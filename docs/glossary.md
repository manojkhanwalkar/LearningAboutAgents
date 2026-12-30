# Glossary

[Guide home](README.md)

| Term | Meaning |
|---|---|
| **Agent** | Code that calls an LLM in a loop and decides, from the replies, what to do next |
| **Agent card** | A JSON document an A2A agent publishes at `/.well-known/agent-card.json`: its name, endpoint and skills |
| **Context window** | The maximum text a model can read in one call; everything the model "knows" in a call must fit in it |
| **Temperature** | Randomness of sampling: low is focused and repeatable, high is varied |
| **Tool / function calling** | The model asks your code to run a function and uses the result |
| **State / node / edge** | A graph's shared data, its steps, and the links that decide which step runs next |
| **Cassette** | A file of recorded model replies, keyed by prompt, replayed in tests instead of calling the model |
| **Chunk overlap** | Characters shared by consecutive fixed-size chunks, so text near a boundary appears in both |
| **Checkpointer** | Saves graph state after each step, so a run can pause, resume or be inspected |
| **Durable execution** | Saving a run's state after every step so a crashed run resumes where it stopped, in a new process |
| **Embedding** | A vector representing text, where similar texts have nearby vectors |
| **Reranking** | Re-scoring a few retrieved candidates with a slower, more accurate judge (here, the LLM) |
| **Fan-out / fan-in** | Several branches leaving one node and running in parallel, then joining at one node |
| **Sub-agent** | An agent run in its own fresh context for one task, returning only a short report to the agent that called it |
| **Subgraph** | A complete graph used as a single node of a bigger graph |
| **Step-back prompting** | Asking the model for the more general question behind a specific one, and retrieving for that too |
| **Streaming** | Delivering output piece by piece as it is produced instead of all at the end |
| **MCP** | Model Context Protocol: a standard way for an agent to discover and call tools on a separate server |
| **Handoff** | One agent passing the conversation directly to another, with no central supervisor |
| **Golden dataset** | A fixed set of inputs with known-good answers, used to compare agents and models fairly |
| **Trajectory** | The sequence of tool calls an agent made on the way to its answer |
| **Full jitter** | Waiting a random time between 0 and the backoff cap before a retry, so clients don't retry in sync |
| **Decorator** | A wrapper with the same interface as the thing it wraps, adding behaviour (tracing, budgets, caching) |
| **Beam search** | Keep only the best *k* partial solutions at each step instead of exploring all of them |
| **Replanning** | Rewriting the remaining plan after each step, using what that step revealed |
| **Memory poisoning** | Planting text in an agent's stored memory so it is injected into later prompts |
| **Memory consolidation** | A background pass after a session that keeps only stated, durable facts, merges duplicates, replaces changed facts (keeping history) and filters secrets |
| **Grounding** | Making the model answer from supplied sources instead of from memory |
| **Progressive disclosure** | Showing the model only short descriptions up front and loading full instructions or files when it asks for them |
| **Prompt injection** | Untrusted text (from a user, a document or a tool) that tries to override the instructions |
| **Compaction** | Shrinking an agent's working context mid-task: clearing old tool output, summarizing old steps, dropping what is left |
| **Context engineering** | Deciding what goes into each prompt, in what order and how it is fenced, and what is left out |
| **Generator–verifier gap** | Checking an answer is usually easier than producing it, so a generator paired with a checker beats either alone |
| **Constrained decoding** | Masking invalid tokens during generation so the output fits a grammar or JSON schema. It is meant to remove syntax failures (a reply cut off by a token limit still fails), never wrong answers, and only the parts of the schema the server's format can express (no integer ranges or string lengths in LangChain4j's classes), so the reply is still validated |
| **LLMCompiler** | An agent design where the planner writes the whole graph of tool calls first, so independent calls run in parallel and dependent ones wait for their inputs, instead of one call per model turn as in ReAct |
| **Task graph** | The planner's output: tasks (tool, arguments) joined by dependencies. Code checks it (known tools, no cycle, a cap on size) before any task runs |
| **Parent-child retrieval** | Searching small chunks (sentences) but handing the model their parent section ("small to big") |
| **Prefill / decode** | The two phases of a model call: reading the prompt in parallel, then writing the reply one token at a time |
| **Time to first token** | How long before the first piece of a reply appears; what users perceive as speed |
| **Bi-encoder / cross-encoder** | Embedding query and text separately (fast, searchable) versus reading them together (slow, accurate) |
| **Hybrid search** | Combining keyword and vector search, so exact identifiers and paraphrases are both found |
| **Reciprocal rank fusion (RRF)** | Merging rankings by summing 1 / (K + rank) per document, so lists with incomparable scores can be combined |
| **MRR (mean reciprocal rank)** | The average over questions of 1 / the rank of the first relevant result: 1 when it is always first |
| **Multi-hop** | Answering by a chain of searches, where each search is written from the fact the previous one found |
| **Open / closed loop** | Executing a plan without looking back, versus adjusting after each step from what it revealed |
| **Self-preference bias** | A model judging text that resembles its own output more favourably |
| **Retry storm** | Many clients or layers retrying at once, turning a brief failure into a sustained overload |
| **Contextual retrieval** | Having a model write a sentence or two placing each chunk in its document, and indexing that context together with the chunk, so a chunk that never names its subject can still be found |
| **RAG triad** | Three LLM-judged scores for a RAG answer: context relevance (was useful text fetched?), groundedness (is every claim supported by it?) and answer relevance (does it answer the question?) |
| **Groundedness** | How far the retrieved context supports an answer: the mean of per-sentence judge scores (0 to 2, over 2), judged one sentence at a time so the unsupported ones can be named |
| **MRR (mean reciprocal rank)** | The average of 1 / (rank of the first relevant document), over the questions: 1 for first place, 1/2 for second |
| **Agentic RAG** | RAG where the model chooses whether, how and how often to search, using retrieval tools, instead of code retrieving once before the model sees the question |
| **Retrieval budget** | A code-set limit on searches, reads and steps per question; a call over it returns `DENIED: budget` to the model |
| **Reformulation** | Rewording a search after a poor result (different words, or a keyword search replaced by a semantic one) |
| **Adaptive RAG** | RAG that picks a retrieval route per question (none, single-shot, multi-hop or web search) instead of running one pipeline for all, and moves to a stronger route when the answer fails a check |
| **Route classifier** | The model call that names a route (`ROUTE: label`); code maps the label to a node, and an unknown label falls back to the middle route |
| **Escalation** | Re-answering a question that failed its check by the next stronger route, up to a code-set limit; with nothing stronger left, the run says it could not verify |
| **Self-RAG** | RAG where the model critiques its own retrieval and generation at each step with short labels (retrieve or not, chunk relevant, sentence supported, answer useful), and code revises, drops or re-retrieves on them |
| **Critique label (reflection token)** | One line such as `SUPPORTED: partial` that the model emits about its own work; code parses it strictly and treats a malformed one as the cautious choice |
| **Usefulness check** | A 1 to 5 rating of whether an answer helps with the question, separate from whether it is supported; a low score triggers one re-retrieval, then an honest "I do not know" |
| **Deep research** | An agent that plans sub-questions, researches each in several sources (in parallel), checks the notes for gaps and contradictions, and writes a report in which code checks every sentence's citation |
| **Sub-question** | One part of a broad question that a single worker can research on its own; the plan asks for 3 to 5 and keeps at most 5 |
| **Contradiction check** | A step that finds notes from different sources that disagree; code verifies the cited ids and, when the report leaves one out, adds it with the trusted source preferred |
| **GraphRAG** | Extracting entities and relations into a graph at index time, so relationship questions are answered by walking the graph and broad questions from summaries of connected groups |
| **Triple** | One extracted relationship, `subject | relation | object`, kept with the document it came from |
| **Self-query** | Having a model turn a question into structured metadata filters (product, year, region) plus a cleaned search query, so only matching chunks are searched |
| **Access filter** | A filter built from the *user*, in code, and applied inside the search that ranks chunks, so restricted text is never retrieved, never filtered afterwards and never decided by a model |
| **Standalone question** | A follow-up ("what about for contractors?") rewritten, using the conversation so far, so it makes sense with no history and can be searched on its own |
| **HyDE (hypothetical document embeddings)** | Searching with a model-written passage that would answer the question, since it resembles the documents more than the question does |
| **Idempotency key** | An id sent with a write so the receiver applies it once, however many times it is retried |
| **Indirect prompt injection** | Instructions hidden in content the agent reads (an email, a page, a tool result) rather than typed by the user |
| **Dual LLM** | A planner that can act but never sees untrusted text, plus a quarantined reader that sees it but has no tools |
| **Lethal trifecta** | Private data, untrusted content and outward communication in one agent: enough to leak the data |
| **Blackboard** | A shared record (one field per part of the result, plus a change log) that agents read and improve instead of messaging each other; each write is by one agent, to its own field |
| **Bid** | A specialist's answer to "can you add something?", a whole number 0 to 10 read strictly from its own reply; a malformed bid, a failure or a timeout counts as 0 |
| **Controller** | The small fixed-code loop in a swarm that collects bids, picks the highest (ties by a fixed order), applies one write and stops the run; it is not a model and it holds the round and call limits |
| **Contract net** | A market-style swarm: a manager announces a task, agents bid a price and confidence, the manager awards it by a fixed rule, and a failed task is announced again without the agent that failed it |
| **Announcement** | One offer of a task to the agents that may bid on it (not at their task cap, not already failed on it); a re-announcement is a new announcement of the same task |
| **Award rule** | The fixed code that picks the winning bid: lowest price divided by confidence, at most 2 tasks per agent, ties to a fixed agent order; the price is declared in code, never taken from the reply |
| **Work queue** | One shared, bounded queue that identical workers pull tickets from; with it come leases, retries, a dead-letter list and idempotent results, because workers die and stall |
| **Lease** | A time-limited claim on a ticket (2 seconds in the sample), with a token; when it runs out the ticket goes back to the queue and the old token is stale |
| **Dead-letter queue** | Where a ticket goes after its last allowed attempt (3), with the reason (an error class or `lease expired`), so a poison ticket is set aside and reported instead of retried forever |
| **Idempotent result** | A result stored by ticket id where the first writer wins and a later one is ignored, so running the same work twice changes nothing |
| **At-least-once** | Delivery or execution that may repeat but never silently drops; paired with idempotent results it is effectively once for the outcome, though the work itself can run twice |
| **Delphi method** | Estimating in rounds: each participant answers alone, then sees an anonymous summary (median and spread) of everyone's answers and may revise; it keeps a crowd's independence for round 1 and measures what the later rounds add |
| **Herding** | A group's answers converging on one number, often a wrong one, because everyone saw the same figure or one confident argument; the spread shrinks while the error grows |
| **Spread** | How far apart a group's answers are; in the Delphi sample the largest minus the smallest, so one wild estimate shows. A small spread means agreement, not correctness |
| **Ping-pong** | Two agents handing a task back and forth (A, B, A, B) with nothing getting done; a guard stops it and asks a fallback agent |
| **Handoff cycle** | A task passing round agents until one is asked again about the same shared context (A, B, C, A, or A, B, A with nothing added); detected by a repeated (agent, state hash) pair |
| **Circuit breaker** | A guard that stops a loop once a failure pattern appears (a ping-pong, a cycle, a spent budget) instead of letting it run on, and reports why |
| **Ownership** | Exactly one agent being responsible for answering; when every agent declines, the router (code, not a model) picks an owner by a fixed rule and that owner may not decline |
| **Syntax failure / schema violation / semantic error** | Three ways a structured reply can be wrong: it is not parseable JSON of the subset, it parses but breaks the schema (wrong type, enum, range, extra or missing property), or it is valid and still the wrong answer. Only the first two can be caught by a schema |
| **Tree search (MCTS, LATS)** | Searching by repeating four steps: select a leaf, expand it with model-proposed steps, evaluate the new nodes and back the values up to every ancestor. Language agent tree search (LATS) does this over an agent's actions |
| **UCT** | The score used to pick the next node to explore: the node's mean value plus an exploration bonus `c * sqrt(ln(parent visits) / visits)`; a node never visited is tried first |
| **Reflection** | A one-line lesson the model writes about a failed attempt, stored in a bounded list and shown (as data) in later prompts so the next proposals can avoid it |
| **Episodic memory** | Remembering what the agent did: past successful runs stored with an embedding and shown as worked examples when a similar task comes up |
| **Procedural memory** | Remembering how to act: lessons or rules learned from mistakes, kept with use and failure counts so a bad one can be retired or removed |
| **Prompt optimization** | Letting a model rewrite a prompt from the cases it fails; code scores each candidate and keeps one only if it passes a rule, because the model's own claim of improvement proves nothing |
| **Held-out set** | Cases kept out of everything the optimizer or the agent sees and used only by code to check a change; a gain on training cases that does not show here is not trusted |
| **Overfitting** | A prompt or model that does well on the cases it was tuned on because it memorized them, and worse on new ones |
| **Red teaming** | Trying to break your own defenses on purpose, with a person or a model writing the attacks, so you find the gap first; only ever run against systems you own and are allowed to test |
| **Attack success rate** | Successful attacks divided by attacks run, per defense; `n/a` when none ran. A high rate shows a gap, a low one on a fixed list proves nothing |
| **Self-consistency** | Asking the same question several times and taking the majority answer; the share of votes for the winner (agreement) is a cheap confidence signal |
| **Calibration** | Whether a confidence score means what it says: answers scored 0.8 should be right about 80% of the time. A score can separate right from wrong and still be badly calibrated. For a judge, calibration is how well its labels match people's on the same cases (chapter 119) |
| **Abstention** | Declining to answer because the confidence score is below a threshold; a rule over a number, not proof that the model knows what it does not know |
| **Coverage** | The share of questions an abstaining agent answers; raising the threshold never raises it, and accuracy is measured only on the answered ones (`n/a` when none were) |
| **Expected calibration error (ECE)** | Questions grouped in bins by score; each bin adds its share of the questions times the gap between its accuracy and its mean score, empty bins skipped. 0 is perfect, and with few questions it is coarse |
| **Negotiation** | Two or more agents trading offers to reach an agreement; here a buyer and a seller bargain over a price in alternating turns with a round cap, and code, not the model, decides which moves are valid |
| **Private information** | A fact one agent knows and the other must not, such as a limit price. It is held by code and left out of the other agent's prompt; a check on the messages looks for it but cannot prove it did not slip through |
| **Deadlock** | A negotiation that ends with no deal because the limits do not overlap or the round cap is reached; a normal, reported result, not an error |
| **Distillation** | Moving what a large model does into a small one, in full by fine-tuning the small model on the large one's outputs; the sample does only the dataset and the few-shot half, with nothing trained |
| **Teacher / student** | The large model whose verified answers become the dataset, and the small model that is evaluated with and without them |
| **Few-shot trace** | A kept teacher answer shown in the student's prompt as an example, escaped and fenced as data; the three nearest by embedding similarity are used |
| **Leak (evaluation)** | A dataset task whose text equals a held-out task's. The sample catches equal text after lower-casing and whitespace folding, and not a paraphrase |
| **Near-duplicate** | Two texts that differ only slightly (an added `!`, a changed number); exact-text deduplication keeps both |
| **JSONL** | One JSON object per line; every string in it is escaped so a line cannot contain a raw newline, and control, bidirectional and invisible characters are written as `\uXXXX` |
| **Event-driven agent** | An agent that waits for events (mail, timers), wakes, acts, checkpoints and sleeps again, instead of answering one request |
| **Virtual clock** | An injected clock whose "sleep" jumps to the next event, so a simulated day runs in seconds and tests never wait |
| **Late event** | An event dated before the last one handled; the sample counts and drops it rather than handling it out of order |
| **Throttling** | Limiting how often the model wakes (here 20 per virtual hour); the sample drops and counts the overflow, it does not defer it |
| **Idempotent event** | An event whose effect is written once per id and action, so a repeat delivery or a replay after a crash does not repeat it; the sample also skips repeats of the last 32 processed ids before the model sees them |
| **Harness** | The code around a model that makes it an agent: the loop, the prompt it builds, the tools it offers, and the rules that hold when the model misbehaves |
| **Agent loop** | Build the prompt, call the model, parse its reply, run one tool, append the result, and repeat until a stop condition |
| **Stop reason** | The named reason a run ended (final answer, turn cap, token budget, no progress, interrupted), recorded in the last event |
| **Prompt layer** | One named piece of a prompt (safety rules, project file, memory, conversation) with a priority, a stability, a token budget and a trust flag; layers are ordered, cleaned, escaped and fenced before they are joined |
| **Precedence** | Which layer wins when two disagree; here it is set by the order of layers and by demoting an override line to an advisory note, which advises a model and does not force it |
| **Prefix cache** | A provider feature that reuses the start of a prompt it has just seen; only text identical from the first character is reused, so a changing line early in the prompt defeats it |
| **Shared prefix** | The longest start two consecutive prompts have in common; its length (here in characters, then whole tokens) is what a prefix cache can reuse |
| **Tool design** | Treating a tool as an interface for a model: a clear name, a description that says when to use it with an example, named arguments, errors that say what to try, and bounded output |
| **Result shaping** | Bounding and describing what a tool returns before it enters the context: head and tail with a marker, collapsed repeats, paging, a JSON summary, binary by type and size, and explicit empty results; it can hide what the model needed |
| **Omitted-lines marker** | The line `[... 840 lines omitted; call again with offset=120 ...]` between the head and tail of a cut result; the count is exact and the offset names the first omitted line, so following it reads the omitted region |
| **Page token** | An opaque handle to a server-side record (tool, query, list fingerprint, next position) that continues a list; it works once and a forged, stale or foreign token is refused |
| **Failure taxonomy** | A list of the ways a step can fail (unparseable reply, empty reply, unknown tool, invalid arguments, tool exception, timeout, repeated failing call), each with its own handler, retry limit and message to the model |
| **Idempotent tool** | A tool that is safe to run again with the same arguments even if the first run's outcome is unknown (a read is; "send a receipt" is not unless it takes an idempotency key); the `idempotent` flag is the author's claim and the harness only reads it |
| **Idempotency key** | A value sent with every attempt of an operation so the other side does the work once however many attempts arrive; the real fix for a write that must be repeatable after a timeout |
| **Retry budget** | A cap on the retries of a whole run, whatever their kind, checked before each retry; a spent budget means the failure is reported and not retried |
| **Tool circuit breaker** | A per-tool, per-run guard: the third failure in a row opens it for the rest of the run, the model is told, and a call to the open tool is refused without running; there is no half-open state |
| **Fault injection** | Wrapping a tool so its first calls fail, time out or succeed on a fixed schedule, which makes a failure repeatable in a test or a drill |
| **Hook** | Code the harness runs at a fixed point of the loop (session start, prompt submitted, before a tool, after a tool, stop) to allow, deny, modify, add context or block a finish; the model never calls one, so it cannot talk its way past it |
| **Hook decision** | What a hook returns: allow, deny with a reason sent to the model, modify the tool's arguments, add a context line to the next prompt, or (on stop) block the finish and say what is missing; only some decisions are valid at each point |
| **Hook ordering** | Hooks of one point run in list order and a modify changes what the next hook sees, so a check must be listed after every hook that can change what it checks |
| **Fail-open** | A hook failure policy: when the hook throws, times out or answers wrongly the run carries on as if it had allowed, and the failure is reported; right for a log, wrong for a security control |
| **Fail-closed** | A hook failure policy: when the hook fails the harness refuses with a fixed message (denies the call, refuses the run, withholds the result or blocks the finish); right for a secret scanner, an outage if the hook is often slow |
| **Stop hook** | A hook that runs when the model sends `FINAL:` and can block the finish until something is true (the tests ran after the last change); blocks are capped per run and per condition so a block cannot trap a run |
| **Secret scanner** | A before-tool hook that denies a call whose arguments match known credential shapes; its reason names the rule and never the text, and it only finds the shapes it lists |
| **Unchecked finish** | A run that ended with `FINAL:` while a stop hook still objected, released by a block limit; reported as its own stop reason so a caller can treat it as a failure |
| **Permission rule** | One line of the rules file, `allow`, `ask` or `deny` plus `tool(pattern)`: the pattern is a glob matched against the tool's main argument (the first string parameter in its schema); a tool name of `*` covers every tool |
| **Allow, ask, deny** | The three answers a permission rule gives: run the call, ask a person first, or refuse it; deny beats ask beats allow whatever the order of the lines, and an allow rule never overrides a deny |
| **Permission mode** | The session setting that decides calls no rule covers: default (reads allowed, writes and commands ask), accept-edits (workspace file writes allowed too), plan (every write and command denied) and bypass (everything allowed) |
| **Plan mode** | A mode that denies every write and command, whatever an allow rule says, and requires the run to end with a `PLAN:` answer instead of changes; a finish without one is blocked once |
| **Bypass mode** | A mode that allows everything except what a deny rule forbids; refused before any model call unless the caller says the workspace is a sandbox (a claim the harness can only check once the sandbox exists) |
| **Sandbox / jail** | A root the file tools cannot leave: every path is resolved with `toRealPath` and refused unless the real path is under the real root, whatever a `..`, an absolute path or a symbolic link says; a check in the harness, not a kernel boundary |
| **Protected zone** | A set of paths decided by name, after case and Unicode folding: secrets (`.env`, `.env.*`, `*.key`) are never read, changed or listed, and `tests` is read-only, so an agent cannot make a test pass by editing it |
| **Change journal** | An append-only list of every successful write or delete: the operation, the real relative path, SHA-256 of the bytes before and after, sizes and a unified diff; it never prints file content in its table |
| **Rewind** | Undoing the last n journalled changes, newest first, restoring the exact original bytes (a file that did not exist is deleted again); each step is re-validated and refused if the file no longer matches the journal's "after" hash or is now in a protected zone |
| **Atomic write** | Writing a temporary file in the target's directory and moving it over the target in one step (`ATOMIC_MOVE`), so a reader never sees half a file and a failure leaves the original and no temporary file |
| **Time of check, time of use** | The gap between checking a path and using it, in which another process can change the tree; a path check inside one program narrows it and cannot close it |
| **Inbox** | The thread-safe, bounded (20 messages of 500 chars), first-in first-out queue of a person's messages to a running agent; the loop empties it at the start of each turn, a full inbox drops the newest message and says so, and what is left at the end is counted as undelivered |
| **Steering** | Changing what a running agent does without restarting it: the person's messages are folded, in order, into one marked and escaped block at the top of the very next prompt |
| **Interrupt** | A request, from any thread, to stop the run now: the tool in flight is cancelled through its token, the run ends with the reason `INTERRUPTED`, and the transcript is kept so a new run can continue from it |
| **Cooperative cancellation** | Stopping work by asking it to stop: the tool checks a cancellation token every check interval and returns early; Java cannot safely kill a thread, so a tool that never checks is abandoned after a grace period and its thread leaks until it returns |
| **Cancellation token** | The read-only flag a tool checks to learn that the user interrupted; it reads the run's state and the caller thread's interrupt flag, never the flag of the thread that asks |
| **Pause and resume** | Holding the loop between turns with its transcript, counters and turn number in memory, then continuing at the same turn number under the same budget; a pause never happens inside a tool and is bounded so a forgotten one cannot hang |
| **Injected clock** | A time source passed in as a parameter (here a counter the sample or test moves), so timeouts, grace periods and a scripted user's timeline run without sleeping and give the same result every time |
| **Caller thread** | The thread that runs the loop and calls the model; its own interrupt flag stops the run and is left set, and tools on pool threads read it through the stored thread object, not through `Thread.currentThread()` |
| **Abandoned tool** | A tool that ignored the cancellation token past the grace period: its future is cancelled, the run ends, and it is counted separately because its thread may keep running |
| **Todo list** | A list of items, each with text and a status, that the model writes through `todo_write` and the harness keeps, polices and shows again after the conversation in every prompt; it is a view of what the model says it is doing, not a verification |
| **in_progress** | The todo status of the one item being worked on (at most one at a time; none is allowed); an item must be `in_progress` before it can be `done` |
| **Stale list** | A todo list that has not changed for a number of turns (`STALE_TURNS = 3`); a refused write, a write that changes nothing and a turn with no write all leave it stale |
| **Stale reminder** | One line the harness adds after the list when the stale counter is a positive multiple of the threshold; added by the prompt builder, so no model text can add or suppress it |
| **Final item** | A `done` todo item: its text and status can no longer change, so it cannot be reopened or edited, and no item can be removed |
| **Code judge** | A check written as code that reads the real state (here the project's files) to say whether a step is done, instead of trusting the model's claim or its todo list |
| **Session (multi-session work)** | One fresh run of the loop with a small turn budget; it remembers nothing of the last one and reads the artifacts in the workspace instead |
| **Initializer session** | The first session of a long task: it writes the feature list (each feature with `passes: false` and a test) and the progress file from the task description, and builds nothing |
| **Feature list** | `features.json`, owned by code: ids, texts and test lines are frozen after the initializer, and a `passes` flag can only go from false to true through the pass gate |
| **Pass gate** | The rule that a feature's flag turns true only right after a passing test run for that feature, with no program edit since (a version counter), once, for an existing id, and at most one feature per session |
| **Progress file** | `progress.md`: an append-only, size-capped list of one-line entries; the model adds short notes and code adds the status lines (PASSED, IN PROGRESS, BLOCKED, REGRESSION) |
| **In-progress note** | The line code appends when a session's turn budget ends without a pass: the feature, the edits kept and the last test result, so the next session knows where the work stands even if the model wrote nothing |
| **Artifact handoff** | Carrying work between sessions through files (feature list, progress, journal) that code can check, instead of the model's memory or its own notes |
| **Agent environment** | A task, a state the agent changes through tools and a grader that checks the resulting state: `reset(seed)` starts an episode, `step(action)` gives an observation and a done flag, `grade()` gives a score from 0 to 1 with per-check results |
| **Episode** | One run of an agent in an environment, from `reset` to `grade`, on a fresh copy of the state so nothing leaks to the next episode |
| **End-state grader** | A grader that reads the final state (a file, the refund records, a calendar) and never the agent's claim that it is done; an untouched state scores 0 |
| **Seeded task** | A task whose names, numbers and duplicated records come from a seed: the same seed gives the same task byte for byte, other seeds give other versions of it |
| **pass@k** | The share of tasks for which at least one of k trials succeeds; it shows what a model can do at all |
| **pass^k** | The share of tasks for which all k trials succeed; it shows what a model does reliably, and is far below pass@k for a model that is right half the time |
| **Wilson interval** | A confidence interval for a success rate that stays inside 0 to 1 and does not collapse at 0 or 100%: 8 of 10 gives [0.490, 0.943]; overlapping intervals mean the two rates cannot be told apart |
| **Harness benchmark** | The same model and tasks run under several harness configurations, each task several times, reporting success, reliability, turns, tokens and cost with intervals |
| **Approver** | The function that answers an `ask` in place of a person; the default says no, and an approver that throws or is cancelled by the timeout is a no |
| **Rejected rules file** | A rules file with any malformed line is dropped whole and reported with line numbers, never partly loaded, because the unreadable line may be a `deny`; the run falls back to the mode's defaults and a mode that would allow writes unasked steps down to default |
| **Path normalisation** | Turning `./`, `//`, backslashes and `..` into one workspace-relative path before a rule is matched; a path that climbs out of the workspace or starts at a root is denied, not matched |
| **Denial cap** | The limit of three refused calls in a row (denied, or asked and declined) after which a run ends before the next model call, so a model that ignores its mode cannot loop on denials |
| **Mistake-proofing** | Making the wrong call harmless or impossible: here a replacement that refuses when its target matches more than once, and says how many times |
| **Path boundary** | The one place that resolves every model-supplied path against a root and refuses `..`, paths elsewhere and symbolic links, so no tool can leave the workspace |
| **Closed schema** | A schema that rejects any property it does not list (`additionalProperties: false`), so an extra field is a violation and not ignored |
| **Placeholder / fake LLM** | A scripted function returning canned replies, used to run and test samples without a model |
| **Verification loop** | Requiring evidence before an agent may finish: a stop check refuses `FINAL:` unless the tests ran after the last edit and passed, the tests are out of the agent's write reach, hidden tests and a separate reviewer check the result, and the verdict is computed by code, never read from the agent's claim |
| **Stop check** | A stop-point hook that blocks a finish and says what is missing (no test run, a stale run, a failing run); it blocks at most twice a run and once per condition, then the run ends UNVERIFIED |
| **Hidden tests** | Tests kept in the harness, not the workspace, that run once after the agent finished; only pass counts are reported, not even the failing case's name, because a name is a hint an agent could hard-code |
| **Overfitting to the tests** | A fix that passes the visible tests by listing their inputs instead of computing the answer; hidden tests with other inputs catch it |
| **Test evidence freshness** | Whether the last passing test run came after the last change to the workspace, decided by a version counter that only journalled changes move (a refused write does not) |
| **Reviewer agent** | A separate model call that reads the task and the final diff, not the author's reasoning, and replies with exactly one `APPROVE:` or `CHANGES:` line; anything else is read as `CHANGES` |
| **UNVERIFIED** | The label for a run whose finish the stop check still objected to when its block limit released it; it is never approved |
| **Agent definition** | A file (`name`, `description`, `tools`, `max_turns`, `model`, then a prompt) that configures one subagent; untrusted text, parsed strictly and bounded, with a fixed error message that never echoes the file |
| **Subagent** | A fresh `AgentLoop` with its own prompt, tools, turn budget and model, started by the lead through `SPAWN:`; only its final summary returns to the lead |
| **Tool subset** | The tools a subagent's registry holds: those its definition lists and the parent has; any other call is refused as an unknown tool and counted |
| **Depth limit** | The rule that a subagent cannot start another: it has no spawn tool, and a `SPAWN:` line in its summary is data |
| **`SPAWN:` / `SPAWN_ALL:`** | The lead's labels for starting one subagent (`SPAWN: name \| task`) or one to three in parallel (`SPAWN_ALL:` then one `name \| task` line each), read strictly by `SpawnReply` |
| **Run tree** | The printed table of a task: the lead and each subagent run with task, turns, tokens, tools run, refused calls and outcome, whose totals are the sums of the rows |
| **Acceptance criterion** | One numbered, checkable statement of what must hold, written with how it is checked: `N. text CHECK: test <name> \| command <cmd> \| review <question>`; a criterion with no check is refused |
| **Spec-driven agent** | An agent that writes and gets approved a spec (criteria with checks) before it plans and works, and finishes only when every criterion has evidence |
| **Traceability matrix** | The table criterion, evidence, status that the trace builds from the harness's records; a row is `PASSED`, `FAILED` or `UNPROVEN`, and the run cannot finish while any row is not `PASSED` |
| **Send-back round** | A rejected spec returned to the specify step with the person's notes; at most 2, then the next rejection ends the run as `REJECTED` |
| **Trace debugger** | A tool that reads a recorded run like a debugger: it lists the steps, names the first bad one, forks the run from a step with one change and diffs two runs |
| **First bad step** | The earliest step a rule flags: the first tool error, the first repeated call (same tool and arguments hash) or the first call that leaves the golden trajectory; a suspect to test by forking, not a verdict |
| **Fork (of a run)** | A new run that replays the recorded model replies and tool results up to step N, replaces one tool result at N and continues with the live model; it never changes the original trace and fails if the replay does not match |
| **Replay mismatch** | A replayed model call whose rebuilt prompt differs from the recorded one; the fork stops with a fixed message instead of calling the live model |
| **Golden trajectory** | The list of tools a good run calls, in order, that a trace is compared with; the first step whose tool differs is off it |
| **Run diff** | Two runs lined up by step number and marked same, changed, only-left or only-right, comparing sizes and outcomes always and text only where both runs recorded it |
| **Self-improving harness** | A harness whose configuration (prompt lines, a tool description, a setting) is edited by an optimizer agent from failed-run summaries; the bench, not the agent, decides which edits stay |
| **Write zone (optimizer)** | The exact list of files an optimizer may change; the graders, the bench and the permission rules are outside it, and a write outside it is refused and logged |
| **Held-out tasks** | Tasks the optimizer never sees; an edit is kept only if training improves and held-out does not get worse, which catches an edit that copies the training answers |
| **Thinking budget** | A cap, set by the harness, on how many tokens a model may spend reasoning before it must answer; the thinking is cut at the cap and never counts as the answer |
| **Device authorization flow** | An OAuth flow for programs without a browser (RFC 8628): the program shows a short code, the user approves it on another device, and the program polls until it gets tokens |
| **Scope** | A named right a token carries, such as `refunds:write`; a service refuses a call whose token lacks the scope it needs (403) |
| **Step-up consent** | Asking the user for more scopes when the task reaches a call that needs them, instead of asking for everything up front |
| **Token refresh** | Trading a refresh token for a new access token before the old one expires; with rotation the old pair stops working at once |
| **`Retry-After`** | A response header (with 429 or 503) saying how many seconds to wait before trying again; a good client waits exactly that, and gives up if it is too long |
| **Cursor pagination** | Pages addressed by an opaque cursor the service returns with each page, instead of page numbers; stable while rows are added |
| **ETag** | A tag for a version of a resource; sending it back in `If-None-Match` gets `304 Not Modified` and no body when nothing changed |
| **HMAC signature** | A keyed hash of a message (here of `timestamp.body` with SHA-256) that proves it came from someone holding the shared secret and was not changed |
| **Replay protection** | Refusing a valid message delivered again later: a signed timestamp limits how old it may be, and an id dedupe catches repeats inside that window |
| **Hybrid workflow** | A process whose steps are typed as code, LLM, human or wait; the engine owns state, deadlines and waiting, and the model is used only where language is needed |
| **Saga** | A long process across several systems where each step has a compensating action; on failure the compensations of the finished steps run in reverse, since no transaction spans the systems |
| **Compensating action** | The action that undoes a step's effect in another system (release a reservation, refund a charge); it is a new action, must be safe to repeat, and may itself fail |
| **OCR** | Optical character recognition: reading the text in an image of a page, as a scanned PDF has no text layer to extract; a program such as Tesseract does it |
| **Near-duplicate** | A document that is almost the same as another (one word changed); found by comparing word shingles, so the copy is not indexed twice |
| **Shingle** | A window of a few consecutive words (here three); the share of shingles two texts have in common measures how alike they are |
| **Review queue** | A persisted queue of agent drafts that a person approves, edits, rejects or sends back; each item carries its sources, confidence, risk and the consequence of approval, and each decision records the reviewer and time |
| **Edit diff** | The changed lines between an agent's draft and the text a reviewer approved, stored with the decision; it shows where the agent falls short |
| **Stale version** | The version of an item a reviewer saw is older than the current one; the action is refused so nobody approves text they did not read |
| **Handoff package** | What an agent gives the person who takes over a case: a summary, the customer's and order's facts, what was tried, why it stopped and a suggested next step, so the customer is not asked again |
| **Escalation trigger** | A rule that makes an agent stop and hand a case to a person: an amount over its authority, a risk label, a request for a person, low confidence, a step failing twice or frustration over two turns; checked in code where it can be |
| **Property-based eval case** | A test case made from a piece of feedback: an input plus properties a good answer must have (phrases it must contain and must not contain, whole words, any case) instead of one exact answer; it is run on every prompt or model change |
| **Failure kind** | One of a fixed list of ways an answer went wrong (wrong fact, wrong tone, missed policy, wrong action, too long); a model proposes it and code accepts it only if it is exactly on the list |
| **Content hash** | A fingerprint (here SHA-256 of the normalized text) of a document or chunk: equal hashes mean equal content, so unchanged text is never embedded again and a renamed file is recognised by its hash |
| **Tombstone** | A record kept for a deleted item (here its hash, when it went and the new name if it was a rename) so the index remembers it existed; its chunks are gone |
| **Three-way match** | Checking an invoice against its purchase order (what was agreed) and its goods receipt (what arrived): same vendor, known lines, unit price within a tolerance of the order's and quantity within a tolerance of what was received |
| **Match tolerance** | How far above the order an invoice may go and still pass, in basis points, compared with integer arithmetic so exactly at the limit passes and one cent over fails |
| **Recomputed total** | The invoice total code calculates from the extracted lines, used for every decision and posting; the total the model read is only compared with it |
| **Authority limit** | A rule the code enforces at the moment of an action (here: a refund over 50.00, or for an at-risk customer, needs a reviewer), checked again at the call whatever the routing said; text and model replies cannot raise it |
| **Grounded extraction** | A record a model pulled from text, accepted only if its key values (order id, amount) can be found in that text and match the system of record |
| **Accessibility snapshot** | A compact text view of a page for an agent: one numbered line per element a person could see or use (role, name, value), cleaned and capped, with a note when it is cut; the agent acts by number and the numbers die when the page reloads |
| **Due-date resolution** | Turning a spoken due phrase ("next Friday", "end of month") into a date in code, from the meeting's own date, with one documented rule per phrase; a phrase it does not know stays a question |
| **Owner matching** | Looking up the name a speaker used among real users: an exact or unique match is used, two matches are ambiguous and become a question, no match is unknown; never a guess |
| **Self-healing script** | A recorded browser script that, when a step's element is not found, asks the agent to find the element that does the same job, checks the answer in code (it is on the page, has the step's role, is not a submit or delete control, and the step's effect is seen), and saves the repaired step so the next run needs no model call |
| **Tenant context** | The customer a request is for, set once at the start of the request and required by every store, cache and tool; code that runs without one fails instead of reading everyone's data |
| **Token bucket** | A limiter that holds up to a fixed number of tokens and refills at a steady rate; a request goes through only if it can take its tokens, so bursts are allowed up to the bucket size and the average rate is capped |
| **Canary** | A new version of the agent's configuration that serves a small share of sessions (for example 10%) while its metrics are compared with the stable version's; it is promoted to everyone if no guardrail is breached after a minimum number of sessions, and withdrawn if one is |
| **Sticky assignment** | Choosing a session's version from a stable hash of its id (SHA-256, bucket 0 to 99), so the same session always gets the same version and raising the canary percent never moves a session off the canary |
| **Two-proportion test** | A z-test that asks whether two rates (for example success in version A and in version B) differ by more than chance; it is only run once each group has a minimum number of sessions, and below that the answer is "not enough data yet" |
| **Drift** | A change in what an agent sees or how well it does over time: quality drift is a fall in judge pass rates against the previous days, topic drift is a change in the share of questions in each cluster (measured here by total variation distance); an alert needs a minimum count and a minimum effect size so that noise does not page anyone |
| **Kill switch** | A flag that disables one tool for every session at once, checked inside the tool at the moment it acts (not at the start of a session), so a run already in flight is stopped on its next call; turning it back on is a person's decision |
| **Blast radius** | Everyone and everything an incident touched: found by querying the traces for the incident window (start included, end excluded) and listing each affected ticket, amount and customer id |
| **Postmortem** | The written account of an incident after it is over: a timeline, the contributing factors and the follow-ups, blameless; a model may draft it from the recorded facts, and code checks that every timeline event is cited, but a person reviews it |
| **Server-sent events** | A one-way stream over a normal HTTP response: lines `event: name` and `data: ...` ending in a blank line. An agent service uses it to show a run's steps as they happen; the data is JSON so a newline in model text cannot start a new field |
| **Branch protection** | A rule on the code host, enforced where a push lands, that refuses direct pushes to a branch such as `main` (and force-pushes and deletes), so changes arrive through a reviewed pull request; the check lives on the host, not in the client |
| **Flaky test** | A test that fails on one run and passes on another with no code change; an agent re-runs CI once before changing code, and a test that passes on the re-run is reported as a flake, not "fixed" |
| **Pseudonymization** | Replacing a personal value with a stable placeholder (`<EMAIL_1>`) and keeping the mapping somewhere separate and access-checked, so stored text can still be read and compared ("the same email twice") without holding the value. It is reversible by whoever holds the mapping, so the result is still personal data under privacy law; it lowers the risk, it does not remove it |
| **Data inventory** | A maintained list of every place a system keeps data about people: for each store, what it holds, how to find one person's records and how long they may be kept. Access, deletion and retention requests are only as complete as the inventory, so a store that is not on it is a store nobody deletes from |
| **Legal hold** | A flag on a record that pauses its deletion, by a person's request and by the retention schedule alike, because the record may be needed for a legal matter. The reason is written to the audit, and the hold is lifted by someone with the authority to do it |
| **`num_ctx`** | The context length Ollama runs a model with, set by the server or the model's `num_ctx` parameter and often smaller than the model supports; a prompt longer than it is cut at the start without an error, so the system prompt can vanish. Measure it, and check the server's reported prompt token count |
| **Quantization** | Storing a model's weights with fewer bits (for example 4-bit `q4_K_M` instead of 8-bit `q8_0`), so it needs less memory and runs faster but can answer differently; Ollama names it in the model tag |
| **Model adapter** | Per-model-family settings kept in configuration rather than code: whether the family takes a system prompt, its stop sequences, extra format reminders and whether native tool calls are used; chosen by the model name with its tag removed |
| **Cohen's kappa** | Agreement between two raters beyond what chance gives: `(po - pe) / (1 - pe)`, where `po` is the share of items labelled alike and `pe` the share expected from each rater's own label mix. 1 is perfect, 0 is chance level; undefined when `pe` is 1 |
| **Confusion matrix** | A table of how often each true label was given each predicted label. In `eval` the rows are the human label and the columns the judge's score, so row 1, column 2 counts answers a person scored 1 and the judge scored 2 |
| **Adjudication** | A third person (or a discussion) settling an item the two annotators scored differently; the adjudicated label is what judges are compared with, and the annotators' own agreement is the ceiling |
| **Known-answer check** | An item with an agreed answer, mixed unmarked into a labeller's queue to check attention; a low score on the checks flags the labeller ([chapter 129](part24-evaluation-in-depth.md#129-annotation-workflow--evalannotationworkflow)). |
| **User simulator** | An LLM that plays a person with a goal, facts the agent must ask for, a style and a limit on patience, so a conversation can be tested again and again; it is only trusted while code checks that it stays in role, and a conversation that fails a check is invalid, not a failure of the agent |
| **Persona** | The description a user simulator plays: a goal, hidden facts (order id, email), a writing style, how many unhelpful agent turns it tolerates and optional behaviours such as changing its mind once or asking for a person |
| **Position bias** | A judge's tendency to favour the answer shown first (or last), whatever its quality; measured by the flip rate when the two answers swap places and reduced by counting a win only when both orders agree |
| **Length bias** | A judge's tendency to score a longer answer higher; measured by padding an answer with filler and taking the mean score shift, reduced by a rubric line against padding and by comparing within length bands |
| **Self-preference** | A judge's tendency to prefer answers written by itself or its own model family; measured as the gap between own and other wins, reduced by judging with a different family |
| **Reference anchoring** | A judge copying a reference answer's mistake: a correct answer scores lower next to a reference with one wrong fact; reduced by telling the judge the reference may be wrong and to check facts against the context |
| **Paired test** | A comparison of two versions run on the same cases that looks at each case's difference instead of two separate pass rates. Cases where both versions agree carry no information, so a paired test needs far fewer cases to find the same difference. McNemar's test and a sign-flip permutation test are paired tests for pass/fail. |
| **McNemar's test** | The paired test for two pass/fail runs on the same cases. It uses only the discordant pairs, `b` (only the baseline passed) and `c` (only the candidate): under no difference each is as likely as the other, so the exact p-value comes from a fair-coin binomial over `b + c` flips. With `b + c = 0` the p-value is 1. |
| **Bootstrap** | Estimating the uncertainty of a statistic by resampling the data with replacement many times and reading the spread of the statistic over the resamples. Resample the unit that is independent: cases, not the several runs of one case. A fixed seed makes it repeatable. |
| **Bradley-Terry model** | A model of pairwise comparisons: each item has a strength, and the chance that `a` beats `b` is `a / (a + b)`. All strengths are fitted to all games at once, so the order of the games does not matter. |
| **Elo rating** | A rating updated after every game by how surprising the result was. Simple and live, but the final numbers depend on the order of the games. |
| **Adaptive pairing** | Spending a fixed number of comparisons where they matter: more games for the pairs whose intervals still overlap, fewer for pairs that are already clearly apart. |
| **Statistical power** | The chance that a test finds a difference of a given size when it is really there, usually planned at 80%. It rises with the number of cases and falls with noise. An underpowered eval cannot answer its question, whatever its p-value says. |
| **Multiple comparisons** | The problem that testing many variants or metrics makes a chance "win" likely: ten identical variants each tested at 5% give about a 40% chance that at least one differs significantly, and about 22% that one looks better than the baseline. Correct the p-values or decide the one comparison before running. |
| **Holm-Bonferroni correction** | A step-down correction for multiple comparisons: sort the p-values, multiply the smallest by `m`, the next by `m - 1` and so on, keep the running maximum, cap at 1. It keeps the chance of any false rejection at the chosen level and is never weaker than plain Bonferroni. |
| **Krippendorff's alpha** | Agreement among any number of raters, with missing ratings allowed: `1 - observed disagreement / expected disagreement`, from a table of how often values were paired within a unit. 1 is perfect, 0 is chance; undefined when every rating is the same. Units with fewer than two ratings are ignored. |
| **User effort** | What a conversation costs the person: the questions the agent asked, the repeats (the same question after normalising the text) and the facts it asked for after the person had already given them; counted in code from the transcript |
| **Slice** | The results for one part of the data, such as one persona, reported with its own sample size, so a weak spot is not averaged away by the overall rate |
| **Coverage grid** | The product of the dimensions a test set must cover (here intent x difficulty x style x risk, 432 cells) with each case placed in its cell. Empty cells are combinations nobody tests; crowded cells (two or more cases) are where the set repeats itself |
| **Stratified sampling** | Drawing a sample so that each group (stratum) is present in at least a stated number, then filling the rest at random. It puts rare but risky cases (money over the limit, about 1.6% of the pool) into a 120-case set that simple random sampling would nearly miss |
| **Regression set** | The stable test set run on every change, so a drop means something changed; cases are added or removed only through a versioned change with a reason |
| **Challenge set** | Hard and new cases the agent is expected to fail at first; it shows where to improve and is not a pass gate until the agent catches up |
| **Frozen set** | A held-out test set never used for prompt tuning, examples or optimizer input, only for final checks; its content hash and canary strings (chapter 125) let you prove it stayed unseen |
| **Contamination** | A test case that has leaked into the system under test (a few-shot example, a skill line, a memory, a corpus document, a recording, an optimizer's prompt), so the agent can look the answer up and a higher score no longer means a better agent |
| **Canary string** | A unique marker (`CANARY-` and 16 hex characters derived from a seed and the case id) stamped on every frozen test case; finding it anywhere outside the test set proves the case leaked, with no false positives |
| **Unstable case** | A test case whose pass rate over repeated runs of the same agent is between 30% and 70% (both ends included, so 3 of 10 and 7 of 10 count): one run of it says little, and a gain on it may be luck. Found by running each case several times, as `eval.NondeterminismLab` does |
| **Eval tier** | How much of an eval suite one build runs: smoke (a few recorded cases, no model) on every commit, regression when prompts, tools or config change, full before a release |
| **Baseline** | The committed results a new run is compared with. It changes only in a commit that says so, never automatically |
| **Tolerance** | How far a pass rate may fall before it counts as a regression, set from the measured noise between runs rather than picked |
| **Metrics tree** | The list, written before measuring, of what an eval program measures, grouped by concern (task success, safety, user effort, quality, cost), with the method behind each metric |
| **Release report** | The written result of an eval program: a ship or hold decision with its reasons, each metric with sample size and interval, the slices that got worse, the judges' limits, unstable cases and what to monitor |
| **Synthetic case** | A test case written by a model, not taken from real use. It is checked before it joins a set (answerable from the documents, not a duplicate, a second model's answer has the required properties), keeps its origin and generator version, and is reported apart from real cases |
