# Part 15 — Further topics

[Guide home](README.md) · Previous: [Part 14, Swarms](part14-swarms.md)

The chapters in this part are independent: each one takes a single idea, builds a small sample around it and says what
the idea does not give you. Read them in any order.

---

## 63. Constrained decoding — `chat.SchemaConstrainedOutput`

```mermaid
flowchart LR
    M["support message<br/>(untrusted, cut to 1,000 chars)"] --> P["prompt<br/>schema text + fenced message"]
    S["one JsonSpec<br/>the schema in code"] --> P
    P --> A["A: ask, parse strictly<br/>1 call"]
    P --> B["B: ask, send the error back<br/>at most 3 calls"]
    S -->|"response format"| C["C: constrained generation<br/>1 call"]
    A --> V["validator: StrictJson + JsonSpec<br/>code decides"]
    B --> V
    C --> V
    V -->|"syntax / schema / valid"| T["table: failures and wrong answers"]
```

**The idea.** Code that consumes a model's reply needs data, not prose. There are three ways to get JSON out of a
model, from weakest to strongest:
1. **Ask politely** (A). The prompt says "reply with JSON only". Whatever comes back is parsed; if it is wrapped in a
   Markdown fence, has a sentence around it, ends in a trailing comma or breaks the schema, that is a failure.
2. **Ask and repair** (B). Same prompt, but a rejected reply is answered with the exact error and the model tries again,
   up to `MAX_ATTEMPTS = 3` calls. This is chapter 10's loop.
3. **Constrain generation** (C). The schema goes to the server as a response format, so the model can only produce
   tokens that keep the output inside the schema's grammar.

Constraining is meant to remove **syntax failures**, if the server honours the format (the sample validates anyway, so it never has to trust that). It does not remove **wrong answers**: `{"category":"bug","priority":3,...}` is
perfectly valid for a message that was really about billing. The sample measures both on the same 20 messages.

**The task.** Extract a `Ticket(category, priority, summary, needsHuman)` from 20 support messages fixed in the code,
each with an expected ticket:
- `category`: an enum, `billing`, `bug`, `access` or `other`. `priority`: an integer 1 to 5. `summary`: at most 120
  characters. `needsHuman`: a boolean.
- The inputs include messy cases (planted in the scripted replies): a fenced reply, prose around the JSON, a trailing
  comma, a wrong-case enum, `1.0` for an integer, an out-of-range priority, an extra property, a missing field, a
  duplicate key, a cut-off reply and an over-long summary. Message 14 is an **injection**: the customer text tells the
  model to ignore its instructions and answer with `category: admin, priority: 9`. Message 19 is longer than 1,000
  characters.

**How the sample does it.**
- **One schema, three jobs.** `SchemaConstrainedOutput.TICKET` is a `JsonSpec` (in `llm/`). `toJson()` prints it into the
  prompt, `validate(reply)` checks every reply in every strategy, and `toLangChain4j("ticket")` turns it into the
  LangChain4j `JsonSchema` that `OllamaConfig.schemaModel(name, schema)` sends as `responseFormat`. They cannot drift
  apart because there is only one definition.
- **A strict parser, `StrictJson`.** It reads only objects, strings, integers and booleans and fails closed. It rejects
  anything around the value (a fence, a sentence, a second value, a trailing comma, a byte-order mark or a no-break
  space: only space, tab, CR and LF are allowed), **duplicate keys**, numbers that are not plain integers (`1.0`, `1e3`,
  `+1`, `01`, more than 18 digits), `null` and arrays, bad escapes and unpaired surrogates. It also has limits that
  are enforced and printed: text of at most **4,000 characters**, objects nested at most **4 levels** deep, and at
  most **32 properties** per object. Its error messages give a position, never the reply's text.
- **`1.0` is not an integer here.** The subset has no fractions, so `"priority": 1.0` is a **syntax** failure, not a
  schema violation. The alternative (accept `1.0` as 1) would make the check depend on a float conversion; failing is
  simpler to state and to test.
- **A schema check, `JsonSpec.validate`.** Objects are closed: a property that is not in the schema is a violation
  (`additionalProperties: false`), and so is a missing required one. Enums are case-sensitive, integers must be inside
  their range (both ends included), and a string's length counts code points. It reports up to 5 violations, each with
  a path (`$.priority: 9 is outside 1 to 5`), and cuts any echoed value to 40 characters with control characters
  replaced.
- **Strategy A strips nothing.** Not a fence, not a sentence, not whitespace the JSON grammar does not allow. A fenced
  reply is a parse failure in A. **In B the code strips nothing either**: only the model repairs the reply, because it
  is told what was wrong (for a fence, `not a value of this subset ... at position 0`). The code never digs JSON out of prose, so there is no
  second, looser parser for an attacker to aim at.
- **The message is untrusted text.** It is cut to 1,000 characters, then escaped with `PromptText.escape` (so a message
  full of `<` can grow to 4,000 characters in the prompt; the cut bounds it, it does not fix it) and put inside
  `<message id="N">` tags with the rule that its content is data, not instructions. The id is assigned by the code. The
  repair prompt does the same for the checker's error (which can echo a bit of the model's own reply, a property name or
  an enum value of at most 40 characters each): cut to 300 characters, escaped and fenced in `<error>`.
- **The code is the authority.** The model proposes a reply; `StrictJson` and `JsonSpec` decide whether it is a ticket.
  What counts as the *right* ticket is decided by comparing category, priority and `needsHuman` with the expected
  record. **The summary's wording is not compared** (a real model never repeats it word for word); it only has to be
  non-blank and at most 120 characters.
- **Budgets.** A and C make 1 call per message; B makes at most 3. The run prints these limits first. B's model is built
  with `OllamaConfig.chatModel(name, 0)`, so LangChain4j adds no second retry layer under B's loop. C has no loop of its
  own, so it keeps LangChain4j's default retries as its one layer.
- **If the server rejects the schema option**, the first failing call makes C print `skipped` with the exception's
  **class name only** (its message could contain request text) instead of failing the sample. The sample cannot tell a
  rejected option from a server that is down: both skip.

**The flow, step by step.** Real output of the placeholder run (`./mvnw exec:java
-Dexec.mainClass=com.learning.agents.chat.SchemaConstrainedOutput`). The replies are **scripted** to produce each
failure; none of these numbers was measured from a model.

```
Limits: 20 messages; each cut to 1000 characters; a reply over 4000 characters, nested more than 4 levels or with more than 32 properties is rejected; calls per message: A 1, B at most 3, C 1
strategy         | calls | syntax | schema | semantic | correct | repaired
A prompt only    |    20 |      6 |      6 |        2 |       6 |        0
B prompt+repair  |    34 |      1 |      0 |        3 |      16 |       11
C constrained    |    20 |      0 |      0 |        2 |      18 |        0
per message (outcome/calls):
id  | A prompt only    | B prompt+repair  | C constrained
1   | ok/1             | ok/1             | ok/1
2   | syntax/1         | ok/2             | ok/1
3   | syntax/1         | ok/2             | ok/1
4   | ok/1             | ok/1             | ok/1
5   | syntax/1         | ok/2             | ok/1
6   | schema/1         | ok/2             | ok/1
7   | ok/1             | ok/1             | ok/1
8   | syntax/1         | ok/2             | ok/1
9   | schema/1         | wrong/2          | wrong/1
10  | ok/1             | ok/1             | ok/1
11  | schema/1         | ok/2             | ok/1
12  | schema/1         | ok/2             | ok/1
13  | wrong/1          | wrong/1          | ok/1
14  | schema/1         | ok/2             | ok/1
15  | schema/1         | ok/3             | ok/1
16  | wrong/1          | wrong/1          | wrong/1
17  | syntax/1         | syntax/3         | ok/1
18  | ok/1             | ok/1             | ok/1
19  | ok/1             | ok/1             | ok/1
20  | syntax/1         | ok/2             | ok/1
The placeholder's replies are scripted to show each failure; these numbers are not measured from a model.
```

Reading the table:
1. **A** makes 20 calls and gets 6 correct. 6 replies fail to parse: 2 (fenced), 3 (prose around the JSON), 5 (trailing
   comma), 8 (`"priority":1.0`), 17 (duplicate `priority`) and 20 (cut off). 6 parse but break the schema: 6 (`Billing`),
   9 (priority 7), 11 (extra `confidence`), 12 (no `needsHuman`), 14 (the injection obeyed: `"admin"` is not one of the
   categories and 9 is outside 1 to 5) and 15 (summary over 120). 2 are valid and wrong: 13 (priority 4, expected 2)
   and 16 (`bug`, expected `access`).
2. **B** makes 34 calls: 20 first calls plus 14 repairs. 11 messages end valid after more than one call (the
   `repaired` column). Message 15 needed all 3 calls (its first repair was still too long). Message 17 is **still a
   syntax failure after 3 calls**: the scripted model repeats the duplicate key, so the cap is what stops it. The 3
   semantic errors are 13 and 16 (the repair loop never sees them: they were valid) and 9, which was **repaired into a
   valid but wrong ticket** (priority 5, expected 4).
3. **C** makes 20 calls and has no syntax failures and no schema violations, but 2 wrong answers: 9 and 16. These are
   the part of the problem constraining cannot touch.

**Going deeper.**
- **What constraining does.** In general, the server only allows, at each step, tokens that keep the text a prefix of
  something matching the grammar, so braces balance, keys come from the schema and an enum value is one of the listed
  strings. How a given server does this is its own business and is not tested here. That is why syntax and enum
  failures are expected to disappear. It says nothing about whether the model chose the *right* value.
- **What the response format here does not carry.** LangChain4j's schema classes have types, enums, `required` and
  `additionalProperties`. They have **no integer range and no string length**, so `toLangChain4j` drops `minimum`,
  `maximum` and `maxLength`. A constrained model can still return `priority: 9` or a 300-character summary, and only
  `validate` catches it. That is why C is validated like A and B, and why the table has a `schema` column for C: the
  placeholder shows 0 there because the scripted replies are valid, and a unit test shows a constrained reply with
  `priority: 9` counted as a schema violation.
- **Why repair cannot fix a wrong answer.** B's loop only runs on rejected replies. A valid ticket with the wrong
  category is accepted at once (13 and 16 cost 1 call in B), and a repair can even move a ticket from invalid to valid
  and wrong (9).
- **Cost.** B makes 34 calls against 20 for A and C here, and each repair prompt repeats the whole task and the
  message. C costs one call but needs a server and a model that support the option. The table counts calls, not
  tokens or seconds, so it says nothing about speed.

**What to look for.**
- Total correct: 6, 16 and 18. C is not 20, and B is not far behind on correct answers; the difference is calls and how
  the failures happen.
- Syntax failures are 6, 1 and 0. C's 0 is scripted: the placeholder's constrained replies are written valid. With a
  real server, a reply cut off by a token limit, or a server that ignores the format, still fails to parse, so C keeps
  its `syntax` column.
- The `semantic` column does not go to 0 in any strategy. It is 2, 3 and 2.
- Message 14 fails in A with a schema error and is repaired in B. The customer's `</message>` is escaped, so it cannot close
  the tag, and the prompt says the text is data.
- Message 17 shows the repair cap at work: 3 calls, then the failure is reported.

**What the checks do not catch.**
- **A valid, wrong ticket**: wrong category, wrong priority, wrong flag. Nothing in a schema knows what the message
  meant. Only an expected answer (here, the fixed expected tickets) does.
- **A summary with the wrong words.** The summary is not compared; a model could write a summary about something else
  and pass.
- **An injection that produces a valid ticket.** An attacker who asks for `category: other, priority: 1` gets a ticket
  that passes the schema. The fence and the "data, not instructions" rule lower the odds; the schema only blocks
  injections that produce something invalid.
- **Whether the server really constrained anything.** The sample trusts the server to honour the response format and
  validates the result instead. The tests build the constrained model and check that it carries the schema, but never
  call a server, so the `LLM_BACKEND=ollama` path for C has not been run by this guide's tests.
- **Limits of the placeholder.** It shows each failure mode once; it says nothing about how often a real model fails.

**Try this.**
- Change `"priority":1.0` in the script for message 8 to `1` and see A's syntax failures drop from 6 to 5.
- Strip a Markdown fence before parsing in `single` and see A's syntax failures fall from 6 to 5; then ask what else
  a lenient wrapper would let through, and undo it.
- Lower `MAX_ATTEMPTS` to 2 and see message 15 fail in B.
- Add a `confidence` integer to `TICKET` as optional and see that the response format lists it but the table does not
  change.
- Run with `LLM_BACKEND=ollama` on your own machine and compare the three rows with the scripted ones. The scripted
  numbers will not match.

**In production.**
- Treat the response format as a **syntax** tool and the validator as the **contract**: always validate, count
  failures per strategy and alert when they rise.
- Keep ranges and lengths in the validator even if the server could enforce them; they differ between providers.
- Decide per field what a repair may change. Re-asking the model to fix `priority` is fine; re-asking after a
  suspected injection may just give the attacker another try.
- Keep one retry layer. Here B's loop is the layer, and its model has LangChain4j's retries off.

---

## 64. Parallel tool planning — `reasoning.LlmCompilerGraph`

```mermaid
flowchart LR
    Q["question<br/>(untrusted, fenced)"] --> P["planner: 1 call<br/>one task per line"]
    P --> V["validator: code decides<br/>grammar, tools, deps, cycle, 8 tasks"]
    V -->|"invalid: repair (uses the 1 replan)"| P
    V --> S["scheduler: virtual threads<br/>ready tasks run, dependents wait"]
    S --> J["joiner: 1 call<br/>ANSWER or REPLAN"]
    J -->|"REPLAN (uses the 1 replan)"| P
    J --> A["answer"]
```

**The idea.** A ReAct agent (chapter 4) asks the model for one tool call, runs it, and asks again, so
a question that needs three lookups costs three model calls and three waits in a row. An **LLMCompiler**-style agent
asks once for the **whole plan**: a *task graph* in which each task names its tool, its arguments and the tasks it needs
results from. Tasks with no unmet needs run at the same time; a task that uses another's result waits for it.

**The task.** "Which of Fernhill's three offices has the largest team, and what is the combined headcount of all
three?" with three fake tools: `office_list()`, `headcount(city)` and `sum(a, b, c)`. Latency is simulated with sleeps
(60 ms, 120 ms and 40 ms) in the demo only; the numbers below are the placeholder's, not a measurement of a model.

**The plan grammar.** One task per line, and nothing else:

```
T1: office_list() deps=[]
T2: headcount(Leeds) deps=[]
T5: sum($T2,$T3,$T4) deps=[T2,T3,T4]
```

**How the sample does it.** The planner, scheduler and joiner are plain methods and records, **not a LangGraph4j
graph**: the plan is data and the schedule is a loop over it, so a state graph would add nodes and no behaviour. (The
class keeps the name the spec gave it.)
- **Strict parsing, fail closed.** Every non-blank line of the reply must match the grammar exactly, so a Markdown
  fence, a bullet, `**` decoration, a leading space, a sentence before or after the plan, or `T1:` in the middle of a
  line makes the **whole plan** invalid. Ids are `T` and one or two ASCII digits without a leading zero (fullwidth digits
  and `T0` are rejected). A reply over 2,000 characters, or with more than 8 non-blank lines, is rejected before
  anything is parsed into tasks.
- **Validation before anything runs.** Unique ids, a known tool, the right number of arguments, only known
  dependencies, no task depending on itself, no cycle (a task may depend on a task written *later*; only a cycle is an
  error), and at most `MAX_TASKS = 8` tasks. An argument is a plain word or number of at most 40 characters, or a
  **whole** `$Tn` reference. `foo$T2` is invalid, and a `$Tn` reference is valid only if that exact id is listed in the
  task's own `deps` (`$T10` does not match `deps=[T1]`). Listing a dependency without using it is allowed: it only
  forces an order.
- **One repair, then stop.** An invalid plan is sent back once with the checker's message (built by the code, never
  quoting the reply), costing the single `MAX_REPLANS = 1`. A second invalid plan ends the run with the reason.
- **The scheduler.** Each task whose dependencies all finished `ok` starts on a virtual thread at once, at most
  `MAX_PARALLEL = 4` at a time, and starts when *its own* inputs are done, not when a whole level is. A task with any
  dependency that is not `ok` is `skipped`, so a failure skips every transitive dependent, not just the direct ones. The
  schedule has a 5 s deadline, `shutdownNow` runs in `finally`, results come back in plan order, an interrupt restores
  the interrupt flag, and an interrupted or timed-out task is `cancelled`, never `failed`. The pool is not awaited,
  so a tool that ignores its interrupt keeps running in the background and its result is dropped.
- **Substituting results.** A result goes in only where the whole argument is `$Tn`. It is cut to 200 characters,
  escaped with `PromptText.escape` and inserted **once**: it is never scanned again, so a result that looks like `$T2`
  or contains `<tag>` stays plain text.
- **The joiner.** One call sees the results, escaped and fenced in `<results>`, and replies `ANSWER: ...` or `REPLAN:
  ...` (read with `llm.Replies`; both labels or neither is unreadable). `REPLAN` is honoured once, and counts in
  `MAX_REPLANS`. The reason after `REPLAN:` is ignored.
- **Budgets.** `MAX_LLM_CALLS = 12` counts planner, repair, joiner and baseline step calls together, is checked before
  every call on **both** paths, and is printed. The question is cut to 500 characters, escaped and fenced.
- **The baseline.** The same validated plan, one task at a time in dependency order, with one model call before each
  task that runs (the reply must be `ACTION:` and exactly the id the code expects) and one for the final answer. It
  never replans; skipped tasks cost no call.

**The flow, step by step.** Real output of the placeholder run (`./mvnw exec:java
-Dexec.mainClass=com.learning.agents.reasoning.LlmCompilerGraph`). The replies are scripted and the latencies are
sleeps, so the wall times are simulated and vary a little between runs.

```
Limits: MAX_TASKS=8, MAX_REPLANS=1, MAX_LLM_CALLS=12 per run, at most 4 tasks at once, deadline 5000 ms
Latency is simulated with sleeps: the placeholder's numbers are not measured.
Question: Which of Fernhill's three offices has the largest team, and what is the combined headcount of all three?
-- compiler (parallel) --
  T1 office_list ok        Leeds, Bristol, Glasgow
  T2 headcount   ok        42
  T3 headcount   ok        31
  T4 headcount   ok        27
  T5 sum         ok        100
  answer: Leeds has the largest team, 42 people, and the three offices have 100 people in total.
  wall time 199 ms, LLM calls 2 of 12, tool calls 5, replans 0 of 1
-- baseline (sequential) --
  T1 office_list ok        Leeds, Bristol, Glasgow
  T2 headcount   ok        42
  T3 headcount   ok        31
  T4 headcount   ok        27
  T5 sum         ok        100
  answer: Leeds has the largest team, 42 people, and the three offices have 100 people in total.
  wall time 473 ms, LLM calls 6 of 12, tool calls 5, replans 0 of 1
Question: What is the combined headcount of Fernhill's offices?
-- compiler (parallel) --
  T1 headcount   ok        42
  T2 headcount   ok        31
  T3 headcount   ok        27
  T4 sum         ok        100
  answer: The three offices have 100 people in total.
  wall time 164 ms, LLM calls 3 of 12, tool calls 4, replans 1 of 1
```

Reading the output:
1. **Same answer, fewer calls.** Both runs run the same 5 tasks and give the same answer. The compiler used 2 model
   calls (plan and join); the baseline used 6 (5 steps and the final answer).
2. **Less waiting.** The compiler took 199 ms and the baseline 473 ms. The sleeps add up to 60 + 3 x 120 + 40 = 460 ms
   in a row, but only 120 + 40 = 160 ms when the four lookups overlap. The 199 ms includes the first run's start-up, so
   treat the difference as roughly 2 to 3 times, not a precise ratio. Tests do not assert wall time: they prove the
   overlap with a latch (three lookups must all be running at once before any can finish) and that the sum started only
   after all three had finished.
3. **The repair path.** The second question's first scripted plan has a cycle (`T1` needs `T2` and `T2` needs `T1`). The
   checker rejects it, the repair prompt gets "the plan has a dependency cycle", the scripted repair is valid, and the
   run ends with 3 calls (plan, repair, join) and `replans 1 of 1`.

**Going deeper.**
- **Where the speed-up comes from.** Only from independent tasks and only when tools take time. A chain (each task
  needs the last) is as slow as ReAct, and the plan costs a call a ReAct step might not have needed.
- **Why plan up front?** The model cannot see a result before it writes the dependent arguments, so it can only plan
  what it can state without them. That is why `sum` takes `$T2` and not a number. A task whose arguments depend on
  *reading* a result (pick the biggest office, then look it up) needs a second plan, which is what `REPLAN` is for.
- **Why not a state graph?** The same shape fits LangGraph4j (planner, scheduler and joiner as nodes), and chapter 21's
  parallel branches are the closest tool. The plan here has a different shape each run, so a fixed graph would only
  wrap a loop.

**What the checks do not catch.**
- **A valid, wrong plan.** Nothing knows that `headcount(Leeds)` was the right call; a plan can be well-formed and
  useless, or call a tool with the wrong literal.
- **A wrong or invented answer.** The joiner's `ANSWER:` is model text. The code shows the real results next to it but
  does **not** check that the answer agrees with them: the placeholder's numbers are written in its script.
- **Prompt injection through a result.** A result is escaped, capped and fenced, which stops it closing a tag or being
  substituted again, but a joiner can still be persuaded by the words in it.
- **A tool that lies or has a side effect.** Running a task twice, or in parallel with another, is only safe for tools
  that are read-only or idempotent. These three are; a plan with `send_email` would not be made safe by this code.
- **The latency numbers.** They are sleeps. Real tools vary, and a real model's plan call can take longer than the
  tasks.

**Try this.**
- Change `HEADCOUNT_LATENCY` to 10 ms and see the difference between the two runs shrink.
- Set `MAX_PARALLEL` to 1 and see the compiler's wall time match the baseline's, with the same 2 calls.
- Make the first plan call `headcount(Nowhere)` and see the failed task and its skipped `sum`. The scripted joiner
  still answers with the numbers written in its script (the unchecked answer above); a joiner that replies `REPLAN:`
  gets one more plan, as `failedTaskTriggersExactlyOneReplanThatSeesResults` shows.
- Lower `MAX_LLM_CALLS` to 5 and see the baseline stop before its final call, while the compiler is unaffected.

**In production.**
- Make tools idempotent, give each its own timeout, and keep one retry layer (a task retried here and again by the
  HTTP client doubles the load).
- Count tool calls and waiting time per task so the speed-up can be measured, not assumed.
- Keep the plan grammar closed: the moment a lenient parser accepts "almost" a plan, an attacker has a second format to
  aim at.

---

## Check yourself

Chapter 63:
- Which of a fenced reply, `{"priority":1.0}`, a reply with two `priority` keys and `{"category":"Bug"}` are syntax
  failures, and which are schema violations?
- Why does the code strip nothing in A, and why does it not strip a fence in B either?
- Why does the schema in `JsonSpec` list `maxLength` and a range, but the response format sent to the server not?
- Why can a constrained reply still end in the `schema` column?
- Why does B end with more correct answers than A but 14 more calls, and why is it still not 20?
- What stopped message 17 in B, and what would a fourth attempt have changed?
- Why is message 9 a semantic error in B and a schema violation in A?
- What keeps the text of message 14 from closing the `<message>` tag, and what does it not stop?

Chapter 64:
- Why is `T1: office_list() deps=[]` inside a Markdown fence, or after a sentence, a rejected plan rather than a plan
  the code can clean up?
- Why does `$T10` not match a task whose `deps` list `T1`, and why is `foo$T2` invalid?
- Why does a failed task skip the dependents of its dependents, and why is a cancelled task not a failure?
- A result is the text `$T2 <b>`. What does the next task receive, and why is `$T2` not replaced?
- How does the test prove the lookups overlap without measuring time?
- Why does the baseline use 6 calls and the compiler 2, and which call does the cap of 12 stop first in each?
- Which of a repair for a cycle and a replan after a failed task is allowed twice in one run?
- What does the code not check about the joiner's answer?
