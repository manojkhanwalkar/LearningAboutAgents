# Part 17: Connecting to real systems

[Guide home](README.md) · Previous: [Part 16, Harness engineering](part16-harness-engineering.md) · Next: [Part 18, Processes and documents](part18-processes-and-documents.md)

Up to here the tools were functions in the same program. Real tools call other people's services, and three things
change. The agent acts **for someone**, with rights that person granted. The service **misbehaves**: it limits your
rate, splits results into pages, fails half-way and changes its format. And work starts from **events**, not from a
person typing. The chapters read in order: 96, then 97, then 98.

## The fake services

Every chapter in this part talks over real HTTP to small local services in `com.learning.agents.fakes`, each a JDK
`HttpServer` on a free loopback port: an OAuth authorization server, billing, ticketing, a CRM, a calendar, a task
tracker and a warehouse. They serve one seeded fictional company (`fakes.Company`: Fernhill Software's customers,
orders, invoices, staff, products and tickets), so every run sees the same numbers. They behave like software-as-a-service
APIs: bearer tokens with scopes (401 for a dead token, 403 naming the missing scope), a token-bucket rate limit per token
answered with 429 and `Retry-After`, opaque cursors for pages, `Idempotency-Key` on writes (a repeat replays the first
answer; the same key with another body is a 422), and signed webhooks. `FakeService.Faults` injects 429s, 503s and slow
answers. Because the client code only knows a base URL and a token, it would work against a real service by changing
those two. Tests start the fakes on port 0 and never touch the network.

```mermaid
flowchart LR
    A["agent loop<br/>(chapter 73)"] --> TL["tool layer<br/>tokens, retries, parsing"]
    TL -->|"HTTP + bearer token"| S["fake service<br/>scopes, rate limit, pages,<br/>idempotency keys"]
    TL -->|"device flow, refresh, revoke"| O["OAuth server"]
    W["webhook receiver<br/>signature, queue"] --> P["event processor<br/>dedupe, order"]
    S -->|"signed webhook"| W
    P --> TL
```

How the chapters relate:

```mermaid
flowchart LR
    A["96 OAuth, scopes and secrets<br/>who the agent acts for"] --> B["97 real API behaviour<br/>limits, retries, pages"]
    B --> C["98 webhooks and schedules<br/>work that starts from events"]
```

---

## 96. OAuth, scopes and secrets — `integrations.OAuthToolAuth`

```mermaid
sequenceDiagram
    participant U as user
    participant L as tool layer
    participant O as OAuth server
    participant B as billing
    L->>O: device_authorization (orders:read)
    O-->>L: device code, user code
    L->>U: open the page, enter the code
    U->>O: approve
    L->>O: token (poll)
    O-->>L: access + refresh token
    L->>B: GET /orders/1042 (Bearer)
    L->>O: refresh (token near expiry)
    L->>B: POST /refunds
    B-->>L: 403 needs scope refunds:write
    L->>U: step-up consent (orders:read refunds:write)
    L->>B: POST /refunds (new token, same idempotency key)
```

**The idea.** An agent that calls a service acts on someone's behalf. It should hold a token that carries only the
rights the task needs, ask for more when it needs more, and lose them when the person says so. The token and every other
secret belong to the **tool layer**: they never go into the prompt, the trace or the model's reply, because anything in
a prompt can come back out.

**How the sample does it.**
- **Device authorization flow** (`DeviceFlowClient`, RFC 8628). It suits a console program: the client asks for a
  device code with the scopes it wants, shows the user a short code and a page to approve it on (`ConsentPrompt`), and
  polls the token endpoint at the server's interval until the user approves, declines or the code expires. A client that
  polls too fast gets `slow_down`, and the interval grows by 5 seconds for that poll and every later one (the fake server
  enforces this). Polling stops after `MAX_POLLS = 20`. In `main` the "user" approves at once (`OAuthServer.approve` stands in for the browser page);
  tests approve, decline or let the code expire.
- **Per-tool scopes.** `get_order` needs `orders:read`, `refund_order` needs `refunds:write`. The agent starts with
  read only. When the refund meets `403 insufficient_scope`, `ToolLayer.call` does not hand the model an error to work
  around: it runs a **step-up consent** for the scopes it holds plus the missing one, and tries the call once more. If the
  user declines, the model gets "the user did not grant [...]; do not retry, tell the user". A second 403 after consent
  stops with "still not allowed", so a tool that declared the wrong scope cannot loop.
- **Refresh and revocation** (`TokenStore`). An access token that expires within `REFRESH_SKEW = 2 minutes` is
  refreshed before it is used. The server rotates refresh tokens, so the old pair dies at once. After a step-up the store
  revokes the pair it replaced (a revocation the server cannot take now is tried again at a later store or refresh, after a wait that doubles, and an
  interrupted request keeps the tokens). When the user revokes access, the next call gets 401; the store forgets the
  tokens and the layer asks for consent again (once). A 429 or 5xx from the token endpoint says nothing about consent: the refresh
  fails with an I/O error and the store keeps the pair for the next try, instead of dropping a live refresh token and
  asking the user again.
- **Secrets** (`SecretStore`). An environment implementation and a file implementation: one file per secret, refused
  if group or others can read or write it, if it is a symbolic link or not a regular file, if it is over 4 KB, or if the
  file system has no POSIX permissions (it cannot check, so it does not trust). The client secret is read on every token
  call and never kept in a field. `redactedBy` registers every value a store returns with the `Redactor`.
- **Redaction** (`Redactor`). Every trace line goes through it: registered values, any `Authorization` header value,
  `client_secret=`, `refresh_token=` and similar form fields, and anything shaped like a Fernhill token. `Tokens.toString`
  hides the values too, so printing the record by mistake leaks nothing.
- **Writes are keyed.** `refund_order` sends `Idempotency-Key: refund-<order>-<amount>`, so the retry after step-up, or
  the model asking twice, refunds once.

**The flow, step by step.** A scripted run (`./mvnw exec:java
-Dexec.mainClass=com.learning.agents.integrations.OAuthToolAuth`; the port and the user codes change each run). The
scripted model reads the order, refunds its amount and answers; a wrapper moves the clock 7 minutes per model call, so the
15-minute token nears expiry before the refund:

```
Secrets: refused a 644 file: secret FERNHILL_CLIENT_SECRET is readable or writable by other users: chmod 600 it
Secrets: reading the client secret from a 600 file
1. Read-only consent through the device flow
  CONSENT: open http://127.0.0.1:37441/device and enter ZFNX-VRTM to grant [orders:read]
  (simulated: the user approves on the server)
2. The task: Refund order 1042 in full: the customer was charged twice.
  CONSENT: open http://127.0.0.1:37441/device and enter CZPT-TCDR to grant [orders:read, refunds:write]
  (simulated: the user approves on the server)
  answer: Refunded order 1042 in full; the refund went through.
  token refreshes so far: 1
3. The user revokes the agent's access
  revoked 1 token pair(s)
  CONSENT: open http://127.0.0.1:37441/device and enter VQGM-VSXV to grant [orders:read, refunds:write]
  (simulated: the user approves on the server)
  answer: Order 1042 has $95.00 refunded.
Trace (secrets redacted):
  consent requested for [orders:read]
  POST /oauth/device_authorization (device code) -> 200
  POST /oauth/token grant=device_code -> 200
  consent granted: [orders:read]
  GET /orders/1042 [orders:read] Authorization: Bearer [redacted] -> 200
  POST /oauth/token (refresh) -> 200
  POST /refunds [refunds:write] Authorization: Bearer [redacted] -> 403
  needs scope refunds:write: asking the user, not retrying
  consent requested for [orders:read, refunds:write]
  POST /oauth/device_authorization (device code) -> 200
  POST /oauth/token grant=device_code -> 200
  POST /oauth/revoke -> 200
  consent granted: [orders:read, refunds:write]
  POST /refunds [refunds:write] Authorization: Bearer [redacted] -> 201
  GET /orders/1042 [orders:read] Authorization: Bearer [redacted] -> 401
  token rejected (revoked or expired): consent is needed again
  consent requested for [orders:read, refunds:write]
  POST /oauth/device_authorization (device code) -> 200
  POST /oauth/token grant=device_code -> 200
  consent granted: [orders:read, refunds:write]
  GET /orders/1042 [orders:read] Authorization: Bearer [redacted] -> 200
Consent steps: [[orders:read], [orders:read, refunds:write], [orders:read, refunds:write]]
```

**Going deeper.**
- *Why consent and not a retry.* A model that sees "403 Forbidden" tries something else: another tool, another
  endpoint, a smaller refund. None of that is what the user wants. The missing scope is a question for the person, so
  the tool layer asks it, and the model only hears the answer.
- *Least privilege over time.* Starting with read scopes means a prompt injection in an order note cannot make the
  first token refund anything. The write scope arrives only when the task reaches a write, with the user looking at it.
- *Why the secret is re-read.* Keeping it in a field means it is in every heap dump and in every object printed by
  mistake. Re-reading costs a file read per token call, which is rare.
- *What it does not show.* There is no PKCE (a device-flow client has no redirect), no token encryption at rest (the
  tokens live in memory only), and the "user" approving is a method call, not a browser session. The fake server keeps
  tokens opaque, so a service must ask it what a token allows; a real one may issue signed JWTs that services check
  themselves.

**What to look for.** The 403 followed by "asking the user, not retrying"; the refresh before the refund; the revoke
call after the step-up; the 401 after the user revoked access; no token text anywhere in the output.

**Try this.**
- Make the consent prompt deny the step-up (`fakes.oauth().deny(code)`) and read what the model is told.
- Set `REFRESH_SKEW` to zero and watch a call fail with 401 at the expiry boundary instead.
- `chmod 644` the secret file in a test and see the store refuse it.

**In production.** Use the provider's own flow (device flow for CLIs, authorization code with PKCE for web), store
refresh tokens encrypted per user, keep scopes per tool in configuration that reviewers can read, and log consent
decisions (who, which scopes, when) as an audit trail. A secret manager replaces the file store; the redaction rule
stays.

---

## 97. Real API behaviour — `integrations.ResilientApiClient`

```mermaid
flowchart LR
    C["call"] --> R{"answer"}
    R -->|"2xx / 304"| OK["result"]
    R -->|"429"| RA{"Retry-After<br/>over 60 s?"}
    RA -->|"no, safe to repeat"| W1["wait exactly Retry-After"] --> C
    RA -->|"yes, or a write without a key"| E["tool error"]
    R -->|"5xx or timeout"| S{"safe to repeat?<br/>(GET, or a key)"}
    S -->|"yes, attempts left"| W2["full-jitter backoff"] --> C
    S -->|"no"| E
    R -->|"other 4xx"| E
    OK --> P["tolerant parse:<br/>unknown fields ignored,<br/>missing field = error + warning"]
```

**The idea.** Real APIs limit your rate, split results into pages, fail part-way, time out and change their response
format. A tool layer that handles these keeps the model from seeing the mess, and from causing one: a model that
retries a refund after a timeout may refund twice.

**How the sample does it.**
- **One retry layer, with rules** (`send`). `429` waits exactly the `Retry-After` it was given, in seconds or as an HTTP
  date measured from the reply's `date` header (one second if the header is missing) and fails if it asks for more than
  `MAX_RETRY_AFTER = 60 s` or cannot be read. `5xx`, connection
  errors and timeouts back off with **full jitter**: a random wait between zero and a ceiling of 200 ms that doubles per
  retry up to 5 s, the rule of chapter 30. Other `4xx` answers are never retried. `MAX_ATTEMPTS = 4` per call, the first
  included.
- **Writes are retried only with an idempotency key.** A `POST` without a key is never repeated, on any failure:
  after a timeout or a 503 nobody knows whether it happened, and the model is told exactly that ("it may have happened").
  With a key the service replays the first answer, so a retry is safe.
- **Pagination two ways.** `list_unpaid_invoices` returns one page and its `next_cursor`, and the model asks for the
  next page: it sees every row and can stop early, at the cost of a model call per page. `unpaid_invoices_total` reads
  every page itself, up to `MAX_PAGES = 10`, totals in code and says `complete: yes` or `no: stopped at the 10-page cap`:
  one model call, and the arithmetic is not the model's. A cursor the model sends back is checked against the shape the
  tool returned before it goes into a URL.
- **Tolerant parsing** (`parsePage`). Unknown fields are ignored. A missing or renamed required field (`id`,
  `amount_due`, `status`) is a tool error ("the billing response format changed") plus a warning that lists the fields it
  did see, never a crash and never a silent zero. The page's `next_cursor` is required too (null on the last page): a
  missing one would read as the last page, and fetch-all would call a partial total complete. A cursor the server
  sends must have the same shape, since it is shown to the model.
- **Conditional requests** (`customerProfile`). The profile is fetched with `If-None-Match`; a `304` reuses the cached
  body and counts a saved transfer. The cache keeps at most 100 entries.
- **No real sleeping.** Waits go through an injected sleeper, a clock advance in tests and in `main`, so a 2-second
  `Retry-After` costs nothing. Timeouts are real: the slow fault holds the answer 600 ms against a 250 ms client timeout.

**The flow, step by step.** A scripted run (`./mvnw exec:java
-Dexec.mainClass=com.learning.agents.integrations.ResilientApiClient`). Run 1 injects one 429 (`Retry-After: 2`), one
503 and one slow answer on the first page; the scripted model follows the cursors and adds up the amounts it was shown:

```
Run 1: the model pages (one page per tool call), with faults
  answer: Customer 7 owes $166.25 in unpaid invoices (17 invoices).
  tool calls 4; requests 7, retries 2, rate-limit waits 1, waited 2.9 s, pages 4, errors to the model 0, 304s 0, warnings 0
Run 2: the tool fetches every page (cap 10) and totals
  answer: Customer 7 owes $166.25 in unpaid invoices.
  tool calls 1; requests 4, retries 0, rate-limit waits 0, waited 0.0 s, pages 4, errors to the model 0, 304s 0, warnings 0
Run 3: the service switches to v2 (amount_due renamed total_due)
  answer: I could not read the invoices: the billing tool reported an error.
  WARNING response format changed: an invoice is missing id, amount_due or status (fields seen: [due_date, id, status, total_due])
Conditional requests: the billing profile three times
  requests sent 3, answered 304 (body reused): 2
Writes: POST /charges meets one 503
  without a key: POST failed with 503 and is not safe to repeat: it may have happened
  with a key: retried, answered 201; charges made: 1
```

Run 1 made 7 requests for 4 pages: the 429 cost a 2-second wait, the 503 and the timeout one jittered retry each, and
the model saw none of it. Run 2 got the same total with one tool call. Run 3 met the renamed field and the model was told
the format changed, with the details in the warning, not in the prompt.

**Going deeper.**
- *Why not retry the 429 for a write?* Most services refuse a 429 before doing anything, but some answer it after the
  work (a gateway timing out in front of a slow backend). Without a key you cannot tell, so the rule stays simple.
- *Which pagination when.* Model paging suits browsing and early stopping ("find the first overdue invoice"); fetch-all
  suits totals, counts and anything a model should not do in its head. The cap matters in both: say when you stopped.
- *Why a warning and an error.* The error tells the model to stop using this tool now; the warning tells the operator
  the contract changed. Silently mapping `total_due` to `amount_due` would hide the change until it mattered.
- *Limits.* The jitter source is seeded, so runs repeat. There is one retry layer: the HTTP client below does not
  retry. `HttpJson` streams each body and stops reading one
  char past `MAX_RESPONSE_CHARS = 100000`; such an answer is a tool error and is not retried.

**What to look for.** `rate-limit waits 1` and `retries 2` in run 1; one tool call in run 2; the warning naming
`total_due` in run 3; two `304`s out of three profile reads; one charge made, not two.

**Try this.**
- Inject `faults.unavailable(..., 4)` on the invoices path and see the tool give up after `MAX_ATTEMPTS`.
- Call `allUnpaid(7, 2)` and read `complete: false`.
- Change the slow fault to 100 ms and watch the timeout retry disappear.

**In production.** Put the retry rules in one client used by every tool, publish metrics for retries, waits and
surfaced errors per service, alert on format warnings, and honour a service's documented rate limits before it has to
send a 429.

---

## 98. Webhooks and schedules — `integrations.TriggeredAgent`

```mermaid
flowchart LR
    T["ticketing service"] -->|"POST, X-Fernhill-Signature"| R{"receiver:<br/>signature? timestamp<br/>within 5 min?"}
    R -->|"no"| X["401"]
    R -->|"yes, queue has room"| A["202 at once"] --> Q["bounded queue (100)"]
    R -->|"queue full"| F["503: send later"]
    Q --> WK["one worker"] --> D{"seen id?"}
    D -->|"yes"| SK["skip"]
    D -->|"no"| O{"version vs handled"}
    O -->|"not newer"| DR["drop"]
    O -->|"gap"| H["hold until the gap fills"]
    O -->|"next"| AG["agent: tags + note"] --> H
    P["poller<br/>(cursor file)"] --> D
    S["daily scheduler<br/>(last run file)"] --> DG["digest agent"]
```

**The idea.** Most production agents start from events: a webhook, a schedule, or a change found by polling. Receiving
events safely means checking **who sent them**, **answering at once** (the sender times out and retries if you make it
wait), handling **each event once**, and coping with events that arrive **out of order**.

**How the sample does it.**
- **Signature and replay protection** (`SignatureVerifier`). The header is `t=<unix seconds>,v1=<hex HMAC-SHA256 of
  "t.body">`. The receiver recomputes it with the shared secret and compares in constant time
  (`MessageDigest.isEqual`). The timestamp is inside the signed text, so an old delivery cannot be given a fresh one
  without the secret, and a timestamp more than `MAX_SKEW = 5 minutes` from the receiver's clock, either way, is
  refused. A replay inside the window passes the signature and is caught by the event-id dedupe.
- **Quick acknowledgement and a work queue** (`WebhookReceiver`). The endpoint reads at most 16 KB, checks the
  signature, parses the event and answers `202` as soon as it is on a bounded queue (`QUEUE_SIZE = 100`); a full queue
  answers `503`, so the sender keeps it and tries later. One worker thread takes events off the queue. Refused deliveries
  are logged without waiting for the worker.
- **Dedupe and ordering** (`EventProcessor`). An event id seen before (the last `MAX_SEEN = 1000`) is skipped. Each
  ticket's events are handled in version order: an event at most the version already handled is dropped, and one that
  skips a version is **held** until the missing one arrives, then released in order. At most `MAX_HELD = 10` are held per
  ticket; past that the oldest is handled out of turn (the log says so) and the versions right after it follow in
  order. A model failure is logged and the worker goes on to the next event, and the log keeps only the last
  `MAX_LOG = 1000` outcomes, so a flood of refused deliveries cannot grow memory. The poller skips and logs a row that is not a
  ticket event (a new event type, say), so one row cannot hold back the events after it.
- **The agent.** For each event the model picks tags and writes one note. The subject is cut to 300 characters, its
  line breaks flattened, and escaped inside `<subject>` tags. Tags must come from an allowlist (at most 3), the note is
  cut to 200 characters, and code makes both calls; the note carries `Idempotency-Key: note-<event id>`.
- **Schedules with catch-up** (`DailyScheduler`). A digest runs daily at 17:00 UTC on the injected clock. The last run's
  time is saved to a file (written to a temporary file and moved into place). On start, if a run time passed since the
  last run, the job runs **once**, however many days were missed.
- **Polling fallback** (`EventPoller`). For a service without webhooks, it reads `GET /events` from a cursor saved after
  every page, and only a well-formed `next_cursor` is saved. A restart reads the cursor file and gets nothing it has
  already seen; anything that also arrived by webhook is a duplicate id and is skipped.

**The flow, step by step.** A scripted run (`./mvnw exec:java
-Dexec.mainClass=com.learning.agents.integrations.TriggeredAgent`). The ticketing fake sends a burst: a good event, the
same body signed with the wrong secret, a delivery signed 10 minutes ago, a duplicate, and three versions of ticket
T-100 with version 3 before version 2. Then the program is "down" for three days, and then it polls:

```
1. A burst of webhooks
  T-101 created -> 202
  forged signature -> 401
  replayed (signed 10 min ago) -> 401
  duplicate of T-101 created -> 202
  T-100 v1 -> 202
  T-100 v3 (early) -> 202
  T-100 v2 (late) -> 202
  ?: 401: bad signature
  ?: 401: timestamp outside the 5-minute window
  evt_1: v1 tagged [refund, billing]
  evt_1: duplicate id: skipped
  evt_2: v1 tagged [billing]
  evt_4: version 3 held: waiting for 2
  evt_3: v2 tagged [billing]
  evt_4: released in order
  evt_4: v3 tagged [billing]
  T-100 tags [billing], notes 3
2. The program was down for 3 days; on start the digest catches up once
  ran on start: true, digests 1
  ran again at once: false
  DIGEST: 5 tickets triaged today; billing leads with 2.
3. Polling fallback with a saved cursor
  first poll read 5 events
    evt_1: duplicate id: skipped
    evt_2: duplicate id: skipped
    evt_3: duplicate id: skipped
    evt_4: duplicate id: skipped
    evt_5: v2 tagged [sync, bug]
  after a restart, the poll read 0 events
Events acted on: 5
```

**Going deeper.**
- *Why answer before working.* Webhook senders wait a few seconds, then retry. An agent that takes 20 seconds per event
  would receive every event several times and look slow to the sender. The queue turns the burst into steady work.
- *Why the window and the dedupe.* The signature proves who sent the bytes, not when. The timestamp window limits how
  long a captured delivery stays useful; the dedupe catches a replay inside the window and a sender's honest retries.
- *Ordering is per key.* Events for different tickets need no order between them. For one ticket, handling version 3
  then version 2 would leave the tags of the older text.
- *Limits.* Dedupe and held events live in memory, so a restart forgets them (the polling cursor survives); a real
  receiver keeps the seen ids in its database. The digest saves its run time after the job finishes, so a crash inside
  the job runs it again on the next start: at least once, never once per missed day.

**What to look for.** The two `401` lines and their reasons; `evt_4` held and then released after `evt_3`; one digest
after three days down, and none on the next tick; the first poll skipping four events it already had and acting on the
fifth; the poll after a restart reading nothing.

**Try this.**
- Send the replayed delivery with `now - 299` and watch it pass the window and be skipped as a duplicate.
- Leave version 2 out of the burst and see version 3 wait.
- Delete the cursor file between the two polls.

**In production.** Use the provider's signing scheme and rotate secrets with an overlap period (accept the old and the
new for a while), store seen event ids with a time to live, put the queue in durable storage, and alert on refused
signatures: a burst of them is either a misconfiguration or an attack.

---

## Check yourself

Chapter 96:
- The refund meets a 403 that names `refunds:write`. What does the tool layer do, and why is that better than
  returning the error to the model?
- Why does the store refresh two minutes early, and what happens to the old refresh token?
- The user revokes access between two calls. Which status does the next call get, and what does the layer do?
- Name three ways the trace could have leaked a token and the rule that stops each.
- Why does the file store refuse a file on a file system without POSIX permissions?

Chapter 97:
- Which failures does the client retry, which does it never retry, and what makes a `POST` safe to retry?
- A 429 says `Retry-After: 3600`. What does the client do, and why?
- When would you give the model the paged tool, and when the fetch-all tool?
- The service renames `amount_due`. What does the model see, and what does the operator see?
- Why does run 1 make 7 requests for 4 pages?

Chapter 98:
- A delivery is signed correctly but its timestamp is 10 minutes old. What happens, and what stops a replay signed one
  minute ago?
- Why does the receiver answer 202 before the agent works, and what does it answer when the queue is full?
- Version 3 of a ticket arrives before version 2. What does the processor do with each?
- The program was down for three days. How many digests run on start, and why not three?
- What keeps the poller from reprocessing events after a restart?

Chapters 96 to 98 together:
- Where do tokens live, and what makes retrying a call safe?

**Next:** [Part 18, Processes and documents](part18-processes-and-documents.md): processes that run for days, and the documents behind them.
