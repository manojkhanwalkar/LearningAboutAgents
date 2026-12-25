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
  A `5xx` or network error is retried with full-jitter backoff, at most `CODE_ATTEMPTS = 3`; a `4xx` stops at once. A
  step that runs out of attempts **stops the process** with its reason (`stopped: create_accounts failed: ...`).
- **The wait and its deadline.** Each tick resumes `await_laptop`, which asks the warehouse whether the laptop shipped.
  At `LAPTOP_DEADLINE = 3 days` after the order, and not a minute before, it escalates to IT, once: the LLM drafts the
  message (a template if the draft is empty or the call fails) and code sends it as a task for the IT administrator.
- **LLM steps with fallbacks.** `draft_plan` gets the role and the team documents, escaped inside tags, and must
  return `PLAN:` and 3 to 7 day lines within 2,000 characters; anything else, or a failed call, gives the template plan,
  and the process carries on. `answer_questions` retrieves the team document sharing the most words with each question
  and accepts an answer only if it cites that document as `[doc-id]`; otherwise the hire is told to ask their buddy.
- **The human step.** `manager_review` reads a decision set from outside (`approve`, or `edit: <plan>`); with no
  decision it pauses again.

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

## Check yourself

Chapter 99:
- Which steps of the onboarding process are code, which LLM, which human and which wait, and why is the deadline check
  not an LLM call?
- What happens when the plan draft is unusable, and what happens when account creation fails three times?
- The program restarts while it waits for the laptop. What carries over, and why is nothing created twice?
- When exactly does the escalation fire, and what stops it firing every day after?
