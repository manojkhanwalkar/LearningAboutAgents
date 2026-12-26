# Part 22: Running agents for many users

[Guide home](README.md) · Previous: [Part 21, Beyond APIs: browsers and code](part21-browsers-and-code.md)

Every sample so far is a `main` method for one person at a terminal. Serving an agent means many users at once, each
in their own session, replies streamed as they happen, limits per customer, and prompts and models that change while
people are using them. This part covers three things: the shape of an agent API (chapter 110), what must be kept apart
when one service has several customers (chapter 111), and how to roll out a changed prompt or model safely (chapter
112). Chapter 113 starts the production monitoring that chapter 114 completes: it scores a sample of live sessions away
from the request path and alerts when quality or the mix of questions drifts (chapter 114 follows as its sample is built).
Everything runs on the loopback address with scripted models, and the tests use real HTTP on a free port and never touch
the network.

```mermaid
flowchart LR
    A["110 serving an agent over HTTP<br/>sessions, streaming, limits, keys"] --> T["111 multi-tenancy and quotas<br/>tenant context on every store, cache and tool"]
    A --> C["112 versioned configs and rollouts<br/>canary, metrics, rollback"]
    T -.->|"a tenant id on every request"| C
    C -.->|"every trace carries the config version"| A
    C --> O["113 online evaluation and drift<br/>sampled judges, daily windows, alerts"]
    A -.->|"session traces"| O
```

---

## 110. Serving an agent over HTTP — `service.AgentHttpService`

```mermaid
flowchart LR
    C["client<br/>X-Api-Key"] --> G{"checks, in order<br/>host, headers, key,<br/>rate, owner, body"}
    G -->|"refused"| E["short JSON error<br/>401 403 404 413 429 431"]
    G -->|"ok"| S{"one run per session?<br/>run slot free?"}
    S -->|"no"| E2["409 or 429<br/>with Retry-After"]
    S -->|"yes"| R["run thread<br/>AgentLoop"]
    R -->|"AgentEvent"| Q["bounded frame queue"]
    Q --> W["handler thread<br/>writes server-sent events,<br/>heartbeat, timeout"]
    W -->|"write fails"| X["cancel the run"]
    CA["POST cancel"] --> X
    X --> R
    R --> P["history saved<br/>(memory or file)"]
```

**The idea.** An agent API is more than a function behind a URL. A run takes seconds and has steps worth showing, so the
reply is a stream of events. A run costs money, so the server must say no when it is busy, and stop a run nobody is
waiting for. Callers are not trusted: they bring a key, their own sessions, and sometimes a body that is too big or
never ends. The sample is a small server on the JDK's `HttpServer` that does the lot with the harness loop from Part 16.

**How the sample does it.**
- **Endpoints.** `POST /sessions` makes a session and returns its id. `POST /sessions/{id}/messages` takes
  `{"text": "..."}` and streams the run. `POST /sessions/{id}/cancel` stops the run in progress. `GET /sessions/{id}`
  returns the history, and `DELETE /sessions/{id}` erases it and frees its place in the store (409 while a run is in
  progress). `GET /health` needs no key. `GET /`, `/app.js` and `/app.css` are the browser page. The server
  binds to `127.0.0.1` only, and each request runs on a virtual thread.
- **The stream** is server-sent events: lines `event: name` and `data: {...}`, then a blank line. The harness's
  `AgentEvent`s become `turn`, `tool_call`, `tool_result` (the size of the result, never its text), `rejected` and
  `stopped`. The final answer then arrives as `text` events of at most 24 characters, and a `done` event closes the
  stream. The data is one line of JSON, and JSON escapes every line break, so model text with a newline in it cannot
  begin a new field (a test sends exactly that). The loop returns its answer only when the run ends, so the chunks are
  a replay of a finished answer, not live tokens; chapter 24's `llm.StreamingLlm` is the way to get those.
- **Keys.** Every `/sessions` call needs `X-Api-Key`. The valid keys are secrets in the `SecretStore` of chapter 96,
  named at start-up. The presented key is hashed with SHA-256 and compared with each configured key's hash using
  `MessageDigest.isEqual`, over all keys, so neither the length nor the position of a match shows in the time. Missing
  or wrong gives 401 with one fixed message; the key is never logged or echoed.
- **Ownership.** A session belongs to the key that made it. Any other key gets 404 on history, messages and cancel, the
  same answer as for an id that does not exist, so a key cannot learn which ids are real. Ids are 128 random bits from
  `SecureRandom`, checked against a strict pattern (32 hex digits) before any lookup or file path.
- **Limits** (each has a test): at most `maxRuns` runs at once, then 429 with `Retry-After: 1`. One run per session, a
  second message gets 409, decided by one atomic `putIfAbsent`; a test fires six at once and exactly one starts. A
  `TokenBucket` per key (the class shared with chapter 111): 429 with `Retry-After` in whole seconds, computed from the
  bucket. A body over the cap gets 413, whether the client states its size or sends it in chunks; the read is bounded
  (`readNBytes(max + 1)`, never an unbounded read) and has a deadline, so a client that stalls mid-body is cut off.
  More than the allowed number or size of headers gets 431. A run has a timeout. The store holds at most N sessions and
  *refuses* the next one (429), never evicting a stranger's quietly; a client frees its own with `DELETE`. A session keeps its last 20 turns of 2000
  characters, and the history says how many older turns it dropped.
- **Cancel and disconnect.** The run owns a virtual thread; the handler thread drains a bounded queue of frames and
  writes them. A cancel call, the timeout, or a failed write interrupts the run's thread, and the harness loop stops at
  the start of its next turn (chapter 73). A client that closed its connection is found by the heartbeat, a comment line
  `: ping` sent when the stream is idle, whose write fails. Cancellation is cooperative: a model call already in flight
  finishes first, and a run that ignores the interrupt keeps its run slot until it returns, so the limit counts real
  work. The client is answered after a short grace period either way.
- **Errors say little.** Every error is `{"error": "..."}` with a fixed message. A model that throws gives "the run
  failed" in the stream and the exception's class name in the log, never its message (it may hold prompt text). A run
  that is cancelled, times out or ends without an answer says so in an `error` event before `done`.
- **The page** is served with `Content-Security-Policy` (scripts and styles only from the same origin, no inline
  script), `X-Content-Type-Options: nosniff`, `Cache-Control: no-store` and no CORS header. It checks the `Host` header,
  which stops a web page reaching the service through a rebound DNS name. `EventSource` cannot send a header, and a key
  in a URL ends up in logs and history, so the page reads the stream with `fetch` and sends the key in a header, kept
  only in the page's memory. Model text goes in with `textContent`, never `innerHTML`. Native labelled controls, a
  visible focus ring, and an `aria-live` region for the streamed answer make it usable by keyboard and screen reader.
- **Sessions on disk.** `SessionStore.FileStore` writes one JSON file per session under one folder, to a temporary
  name and then an atomic move, so a crash leaves the old file or the new one. It reads only a regular file (never a
  link) of at most 512 KiB, checks every field, and counts and skips a file that fails. `AGENT_SESSIONS_DIR` sets the
  folder (default `target/sessions`).
- **The agent sees one message.** `AgentLoop.run` takes one task, so each call starts fresh and the history is kept for
  the client. Feeding old turns back is a design choice with a cost (tokens, and untrusted text carried forward).

**The real output** (a scripted run that starts the service and calls it over HTTP, not a measurement; the session id
differs on every run):

```text
POST /sessions with a wrong key -> 401
POST /sessions -> 201 (id 32 hex)
POST .../messages -> 200, the event stream:
  event: turn
  data: {"seq":1,"turn":1}
  event: tool_call
  data: {"seq":2,"tool":"add","argChars":18}
  event: tool_result
  data: {"seq":3,"tool":"add","resultChars":2,"outcome":"TOOL_OK"}
  event: turn
  data: {"seq":4,"turn":2}
  event: stopped
  data: {"seq":5,"reason":"FINAL_ANSWER"}
  event: text
  data: {"chunk":"The sum of 12 and 30 is "}
  event: text
  data: {"chunk":"42, worked out by the ad"}
  event: text
  data: {"chunk":"d tool."}
  event: done
  data: {"status":"completed"}
GET /sessions/{id} -> 200 {"id":"...","droppedTurns":0,"history":[{"text":"What is 12 plus 30?","role":"user"}, ...]}
stats: Stats[started=1, ended={COMPLETED=1, ...}, busy=0, rateLimited=0, unauthorized=1, sessionsRefused=0, persistFailures=0]
```

To use the page, set `AGENT_API_KEYS` to the names of environment variables that hold keys, set those variables, and run
`./mvnw exec:java -Dexec.mainClass=com.learning.agents.service.AgentHttpService -Dexec.args="--serve 8080"`.

**Going deeper.**
- *Why a bounded queue between the run and the socket.* The run must never wait on a slow client, and the client must
  never see events out of order. One queue, written by the run and read by one thread, gives both. A run produces at
  most about 50 events and 170 chunks, far under the cap, so a full queue is a bug that fails the run.
- *Why 404 and not 403 for another key's session.* A 403 confirms the id exists. Same answer for "not yours" and "not
  there" leaves nothing to probe.
- *Why refuse sessions instead of evicting.* Evicting the oldest would let one caller push another's session out.
- *Limits.* The JDK server has no cap on open connections; a reverse proxy or the operating system must provide one.
  The body deadline closes the exchange on a timer. The loop keeps one run to one thread and no state between runs, so
  scaling out means a shared session store and sticky routing for a running stream. Keys are compared as digests, but
  nothing rotates them. Sessions do not expire: a client deletes its own, and nothing else removes old history (an
  idle-session expiry and a per-key session quota, chapter 111, are the next steps). There is no TLS: it listens on loopback, and a real deployment puts TLS in front.

**What to look for.** The order of the events, with sizes where a result would be; the 401 that never says why; the
`stopped` event before the chunks.

**Try this.**
- Set the run limit to 1, start two long runs and read the 429 and its `Retry-After`.
- Close the browser tab during a run and watch the run end as `DISCONNECTED` in the stats.
- Put a symbolic link in the sessions folder and see the file counted as corrupt, not read.

**In production.** Put TLS and a connection limit in front, rotate keys, send the counters to your monitoring, and
decide how much history the agent should see on each call.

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
  estimate plus the 100-token output cap), under one lock, and **settled after** on the day it was booked (so a
  request that runs past midnight never refunds yesterday's tokens from today): the unused part is given back, and a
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
  into `0.0` so equal values hash alike. A layer with an unpaired surrogate is refused, because UTF-8 would write it as
  `?` and it would hash like a layer that really has a `?`.
- **A registry folder** (`ConfigRegistry`). Each version is a file named by its hash, written to a temporary file and
  moved into place atomically. Storing the same config again changes nothing; a file that already exists with other
  content is refused. A load checks that the id is 64 lowercase hex characters before it touches the file system,
  refuses symlinks and files over 256 KiB (room for the largest valid config written with JSON escapes), and **recomputes the hash**: a file edited by hand no longer hashes to its own
  name and raises `TamperedConfigException` instead of being served. The folder holds at most 200 versions.
- **Sticky assignment** (`Rollout.bucket`). The bucket is the first 8 bytes of SHA-256 over the rollout's salt (the
  candidate's hash) and the session id, as an unsigned number modulo 100. It is not `String.hashCode`, a 32-bit sum
  under which ids that differ only in their last character land in neighbouring buckets, so sequential ids would join
  the canary in runs. A session is on the canary when its bucket is below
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
  which rollout assigned it; `finish` feeds the result to the rollout only if the session began in that rollout on that
  version and has not finished already, so a repeated or forged finish is ignored rather than counted twice. The trace
  list and the open sessions are each capped at 5,000 and the drops are counted.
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
  different question, "is this difference more than chance?", and is stricter about small samples: with 50 canary
  sessions the report still says "not enough data yet" when asked for 1,000 on each side, and shows what the test would say at 30.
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

## 113. Online evaluation and drift — `monitoring.OnlineEvaluator`

```mermaid
flowchart LR
    S["finished session"] --> C["code metrics<br/>every session, O(1)"]
    S --> H{"SHA-256 of id<br/>in the 10% sample?"}
    H -->|"no"| X["done"]
    H -->|"yes"| Q{"bounded queue<br/>has room?"}
    Q -->|"no"| D["dropped and counted"]
    Q -->|"yes"| R["redact, flatten,<br/>cap, escape, fence"]
    R --> J["judges: groundedness,<br/>policy, tone (PASS or FAIL)"]
    J --> W["day window<br/>counters only"]
    C --> W
    W --> A{"min count AND<br/>min effect size?"}
    A -->|"yes"| AL["alert that says what changed"]
    A -->|"no"| Q2["no alert"]
```

**The idea.** An offline eval says the agent was good on your test set. It cannot say whether it is good on today's
traffic, and traffic changes: a product launches, a policy is rewritten, a model is updated behind an alias. Monitoring
is evaluation that never stops: cheap numbers for every session, a judged sample for quality, and a comparison of each
day with the days before it. The two ways to get it wrong are to watch too little (a week of bad answers before anyone
notices) and to alert on noise (so that people stop reading alerts).

**How the sample does it.**
- **Session traces.** `SessionTrace` is the shape example 78 records: ids, tool errors, turns, latency, tokens, cost in
  micro-dollars (a `long`), whether a person took over, and the question and answer text that the judges read. The
  constructor refuses a malformed id or a negative count. The simulation runs seven days on an injected clock and a
  seeded random source; on day 5 a product launch brings "Aurora" questions that the agent handles badly (more
  escalations, more tool errors, answers with nothing to back them).
- **Code metrics on every session.** `observe` adds the session to its day window (counters only, so memory does not
  grow with traffic) and returns. It does no model call and no embedding. At most `maxDays` (14) windows are kept; an older
  one is evicted and counted, and a trace dated more than a day ahead of the clock is refused, so a bad timestamp cannot
  push real days out.
- **A stable 10% sample.** A session is judged when the first eight bytes of the SHA-256 of its id, taken as an unsigned
  number modulo 10,000, are below 1,000. It is not `String.hashCode`, so sequential ids do not cluster, and the same
  session is always in or out. A test over 20,000 ids finds between 9.25% and 10.75%, and another recomputes the
  hash independently.
- **Judges off the request path.** Sampled sessions go to a `ThreadPoolExecutor` with a fixed number of workers and a
  bounded queue. When the queue is full the sample is dropped and counted (`droppedSamples`), and `observe` returns at
  once either way. A test holds the one worker on a latch and checks that requests keep returning and that the drops are
  counted. The model function has to carry its own timeout: a stuck call holds a worker.
- **Judges see redacted text only.** The text is redacted first (`UnaryOperator<String>`, by default the earlier
  `PersonalDataRedactor`; example 83 will replace it with a stronger one through this one argument), then control
  characters are flattened, each field is cut to 800 characters, and the result is escaped and placed inside a fence the
  prompt calls data. The redaction runs on the whole text up to 20,000 characters and the cut comes after it, because a
  cut before redaction could leave half an email address that no pattern matches. A longer text, or a redactor that
  throws, skips the sample and counts it: nothing raw ever goes to a model. A test checks that the prompt holds neither
  the email nor the phone number from the trace.
- **A strict label list.** A judge must answer exactly `PASS` or `FAIL`. `pass`, `PASS because...`, an empty reply and
  an exception are all `invalid`: counted per judge and day, and never a pass.
- **Windows and baselines.** Each day is compared with the up to three days before it. Quality uses the existing
  `TwoProportionTest` on the judge pass rates. Topics use the share of sampled questions in each cluster: each question
  is embedded (here `HashingEmbeddingModel`) and put with the nearest of four fixed centroids (orders, refunds, account,
  aurora), or in `other` when nothing is close enough; the distance between today's shares and the baseline's is the
  total variation distance, half the sum of the absolute differences.
- **Alerts with a floor.** A quality alert needs at least 50 judged sessions today and in the baseline, a significant
  difference at the 1% level **and** a fall of at least 10 points; a topic alert needs 50 sampled sessions on each
  side and a distance of at least 0.20. The text names the change and where the failures are: "groundedness fell from
  92% to 77% on 140 sampled sessions; 75% of failures are about aurora". Numbers use `Locale.ROOT`.
- **Rules you can add.** `addRule(name, rule)` takes a function from today's `DayMetrics` and the baseline to an optional
  alert text. Chapter 114 adds "refunds per ticket over 1" this way.
- **A file for the dashboard.** `writeMetrics` writes the daily counters as JSON to a plain file name under a folder you
  give it, through a temporary file and an atomic move. It holds counters, topic names and judge counts, and no session
  text.

**The real output** (a scripted run: seeded traffic and a placeholder judge whose labels come from a hash of the prompt,
so it shows the mechanism, not a measurement of any model):

```text
Scripted run (seeded, made-up judge labels; not a measurement).
day        sessions  esc%  toolErr  latency  cost/session  judged  ground  policy  tone  invalid  dropped
2026-03-02      1400    6%       79   2019ms     $0.011024     147     92%     97%  100%        3        0
2026-03-03      1400    6%       61   1982ms     $0.011016     128     91%     97%  100%        3        0
2026-03-04      1400    5%       59   1998ms     $0.011077     138     94%     98%  100%        1        0
2026-03-05      1400    7%       60   2027ms     $0.011082     137     91%     99%  100%        0        0
2026-03-06      1400   16%      151   2417ms     $0.011078     141     77%     96%  100%        2        0
2026-03-07      1400   15%      141   2464ms     $0.011062     137     72%     97%  100%        2        0
2026-03-08      1400   15%      182   2468ms     $0.011006     136     65%     97%  100%        2        0
metrics written to monitoring/daily-metrics.json

ALERT 2026-03-06 [groundedness-drop] groundedness fell from 92% to 77% on 140 sampled sessions; 75% of failures are about aurora
ALERT 2026-03-06 [topic-drift] topic mix moved (distance 0.32 on 141 sampled sessions): aurora rose from 0% to 21%
ALERT 2026-03-07 [groundedness-drop] groundedness fell from 87% to 72% on 137 sampled sessions; 87% of failures are about aurora
ALERT 2026-03-07 [topic-drift] topic mix moved (distance 0.25 on 137 sampled sessions): aurora rose from 7% to 32%
ALERT 2026-03-08 [groundedness-drop] groundedness fell from 80% to 65% on 134 sampled sessions; 94% of failures are about aurora
ALERT 2026-03-08 [topic-drift] topic mix moved (distance 0.20 on 136 sampled sessions): aurora rose from 18% to 38%
```

Days 1 to 4 stay quiet although the pass rate wobbles by a few points; day 5 fires, and the alert already points at the
new product. Days 6 and 7 keep firing, but each says "from 87%" and "from 80%" and not "from 92%": the baseline of the
three days before now includes the bad days. A baseline that moves with the data comes to accept a problem that lasts, so
a real system also compares with a fixed reference period. The `invalid` column shows replies that were not a clean label (one in 200 here), counted instead of
being read as a pass.

**Going deeper.**
- *Why sample and not judge everything.* A judge call costs about as much as the answer it checks. Ten percent
  gives about 140 verdicts a day here, enough to see a 15-point change; the cheap metrics cover every session. The rate
  is a setting, and the hash makes a rerun on the same traffic judge the same sessions.
- *Why a minimum count and a minimum effect size.* The first alone alerts on a trivial change measured over a huge
  number of sessions; the second alone alerts on a big swing over six sessions. A test with 1,000 sessions a day and a
  6-point fall checks that a significant but small change stays quiet.
- *Why drop and count instead of waiting.* A request that waits for a judge turns a slow judge model into a slow product.
  The count tells you the sample is thinner than planned.
- *Why topic drift.* Quality scores fall after the questions change, and the topic shares change before. They also
  explain a fall: "75% of failures are about aurora" is a different next step from "everything got worse".
- *Limits.* The judges are another model and make mistakes; a judge from the same family as the agent tends to like its
  answers. Topics are measured on the sampled sessions, not all of them, and the four centroids are fixed: a new topic
  with no centroid lands in `other`. The redactor is pattern based and not a guarantee. The three-day baseline is
  blind to slow drift, and nothing corrects for looking at many rules every day, so some false alerts are expected.
  The simulation's numbers are invented.

**What to look for.** Days 1 to 4 with no `ALERT` lines; the first `ALERT` on 2026-03-06 naming `aurora`; the `invalid`
column above zero while the pass rates ignore it; `dropped` at 0 because the queue is large enough for 140 samples.

**Try this.**
- Set `sampleBasisPoints` to 100 (1%) and see that the alert no longer fires: the sample is below the minimum count.
- Change a judge to answer `pass` in lower case and watch every verdict become `invalid`.
- Replace the redactor with `text -> text` and read the prompts the judge function receives.

**In production.** Send the daily JSON to the dashboard you already have and page on the alerts, not the table. Keep a
human-labelled set of sessions to check the judges against, re-check it when you change the judge model, and store the
judge verdicts with the session id (not the text) so a disputed alert can be traced.

---

---

## Check yourself

Chapter 110:
- Why does the stream carry the size of a tool result and not the result, and what stops model text from adding a field
  to an event?
- What happens, step by step, when a client closes its tab in the middle of a run, and why can the run still hold its
  slot for a while?
- A second key asks for the first key's session. What does it get, and why not 403?
- Six messages arrive for one session at once. Which line decides who runs, and what do the others get?
- Why does the page not use `EventSource`, and where does the key live?
- Which limits protect memory, and what does each do when it is reached?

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
- With 50 canary sessions, why does the A/B report say "not enough data yet" while the rollout has already promoted the canary?

Chapter 113:
- Why is the sample chosen by a hash of the session id, and what would `String.hashCode` do to it?
- What happens to a sampled session when the judge queue is full, and why is that better than waiting?
- Why is the session text redacted before it is cut to length, and what happens when the redactor fails?
- A judge replies "PASS, it looks fine". What is counted, and why is that not a pass?
- Why does an alert need both a minimum count and a minimum effect size? Give a case that each one alone gets wrong.
- Why do the alerts on days 6 and 7 start from a lower pass rate than the one on day 5, and what would you add to catch a problem that lasts?
