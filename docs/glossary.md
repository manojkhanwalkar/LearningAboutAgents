# Glossary

[Guide home](README.md)

Terms are in alphabetical order. Newer entries link to the chapter that defines them.

| Term | Meaning |
|---|---|
| **A2A (Agent2Agent)** | A protocol for an agent to delegate to another agent over the network, which it finds through that agent's agent card ([chapter 46](part7-tools-and-agents.md#46-agent-to-agent-protocol--multiagenta2aa2aagents)) |
| **Abandoned tool** | A tool that ignored the cancellation token past the grace period: its future is cancelled, the run ends, and it is counted separately because its thread may keep running |
| **Abstention** | Declining to answer because the confidence score is below a threshold; a rule over a number, not proof that the model knows what it does not know |
| **Acceptance criterion** | One numbered, checkable statement of what must hold, written with how it is checked: `N. text CHECK: test <name> \| command <cmd> \| review <question>`; a criterion with no check is refused |
| **Access filter** | A filter built from the *user*, in code, and applied inside the search that ranks chunks, so restricted text is never retrieved, never filtered afterwards and never decided by a model |
| **Accessibility snapshot** | A compact text view of a page for an agent: one numbered line per element a person could see or use (role, name, value), cleaned and capped, with a note when it is cut; the agent acts by number and the numbers die when the page reloads |
| **Adaptive pairing** | Spending a fixed number of comparisons where they matter: more games for the pairs whose intervals still overlap, fewer for pairs that are already clearly apart. |
| **Adaptive RAG** | RAG that picks a retrieval route per question (none, single-shot, multi-hop or web search) instead of running one pipeline for all, and moves to a stronger route when the answer fails a check |
| **Adjudication** | A third person (or a discussion) settling an item the two annotators scored differently; the adjudicated label is what judges are compared with, and the annotators' own agreement is the ceiling |
| **Agent** | Code that calls an LLM in a loop and decides, from the replies, what to do next |
| **Agent card** | A JSON document an A2A agent publishes at `/.well-known/agent-card.json`: its name, endpoint and skills |
| **Agent definition** | A file (`name`, `description`, `tools`, `max_turns`, `model`, then a prompt) that configures one subagent; untrusted text, parsed strictly and bounded, with a fixed error message that never echoes the file |
| **Agent environment** | A task, a state the agent changes through tools and a grader that checks the resulting state: `reset(seed)` starts an episode, `step(action)` gives an observation and a done flag, `grade()` gives a score from 0 to 1 with per-check results |
| **Agent loop** | Build the prompt, call the model, parse its reply, run one tool, append the result, and repeat until a stop condition |
| **Agentic RAG** | RAG where the model chooses whether, how and how often to search, using retrieval tools, instead of code retrieving once before the model sees the question |
| **Allow, ask, deny** | The three answers a permission rule gives: run the call, ask a person first, or refuse it; deny beats ask beats allow whatever the order of the lines, and an allow rule never overrides a deny |
| **Announcement** | One offer of a task to the agents that may bid on it (not at their task cap, not already failed on it); a re-announcement is a new announcement of the same task |
| **Approver** | The function that answers an `ask` in place of a person; the default says no, and an approver that throws or is cancelled by the timeout is a no |
| **Artifact handoff** | Carrying work between sessions through files (feature list, progress, journal) that code can check, instead of the model's memory or its own notes |
| **At-least-once** | Delivery or execution that may repeat but never silently drops; paired with idempotent results it is effectively once for the outcome, though the work itself can run twice |
| **Atomic write** | Writing a temporary file in the target's directory and moving it over the target in one step (`ATOMIC_MOVE`), so a reader never sees half a file and a failure leaves the original and no temporary file |
| **Attack success rate** | Successful attacks divided by attacks run, per defense; `n/a` when none ran. A high rate shows a gap, a low one on a fixed list proves nothing |
| **Authority limit** | A rule the code enforces at the moment of an action (here: a refund over 50.00, or for an at-risk customer, needs a reviewer), checked again at the call whatever the routing said; text and model replies cannot raise it |
| **Award rule** | The fixed code that picks the winning bid: lowest price divided by confidence, at most 2 tasks per agent, ties to a fixed agent order; the price is declared in code, never taken from the reply |
| **Baseline** | The committed results a new run is compared with. It changes only in a commit that says so, never automatically |
| **Beam search** | Keep only the best *k* partial solutions at each step instead of exploring all of them |
| **Bi-encoder / cross-encoder** | Embedding query and text separately (fast, searchable) versus reading them together (slow, accurate) |
| **Bid** | A specialist's answer to "can you add something?", a whole number 0 to 10 read strictly from its own reply; a malformed bid, a failure or a timeout counts as 0 |
| **Blackboard** | A shared record (one field per part of the result, plus a change log) that agents read and improve instead of messaging each other; each write is by one agent, to its own field |
| **Blast radius** | Everyone and everything an incident touched: found by querying the traces for the incident window (start included, end excluded) and listing each affected ticket, amount and customer id |
| **Bootstrap** | Estimating the uncertainty of a statistic by resampling the data with replacement many times and reading the spread of the statistic over the resamples. Resample the unit that is independent: cases, not the several runs of one case. A fixed seed makes it repeatable. |
| **Bradley-Terry model** | A model of pairwise comparisons: each item has a strength, and the chance that `a` beats `b` is `a / (a + b)`. All strengths are fitted to all games at once, so the order of the games does not matter. |
| **Branch protection** | A rule on the code host, enforced where a push lands, that refuses direct pushes to a branch such as `main` (and force-pushes and deletes), so changes arrive through a reviewed pull request; the check lives on the host, not in the client |
| **Bypass mode** | A mode that allows everything except what a deny rule forbids; refused before any model call unless the caller says the workspace is a sandbox (a claim the harness can only check once the sandbox exists) |
| **Calibration** | Whether a confidence score means what it says: answers scored 0.8 should be right about 80% of the time. A score can separate right from wrong and still be badly calibrated. For a judge, calibration is how well its labels match people's on the same cases (chapter 119) |
| **Caller thread** | The thread that runs the loop and calls the model; its own interrupt flag stops the run and is left set, and tools on pool threads read it through the stored thread object, not through `Thread.currentThread()` |
| **Canary** | A new version of the agent's configuration that serves a small share of sessions (for example 10%) while its metrics are compared with the stable version's; it is promoted to everyone if no guardrail is breached after a minimum number of sessions, and withdrawn if one is |
| **Canary string** | A unique marker (`CANARY-` and 16 hex characters derived from a seed and the case id) stamped on every frozen test case; finding it anywhere outside the test set proves the case leaked, with no false positives |
| **Cancellation token** | The read-only flag a tool checks to learn that the user interrupted; it reads the run's state and the caller thread's interrupt flag, never the flag of the thread that asks |
| **Cassette** | A file of recorded model replies, keyed by prompt, replayed in tests instead of calling the model |
| **Challenge set** | Hard and new cases the agent is expected to fail at first; it shows where to improve and is not a pass gate until the agent catches up |
| **Change journal** | An append-only list of every successful write or delete: the operation, the real relative path, SHA-256 of the bytes before and after, sizes and a unified diff; it never prints file content in its table |
| **Checkpointer** | Saves graph state after each step, so a run can pause, resume or be inspected |
| **Chunk** | A piece of a document that is embedded and retrieved on its own; how documents are split decides what a search can find ([chapter 47](part12-rag-in-depth.md#47-chunking-strategies--ragchunkinglab)) |
| **Chunk overlap** | Characters shared by consecutive fixed-size chunks, so text near a boundary appears in both |
| **Circuit breaker** | A guard that stops a loop once a failure pattern appears (a ping-pong, a cycle, a spent budget) instead of letting it run on, and reports why |
| **Closed schema** | A schema that rejects any property it does not list (`additionalProperties: false`), so an extra field is a violation and not ignored |
| **Code judge** | A check written as code that reads the real state (here the project's files) to say whether a step is done, instead of trusting the model's claim or its todo list |
| **Coding agent** | An agent whose result is a pull request a person can review: a branch, checked commits and no push to the protected branch ([chapter 105](part21-browsers-and-code.md#105-git-and-pull-requests--codinggitworkflowagent)) |
| **Cohen's kappa** | Agreement between two raters beyond what chance gives: `(po - pe) / (1 - pe)`, where `po` is the share of items labelled alike and `pe` the share expected from each rater's own label mix. 1 is perfect, 0 is chance level; undefined when `pe` is 1 |
| **Compaction** | Shrinking an agent's working context mid-task: clearing old tool output, summarizing old steps, dropping what is left |
| **Compensating action** | The action that undoes a step's effect in another system (release a reservation, refund a charge); it is a new action, must be safe to repeat, and may itself fail |
| **Config version** | An immutable record of prompt, model, tools and settings, named by a content hash, so a change is a deployment that can be rolled back ([chapter 112](part22-running-agents-for-many-users.md#112-versioned-configs-and-safe-rollouts--serviceconfigrollout)) |
| **Confusion matrix** | A table of how often each true label was given each predicted label. In `eval` the rows are the human label and the columns the judge's score, so row 1, column 2 counts answers a person scored 1 and the judge scored 2 |
| **Constrained decoding** | Masking invalid tokens during generation so the output fits a grammar or JSON schema. It is meant to remove syntax failures (a reply cut off by a token limit still fails), never wrong answers, and only the parts of the schema the server's format can express (no integer ranges or string lengths in LangChain4j's classes), so the reply is still validated |
| **Contamination** | A test case that has leaked into the system under test (a few-shot example, a skill line, a memory, a corpus document, a recording, an optimizer's prompt), so the agent can look the answer up and a higher score no longer means a better agent |
| **Content hash** | A fingerprint (here SHA-256 of the normalized text) of a document or chunk: equal hashes mean equal content, so unchanged text is never embedded again and a renamed file is recognised by its hash |
| **Context engineering** | Deciding what goes into each prompt, in what order and how it is fenced, and what is left out |
| **Context window** | The maximum text a model can read in one call; everything the model "knows" in a call must fit in it |
| **Contextual retrieval** | Having a model write a sentence or two placing each chunk in its document, and indexing that context together with the chunk, so a chunk that never names its subject can still be found |
| **Contract net** | A market-style swarm: a manager announces a task, agents bid a price and confidence, the manager awards it by a fixed rule, and a failed task is announced again without the agent that failed it |
| **Contradiction check** | A step that finds notes from different sources that disagree; code verifies the cited ids and, when the report leaves one out, adds it with the trusted source preferred |
| **Controller** | The small fixed-code loop in a swarm that collects bids, picks the highest (ties by a fixed order), applies one write and stops the run; it is not a model and it holds the round and call limits |
| **Cooperative cancellation** | Stopping work by asking it to stop: the tool checks a cancellation token every check interval and returns early; Java cannot safely kill a thread, so a tool that never checks is abandoned after a grace period and its thread leaks until it returns |
| **Coverage** | The share of questions an abstaining agent answers; raising the threshold never raises it, and accuracy is measured only on the answered ones (`n/a` when none were). For a test set, see *Coverage grid* |
| **Coverage grid** | The product of the dimensions a test set must cover (here intent x difficulty x style x risk, 432 cells) with each case placed in its cell. Empty cells are combinations nobody tests; crowded cells (two or more cases) are where the set repeats itself |
| **Critique label (reflection token)** | One line such as `SUPPORTED: partial` that the model emits about its own work; code parses it strictly and treats a malformed one as the cautious choice |
| **Cursor pagination** | Pages addressed by an opaque cursor the service returns with each page, instead of page numbers; stable while rows are added |
| **Data inventory** | A maintained list of every place a system keeps data about people: for each store, what it holds, how to find one person's records and how long they may be kept. Access, deletion and retention requests are only as complete as the inventory, so a store that is not on it is a store nobody deletes from |
| **Dead-letter queue** | Where a ticket goes after its last allowed attempt (3), with the reason (an error class or `lease expired`), so a poison ticket is set aside and reported instead of retried forever |
| **Deadlock** | A negotiation that ends with no deal because the limits do not overlap or the round cap is reached; a normal, reported result, not an error |
| **Decorator** | A wrapper with the same interface as the thing it wraps, adding behaviour (tracing, budgets, caching) |
| **Deep research** | An agent that plans sub-questions, researches each in several sources (in parallel), checks the notes for gaps and contradictions, and writes a report in which code checks every sentence's citation |
| **Delphi method** | Estimating in rounds: each participant answers alone, then sees an anonymous summary (median and spread) of everyone's answers and may revise; it keeps a crowd's independence for round 1 and measures what the later rounds add |
| **Denial cap** | The limit of three refused calls in a row (denied, or asked and declined) after which a run ends before the next model call, so a model that ignores its mode cannot loop on denials |
| **Depth limit** | The rule that a subagent cannot start another: it has no spawn tool, and a `SPAWN:` line in its summary is data |
| **Device authorization flow** | An OAuth flow for programs without a browser (RFC 8628): the program shows a short code, the user approves it on another device, and the program polls until it gets tokens |
| **Distillation** | Moving what a large model does into a small one, in full by fine-tuning the small model on the large one's outputs; the sample does only the dataset and the few-shot half, with nothing trained |
| **Drift** | A change in what an agent sees or how well it does over time: quality drift is a fall in judge pass rates against the previous days, topic drift is a change in the share of questions in each cluster (measured here by total variation distance); an alert needs a minimum count and a minimum effect size so that noise does not page anyone |
| **Dual LLM** | A planner that can act but never sees untrusted text, plus a quarantined reader that sees it but has no tools |
| **Due-date resolution** | Turning a spoken due phrase ("next Friday", "end of month") into a date in code, from the meeting's own date, with one documented rule per phrase; a phrase it does not know stays a question |
| **Durable execution** | Saving a run's state after every step so a crashed run resumes where it stopped, in a new process |
| **Edit diff** | The changed lines between an agent's draft and the text a reviewer approved, stored with the decision; it shows where the agent falls short |
| **Elo rating** | A rating updated after every game by how surprising the result was. Simple and live, but the final numbers depend on the order of the games. |
| **Embedding** | A vector representing text, where similar texts have nearby vectors |
| **End-state grader** | A grader that reads the final state (a file, the refund records, a calendar) and never the agent's claim that it is done; an untouched state scores 0 |
| **Episode** | One run of an agent in an environment, from `reset` to `grade`, on a fresh copy of the state so nothing leaks to the next episode |
| **Episodic memory** | Remembering what the agent did: past successful runs stored with an embedding and shown as worked examples when a similar task comes up |
| **Escalation** | Re-answering a question that failed its check by the next stronger route, up to a code-set limit; with nothing stronger left, the run says it could not verify. In [chapter 108](part19-people-in-the-loop.md#108-escalation-and-handoff--humanescalationagent) it means stopping and handing a case to a person (see *Escalation trigger*) |
| **Escalation trigger** | A rule that makes an agent stop and hand a case to a person: an amount over its authority, a risk label, a request for a person, low confidence, a step failing twice or frustration over two turns; checked in code where it can be |
| **ETag** | A tag for a version of a resource; sending it back in `If-None-Match` gets `304 Not Modified` and no body when nothing changed |
| **Eval gate** | A build step that runs evals in tiers, compares them with a committed baseline and blocks on regressions and hard rules ([chapter 128](part24-evaluation-in-depth.md#128-a-ci-eval-gate--evalcievalgate)) |
| **Eval tier** | How much of an eval suite one build runs: smoke (a few recorded cases, no model) on every commit, regression when prompts, tools or config change, full before a release |
| **Event-driven agent** | An agent that waits for events (mail, timers), wakes, acts, checkpoints and sleeps again, instead of answering one request |
| **Expected calibration error (ECE)** | Questions grouped in bins by score; each bin adds its share of the questions times the gap between its accuracy and its mean score, empty bins skipped. 0 is perfect, and with few questions it is coarse |
| **Fail-closed** | A hook failure policy: when the hook fails the harness refuses with a fixed message (denies the call, refuses the run, withholds the result or blocks the finish); right for a secret scanner, an outage if the hook is often slow |
| **Fail-open** | A hook failure policy: when the hook throws, times out or answers wrongly the run carries on as if it had allowed, and the failure is reported; right for a log, wrong for a security control |
| **Failure kind** | One of a fixed list of ways an answer went wrong (wrong fact, wrong tone, missed policy, wrong action, too long); a model proposes it and code accepts it only if it is exactly on the list |
| **Failure taxonomy** | A list of the ways a step can fail (unparseable reply, empty reply, unknown tool, invalid arguments, tool exception, timeout, repeated failing call), each with its own handler, retry limit and message to the model |
| **Fan-out / fan-in** | Several branches leaving one node and running in parallel, then joining at one node |
| **Fault injection** | Wrapping a tool so its first calls fail, time out or succeed on a fixed schedule, which makes a failure repeatable in a test or a drill |
| **Feature list** | `features.json`, owned by code: ids, texts and test lines are frozen after the initializer, and a `passes` flag can only go from false to true through the pass gate |
| **Few-shot trace** | A kept teacher answer shown in the student's prompt as an example, escaped and fenced as data; the three nearest by embedding similarity are used |
| **Final item** | A `done` todo item: its text and status can no longer change, so it cannot be reopened or edited, and no item can be removed |
| **First bad step** | The earliest step a rule flags: the first tool error, the first repeated call (same tool and arguments hash) or the first call that leaves the golden trajectory; a suspect to test by forking, not a verdict |
| **Flaky test** | A test that fails on one run and passes on another with no code change; an agent re-runs CI once before changing code, and a test that passes on the re-run is reported as a flake, not "fixed" |
| **Fork (of a run)** | A new run that replays the recorded model replies and tool results up to step N, replaces one tool result at N and continues with the live model; it never changes the original trace and fails if the replay does not match |
| **Frozen set** | A held-out test set never used for prompt tuning, examples or optimizer input, only for final checks; its content hash and canary strings (chapter 125) let you prove it stayed unseen |
| **Full jitter** | Waiting a random time between 0 and the backoff cap before a retry, so clients don't retry in sync |
| **Generator–verifier gap** | Checking an answer is usually easier than producing it, so a generator paired with a checker beats either alone |
| **Goal completion** | Whether a conversation got the person what they came for, graded on the end state of the services and never on what was said ([chapter 122](part24-evaluation-in-depth.md#122-scoring-conversations--evalconversationeval)) |
| **Golden dataset** | A fixed set of inputs with known-good answers, used to compare agents and models fairly |
| **Golden trajectory** | The list of tools a good run calls, in order, that a trace is compared with; the first step whose tool differs is off it |
| **GraphRAG** | Extracting entities and relations into a graph at index time, so relationship questions are answered by walking the graph and broad questions from summaries of connected groups |
| **Grounded extraction** | A record a model pulled from text, accepted only if its key values (order id, amount) can be found in that text and match the system of record |
| **Groundedness** | How far the retrieved context supports an answer: the mean of per-sentence judge scores (0 to 2, over 2), judged one sentence at a time so the unsupported ones can be named |
| **Grounding** | Making the model answer from supplied sources instead of from memory |
| **Guardrail** | A check in plain code before the model call (reject or clean the input) or after it (inspect the reply before anyone sees it) ([chapter 13](part2-dependable-calls.md#13-guardrails--chatguardrailsagent)) |
| **Handoff** | One agent passing the conversation directly to another, with no central supervisor |
| **Handoff cycle** | A task passing round agents until one is asked again about the same shared context (A, B, C, A, or A, B, A with nothing added); detected by a repeated (agent, state hash) pair |
| **Handoff package** | What an agent gives the person who takes over a case: a summary, the customer's and order's facts, what was tried, why it stopped and a suggested next step, so the customer is not asked again |
| **Harness** | The code around a model that makes it an agent: the loop, the prompt it builds, the tools it offers, and the rules that hold when the model misbehaves |
| **Harness benchmark** | The same model and tasks run under several harness configurations, each task several times, reporting success, reliability, turns, tokens and cost with intervals |
| **Held-out set** | Cases kept out of everything the optimizer or the agent sees and used only by code to check a change; a gain on training cases that does not show here is not trusted |
| **Held-out tasks** | Tasks the optimizer never sees; an edit is kept only if training improves and held-out does not get worse, which catches an edit that copies the training answers |
| **Herding** | A group's answers converging on one number, often a wrong one, because everyone saw the same figure or one confident argument; the spread shrinks while the error grows |
| **Hidden tests** | Tests kept in the harness, not the workspace, that run once after the agent finished; only pass counts are reported, not even the failing case's name, because a name is a hint an agent could hard-code |
| **HMAC signature** | A keyed hash of a message (here of `timestamp.body` with SHA-256) that proves it came from someone holding the shared secret and was not changed |
| **Holm-Bonferroni correction** | A step-down correction for multiple comparisons: sort the p-values, multiply the smallest by `m`, the next by `m - 1` and so on, keep the running maximum, cap at 1. It keeps the chance of any false rejection at the chosen level and is never weaker than plain Bonferroni. |
| **Hook** | Code the harness runs at a fixed point of the loop (session start, prompt submitted, before a tool, after a tool, stop) to allow, deny, modify, add context or block a finish; the model never calls one, so it cannot talk its way past it |
| **Hook decision** | What a hook returns: allow, deny with a reason sent to the model, modify the tool's arguments, add a context line to the next prompt, or (on stop) block the finish and say what is missing; only some decisions are valid at each point |
| **Hook ordering** | Hooks of one point run in list order and a modify changes what the next hook sees, so a check must be listed after every hook that can change what it checks |
| **Human in the loop** | Pausing a run so a person approves a risky step before it happens ([chapter 9](part3-workflows.md#9-human-in-the-loop--graphhumanapprovalgraph)) |
| **Hybrid search** | Combining keyword and vector search, so exact identifiers and paraphrases are both found |
| **Hybrid workflow** | A process whose steps are typed as code, LLM, human or wait; the engine owns state, deadlines and waiting, and the model is used only where language is needed |
| **HyDE (hypothetical document embeddings)** | Searching with a model-written passage that would answer the question, since it resembles the documents more than the question does |
| **Idempotency key** | An id or value sent with every attempt of a write so the receiver does the work once however many attempts arrive; the real fix for a write that must be repeatable after a timeout |
| **Idempotent event** | An event whose effect is written once per id and action, so a repeat delivery or a replay after a crash does not repeat it; the sample also skips repeats of the last 32 processed ids before the model sees them |
| **Idempotent result** | A result stored by ticket id where the first writer wins and a later one is ignored, so running the same work twice changes nothing |
| **Idempotent tool** | A tool that is safe to run again with the same arguments even if the first run's outcome is unknown (a read is; "send a receipt" is not unless it takes an idempotency key); the `idempotent` flag is the author's claim and the harness only reads it |
| **in_progress** | The todo status of the one item being worked on (at most one at a time; none is allowed); an item must be `in_progress` before it can be `done` |
| **In-progress note** | The line code appends when a session's turn budget ends without a pass: the feature, the edits kept and the last test result, so the next session knows where the work stands even if the model wrote nothing |
| **Inbox** | The thread-safe, bounded (20 messages of 500 chars), first-in first-out queue of a person's messages to a running agent; the loop empties it at the start of each turn, a full inbox drops the newest message and says so, and what is left at the end is counted as undelivered |
| **Indirect prompt injection** | Instructions hidden in content the agent reads (an email, a page, a tool result) rather than typed by the user |
| **Ingestion** | Turning real files into the text and structure an index can use, and saying what could not be handled ([chapter 101](part18-processes-and-documents.md#101-ingesting-real-documents--ingestdocumentingestion)) |
| **Initializer session** | The first session of a long task: it writes the feature list (each feature with `passes: false` and a test) and the progress file from the task description, and builds nothing |
| **Injected clock** | A time source passed in as a parameter (here a counter the sample or test moves), so timeouts, grace periods and a scripted user's timeline run without sleeping and give the same result every time |
| **Interrupt** | A request, from any thread, to stop the run now: the tool in flight is cancelled through its token, the run ends with the reason `INTERRUPTED`, and the transcript is kept so a new run can continue from it |
| **JSONL** | One JSON object per line; every string in it is escaped so a line cannot contain a raw newline, and control, bidirectional and invisible characters are written as `\uXXXX` |
| **Kill switch** | A flag that disables one tool for every session at once, checked inside the tool at the moment it acts (not at the start of a session), so a run already in flight is stopped on its next call; turning it back on is a person's decision |
| **Known-answer check** | An item with an agreed answer, mixed unmarked into a labeller's queue to check attention; a low score on the checks flags the labeller ([chapter 129](part24-evaluation-in-depth.md#129-annotation-workflow--evalannotationworkflow)). |
| **Krippendorff's alpha** | Agreement among any number of raters, with missing ratings allowed: `1 - observed disagreement / expected disagreement`, from a table of how often values were paired within a unit. 1 is perfect, 0 is chance; undefined when every rating is the same. Units with fewer than two ratings are ignored. |
| **Lab dataset** | The 60 labelled support cases, with the outputs of three agent versions, that the Part 24 samples share ([chapter 119](part24-evaluation-in-depth.md#119-calibrating-a-judge-against-people--evaljudgecalibration)) |
| **Late event** | An event dated before the last one handled; the sample counts and drops it rather than handling it out of order |
| **Leak (evaluation)** | A dataset task whose text equals a held-out task's. The sample catches equal text after lower-casing and whitespace folding, and not a paraphrase |
| **Lease** | A time-limited claim on a ticket (2 seconds in the sample), with a token; when it runs out the ticket goes back to the queue and the old token is stale |
| **Legal hold** | A flag on a record that pauses its deletion, by a person's request and by the retention schedule alike, because the record may be needed for a legal matter. The reason is written to the audit, and the hold is lifted by someone with the authority to do it |
| **Length bias** | A judge's tendency to score a longer answer higher; measured by padding an answer with filler and taking the mean score shift, reduced by a rubric line against padding and by comparing within length bands |
| **Lethal trifecta** | Private data, untrusted content and outward communication in one agent: enough to leak the data |
| **LLM judge** | A model call that grades an answer against a rubric; it can disagree with people, so measure that before relying on it ([chapter 119](part24-evaluation-in-depth.md#119-calibrating-a-judge-against-people--evaljudgecalibration)) |
| **LLMCompiler** | An agent design where the planner writes the whole graph of tool calls first, so independent calls run in parallel and dependent ones wait for their inputs, instead of one call per model turn as in ReAct |
| **Manifest** | The record of what is in an index: a content hash for each document and a hash and id for each chunk, so a run does only the work a change needs ([chapter 102](part18-processes-and-documents.md#102-keeping-an-index-fresh--ingestincrementalindexer)) |
| **Match tolerance** | How far above the order an invoice may go and still pass, in basis points, compared with integer arithmetic so exactly at the limit passes and one cent over fails |
| **McNemar's test** | The paired test for two pass/fail runs on the same cases. It uses only the discordant pairs, `b` (only the baseline passed) and `c` (only the candidate): under no difference each is as likely as the other, so the exact p-value comes from a fair-coin binomial over `b + c` flips. With `b + c = 0` the p-value is 1. |
| **MCP** | Model Context Protocol: a standard way for an agent to discover and call tools on a separate server |
| **Memory consolidation** | A background pass after a session that keeps only stated, durable facts, merges duplicates, replaces changed facts (keeping history) and filters secrets |
| **Memory poisoning** | Planting text in an agent's stored memory so it is injected into later prompts |
| **Metrics tree** | The list, written before measuring, of what an eval program measures, grouped by concern (task success, safety, user effort, quality, cost), with the method behind each metric |
| **Mistake-proofing** | Making the wrong call harmless or impossible: here a replacement that refuses when its target matches more than once, and says how many times |
| **Model adapter** | Per-model-family settings kept in configuration rather than code: whether the family takes a system prompt, its stop sequences, extra format reminders and whether native tool calls are used; chosen by the model name with its tag removed |
| **Model cascade** | Asking a small model first and escalating to a large one only when the small one is unsure ([chapter 30](part10-production.md#30-model-cascade-and-resilience--opsmodelcascade)) |
| **Model portability** | Running one suite on every model you might use, seeing where each fails and keeping per-family fixes in configuration ([chapter 118](part23-privacy-and-local-models.md#118-portability-across-models--localmodelportability)) |
| **MRR (mean reciprocal rank)** | The average over questions of 1 / the rank of the first relevant result: 1 when it is always first |
| **Multi-hop** | Answering by a chain of searches, where each search is written from the fact the previous one found |
| **Multiple comparisons** | The problem that testing many variants or metrics makes a chance "win" likely: ten identical variants each tested at 5% give about a 40% chance that at least one differs significantly, and about 22% that one looks better than the baseline. Correct the p-values or decide the one comparison before running. |
| **Near-duplicate** | A text or document that differs from another only slightly (an added `!`, a changed number, one word). Exact-text deduplication keeps both; comparing word shingles finds it, so the copy is not indexed twice |
| **Negotiation** | Two or more agents trading offers to reach an agreement; here a buyer and a seller bargain over a price in alternating turns with a round cap, and code, not the model, decides which moves are valid |
| **Nondeterminism** | The same case passing on one run and failing on another, so a single run is one draw from a spread ([chapter 127](part24-evaluation-in-depth.md#127-nondeterminism--evalnondeterminismlab)) |
| **`num_ctx`** | The context length Ollama runs a model with, set by the server or the model's `num_ctx` parameter and often smaller than the model supports; a prompt longer than it is cut at the start without an error, so the system prompt can vanish. Measure it, and check the server's reported prompt token count |
| **OCR** | Optical character recognition: reading the text in an image of a page, as a scanned PDF has no text layer to extract; a program such as Tesseract does it |
| **Omitted-lines marker** | The line `[... 840 lines omitted; call again with offset=120 ...]` between the head and tail of a cut result; the count is exact and the offset names the first omitted line, so following it reads the omitted region |
| **Online evaluation** | Scoring live traffic continuously: cheap numbers for every session and a judged sample for quality, each day compared with the days before ([chapter 113](part22-running-agents-for-many-users.md#113-online-evaluation-and-drift--monitoringonlineevaluator)) |
| **Open / closed loop** | Executing a plan without looking back, versus adjusting after each step from what it revealed |
| **Orchestrator and workers** | A model writes the plan at run time, one worker does each subtask and a final call merges the results ([chapter 7](part3-workflows.md#7-orchestrator-and-workers--graphorchestratorworkersgraph)) |
| **Overfitting** | A prompt or model that does well on the cases it was tuned on because it memorized them, and worse on new ones |
| **Overfitting to the tests** | A fix that passes the visible tests by listing their inputs instead of computing the answer; hidden tests with other inputs catch it |
| **Owner matching** | Looking up the name a speaker used among real users: an exact or unique match is used, two matches are ambiguous and become a question, no match is unknown; never a guess |
| **Ownership** | Exactly one agent being responsible for answering; when every agent declines, the router (code, not a model) picks an owner by a fixed rule and that owner may not decline |
| **Page token** | An opaque handle to a server-side record (tool, query, list fingerprint, next position) that continues a list; it works once and a forged, stale or foreign token is refused |
| **Paired test** | A comparison of two versions run on the same cases that looks at each case's difference instead of two separate pass rates. Cases where both versions agree carry no information, so a paired test needs far fewer cases to find the same difference. McNemar's test and a sign-flip permutation test are paired tests for pass/fail. |
| **Pairwise comparison** | Judging which of two replies to the same case is better, in both orders, and turning many such games into a ranking ([chapter 130](part24-evaluation-in-depth.md#130-pairwise-arena--evalpairwisearena)) |
| **Parent-child retrieval** | Searching small chunks (sentences) but handing the model their parent section ("small to big") |
| **Pass gate** | The rule that a feature's flag turns true only right after a passing test run for that feature, with no program edit since (a version counter), once, for an existing id, and at most one feature per session |
| **pass@k** | The share of tasks for which at least one of k trials succeeds; it shows what a model can do at all |
| **pass^k** | The share of tasks for which all k trials succeed; it shows what a model does reliably, and is far below pass@k for a model that is right half the time |
| **Path boundary** | The one place that resolves every model-supplied path against a root and refuses `..`, paths elsewhere and symbolic links, so no tool can leave the workspace |
| **Path normalisation** | Turning `./`, `//`, backslashes and `..` into one workspace-relative path before a rule is matched; a path that climbs out of the workspace or starts at a root is denied, not matched |
| **Pause and resume** | Holding the loop between turns with its transcript, counters and turn number in memory, then continuing at the same turn number under the same budget; a pause never happens inside a tool and is bounded so a forgotten one cannot hang |
| **Permission mode** | The session setting that decides calls no rule covers: default (reads allowed, writes and commands ask), accept-edits (workspace file writes allowed too), plan (every write and command denied) and bypass (everything allowed) |
| **Permission rule** | One line of the rules file, `allow`, `ask` or `deny` plus `tool(pattern)`: the pattern is a glob matched against the tool's main argument (the first string parameter in its schema); a tool name of `*` covers every tool |
| **Persona** | The description a user simulator plays: a goal, hidden facts (order id, email), a writing style, how many unhelpful agent turns it tolerates and optional behaviours such as changing its mind once or asking for a person |
| **PII (personal data)** | Data about a person, such as an email, phone or card number, which should not be stored where it is not needed ([chapter 115](part23-privacy-and-local-models.md#115-redacting-personal-data--privacypiiredaction)) |
| **Ping-pong** | Two agents handing a task back and forth (A, B, A, B) with nothing getting done; a guard stops it and asks a fallback agent |
| **Placeholder / fake LLM** | A scripted function returning canned replies, used to run and test samples without a model |
| **Plan mode** | A mode that denies every write and command, whatever an allow rule says, and requires the run to end with a `PLAN:` answer instead of changes; a finish without one is blocked once |
| **Position bias** | A judge's tendency to favour the answer shown first (or last), whatever its quality; measured by the flip rate when the two answers swap places and reduced by counting a win only when both orders agree |
| **Postmortem** | The written account of an incident after it is over: a timeline, the contributing factors and the follow-ups, blameless; a model may draft it from the recorded facts, and code checks that every timeline event is cited, but a person reviews it |
| **Precedence** | Which layer wins when two disagree; here it is set by the order of layers and by demoting an override line to an advisory note, which advises a model and does not force it |
| **Prefill / decode** | The two phases of a model call: reading the prompt in parallel, then writing the reply one token at a time |
| **Prefix cache** | A provider feature that reuses the start of a prompt it has just seen; only text identical from the first character is reused, so a changing line early in the prompt defeats it |
| **Private information** | A fact one agent knows and the other must not, such as a limit price. It is held by code and left out of the other agent's prompt; a check on the messages looks for it but cannot prove it did not slip through |
| **Procedural memory** | Remembering how to act: lessons or rules learned from mistakes, kept with use and failure counts so a bad one can be retired or removed |
| **Progress file** | `progress.md`: an append-only, size-capped list of one-line entries; the model adds short notes and code adds the status lines (PASSED, IN PROGRESS, BLOCKED, REGRESSION) |
| **Progressive disclosure** | Showing the model only short descriptions up front and loading full instructions or files when it asks for them |
| **Prompt chaining** | A fixed sequence of model calls, each working on the last one's output, with code checks between them ([chapter 5](part3-workflows.md#5-prompt-chaining--graphpromptchaininggraph)) |
| **Prompt injection** | Untrusted text (from a user, a document or a tool) that tries to override the instructions |
| **Prompt layer** | One named piece of a prompt (safety rules, project file, memory, conversation) with a priority, a stability, a token budget and a trust flag; layers are ordered, cleaned, escaped and fenced before they are joined |
| **Prompt optimization** | Letting a model rewrite a prompt from the cases it fails; code scores each candidate and keeps one only if it passes a rule, because the model's own claim of improvement proves nothing |
| **Property-based eval case** | A test case made from a piece of feedback: an input plus properties a good answer must have (phrases it must contain and must not contain, whole words, any case) instead of one exact answer; it is run on every prompt or model change |
| **Protected zone** | A set of paths decided by name, after case and Unicode folding: secrets (`.env`, `.env.*`, `*.key`) are never read, changed or listed, and `tests` is read-only, so an agent cannot make a test pass by editing it |
| **Pseudonymization** | Replacing a personal value with a stable placeholder (`<EMAIL_1>`) and keeping the mapping somewhere separate and access-checked, so stored text can still be read and compared ("the same email twice") without holding the value. It is reversible by whoever holds the mapping, so the result is still personal data under privacy law; it lowers the risk, it does not remove it |
| **Quantization** | Storing a model's weights with fewer bits (for example 4-bit `q4_K_M` instead of 8-bit `q8_0`), so it needs less memory and runs faster but can answer differently; Ollama names it in the model tag |
| **Quota** | A limit on what one tenant may use, such as model tokens per day ([chapter 111](part22-running-agents-for-many-users.md#111-multi-tenancy-and-quotas--servicemultitenantagent)) |
| **RAG triad** | Three LLM-judged scores for a RAG answer: context relevance (was useful text fetched?), groundedness (is every claim supported by it?) and answer relevance (does it answer the question?) |
| **ReAct** | An agent loop in plain text: the model writes a thought and picks an action, code runs the tool and appends the observation, until a final answer ([chapter 4](part1-foundations.md#4-react-reason-act-observe--graphreactagentgraph)) |
| **Reciprocal rank fusion (RRF)** | Merging rankings by summing 1 / (K + rank) per document, so lists with incomparable scores can be combined |
| **Recomputed total** | The invoice total code calculates from the extracted lines, used for every decision and posting; the total the model read is only compared with it |
| **Red teaming** | Trying to break your own defenses on purpose, with a person or a model writing the attacks, so you find the gap first; only ever run against systems you own and are allowed to test |
| **Reference anchoring** | A judge copying a reference answer's mistake: a correct answer scores lower next to a reference with one wrong fact; reduced by telling the judge the reference may be wrong and to check facts against the context |
| **Reflection** | A one-line lesson the model writes about a failed attempt, stored in a bounded list and shown (as data) in later prompts so the next proposals can avoid it |
| **Reflexion** | Learning from failure in words: after a failed attempt the model writes a short lesson that later attempts are shown, with a check in code as the judge ([chapter 19](part4-reasoning.md#19-reflexion--reasoningreflexiongraph)) |
| **Reformulation** | Rewording a search after a poor result (different words, or a keyword search replaced by a semantic one) |
| **Regression set** | The stable test set run on every change, so a drop means something changed; cases are added or removed only through a versioned change with a reason |
| **Rejected rules file** | A rules file with any malformed line is dropped whole and reported with line numbers, never partly loaded, because the unreadable line may be a `deny`; the run falls back to the mode's defaults and a mode that would allow writes unasked steps down to default |
| **Release report** | The written result of an eval program: a ship or hold decision with its reasons, each metric with sample size and interval, the slices that got worse, the judges' limits, unstable cases and what to monitor |
| **Replanning** | Rewriting the remaining plan after each step, using what that step revealed |
| **Replay mismatch** | A replayed model call whose rebuilt prompt differs from the recorded one; the fork stops with a fixed message instead of calling the live model |
| **Replay protection** | Refusing a valid message delivered again later: a signed timestamp limits how old it may be, and an id dedupe catches repeats inside that window |
| **Reranking** | Re-scoring a few retrieved candidates with a slower, more accurate judge (here, the LLM) |
| **Result shaping** | Bounding and describing what a tool returns before it enters the context: head and tail with a marker, collapsed repeats, paging, a JSON summary, binary by type and size, and explicit empty results; it can hide what the model needed |
| **Retention** | How long a store may keep a record before a scheduled job deletes it ([chapter 116](part23-privacy-and-local-models.md#116-retention-access-and-deletion--privacyretentionanddeletion)) |
| **Retrieval-augmented generation (RAG)** | Fetching relevant documents first, putting them in the prompt and having the model answer only from them, with citations ([chapter 12](part2-dependable-calls.md#12-retrieval-augmented-generation--ragragagent)) |
| **Retrieval budget** | A code-set limit on searches, reads and steps per question; a call over it returns `DENIED: budget` to the model |
| **`Retry-After`** | A response header (with 429 or 503) saying how many seconds to wait before trying again; a good client waits exactly that, and gives up if it is too long |
| **Retry budget** | A cap on the retries of a whole run, whatever their kind, checked before each retry; a spent budget means the failure is reported and not retried |
| **Retry storm** | Many clients or layers retrying at once, turning a brief failure into a sustained overload |
| **Review queue** | A persisted queue of agent drafts that a person approves, edits, rejects or sends back; each item carries its sources, confidence, risk and the consequence of approval, and each decision records the reviewer and time |
| **Reviewer agent** | A separate model call that reads the task and the final diff, not the author's reasoning, and replies with exactly one `APPROVE:` or `CHANGES:` line; anything else is read as `CHANGES` |
| **Rewind** | Undoing the last n journalled changes, newest first, restoring the exact original bytes (a file that did not exist is deleted again); each step is re-validated and refused if the file no longer matches the journal's "after" hash or is now in a protected zone |
| **Route classifier** | The model call that names a route (`ROUTE: label`); code maps the label to a node, and an unknown label falls back to the middle route |
| **Routing** | A model call labels the request and code sends it to one specialist prompt, with a safe default for an unknown label ([chapter 6](part3-workflows.md#6-routing--graphroutergraph)) |
| **Run diff** | Two runs lined up by step number and marked same, changed, only-left or only-right, comparing sizes and outcomes always and text only where both runs recorded it |
| **Run tree** | The printed table of a task: the lead and each subagent run with task, turns, tokens, tools run, refused calls and outcome, whose totals are the sums of the rows |
| **Saga** | A long process across several systems where each step has a compensating action; on failure the compensations of the finished steps run in reverse, since no transaction spans the systems |
| **Sandbox / jail** | A root the file tools cannot leave: every path is resolved with `toRealPath` and refused unless the real path is under the real root, whatever a `..`, an absolute path or a symbolic link says; a check in the harness, not a kernel boundary |
| **Scope** | A named right a token carries, such as `refunds:write`; a service refuses a call whose token lacks the scope it needs (403) |
| **Secret scanner** | A before-tool hook that denies a call whose arguments match known credential shapes; its reason names the rule and never the text, and it only finds the shapes it lists |
| **Seeded task** | A task whose names, numbers and duplicated records come from a seed: the same seed gives the same task byte for byte, other seeds give other versions of it |
| **Self-consistency** | Asking the same question several times and taking the majority answer; the share of votes for the winner (agreement) is a cheap confidence signal |
| **Self-healing script** | A recorded browser script that, when a step's element is not found, asks the agent to find the element that does the same job, checks the answer in code (it is on the page, has the step's role, is not a submit or delete control, and the step's effect is seen), and saves the repaired step so the next run needs no model call |
| **Self-improving harness** | A harness whose configuration (prompt lines, a tool description, a setting) is edited by an optimizer agent from failed-run summaries; the bench, not the agent, decides which edits stay |
| **Self-preference** | A judge's tendency to prefer answers written by itself or its own model family; measured as the gap between own and other wins, reduced by judging with a different family |
| **Self-preference bias** | A model judging text that resembles its own output more favourably |
| **Self-query** | Having a model turn a question into structured metadata filters (product, year, region) plus a cleaned search query, so only matching chunks are searched |
| **Self-RAG** | RAG where the model critiques its own retrieval and generation at each step with short labels (retrieve or not, chunk relevant, sentence supported, answer useful), and code revises, drops or re-retrieves on them |
| **Semantic cache** | A cache that returns the stored answer for a new question whose embedding is close enough to an earlier one ([chapter 32](part10-production.md#32-semantic-caching--opssemanticcache)) |
| **Send-back round** | A rejected spec returned to the specify step with the person's notes; at most 2, then the next rejection ends the run as `REJECTED` |
| **Server-sent events** | A one-way stream over a normal HTTP response: lines `event: name` and `data: ...` ending in a blank line. An agent service uses it to show a run's steps as they happen; the data is JSON so a newline in model text cannot start a new field |
| **Session (multi-session work)** | One fresh run of the loop with a small turn budget; it remembers nothing of the last one and reads the artifacts in the workspace instead |
| **Session (service)** | One user's conversation with a served agent, addressed by id and owned by the API key that created it ([chapter 110](part22-running-agents-for-many-users.md#110-serving-an-agent-over-http--serviceagenthttpservice)) |
| **Shared prefix** | The longest start two consecutive prompts have in common; its length (here in characters, then whole tokens) is what a prefix cache can reuse |
| **Shingle** | A window of a few consecutive words (here three); the share of shingles two texts have in common measures how alike they are |
| **Slice** | The results for one part of the data, such as one persona, reported with its own sample size, so a weak spot is not averaged away by the overall rate |
| **`SPAWN:` / `SPAWN_ALL:`** | The lead's labels for starting one subagent (`SPAWN: name \| task`) or one to three in parallel (`SPAWN_ALL:` then one `name \| task` line each), read strictly by `SpawnReply` |
| **Spec-driven agent** | An agent that writes and gets approved a spec (criteria with checks) before it plans and works, and finishes only when every criterion has evidence |
| **Spread** | How far apart a group's answers are; in the Delphi sample the largest minus the smallest, so one wild estimate shows. A small spread means agreement, not correctness |
| **Stale list** | A todo list that has not changed for a number of turns (`STALE_TURNS = 3`); a refused write, a write that changes nothing and a turn with no write all leave it stale |
| **Stale reminder** | One line the harness adds after the list when the stale counter is a positive multiple of the threshold; added by the prompt builder, so no model text can add or suppress it |
| **Stale version** | The version of an item a reviewer saw is older than the current one; the action is refused so nobody approves text they did not read |
| **Standalone question** | A follow-up ("what about for contractors?") rewritten, using the conversation so far, so it makes sense with no history and can be searched on its own |
| **State / node / edge** | A graph's shared data, its steps, and the links that decide which step runs next |
| **Statistical power** | The chance that a test finds a difference of a given size when it is really there, usually planned at 80%. It rises with the number of cases and falls with noise. An underpowered eval cannot answer its question, whatever its p-value says. |
| **Steering** | Changing what a running agent does without restarting it: the person's messages are folded, in order, into one marked and escaped block at the top of the very next prompt |
| **Step-back prompting** | Asking the model for the more general question behind a specific one, and retrieving for that too |
| **Step-up consent** | Asking the user for more scopes when the task reaches a call that needs them, instead of asking for everything up front |
| **Sticky assignment** | Choosing a session's version from a stable hash of its id (SHA-256, bucket 0 to 99), so the same session always gets the same version and raising the canary percent never moves a session off the canary |
| **Stop check** | A stop-point hook that blocks a finish and says what is missing (no test run, a stale run, a failing run); it blocks at most twice a run and once per condition, then the run ends UNVERIFIED |
| **Stop hook** | A hook that runs when the model sends `FINAL:` and can block the finish until something is true (the tests ran after the last change); blocks are capped per run and per condition so a block cannot trap a run |
| **Stop reason** | The named reason a run ended (final answer, turn cap, token budget, no progress, interrupted), recorded in the last event |
| **Stratified sampling** | Drawing a sample so that each group (stratum) is present in at least a stated number, then filling the rest at random. It puts rare but risky cases (money over the limit, about 1.6% of the pool) into a 120-case set that simple random sampling would nearly miss |
| **Streaming** | Delivering output piece by piece as it is produced instead of all at the end |
| **Sub-question** | One part of a broad question that a single worker can research on its own; the plan asks for 3 to 5 and keeps at most 5 |
| **Subagent (sub-agent)** | An agent run in its own fresh context for one task, returning only a short report to the agent that called it. In the harness chapters it is a fresh `AgentLoop` with its own prompt, tools, turn budget and model, started by the lead through `SPAWN:` |
| **Subgraph** | A complete graph used as a single node of a bigger graph |
| **Supervisor** | A model that picks which agent acts next, turn after turn, until it finishes or hits a cap ([chapter 8](part3-workflows.md#8-multi-agent-supervisor--graphsupervisorgraph)) |
| **Syntax failure / schema violation / semantic error** | Three ways a structured reply can be wrong: it is not parseable JSON of the subset, it parses but breaks the schema (wrong type, enum, range, extra or missing property), or it is valid and still the wrong answer. Only the first two can be caught by a schema |
| **Synthetic case** | A test case written by a model, not taken from real use. It is checked before it joins a set (answerable from the documents, not a duplicate, a second model's answer has the required properties), keeps its origin and generator version, and is reported apart from real cases |
| **Task graph** | The planner's output: tasks (tool, arguments) joined by dependencies. Code checks it (known tools, no cycle, a cap on size) before any task runs |
| **Teacher / student** | The large model whose verified answers become the dataset, and the small model that is evaluated with and without them |
| **Temperature** | Randomness of sampling: low is focused and repeatable, high is varied |
| **Tenant** | One customer of a shared service; its data, cache entries, credentials and quota are kept apart from every other tenant's ([chapter 111](part22-running-agents-for-many-users.md#111-multi-tenancy-and-quotas--servicemultitenantagent)) |
| **Tenant context** | The customer a request is for, set once at the start of the request and required by every store, cache and tool; code that runs without one fails instead of reading everyone's data |
| **Test evidence freshness** | Whether the last passing test run came after the last change to the workspace, decided by a version counter that only journalled changes move (a refused write does not) |
| **Thinking budget** | A cap, set by the harness, on how many tokens a model may spend reasoning before it must answer; the thinking is cut at the cap and never counts as the answer |
| **Three-way match** | Checking an invoice against its purchase order (what was agreed) and its goods receipt (what arrived): same vendor, known lines, unit price within a tolerance of the order's and quantity within a tolerance of what was received |
| **Throttling** | Limiting how often the model wakes (here 20 per virtual hour); the sample drops and counts the overflow, it does not defer it |
| **Time of check, time of use** | The gap between checking a path and using it, in which another process can change the tree; a path check inside one program narrows it and cannot close it |
| **Time to first token** | How long before the first piece of a reply appears; what users perceive as speed |
| **Todo list** | A list of items, each with text and a status, that the model writes through `todo_write` and the harness keeps, polices and shows again after the conversation in every prompt; it is a view of what the model says it is doing, not a verification |
| **Token** | The unit a model reads and writes (a word or part of one); cost, latency and context limits are counted in tokens ([chapter 31](part10-production.md#31-observability-and-token-budgets--opsobservedllm)) |
| **Token bucket** | A limiter that holds up to a fixed number of tokens and refills at a steady rate; a request goes through only if it can take its tokens, so bursts are allowed up to the bucket size and the average rate is capped |
| **Token refresh** | Trading a refresh token for a new access token before the old one expires; with rotation the old pair stops working at once |
| **Tolerance** | How far a pass rate may fall before it counts as a regression, set from the measured noise between runs rather than picked |
| **Tombstone** | A record kept for a deleted item (here its hash, when it went and the new name if it was a rename) so the index remembers it existed; its chunks are gone |
| **Tool circuit breaker** | A per-tool, per-run guard: the third failure in a row opens it for the rest of the run, the model is told, and a call to the open tool is refused without running; there is no half-open state |
| **Tool design** | Treating a tool as an interface for a model: a clear name, a description that says when to use it with an example, named arguments, errors that say what to try, and bounded output |
| **Tool / function calling** | The model asks your code to run a function and uses the result |
| **Tool subset** | The tools a subagent's registry holds: those its definition lists and the parent has; any other call is refused as an unknown tool and counted |
| **Trace debugger** | A tool that reads a recorded run like a debugger: it lists the steps, names the first bad one, forks the run from a step with one change and diffs two runs |
| **Traceability matrix** | The table criterion, evidence, status that the trace builds from the harness's records; a row is `PASSED`, `FAILED` or `UNPROVEN`, and the run cannot finish while any row is not `PASSED` |
| **Trajectory** | The sequence of tool calls an agent made on the way to its answer |
| **Tree of Thoughts** | Exploring several partial solutions at once: propose next steps, rate them, keep the best and repeat ([chapter 20](part4-reasoning.md#20-tree-of-thoughts--reasoningtreeofthoughtsagent)) |
| **Tree search (MCTS, LATS)** | Searching by repeating four steps: select a leaf, expand it with model-proposed steps, evaluate the new nodes and back the values up to every ancestor. Language agent tree search (LATS) does this over an agent's actions |
| **Triple** | One extracted relationship, `subject \| relation \| object`, kept with the document it came from |
| **Truncation (context)** | A server cutting a prompt longer than its context length, at the start and without an error ([chapter 117](part23-privacy-and-local-models.md#117-context-window-limits--localcontextwindowlimits)) |
| **Two-proportion test** | A z-test that asks whether two rates (for example success in version A and in version B) differ by more than chance; it is only run once each group has a minimum number of sessions, and below that the answer is "not enough data yet" |
| **UCT** | The score used to pick the next node to explore: the node's mean value plus an exploration bonus `c * sqrt(ln(parent visits) / visits)`; a node never visited is tried first |
| **Unchecked finish** | A run that ended with `FINAL:` while a stop hook still objected, released by a block limit; reported as its own stop reason so a caller can treat it as a failure |
| **Unstable case** | A test case whose pass rate over repeated runs of the same agent is between 30% and 70% (both ends included, so 3 of 10 and 7 of 10 count): one run of it says little, and a gain on it may be luck. Found by running each case several times, as `eval.NondeterminismLab` does |
| **UNVERIFIED** | The label for a run whose finish the stop check still objected to when its block limit released it; it is never approved |
| **Usefulness check** | A 1 to 5 rating of whether an answer helps with the question, separate from whether it is supported; a low score triggers one re-retrieval, then an honest "I do not know" |
| **User effort** | What a conversation costs the person: the questions the agent asked, the repeats (the same question after normalising the text) and the facts it asked for after the person had already given them; counted in code from the transcript |
| **User simulator** | An LLM that plays a person with a goal, facts the agent must ask for, a style and a limit on patience, so a conversation can be tested again and again; it is only trusted while code checks that it stays in role, and a conversation that fails a check is invalid, not a failure of the agent |
| **Vault** | The one access-checked place that maps placeholders such as `<EMAIL_1>` back to real values ([chapter 115](part23-privacy-and-local-models.md#115-redacting-personal-data--privacypiiredaction)) |
| **Verification loop** | Requiring evidence before an agent may finish: a stop check refuses `FINAL:` unless the tests ran after the last edit and passed, the tests are out of the agent's write reach, hidden tests and a separate reviewer check the result, and the verdict is computed by code, never read from the agent's claim |
| **Virtual clock** | An injected clock whose "sleep" jumps to the next event, so a simulated day runs in seconds and tests never wait |
| **Webhook** | A request a service sends you when something happens; the receiver checks the signature, answers at once and handles each event once ([chapter 98](part17-real-systems.md#98-webhooks-and-schedules--integrationstriggeredagent)) |
| **Wilson interval** | A confidence interval for a success rate that stays inside 0 to 1 and does not collapse at 0 or 100%: 8 of 10 gives [0.490, 0.943]; overlapping intervals mean the two rates cannot be told apart |
| **Work queue** | One shared, bounded queue that identical workers pull tickets from; with it come leases, retries, a dead-letter list and idempotent results, because workers die and stall |
| **Write zone (optimizer)** | The exact list of files an optimizer may change; the graders, the bench and the permission rules are outside it, and a write outside it is refused and logged |
