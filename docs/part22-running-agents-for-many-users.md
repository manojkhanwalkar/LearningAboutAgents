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

## Check yourself

Chapter 111:
- Why does every store require a tenant context instead of taking a tenant id argument, and what happens without one?
- A Globex user asks about Acme's support hours. Why can the answer not contain Acme's text, even if the model is asked
  nicely?
- How does the shared cache hand one tenant's answer to another, and what single change stops it?
- Why is the quota reserved before the model call, and what is given back afterwards?
- When does a tenant's daily quota reset, and which clock decides?
- How does a test show that each tenant's tool call carried that tenant's own credential?
