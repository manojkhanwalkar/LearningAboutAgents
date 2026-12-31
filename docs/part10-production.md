# Part 10 — Running agents in production: quality, cost and speed

[Guide home](README.md) · Previous: [Part 9, LangGraph4j features](part9-langgraph.md) · Next:
[Part 11, beyond text](part11-multimodal.md)

A sample that works on its default question is a long way from an agent you can run for real. Running one means
answering three questions continuously: **is it right?** (quality), **what does it cost?** (tokens and calls), and
**is it fast and available?** (latency and failures). This part gives one tool for each, plus two for making
changes safely.

```mermaid
flowchart LR
    subgraph quality["Is it right?"]
        E29["29. evaluate the answers"] --> E36["36. evaluate the path"]
    end
    subgraph cost["What does it cost?"]
        O31["31. observe every call,<br/>enforce a token budget"] --> C32["32. cache near-duplicate<br/>questions"]
    end
    subgraph speed["Is it fast and up?"]
        M30["30. small model first,<br/>retries, fallback"]
    end
    subgraph change["Changing it safely"]
        R42["42. record real replies,<br/>replay in tests"]
    end
    quality --> cost --> speed --> change
```

**Measure quality first.** Every other change in this part (a cheaper model, a cache, a retry policy) needs a way to
tell whether it made the agent worse. That is why evaluation comes first in the reading order, even though it is
the least exciting.

**Read in this order: 29 → 36 → 31 → 30 → 32 → 42.** Chapter 43 (durable resume, [Part 9](part9-langgraph.md))
belongs here too: it is how a long run survives a crash.

---

## 29. Evaluating agents — `ops.EvalHarness`

**The idea.** "Did that prompt change make it better?" can't be answered by trying two questions by hand. An
*evaluation harness* runs a fixed **golden dataset** (questions with known answers) through each candidate agent or
model, and scores every answer the same way. Then you compare numbers, always on the same dataset.

**How the sample does it.**
- `GOLDEN` has five cases. Each has a question, a reference answer and the facts the answer must contain.
- Every answer is scored twice:
  - The **code check** (`codeCheck`) asks whether the answer contains every required fact as whole words, ignoring case
    ("12" doesn't match "120" or "12.5"; the check for phrases an answer must *not* contain, `mentionsForbidden`, does
    flag "12.5", because there a miss would be a pass). It is repeatable, but blind to wording: "Twelve" fails where "12" was expected.
  - The **LLM judge** compares the answer with the reference and must start its reply with PASS or FAIL. Anything else
    is recorded as unreadable, not guessed. The answer being graded is fenced as data, so an answer can't tell the
    judge to pass it.
- A result where the two scores **disagree** is flagged "← read this one". Those are the cases where the code check is
  too strict, or the judge too lenient. Reading them is how you calibrate both.
- `main` scores a strong and a weak placeholder candidate on the same dataset.

**The flow, step by step.**
1. The harness runs each of the five `GOLDEN` cases ("What is the capital of Australia?", "What is 15% of 80?", ...)
   through a candidate.
2. For each answer, the **code check** looks for every required fact as whole words, ignoring case: "Canberra" for
   the first, "12" for the second.
3. The **LLM judge** gets the question, the reference answer and the candidate's answer (fenced), and must start its
   reply with PASS or FAIL.
4. If the two scores disagree, the row is flagged "← read this one". An answer of "Twelve" fails the code check but
   passes the judge, for example.
5. The totals for each candidate are printed side by side: strong and weak, on the same dataset, scored the same
   way.

**Going deeper.**
- *Evaluation is statistics.* An agent is a random process, so a score is an estimate with error bars. With *n*
  cases and a pass rate *p*, the standard error is about √(p(1 − p)/n). At 80% on 100 cases that is ±4 points, so
  roughly ±8 points at 95% confidence. Five cases can show a dramatic failure but can't tell 80% from 90%. Run each
  case several times, too, because one run of a stochastic system is one sample.
- *Grade the path, not just the answer.* An agent can reach the right answer by luck, or by calling a tool it
  shouldn't have. For agents, check the trajectory as well: which tools were called, how many steps it took, what
  it cost.
- *Goodhart's law.* Once a score becomes the target, it stops measuring what you wanted. Tuning prompts against a
  small golden set over-fits to it, so keep a held-out set you rarely look at.
- *Grow the set from failures.* Each production bug becomes a new case. Over time the golden set captures what
  actually goes wrong, which no one could have written up front.

**What to look for.** Candidate A: 5/5 on both. Candidate B: the code check gives 2/5 and the judge 3/5. The one
disagreement is "Twelve", which is right but phrased differently.

**Try this.**
- Add cases from real user questions, especially ones your agent got wrong.
- With `LLM_BACKEND=ollama`, run it once per model (`OLLAMA_MODEL=gemma3`, then another) and compare the scores.

**In production.**
- Run evaluations in CI on every prompt or model change, and fail the build on a drop.
- Check the judge against human labels before you trust it.
- Keep the golden set out of your prompts and examples, or you are testing on the answers.

---

## 36. Trajectory evaluation — `ops.TrajectoryEval`

**The idea.** Two agents can give the same right answer while one takes a wasteful or unsafe path: it repeats calls,
uses a tool it shouldn't, or gets lucky after a detour. An eval that scores only the final answer (chapter 29) can't
see that. *Trajectory evaluation* scores the sequence of tool calls too.

**How the sample does it.**
- The agent under test is chapter 4's `ReActAgentGraph`, unchanged. Each tool from `ReActTools.defaults()` is wrapped
  in a recorder that appends a `Call(tool, input)` before running the real tool, so the trajectory is captured
  without touching the graph.
- The golden set has 4 cases. Each `Case` has a question, the expected calls, the tools it forbids, and a string the
  answer must contain. For example, "How many times taller is the Burj Khalifa than the Eiffel Tower?" expects
  `lookup(burj khalifa)`, `lookup(eiffel tower)`, `calculate(828 / 330)`.
- Every metric is computed in code:
  - **exact**: the same calls in the same order;
  - **in-order**: the expected calls appear in order, with extra calls allowed;
  - **any-order**: the same set of calls;
  - **redundant**: calls that repeat an earlier call with the same input;
  - **forbidden**: calls to a tool the case forbids;
  - **answer**: the code check from chapter 29 (`EvalHarness.codeCheck`: whole words, ignoring case).
- Calls and forbidden tool names are compared after normalizing case and spaces, so `lookup[ Eiffel Tower ]`
  matches `lookup(eiffel tower)`.
- Only calls that reach a real tool are recorded: an action naming a tool that doesn't exist gets an "Invalid
  action" observation from the graph but is not part of the trajectory.
- Two candidates run. "Careful" makes exactly the expected calls. "Sloppy" reaches the same answers, but looks up the
  Burj Khalifa twice and uses the calculator on the Everest question, which forbids it.
- A trajectory passes when the expected calls appear in order with no redundant or forbidden calls, in a run that did
  not fail: a run that threw shows `error` and counts in no total, whatever calls it made first. The last line
  names the cases where the answer passed but the trajectory failed.

**The flow, step by step.**
1. Each `ReActTools` tool is wrapped in a recorder that appends `Call(tool, input)` and then runs the real tool. The
   ReAct graph from chapter 4 runs unchanged.
2. For "How many times taller is the Burj Khalifa than the Eiffel Tower?", the careful candidate makes exactly the
   three expected calls. The sloppy one looks up the Burj Khalifa twice.
3. Each trajectory is scored in code: exact match, in-order match, any-order match, redundant calls and forbidden
   calls. Calls are compared after normalizing case and spaces.
4. The answer is scored too, with chapter 29's code check.
5. The last line lists the cases where the answer passed but the trajectory failed: `ratio, everest` for the
   sloppy candidate. Those are exactly the problems an answer-only eval misses.

**Going deeper.**
- *Pick the metric to fit the task.* Exact match is too strict when several orders are valid (look up the Eiffel
  Tower first or the Burj Khalifa first). In-order match tolerates extra calls but not reordering; any-order match
  tolerates both. The sample uses in-order plus the redundant and forbidden counts as its pass rule.
- *Forbidden tools are a safety check, not a style check.* "Never call `send_email` while summarizing" or "never
  call `delete` on a read-only question" are trajectory rules. Answer-only evals miss them entirely.
- *Redundant calls are cost.* Each repeat is another model turn and another tool call. On a real workload,
  redundancy is often the largest gap between two agents with equal accuracy.
- *Judging trajectories with an LLM.* When there is no single expected path, an LLM judge can rate a trajectory
  against a rubric ("did it verify before acting?"). Keep the code metrics as well: they are cheap, exact and
  never drift.

**What to look for.**
- Careful: every column `yes`, `0`, `0` and `pass`, and the line "Every passing answer also took a clean path."
- Sloppy: answers `4/4`, but `redundant 1` on ratio, `forbidden 1` on everest, and
  "Answer passed but trajectory failed: ratio, everest". That line is the lesson.

**Try this.**
- Add a case where two orders are both valid and see which metrics still pass.
- Make the pass rule `exact` instead of in-order and see how many good runs fail.
- Run with `LLM_BACKEND=ollama`: both candidates are then the same model, and differences between the tables are
  run-to-run variation.

**In production.**
- Record real trajectories and sample them for review. Chapter 31 records sizes, not content, so trajectory logging
  needs its own privacy decision: tool inputs often contain user data.
- Add trajectory checks to the same CI gate as answer checks, so a prompt change that adds wasteful calls is caught.
- Track redundant calls per task over time; a rise usually means a prompt or tool description got worse.

---

## 31. Observability and token budgets — `ops.ObservedLlm`

**The idea.** You can't fix what you can't see. Every model call should be measured: how long it took, how big the
prompt and reply were, and roughly how many tokens it used. A loop cap bounds the *number* of calls, but prompts grow
every turn, so a **token budget** also bounds their *cost*.

**How the sample does it.**
- `ObservedLlm` is a **decorator**. It wraps any `Function<String, String>`, so existing samples are observed without
  changing them.
- It records each call's latency, prompt and reply size, and estimated tokens (characters ÷ 4, a rule of thumb), and
  logs the same at debug level.
- It never records or logs the prompt or reply text, because prompts often hold user data.
- Before a call, it reserves the prompt's tokens **plus the largest reply allowed** (`maxReplyTokens`). If that doesn't
  fit, it throws `BudgetExceededException` **without calling the model**. Afterwards the reservation is settled to the
  reply's real size.
- Reserving up front means concurrent calls can't all slip past the check together. Counting the reply in the
  reservation means a long reply can't blow the budget.
- That only holds if the model really stops at that size, so give it the same output limit (Ollama `numPredict`). A
  reply that still runs over is charged in full and flagged "REPLY OVER LIMIT".
- The history is capped (`MAX_RECORDS`).
- `ObservabilityDemo` wraps the router (chapter 6) to print a call table. It then wraps a runaway supervisor whose
  writer produces long drafts and never finishes, under a 1,500-token budget with replies of at most 300 tokens.

**The flow, step by step.**
1. `ObservabilityDemo` wraps the router (chapter 6) in `ObservedLlm`. For each call, the decorator reserves the
   prompt's estimated tokens plus the largest allowed reply, calls the model, then settles the reservation to the
   real size.
2. It records latency, sizes and estimated tokens (never the text) and prints a table of four calls.
3. It then wraps a runaway supervisor, whose writer never finishes, in a 1,500-token budget with replies of at most
   300 tokens.
4. Each turn the prompt grows. When a reservation would no longer fit, `ObservedLlm` throws
   `BudgetExceededException` **before** calling the model.
5. The run stops with "Outcome: stopped by the budget", at about 1,200 tokens, before the supervisor's own turn limit
   was reached.

**Going deeper.**
- *Traces, not just logs.* An agent run is a tree of calls: a request, its graph nodes, each model call and tool
  call inside them. Recording each as a *span* with a parent lets you see where time and tokens went in one run.
  OpenTelemetry now has semantic conventions for GenAI spans, so standard tools can display them.
- *Reservation is a credit-card hold.* Like a hotel authorising your card for the maximum before settling the real
  bill, the budget holds the worst case before the call and settles afterwards. That is what keeps concurrent calls
  from overspending together.
- *Metadata, not content.* Sizes, timings, model names and token counts are enough to find almost every cost and
  latency problem. Prompt text isn't needed for that, and it is often personal data.
- *Cost spikes are usually loops.* Remember chapter 4's quadratic growth. A run that hits its step limit costs far
  more than a typical one, so watch the high percentiles of tokens per request, not just the average.

**What to look for.** The router's table of four calls. The supervisor table grows to about 1,200 tokens, then
"Outcome: stopped by the budget", before the supervisor's own turn limit is reached. LangGraph4j also logs the
exception as an ERROR, which is expected.

**Try this.**
- Wrap the RAG agent and see where its tokens go: retrieval context dominates.
- Use exact counts: with a LangChain4j `ChatModel`, read `ChatResponse.tokenUsage()`, or add a `ChatModelListener`
  to the model builder.

**In production.**
- Send these numbers to your metrics system (latency percentiles, tokens per request, error rate).
- Set budgets per request and per user.
- Alert on cost spikes; they are usually loops.

---

## 30. Model cascade and resilience — `ops.ModelCascade`

**The idea.** Two techniques that make local models practical:
- **Cascade.** Ask a small, fast model first and let it rate its own confidence. Escalate to a big model only when it
  is unsure. Most questions are easy, so most never pay for the big model.
- **Resilience.** Models time out, get overloaded and crash. Every call needs a deadline. Failures that may succeed
  next time get retried, with backoff and jitter. Failures that won't (a bad request) don't. If the big model stays
  down, a fallback model answers.

**How the sample does it.**
- The small model must reply `ANSWER: ...` plus `CONFIDENCE: 0-100`. Below `MIN_CONFIDENCE` (70), or if the reply is
  unreadable (a confidence above 100 or a fraction is), the cascade escalates. A blank reply from a model counts as a
  failure, so the next one is asked.
- `callWithRetry` runs each call on its own virtual thread with a deadline (`CALL_TIMEOUT`, 60 s). At the deadline it
  interrupts the call and **stops waiting**. A call that ignores the interrupt keeps running in the background, but the
  caller is never held. Note the trap this avoids: closing an executor in try-with-resources waits for a cancelled task
  to finish, which quietly defeats the deadline.
- `isRetryable` accepts timeouts, LangChain4j's `RetriableException` family (server errors, rate limits) and the
  sample's `TransientModelException`. Everything else is final.
- Retries wait with **full jitter**: a random time between 0 and min(2 s, 200 ms × 2^(attempt−1)), for at most
  `MAX_ATTEMPTS` (3) attempts. The randomness keeps many clients from retrying at the same moment and overloading the
  server again.
- **One retry layer.** With Ollama, the models are built with `OllamaConfig.chatModel(name, 0)`, which turns off the
  client's own retries. Otherwise every failure would be retried 3 × 3 times.
- Separate models per tier come from `CASCADE_SMALL_MODEL`, `CASCADE_LARGE_MODEL` and `CASCADE_FALLBACK_MODEL`.

**The flow, step by step.**
Three questions, three paths:

1. "What is the capital of France?" The **small** model answers "Paris." with `CONFIDENCE: 98`. That is above 70, so
   the answer is used. One call.
2. "In one sentence, what does the Riemann hypothesis say?" The small model is unsure (`CONFIDENCE: 30`), so the
   cascade escalates to the **large** model. Its first call fails with a simulated 503, which is retryable, so it
   waits a random backoff and tries again. The second attempt answers.
3. "What is Lobachevsky known for?" The small model is unsure; the large model fails on every attempt. After
   `MAX_ATTEMPTS` (3) the cascade goes to the **fallback** model, which answers.

Every call runs with a 60-second deadline, and only recoverable errors are retried. `main` prints which tier
answered each question, and how many attempts it took.

**Going deeper.**
- *The cascade's arithmetic.* Expected cost is `small + P(escalate) × large`. With a large model 10 times the price
  and 20% of questions escalating, that is 1 + 2 = 3 units instead of 10. At 90% escalation it is 1 + 9 = 10: no
  saving, plus the small model's latency on every question. The escalation rate decides whether a cascade pays.
- *Self-rated confidence is a weak signal.* Models are poorly calibrated about their own correctness and often
  report high confidence on wrong answers. Stronger escalation signals are agreement between samples (14), a
  checker in code (19, 20) or a separate judge (16), or the token probabilities, where the server exposes them.
- *Retry layers multiply.* Two layers of 3 attempts make up to 9 calls per failure, and three layers make 27. Retries
  without jitter all fire at once and knock an overloaded server down again (*retry storm*). One layer, full jitter
  and a total deadline keep retries from making an outage worse.
- *The next pattern: circuit breakers.* When a model keeps failing, stop calling it for a while and go straight to
  the fallback. That gives it room to recover and saves every caller a timeout.

**What to look for.**
- Paris is answered by the small model.
- The Riemann question escalates: the large model fails once with "503", retries after a random wait, and answers.
- The Lobachevsky question exhausts the large model's attempts and is answered by the fallback.

**Try this.**
- Lower `MIN_CONFIDENCE` to 20 and see how much the big model is spared, and what that costs in quality. Use the
  evaluation harness from chapter 29 to measure it.
- Make the small model's confidence unreliable (always 99). Self-rated confidence is a weak signal; consider a
  verifier step instead.

**In production.**
- Retry only operations that are safe to repeat. A model call is, but a tool that sends an email is not.
- Cap the total time across retries.
- Watch your escalation rate. If most questions escalate, the small model is the wrong one.

---

## 32. Semantic caching — `ops.SemanticCache`

**The idea.** Many questions are repeats in different words. A *semantic cache* embeds each question and, when a new
one is close enough to an earlier one, returns the stored answer instead of calling the model. It saves cost and
latency, and it's only safe if "close enough" is set carefully.

**How the sample does it.**
- `lookup` embeds the question and finds the most similar unexpired entry. If its cosine similarity is at least the
  threshold, that answer is a hit. Otherwise the model is called (outside the lock, so a slow call doesn't block other
  lookups) and the answer is stored.
- The cache is bounded twice: at most `MAX_ENTRIES` (100), least recently used evicted first, and a time-to-live, so
  stale answers expire.
- `main` runs the same three questions at two thresholds.

**The flow, step by step.**
Three questions, run twice: at a threshold of 0.90, then at 0.40.

1. "What is the capital of France?" The cache is empty, so the model is called and the answer is stored with the
   question's embedding.
2. "what's the capital of France" is embedded. Its cosine similarity with the stored question is above 0.90: a
   **hit**, answered without a model call.
3. "What is the capital of Spain?" At 0.90 its similarity to the France question is too low, so the model is
   called and the right answer comes back.
4. At 0.40, the Spain question is "close enough" to the France one, so it is a **false hit**: it gets "Paris".

The same mechanism saves a call in step 2 and gives a wrong answer in step 4. Only the threshold differs.

**Going deeper.**
- *A semantic cache is approximate.* An exact-match cache never returns a wrong answer; it only misses. A semantic
  cache trades some correctness for a higher hit rate, and the threshold sets that trade.
- *The most dangerous near-misses differ in one detail.* "Capital of France" and "capital of Spain" are nearly
  identical in meaning-space because they differ in a single entity, and that entity is the whole question.
  Embeddings capture topic well and specifics poorly.
- *Layer the caches.* Check an exact (normalised-text) cache first, then the semantic one. Exact hits are free and
  always safe.
- *Don't confuse it with prompt caching.* Model providers' *prompt caching* reuses computation on an identical prompt
  prefix. It saves time and money and never changes the answer. A semantic cache skips the model entirely, which is
  why it can be wrong.

**What to look for.**
- At threshold 0.90, the reworded France question is a hit and the Spain question is a model call.
- At 0.40, Spain is a **false hit** and gets Paris. That's worse than no cache at all, and it is the risk every
  semantic cache carries.

**Try this.**
- With a real embedding model, find the threshold where reworded questions still hit and different ones don't. It
  will differ from the placeholder's.
- Cache only answers that don't depend on details a near-duplicate can change: names, numbers, dates, user identity.

**In production.**
- Scope cache entries per user or tenant, so one user's answer is never served to another.
- Invalidate them when the underlying data changes.
- Log hits with their similarity, so false hits can be found.

---

## 42. Record and replay — `ops.RecordReplayLlm`

**The idea.** Every test in this repository runs against a hand-written `ScriptedLlm`. That keeps tests fast and
offline, but the canned replies are what *you* think a model says, not what it does say. *Record and replay* closes
the gap: run once against a real model and save its replies in a *cassette* file, then replay that file in tests.
The tests stay fast and offline, yet they exercise real model output. And when a prompt changes, its recording is
missing, so the test fails loudly instead of passing on stale replies.

**How the sample does it.**
- `RecordReplayLlm` is a decorator, like chapter 31's `ObservedLlm`: it wraps any `Function<String, String>` and
  has three modes:
  - **RECORD** calls the real model and saves every reply;
  - **REPLAY** never calls the model, and throws `MissingRecordingException` when a prompt has no reply left;
  - **AUTO** replays what is recorded and records what is missing.
- Each entry is keyed by the SHA-256 of the prompt, after turning CRLF and CR line endings into LF. Each key keeps a *list* of
  replies, replayed in order, so a prompt asked five times (chapter 14's self-consistency votes) replays five
  different answers. Asking once more than recorded also throws.
- The cassette is JSON: a version, the model name, and entries holding the key, a 200-character prompt preview and
  the replies. It is written to a temporary file and then moved into place after every recorded reply, so a crash
  can't leave a half-written file. RECORD starts a new cassette, though, so a re-recording that fails partway leaves
  the replies recorded so far: restore the old cassette from version control, or record again. REPLAY refuses a
  missing or malformed cassette up front. The wrapper is thread-safe, and it calls the model outside its lock; give
  each cassette file to one wrapper only, because two wrappers on one file overwrite each other.
- The exception names the key and the prompt preview and says to re-record. That is how a prompt change is caught.
- `main` runs chapter 6's `RouterGraph` twice. The first run is RECORD, through `LlmProvider.resolve`, so with
  `LLM_BACKEND=ollama` it records real replies into `target/cassettes/router.json`. The second run is REPLAY, with
  a delegate that throws if it is ever called. It prints both runs and their delegate call counts: 6, then 0.
  Pass a question as the argument to route it instead of the three default queries.

**The flow, step by step.**
1. **Record**: `RouterGraph` runs its three default messages through `RecordReplayLlm` in RECORD mode. Each prompt
   goes to the real model (the placeholder by default; Ollama with `LLM_BACKEND=ollama`), and the reply is saved
   under the SHA-256 of the prompt in `target/cassettes/router.json`. Six calls.
2. **Replay**: the same three messages run again, through a wrapper in REPLAY mode whose delegate throws if it is
   ever called. Each prompt's key is found in the cassette, and the recorded reply is returned. Zero calls.
3. `main` prints both runs and "Replay matches the recording."

Change one word in a router prompt and replay the old cassette, for example from a test that builds the wrapper
in REPLAY mode (`main` records afresh first, so it won't show this): that prompt's key is missing, and the wrapper
throws an exception naming the key and the prompt.

**Going deeper.**
- *What it catches, and what it doesn't.* Replay catches changes on *your* side: a reworded prompt, a new step, a
  changed order of calls. It can't catch *model drift*, because a replayed test never asks the model again. Pair it
  with chapter 29's evaluations, which do ask the model, on a schedule.
- *Exact keys are strict on purpose.* Any change to a prompt, even a space, is a new key. That is noisy, but it is
  honest: the model might well answer the new prompt differently. Fuzzy matching would hide exactly the changes you
  want to see.
- *Cassettes are fixtures.* Review them like code. A recorded reply can be wrong, and the test will then lock in that
  wrong behaviour. Read a new cassette before you trust it.
- *Privacy.* A cassette holds prompts and replies. Never record real user data, and treat a cassette like any other
  file that might contain it.

**What to look for.**
- `RECORD (delegate calls: 6)` then `REPLAY (delegate calls: 0)`, and "Replay matches the recording."
- Open `target/cassettes/router.json`: six entries, each with a key, a preview and one reply.

**Try this.**
- Copy `target/cassettes/router.json` into `src/test/resources`, and write a test that replays it through a REPLAY
  `RecordReplayLlm` and `RouterGraph`. Then change one word in `RouterGraph`'s classify prompt and run the test.
  Read the exception.
- Record with `LLM_BACKEND=ollama` and copy that cassette instead: the test now runs without Ollama, against real
  replies.
- Use AUTO in a test and add a new query: only the new prompts call the model.

**In production.**
- Re-record cassettes on a schedule, and diff them: a changed reply is a signal of model drift worth reading.
- Keep cassettes small and focused, one per scenario, so a re-record touches one file.
- Scrub or synthesize any personal data before recording, and review cassettes in pull requests.

---

## Check yourself

- How would you know that a prompt change made your agent better and not just different?
- How would you catch an agent that answers right by the wrong path?
- Which of these tools would you add first to an agent that is already in front of users, and why?

**Next:** [Part 11, beyond text](part11-multimodal.md): images as input, measured against known truth.
