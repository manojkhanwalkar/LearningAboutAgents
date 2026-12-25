# Part 18: Processes and documents

[Guide home](README.md) · Previous: [Part 17, Connecting to real systems](part17-real-systems.md)

Real processes run for days, wait on people and other systems, and change things that must be put back if a later step
fails. The chapters in this part read in order. Chapter 99 decides which steps get an LLM at all; chapter 100 undoes
work safely across systems. Chapters 101 and 102 (document ingestion) follow as their samples are built. Both samples
run against the fake services of [Part 17](part17-real-systems.md#the-fake-services).

---

## 99. Hybrid workflow — `workflow.HybridWorkflow`

```mermaid
flowchart LR
    S(["signed offer"]) --> CA["create_accounts<br/>CODE"]
    CA -->|"failed after 3 attempts"| STOP(["stopped, with reason"])
    CA --> OL["order_laptop<br/>CODE"]
    OL --> AW["await_laptop<br/>WAIT (pause)"]
    AW -->|"not shipped"| AW
    AW -.->|"deadline passed, once"| ES["escalate_to_it<br/>LLM drafts, code sends"]
    AW -->|"shipped"| DP["draft_plan<br/>LLM, template fallback"]
    DP --> MR["manager_review<br/>HUMAN (pause)"]
    MR --> AQ["answer_questions<br/>LLM + retrieval"]
    AQ --> E(["done"])
```

**The idea.** In a dependable process most steps are plain code. The LLM is used only where language or judgement is
needed, and the **workflow engine**, not the model, owns state, deadlines and waiting. The sample makes that split
visible: every step is typed as code, LLM, human or wait, in its Javadoc and in the table printed at the end.

**How the sample does it.**
- **The engine.** A LangGraph4j graph with a `FileSystemSaver` (chapter 43). It is compiled with `interruptBefore` on
  the two steps that wait, `await_laptop` and `manager_review`, so the process stops there and is resumed from its
  checkpoint by whoever owns the clock: a tick, an event, a person. The checkpoint holds the state only (names, ids,
  timestamps, the plan); tokens stay in the `Services` record outside the graph.
- **Code steps.** `create_accounts` creates the new hire's account in the calendar and the task tracker (a `409` for a
  known email returns the existing id, so a rerun finds it); `order_laptop` places the equipment order. Every write
  carries an idempotency key built from the hire's email, so a retry or a rerun after a crash creates nothing twice.
  Bodies are written with their fields in a fixed order: `Map.of` iterates differently in each JVM, and a service
  refuses a known key sent with a different body.
  A `5xx` or network error is retried with full-jitter backoff, at most `CODE_ATTEMPTS = 3`; a `4xx` stops at once. A
  step that runs out of attempts **stops the process** with its reason (`stopped: create_accounts failed: ...`).
- **The wait and its deadline.** Each tick resumes `await_laptop`, which asks the warehouse whether the laptop shipped.
  At `LAPTOP_DEADLINE = 3 days` after the order, and not a minute before, it escalates to IT, once: the LLM drafts the
  message (a template if the draft is empty or the call fails), cut to the task tracker's 200-character title limit,
  and code sends it as a task for the IT administrator. Sending is a code step: if it fails, the process stops with
  the reason rather than carrying on with IT never told. If the node reruns after a crash and redrafts the message,
  the service answers `422` for the reused key with a new body; that means the task already exists, so nothing is
  sent twice.
- **LLM steps with fallbacks.** `draft_plan` gets the role and the team documents, escaped inside tags, and must
  return `PLAN:` and 3 to 7 day lines within 2,000 characters; anything else, or a failed call, gives the template plan,
  and the process carries on. `answer_questions` retrieves the team document sharing the most words with each question
  and accepts an answer only if it cites that document as `[doc-id]`; otherwise the hire is told to ask their buddy.
- **The human step.** `manager_review` reads a decision set from outside (`approve`, or `edit: <plan>`); with no
  decision it pauses again. `review` refuses any other decision, and refuses one while no plan is waiting: a decision
  recorded early would approve a plan nobody has read.

**The flow, step by step.** A scripted run (`./mvnw exec:java -Dexec.mainClass=com.learning.agents.workflow.HybridWorkflow`).
The calendar answers `503` once, simulated days pass, the program restarts on day 2 (a new graph reads the
checkpoint directory), and the supplier ships on day 4:

```
Day 0: waiting for the laptop
Day 1: waiting for the laptop
Day 2: the program restarts; a new graph reads the checkpoint
Day 2: waiting for the laptop
Day 3: waiting for the laptop (IT was told)
Day 4: the supplier ships the laptop
Day 4: waiting for the manager (IT was told)
Plan (llm):
  PLAN:
  - Monday: accounts, laptop, meet Morgan and your buddy
  - Tuesday: set up the ledger repository and run ./mvnw verify
  - Wednesday: pair on Ledger Sync; join stand-up at 09:30
  - Thursday: pick a small change with your buddy
  - Friday: ship the change and review the week
The manager approves the plan (simulated)
  Q: What time is stand-up?
  A: Stand-up is at 09:30 [platform-handbook].
  Q: How do I get VPN access?
  A: Ask IT for VPN access after cloning the repository [dev-setup].
  Q: When do I join the on-call rota?
  A: You join the on-call rota after your first month, shadowing first [on-call].
IT tasks: 1
Status: done
  step               kind    duration retries  outcome
  create_accounts    CODE       0 min       1  accounts [calendar=u1, tasks=u1]
  order_laptop       CODE       0 min       0  ordered
  escalate_to_it     LLM        0 min       0  drafted by llm, sent by code to Riley Shaw
  await_laptop       WAIT       4.0 d       0  shipped (after escalation)
  draft_plan         LLM        0 min       0  llm
  manager_review     HUMAN      0 min       0  approved
  answer_questions   LLM        0 min       0  3 answered from documents, 0 fallback
```

**Going deeper.**
- *Who owns time.* The model never decides that three days have passed or that it is time to escalate; the engine reads
  its clock and the deadline is a comparison in code. An LLM asked "is the laptop late?" would be right most of the time,
  which is not good enough for a deadline.
- *Two kinds of failure.* A broken LLM step degrades: a template plan is worse than a tailored one, but the hire still
  gets a plan. A broken code step stops: an account that was not created cannot be papered over, and carrying on would
  hide the problem.
- *Resuming is replaying a node.* After a restart LangGraph4j reruns the node it was about to run. That is why every
  write in a node carries a key: the escalation task, for example, is keyed by the order id.
- *Limits.* Durations of the human and code steps are not measured (they show 0); the step that resumes a wait does not
  handle a process stuck forever (a real engine adds an overall timeout); retrieval is word overlap, not chapter 12's
  index.

**What to look for.** `retries 1` on `create_accounts` (the injected 503); day 2's restart changing nothing; the
escalation on day 3 and not before; `WAIT 4.0 d` in the table; every kind of step in one process.

**Try this.**
- Make the LLM throw and see the template plan and the fallback answers.
- Inject three 503s on `/users` and read the stop reason.
- Ship the laptop on day 2 and see that no escalation is sent.

**In production.** Use a workflow engine with durable timers (Temporal, a database-backed scheduler or LangGraph's
platform), keep the step-kind table as a design document, measure each LLM step against its template, and page a person
when a code step stops the process.

---

## 100. Sagas and compensation — `workflow.SagaWorkflow`

```mermaid
flowchart LR
    R["reserve_stock<br/>undo: release"] --> C["charge_card<br/>undo: refund"]
    C --> B["book_shipping<br/>undo: cancel"]
    B --> M["send_confirmation<br/>(nothing to undo)"]
    M --> OK(["COMPLETED"])
    B -->|"fails"| A{"agent: TRY one<br/>allowed option?<br/>(at most 2)"}
    A -->|"allowed, untried"| B
    A -->|"refused, gave up, limit"| U["compensate in reverse"]
    U -->|"each undo: 3 attempts, backoff"| CP(["COMPENSATED"])
    U -->|"an undo still fails"| NA(["NEEDS_ATTENTION<br/>summary for a person"])
    LOG[("saga log on disk<br/>every transition, synced")] -.- R
    LOG -.- U
```

**The idea.** When a step fails after earlier steps changed other systems, there is no transaction to roll back across
a warehouse, a payment provider and a carrier. A **saga** pairs each step with a **compensating action** and, on
failure, runs the compensations of the finished steps in reverse. Before giving up, the agent may try a bounded
recovery (another carrier), chosen from a list the code allows.

**How the sample does it.**
- **Steps and their undo** (`Step`). Order fulfilment against the fakes: reserve stock (undo: release it), charge the
  card (undo: refund the charge), book shipping with a carrier (undo: cancel the booking), send the confirmation
  (nothing to undo; it is the last step). Every step's key is `<saga id>-<step>[-<option>]` and every compensation's is
  `<saga id>-undo-<step>`, and the fakes treat a repeated key, a second release and a second refund as no-ops, so any
  step or compensation can run twice safely.
- **The saga log** (`SagaLog`). One JSON line per transition (`STARTED`, `DONE` with the resource id, `FAILED`,
  `UNKNOWN`, `RECOVERY`, `COMPENSATING`, `COMPENSATED`, `COMPENSATION_FAILED`, and the saga's own status), appended
  with `SYNC` before the saga moves on. `run()` reads it first: finished steps are skipped, an interrupted step reruns
  with the option and key it had, an interrupted compensation carries on from where it stopped, and a saga that already
  ended just reports. A last line without its newline is a write torn by a crash and is cut off; any other line that is
  not JSON, or a log over 500 lines or 1 MiB, is refused as corrupt.
- **A step that may have happened.** A timeout, a dropped connection, a 5xx other than 503 or a reply that cannot be
  read does not prove the step failed: the charge may have gone through. The step is logged `UNKNOWN`, the saga tries
  no other option (that could book twice) and compensates; compensation first replays the step with the same key, so
  the service returns the first outcome (or does it now), and then undoes it. If the outcome stays unknown after three
  attempts, the saga stops in `NEEDS_ATTENTION` with the step as an open item.
- **Bounded recovery by the agent.** When a step with options fails, the model sees the step, the allowed options, what
  was tried and the failure message (flattened to one line, escaped, cut to 200 characters, fenced) and replies `TRY: <option>` or `GIVE UP`. Code
  accepts only an untried option from the list; anything else is **refused** and logged. Each proposal, refused or not,
  counts towards `MAX_RECOVERIES = 2`; then the saga compensates. A step with one option, or none, compensates at once.
- **Compensation that fails.** Each compensation is tried `COMPENSATION_ATTEMPTS = 3` times with full-jitter backoff.
  If it still fails, the saga stops in `NEEDS_ATTENTION` and the result lists the open items for a person: each step
  that is still done or half undone, with its resource id.

**The flow, step by step.** A scripted run (`./mvnw exec:java -Dexec.mainClass=com.learning.agents.workflow.SagaWorkflow`).
The scripted model proposes carrier B when carrier A fails, `drone-express` (not on the list) when carrier B fails, and
gives up otherwise. Run 4 allows carrier C only and makes the refund fail three times:

```
Run 1: everything works
  reserve_stock STARTED
  reserve_stock DONE rsv_1
  charge_card STARTED
  charge_card DONE ch_1
  book_shipping STARTED [carrier-a]
  book_shipping DONE shp_1 [carrier-a]
  send_confirmation STARTED
  send_confirmation DONE msg_1
  saga completed
  => COMPLETED, recoveries 0
Run 2: carrier A is down; the agent proposes carrier B
  reserve_stock STARTED
  reserve_stock DONE rsv_2
  charge_card STARTED
  charge_card DONE ch_2
  book_shipping STARTED [carrier-a]
  book_shipping FAILED [carrier-a]
  book_shipping failed: /shipments answered 503: carrier-a is not taking bookings
  the agent proposes carrier-b
  book_shipping STARTED [carrier-b]
  book_shipping DONE shp_2 [carrier-b]
  send_confirmation STARTED
  send_confirmation DONE msg_2
  saga completed
  => COMPLETED, recoveries 1
Run 3: carriers A and B are down; a proposal outside the list is refused, so the saga compensates
  reserve_stock STARTED
  reserve_stock DONE rsv_3
  charge_card STARTED
  charge_card DONE ch_3
  book_shipping STARTED [carrier-a]
  book_shipping FAILED [carrier-a]
  book_shipping failed: /shipments answered 503: carrier-a is not taking bookings
  the agent proposes carrier-b
  book_shipping STARTED [carrier-b]
  book_shipping FAILED [carrier-b]
  book_shipping failed: /shipments answered 503: carrier-b is not taking bookings
  refused proposal drone-express: not an untried allowed option [carrier-a, carrier-b, carrier-c]
  compensating in reverse
  charge_card COMPENSATING ch_3
  charge_card COMPENSATED ch_3
  reserve_stock COMPENSATING rsv_3
  reserve_stock COMPENSATED rsv_3
  saga compensated
  => COMPENSATED, recoveries 2
Run 4: carrier C is down with no alternative, and the refund fails during compensation
  reserve_stock STARTED
  reserve_stock DONE rsv_4
  charge_card STARTED
  charge_card DONE ch_4
  book_shipping STARTED [carrier-c]
  book_shipping FAILED [carrier-c]
  book_shipping failed: /shipments answered 503: carrier-c is not taking bookings
  compensating in reverse
  charge_card COMPENSATING ch_4
  charge_card COMPENSATION_FAILED ch_4
  compensation of charge_card failed: /charges/ch_4/refund answered 503: try again later (attempt 3 of 3)
  => NEEDS_ATTENTION, recoveries 0
  OPEN: reserve_stock (rsv_4) is done: undo it by hand
  OPEN: charge_card (ch_4) is compensation failed: undo it by hand
Stock FS-LEDGER 97 (of 100: two orders shipped, one still reserved)
Shipments {shp_1=booked, shp_2=booked}
```

**Going deeper.**
- *Why reverse order.* Later steps often depend on earlier ones: you cancel the shipment before refunding the money,
  and release stock last, so a person reading the log mid-way sees a consistent picture.
- *Compensation is not undo.* A refund is a new transaction, not the charge disappearing; the customer sees both.
  Some steps cannot be compensated at all (an email sent), which is why the confirmation is last: the pivot after
  which the saga only goes forward.
- *Why the model's choice is checked.* The failure message comes from another system and could say anything. The
  model may only pick from options the code already trusts; a proposal outside them is refused, not attempted.
- *Limits.* The log is a local file and one process runs a saga at a time (no lock against two runners). Recoveries
  apply to the step that failed, not to earlier steps. The open-item summary is text for a person, not a ticket.

**What to look for.** Run 2's single recovery; run 3's refused proposal and the compensations in reverse; run 4's three
attempts at the refund and the two open items; stock 97 at the end: two orders shipped and one reservation still held,
waiting for the person.

**Try this.**
- Pass `crashAfterCompensations = 1` and run the saga again with a new object: the refund is not repeated.
- Raise `MAX_RECOVERIES` to 3 with all carriers down and count the bookings tried.
- Make the model propose `carrier-a` again after it failed and read why it is refused.

**In production.** Keep the saga log in the database of the service that runs it, with a lock per saga; give each
compensation a human runbook entry; alert on `NEEDS_ATTENTION`; and make every step's API accept idempotency keys before
you put it in a saga.

---

## Check yourself

Chapter 99:
- Which steps of the onboarding process are code, which LLM, which human and which wait, and why is the deadline check
  not an LLM call?
- What happens when the plan draft is unusable, and what happens when account creation fails three times?
- The program restarts while it waits for the laptop. What carries over, and why is nothing created twice?
- When exactly does the escalation fire, and what stops it firing every day after?

Chapter 100:
- In which order are the compensations run, and why that order?
- The process dies after the refund but before the stock is released. What does the next run do, and why is the refund
  not repeated?
- The model replies `TRY: drone-express`. What happens, and does it count towards the limit?
- The refund fails three times. What state does the saga end in, and what does the person get?

Chapters 99 and 100 together:
- Which steps should never be an LLM call, and how do you undo a step in another system?
