# Part 22: Running agents for many users

[Guide home](README.md) · Previous: [Part 21, Beyond APIs: browsers and code](part21-browsers-and-code.md)

Every sample so far was one person at a terminal. Serving an agent means many users at once, each with their own
session, streamed replies, limits per customer, and changes to prompts and models while people are using it. This part
covers those: chapter 110 on serving an agent over HTTP, chapter 111 on keeping customers apart, and chapter 112 on
rolling out changes safely. Chapters 113 and 114 on production monitoring follow as their samples are built. Everything
runs against local fake services and needs no network.

```mermaid
flowchart LR
    H["110 serving over HTTP<br/>sessions, streaming, limits, API keys"] --> T["111 multi-tenancy<br/>tenant context, quotas, cache leak"]
    T --> R["112 safe rollouts<br/>versions, canary, rollback"]
    H -.->|"shares the token bucket"| T
```

---

## 111. Multi-tenancy and quotas — `service.MultiTenantAgent`

```mermaid
flowchart LR
    Q["request from tenant"] --> C["TenantContext<br/>(ScopedValue, set once)"]
    C --> RL{"token bucket<br/>per tenant"}
    RL -->|"empty"| X1["RATE_LIMITED<br/>retry after n s"]
    RL -->|"ok"| P["retrieval:<br/>this tenant's documents only,<br/>then rank"]
    P --> QU{"reserve tokens<br/>(daily, UTC)"}
    QU -->|"over"| X2["OVER_QUOTA"]
    QU -->|"ok"| CA["answer cache<br/>(one per tenant)"]
    CA -->|"miss"| M["model call"]
    CA -->|"hit"| S["settle: 0 tokens"]
    M --> S2["settle: real tokens,<br/>refund the rest"]
```

**The idea.** When one service serves several customers (tenants), the dangerous bugs are not crashes but leaks: one
customer sees another's answer, document or bill. They come from places that are shared by accident, such as a cache, a
memory list or a credential. The defence is to make "which tenant is this?" part of every call and to fail loudly when
it is missing, so a forgotten filter cannot quietly turn into "everyone's data".

**How the sample does it.**
- **A tenant context** (`TenantContext`). The tenant id is checked against a strict pattern (a lowercase letter, then
  1 to 31 lowercase letters, digits or hyphens) and bound in a `ScopedValue` for the length of one request. It is not
  inherited by threads you start yourself, and it is gone when the request ends, so it cannot leak into the next request
  on the same thread. `DocumentStore`, `MemoryStore`, `AnswerCache`, `TokenQuota` and `TenantTools` each call
  `TenantContext.require()` first; without a context they throw `MissingTenantException` with a fixed message that
  names no tenant. A test calls each of them bare.
- **Retrieval filters first** (`DocumentStore.search`). The candidate list is the current tenant's own documents,
  chosen in code before any scoring. The model is never asked to filter, and a question that names the other tenant
  ("What are Acme support hours?" from Globex) finds nothing, because Acme's text is never scored.
- **The leak, then the fix.** `AnswerCache` wraps chapter 32's `SemanticCache`. Shared by everyone, Globex's "what is
  the refund window" is a hit on Acme's earlier question and returns Acme's 30 days. Keyed by tenant (one cache each),
  Globex gets its own 90 days. Both are tests.
- **Each tenant's tools use its own credential** (`TenantTools`). The credential is read from a `SecretStore` under
  the name `crm-<tenant>`, never from a prompt. A test runs a fake CRM that echoes the subject of the token it was
  called with, and Acme's call arrives as `acme-crm`, Globex's as `globex-crm`. The tool returns the customer's name and
  plan only, not the email. Errors are fixed text ("tool not enabled", "tool credential not configured") about the
  caller, not about anyone else.
- **Rate limit and quota.** Each tenant has a `TokenBucket` (chapter 110's) and a daily token quota on the injected
  clock, with the day being the UTC calendar day. The quota is **reserved before** the model call (the prompt's
  estimate plus the 100-token output cap), under one lock, and **settled after**: the unused part is given back, and a
  cache hit or a failed call costs nothing. A test with 64 threads, repeated 20 times, never grants more than the limit.
  A reservation is checked even for a request that turns out to be a cache hit, so a tenant at its limit is refused
  rather than served from cache.
- **Cost** is in `long` micro-dollars (2,000 per 1,000 tokens, rounded up) and printed with `Locale.ROOT`, never as a
  `double`.
- **Customer content stays small.** A prompt holds at most 2 document excerpts of 300 characters and 2 memories of 80,
  each escaped and fenced, with control characters removed. Nothing logs a question, a document or an answer.

**The real output** (a scripted run with the placeholder model, not a measurement; columns shortened):

```text
1. Shared cache (chapter 32's cache, one for everyone)
  acme: What is the refund window?   OK  hit=false tokens=72  From our documents: The Acme refund window is 30 days from delivery.
  globex: what is the refund window  OK  hit=true  tokens=0   From our documents: The Acme refund window is 30 days from delivery.
2. Cache keyed by tenant
  acme: What is the refund window?   OK  hit=false tokens=72  From our documents: The Acme refund window is 30 days from delivery.
  globex: what is the refund window  OK  hit=false tokens=74  From our documents: The Globex refund window is 90 days from purchase.
3. A question that names the other tenant
  globex: What is Acme's support hours? OK  hit=false tokens=60  I have no document about that.
4. Each tenant's tool uses its own credential
  acme: customer_lookup 1            customer 1: Avery Lane, plan team
  globex: customer_lookup 2          customer 2: Blake Moor, plan starter
5. Rate limit (burst 3, one more request earned per 10 s)
  rapid: request 1..3                OK
  rapid: request 4                   RATE_LIMITED  rate limit: retry after 10 s
6. Daily quota (250 tokens) and the next UTC day
  tiny: request 1, 2                 OK  (62 and 73 tokens)
  tiny: request 3, 4                 OVER_QUOTA  daily token quota used up; it resets at 00:00 UTC
  16 hours later (a new UTC day):
  tiny: request 5                    OK
7. Usage
tenant     requests   tokens       cost  hits  rate  quota
acme              1       72  $0.000144     0     0      0
globex            2      134  $0.000268     0     0      0
rapid             4      211  $0.000422     0     1      0
tiny              5      219  $0.000438     0     0      2
```

**Going deeper.**
- *Why a context and not an argument.* A `tenantId` parameter can be forgotten, or passed the wrong value deep in a
  call chain. A context that must be present turns the forgotten case into an exception in the first test.
- *Why reserve, then settle.* Checking "used so far" and adding later lets two concurrent requests both pass. Reserving
  under one lock makes the check and the spend one step.
- *Why unknown tenants get one message.* "Unknown tenant" is the same for a bad id and a missing one, so the service
  does not tell a caller which tenant ids exist.
- *Limits.* Tenants and their keys live in memory (at most 50). Token counts are an estimate (four characters a token),
  not the model's own count. Documents are ranked by shared words, which is crude. The model's own tool loop is not
  included: `useTool` runs one call. A shared cache is kept as an option only to show the leak. Rate limits and quotas
  are per process, so several servers need a shared store.

**What to look for.** Globex receiving Acme's 30 days in step 1 and its own 90 in step 2; "no document" in step 3;
the rejected counts in the usage table matching the refusals above it.

**Try this.**
- Add a document to Globex that mentions "Acme" and see that it, not Acme's, is found.
- Lower Acme's burst to 1 and watch the rate column.
- Remove the `TenantContext.require()` call from `AnswerCache.lookup` and read which test fails.

**In production.** Put the tenant id in the authenticated session, not in the request body. Add a test that fails when a
new store or cache is added without a tenant key. Meter usage from the model's real token counts, and alert on a tenant
close to its quota before it is refused.

---

## 112. Versioned configs and safe rollouts — `service.ConfigRollout`

```mermaid
flowchart LR
    C["AgentConfig<br/>(immutable)"] --> H["SHA-256 of a<br/>canonical text"]
    H --> R["registry file<br/>named by the hash"]
    S["session id"] --> B["bucket 0-99<br/>(SHA-256 of salt + id)"]
    B -->|"bucket < 10"| CAN["canary version"]
    B -->|"otherwise"| STA["stable version"]
    CAN --> M["metrics per version"]
    STA --> M
    M --> D{"minimum sessions<br/>on both sides?"}
    D -->|"no"| W["keep watching"]
    D -->|"guardrail breached"| RB["ROLLED_BACK<br/>stable serves everyone"]
    D -->|"all held"| PR["PROMOTED<br/>canary serves everyone"]
```

**The idea.** A new prompt, model or tool set changes what the agent does for every user, so it is a deployment and
should be handled like one: stored as a version that can never change, shown first to a small share of sessions, watched
against the current version, and withdrawn automatically if it does worse. A person editing a prompt in a settings page
and hoping is the opposite of this.

**How the sample does it.**
- **An immutable version** (`AgentConfig`). A record of prompt layers, model name, tool set, temperature and output cap.
  The constructor copies the lists (a tool set is sorted and de-duplicated, because it has no order; prompt layers keep
  theirs) and checks every field. Its **content hash** is SHA-256 over a canonical text in which every field is written
  as `name=length:text`, so a value cannot imitate the end of a field: `["ab", "c"]` and `["a", "bc"]` hash differently,
  and so does one layer that contains text shaped like a second layer. Numbers use `Locale.ROOT`, and `-0.0` is turned
  into `0.0` so equal values hash alike.
- **A registry folder** (`ConfigRegistry`). Each version is a file named by its hash, written to a temporary file and
  moved into place atomically. Storing the same config again changes nothing; a file that already exists with other
  content is refused. A load checks that the id is 64 lowercase hex characters before it touches the file system,
  refuses symlinks and files over 64 KiB, and **recomputes the hash**: a file edited by hand no longer hashes to its own
  name and raises `TamperedConfigException` instead of being served. The folder holds at most 200 versions.
- **Sticky assignment** (`Rollout.bucket`). The bucket is the first 8 bytes of SHA-256 over the rollout's salt (the
  candidate's hash) and the session id, as an unsigned number modulo 100. It is not `String.hashCode`, which is not
  specified to stay the same between releases and is easy to bias. A session is on the canary when its bucket is below
  the percent, so it stays on one version for its whole life, a test over 20,000 ids finds between 9% and 11%, and
  raising the percent keeps every earlier canary session on the canary. Using the candidate as the salt means the same
  unlucky sessions are not always the first to try each new version.
- **Metrics per version** (`RolloutMetrics`). Only counters: sessions, successes, escalations, cost in whole
  micro-dollars (a `long`, never a `double`) and latency, so memory does not grow with traffic. The chapter 113 and 114
  samples can reuse the class.
- **A rule for rolling back** (`Rollout`). Nothing is decided until **both** versions have at least `minSessions`
  sessions. Then the canary is rolled back if its escalation rate is higher by more than the allowed rise, its success
  rate lower by more than the allowed drop, or its cost per session over the allowed share of the stable version's.
  Otherwise it is promoted. The decision is made once and a later bad run does not undo it.
- **An A/B test that waits** (`TwoProportionTest`). It compares two rates with the pooled two-proportion z-test
  (`z = (p1 - p2) / sqrt(p(1 - p)(1/n1 + 1/n2))`, two-sided p-value from the normal distribution). Below the minimum
  sample size it returns `NOT_ENOUGH_DATA`, and the report prints "not enough data yet" rather than a winner. The tests
  check hand-computed values: 60 of 100 against 40 of 100 gives z = 2.8284 and p = 0.004678.
- **Every trace names its version.** `ConfigRollout.begin` writes a `Trace` with the session id, the config hash and
  which rollout assigned it; `finish` feeds the result to the rollout only if the session began in that rollout. The
  trace list is capped at 5,000 and the drops are counted.
- **No model here.** The simulation draws each session's outcome from a seeded random source with a different rate per
  version, so no agent reply is produced and nothing calls Ollama.

**The real output** (a scripted run of 2,000 sessions with a seed and made-up rates, not a measurement of any model;
hashes shortened):

```text

Scripted run (seeded, made-up rates; not a measurement).
Registry holds 3 versions:
  v1 = 7587a8170017
  v2 = 3ff110f000c4
  v3 = fa3eeb57728d

Canary v2 against v1: PROMOTED (no guardrail breached after the minimum number of sessions)
  v1  n=420 success=72.4% escalated=13.3% cost=$0.000450 latency=1094 ms
  v2  n=50 success=92.0% escalated=4.0% cost=$0.000433 latency=986 ms
  A/B on success (canary first), at least 1000 sessions each: not enough data yet
  A/B on success (canary first), at least 30 sessions each: first is higher (z=3.01, p=0.0026)
Canary v3 against v2: ROLLED_BACK (escalation rate rose by more than the allowed amount)
  v2  n=473 success=85.2% escalated=7.2% cost=$0.000430 latency=1001 ms
  v3  n=50 success=74.0% escalated=26.0% cost=$0.000436 latency=975 ms
  A/B on success (canary first), at least 1000 sessions each: not enough data yet
  A/B on success (canary first), at least 30 sessions each: second is higher (z=-2.06, p=0.0393)

Version serving everyone at the end: v2
Traces kept: 2000, dropped: 0, sessions finished outside a running canary: 1007
```

**Going deeper.**
- *Why hash a canonical text and not the JSON file.* Two serialisations of the same config (key order, spacing) would
  hash differently, and two different configs must never hash alike. The canonical text has one form, and the file is only
  a storage format that is checked against it on load.
- *Why a minimum on both sides.* The canary is the small side. Deciding when the stable side has 400 sessions and the
  canary 6 would act on noise. In the run, each decision comes after the canary's 50th session.
- *Why the A/B test and the guardrails differ.* The guardrails are a cheap, fixed rule that acts. The test answers a
  different question, "is this difference more than chance?", and is stricter about small samples: at 50 sessions each
  the report still says "not enough data yet" when asked for 1,000, and shows what the test would say at 30.
- *Why the stable version changes only on promotion.* A rolled-back candidate leaves the stable version untouched, so
  the next candidate is compared against the same baseline.
- *Limits.* The rates are invented, and the sample ends where the monitoring chapters begin: it does not look at quality
  beyond success, escalation, cost and latency. Thresholds are per-rollout settings with no statistical correction for
  looking repeatedly, so a rollout with a small minimum can still be fooled by noise; the minimum has to be sized for the
  traffic. The registry and the rollout live in one process. Cost per session is an average, so one very expensive
  session can hide in it.

**What to look for.** `Canary v2 ... PROMOTED` and `Canary v3 ... ROLLED_BACK` with a reason that names the rule; the
v3 canary count stopping at 50 and the stable version staying on v2; and the two A/B lines for the same data, one
refusing to name a winner.

**Try this.**
- Change v3's escalation rate to 0.10 and see it promoted instead.
- Raise the minimum to 200 sessions and see the canary still running at the end of the 2,000 sessions.
- Edit one character of a file in the registry folder and call `load`: the tamper check refuses it.

**In production.** Keep the registry in version control or object storage with write-once rules, and log the hash on
every request. Send canary traffic by something stable (a user or account id) rather than a fresh session when users
compare experiences. Alert on a rollback, and keep a way to roll back by hand that does not need the metrics to agree.

---

## Check yourself

Chapter 111:
- Why does every store require a tenant context instead of taking a tenant id argument, and what happens without one?
- A Globex user asks about Acme's support hours. Why can the answer not contain Acme's text, even if the model is asked
  nicely?
- How does the shared cache hand one tenant's answer to another, and what single change stops it?
- Why is the quota reserved before the model call, and what is given back afterwards?
- When does a tenant's daily quota reset, and which clock decides?
- How does a test show that each tenant's tool call carried that tenant's own credential?

Chapter 112:
- Why is a config's hash computed over a canonical text with lengths, and what would go wrong with plain concatenation?
- How does the registry notice that someone edited a stored version by hand?
- Why is the canary chosen by a hash of the session id, and why not `String.hashCode` or a random number per request?
- What stops the rollout from deciding after six canary sessions?
- Name two ways a canary can be judged worse. Which one needs a threshold you choose, and which needs a sample size?
- At 50 sessions each, why does the A/B report say "not enough data yet" while the rollout has already promoted the canary?
