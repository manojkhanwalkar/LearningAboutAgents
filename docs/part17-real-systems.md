# Part 17: Connecting to real systems

[Guide home](README.md) · Previous: [Part 16, Harness engineering](part16-harness-engineering.md)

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
  polls the token endpoint at the server's interval until the user approves, declines or the code expires. Polling stops
  after `MAX_POLLS = 20`. In `main` the "user" approves at once (`OAuthServer.approve` stands in for the browser page);
  tests approve, decline or let the code expire.
- **Per-tool scopes.** `get_order` needs `orders:read`, `refund_order` needs `refunds:write`. The agent starts with
  read only. When the refund meets `403 insufficient_scope`, `ToolLayer.call` does not hand the model an error to work
  around: it runs a **step-up consent** for the scopes it holds plus the missing one, and tries the call once more. If the
  user declines, the model gets "the user did not grant [...]; do not retry, tell the user". A second 403 after consent
  stops with "still not allowed", so a tool that declared the wrong scope cannot loop.
- **Refresh and revocation** (`TokenStore`). An access token that expires within `REFRESH_SKEW = 2 minutes` is
  refreshed before it is used. The server rotates refresh tokens, so the old pair dies at once. After a step-up the store
  revokes the pair it replaced. When the user revokes access, the next call gets 401; the store forgets the tokens and
  the layer asks for consent again (once).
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

## Check yourself

Chapter 96:
- The refund meets a 403 that names `refunds:write`. What does the tool layer do, and why is that better than
  returning the error to the model?
- Why does the store refresh two minutes early, and what happens to the old refresh token?
- The user revokes access between two calls. Which status does the next call get, and what does the layer do?
- Name three ways the trace could have leaked a token and the rule that stops each.
- Why does the file store refuse a file on a file system without POSIX permissions?
