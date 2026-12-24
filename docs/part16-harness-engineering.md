# Part 16: Harness engineering

[Guide home](README.md) · Previous: [Part 15, Further topics](part15-further-topics.md)

A model alone answers one prompt. What turns it into an agent is the code around it: the loop, the prompt it builds
each turn, the tools it offers, what it does with their results, and the rules that hold when the model misbehaves.
That code is the **harness**. The chapters in this part read in order, and each adds one part to the loop that chapter
73 builds. This file holds the chapters written so far; the rest follow as their samples are added.

## What a harness is

Every harness has the same cycle. It **builds the prompt**, **calls the model**, **parses the reply**, **checks and
runs** what the reply asks for, **shapes the result**, and **checks whether to stop**; the result goes into the next
prompt, and the cycle repeats until a stop condition. Around the cycle sit things the harness puts in every prompt
(instructions, a todo list, memory, messages from the user) and things that measure it (environments, benchmarks,
traces). Chapter 73 builds the cycle itself: parse, check, run and stop. Later chapters of this part add the other
boxes one at a time, and this section will point to each when it exists.

---

## 73. The agent loop from scratch — `harness.MinimalHarness`

```mermaid
flowchart LR
    T["task<br/>(cut, escaped, fenced)"] --> P["build prompt<br/>protocol + tools + transcript"]
    P --> M["model call<br/>(ObservedLlm: token budget)"]
    M -->|"budget refused"| S1["stop: TOKEN_BUDGET"]
    M --> R["parse: exactly one<br/>TOOL: or FINAL: line"]
    R -->|"FINAL:"| S2["stop: FINAL_ANSWER"]
    R -->|"invalid"| E["report to the model<br/>(turn used)"]
    R -->|"TOOL:"| V{"registered?<br/>args valid?"}
    V -->|"no"| E
    V -->|"yes, third identical call"| S3["stop: NO_PROGRESS"]
    V -->|"yes"| X["run the handler<br/>(a throw is reported, counted)"]
    X --> C["cut, escape, fence the result"]
    C --> P
    E --> P
    I["interrupt flag set"] -.->|"read at each turn"| S4["stop: INTERRUPTED"]
    L["10 turns used"] -.-> S5["stop: MAX_TURNS"]
```

**The idea.** An agent is a loop: assemble the prompt, call the model, parse its reply, run a tool, append the result,
and repeat until a stop condition. LangChain4j's AI Services (chapter 2) and LangGraph4j's graphs (chapter 5 and the chapters after it) do
this for you. This sample writes the loop in plain Java, under 300 lines with no framework, so you can see every
decision the libraries make: what a reply may look like, what is checked before anything runs, and exactly when the
loop stops. It is the core that the rest of Part 16 extends (`harness.core`).

**How the sample does it.**
- **The pieces** (`harness.core`). `Message` is one transcript entry (user, assistant or tool). `Tool` has a name, a
  description for the model, an argument schema, a tier and a handler. `ToolRegistry` holds the tools by name.
  `AgentLoop` runs one task. `AgentEvent` is one step of the run, and `StopReason` names why it ended. The model is a
  `Function<String, String>`, as everywhere in the repo, so the placeholder works.
- **The reply protocol.** The model sends `TOOL: name {json args}` or `FINAL: answer`. The parser looks at the **whole
  reply** and requires **exactly one** protocol line: a line that starts, after spaces, punctuation and digits, with `TOOL:` or
  `FINAL:` in any case. No such line, two of them (an empty `FINAL:` counts), or a `TOOL:` and a `FINAL:` together, is
  invalid and nothing runs. Decoration is counted but not forgiven: `**TOOL: add {}**` is read as a call whose
  arguments are `{}**`, which then fails validation. A label in the middle of a line is plain text. Lines end at `\n`,
  `\r`, and also at a vertical tab, a form feed, `U+0085`, `U+2028` and `U+2029`, so a separator a viewer shows as a
  line break cannot hide a second label; list numbering (`2. TOOL: ...`) is skipped like punctuation.
- **Arguments are checked before anything runs.** The text after the tool name must be one JSON object. The harness
  refuses any argument text over `MAX_ARGS_CHARS = 1000` **before parsing it**, then parses with Jackson set to reject a
  duplicate key and text after the object, with nesting limited to 4 levels, strings to 500 and numbers to 40
  characters. The schema is flat: each key is a string, an integer, a number or a boolean. Refused: a key the schema
  does not list, a missing required key, a wrong type, `null`, an array or object as a value, `1.0` or `1e3` for an
  integer, an integer that does not fit a `long`, and a number that is not finite (`1e999`). A `number` reaches the
  handler as a `Double`.
- **Stop reasons.** Every run ends with one, named in its last event. `FINAL_ANSWER`; `MAX_TURNS` (`MAX_TURNS = 10`:
  every turn counts, including a rejected reply, so ten bad replies end the run); `TOKEN_BUDGET` (the model is wrapped
  in `ObservedLlm`, which refuses a call that would pass its budget, and the loop turns that refusal into the stop);
  `NO_PROGRESS`; and `INTERRUPTED`.
- **What "the same call" means.** The identity of a call is the tool name plus its **validated** arguments with keys
  sorted and each value in its declared type: `{"a": 1, "b": 2}`, `{"b":2,   "a":1.0}` and `{"a": 1.0, "b": 2.0}` are
  the same call for two `number` keys, and `-0.0` is `0.0`. A call seen `REPEAT_LIMIT = 3` times in a run, in a row or
  not, is **not run** the third time and the run stops. So a tool never runs more than twice with the same arguments.
  A different value is a different call. Rejected replies do not count here; `MAX_TURNS` bounds them.
- **The interrupt flag.** The loop reads the thread's flag at the start of each turn. If it is set, the run stops with
  `INTERRUPTED`, **before** a new turn starts, and the flag is left set. A handler that sets it (or throws
  `InterruptedException`, which restores it) ends the run after that turn.
- **Unknown tools and bad calls go back to the model.** An unknown tool name, bad arguments or an invalid reply are
  reported to the model as a result (`ERROR UNKNOWN_TOOL: ...`), cost one turn, and are counted. They are never thrown.
  A tool name is limited to lower-case letters, digits and `_`, so echoing it is safe. An unknown name is never copied
  into an event.
- **A handler that throws.** Reported to the model (the exception's class and message, cut and escaped), counted as
  `TOOL_ERROR`, and the run goes on.
- **Tool results are untrusted.** A result is cut to `MAX_RESULT_CHARS = 1000` (with a note saying how much was cut),
  escaped with `PromptText.escape`, and shown inside `<result>` tags. So a result with `</result>` or a line starting
  `FINAL:` stays inert text in the prompt. The model's own replies come back the same way inside `<reply>` tags, and the
  task inside `<task>` is cut to 1000 characters and escaped. A reply is cut to `MAX_REPLY_CHARS = 4000` before it is
  parsed, so a label that comes after the cut is never seen. Escaping keeps text from closing its tag; a `FINAL:` line
  inside a result is still a line of the prompt, and it never acts because the parser reads only the model's reply.
  Neither stops a model from being persuaded by instructions inside a result (it may copy that line into its reply).
- **Events.** One `AgentEvent` per step, in order, to a listener and in the result: `TURN_STARTED`, `TOOL_CALLED`,
  `TOOL_RETURNED`, `REPLY_REJECTED` and `STOPPED`. An event holds the sequence number, the turn, the tool name, the
  argument size, the result size (before the cap), the elapsed milliseconds and the outcome or stop reason. It holds
  **no prompt, reply, argument or result text**, and the trace `main` prints shows only these fields. The elapsed time
  comes from an injectable clock, so a test never sleeps.
- **The counters add up.** Every started turn ends in exactly one `Outcome` (`TOOL_OK`, `TOOL_ERROR`, `UNKNOWN_TOOL`,
  `INVALID_ARGS`, `INVALID_REPLY`, `FINAL`, `NO_PROGRESS`, `BUDGET`), so the outcome counts add up to the turn count.
  A test checks this on every path and `main` prints the sum.
- **The sample workspace.** `harness/core` also holds a tiny Java project for the coding-agent examples that follow,
  kept under `src/main/resources/harness/workspace/`: three source files (`MathUtil`, `TextUtil`, `Inventory`), a task
  list and a test file of plain assertions. `SampleWorkspace.copy()` copies it into a fresh temporary directory
  (only the 5 named files, each at most 20 KB; closing it deletes the directory, never following a link), and
  `WorkspaceTests.run` loads the sources and the test file into JShell and reads the `PASS`/`FAIL` lines. The original
  has a bug in `countWords`: 11 tests, **9 pass and 2 fail**; with the bug fixed all 11 pass. This sample's `main` does
  not use the workspace; it is there for the coding-agent samples planned later in this part. **JShell is not a security sandbox**: it runs snippets in a second JVM
  with the same file, network and process access as yours. Run it only on code you would run anyway. The time limit and
  output cap stop an endless loop and a flood of output, and nothing else.

**The task.** Chapter 2's calculator question, "What is the square root of (12.5 multiplied by 8) plus 4?", with the
same three tools (`add`, `multiply`, `sqrt`) as `number` tools. The placeholder model asks for one tool per result it has
seen, then answers.

**The flow, step by step.** Real output of the placeholder run (`./mvnw exec:java
-Dexec.mainClass=com.learning.agents.harness.MinimalHarness`). The millisecond figures in brackets are measured and vary
from run to run; every other number is the same each time:

```
Task: What is the square root of (12.5 multiplied by 8) plus 4?

Run 1: the calculator task through the loop
  #1 turn 1 TURN_STARTED (0 ms)
  #2 turn 1 TOOL_CALLED tool=multiply args=19 chars (64 ms)
  #3 turn 1 TOOL_RETURNED tool=multiply args=19 chars result=5 chars outcome=TOOL_OK (64 ms)
  #4 turn 2 TURN_STARTED (69 ms)
  #5 turn 2 TOOL_CALLED tool=sqrt args=12 chars (69 ms)
  #6 turn 2 TOOL_RETURNED tool=sqrt args=12 chars result=4 chars outcome=TOOL_OK (70 ms)
  #7 turn 3 TURN_STARTED (70 ms)
  #8 turn 3 TOOL_CALLED tool=add args=19 chars (71 ms)
  #9 turn 3 TOOL_RETURNED tool=add args=19 chars result=4 chars outcome=TOOL_OK (71 ms)
  #10 turn 4 TURN_STARTED (71 ms)
  #11 turn 4 STOPPED reason=FINAL_ANSWER (72 ms)
  stopped: FINAL_ANSWER, turns 4, model calls 4, tool runs 3, model tokens used (estimated) 635 of 4000
  turn outcomes {TOOL_OK=3, FINAL=1} add up to 4 = turns 4
  answer: The answer is 14.

Step counts, side by side (chapter 2's counts are from its flow, not run here):
                                     tool calls  model calls
  chapter 2 (AiServices)                      3            4
  this loop (AgentLoop)                       3            4

Run 2: the same call, spelled three ways
  #1 turn 1 TURN_STARTED (0 ms)
  #2 turn 1 TOOL_CALLED tool=add args=16 chars (0 ms)
  #3 turn 1 TOOL_RETURNED tool=add args=16 chars result=3 chars outcome=TOOL_OK (0 ms)
  #4 turn 2 TURN_STARTED (0 ms)
  #5 turn 2 TOOL_CALLED tool=add args=18 chars (1 ms)
  #6 turn 2 TOOL_RETURNED tool=add args=18 chars result=3 chars outcome=TOOL_OK (2 ms)
  #7 turn 3 TURN_STARTED (2 ms)
  #8 turn 3 REPLY_REJECTED tool=add args=20 chars outcome=NO_PROGRESS (2 ms)
  #9 turn 3 STOPPED reason=NO_PROGRESS (3 ms)
  stopped: NO_PROGRESS, turns 3, model calls 3, tool runs 2, model tokens used (estimated) 415 of 4000
  turn outcomes {TOOL_OK=2, NO_PROGRESS=1} add up to 3 = turns 3
```

1. Turn 1: the model sends `TOOL: multiply {"a": 12.5, "b": 8}`. That is 19 characters of arguments, which pass the
   schema (both `number`). The tool returns `100.0`, 5 characters, and `TOOL_RETURNED` records `args=19 chars result=5
   chars` and not the text.
2. Turn 2: `sqrt {"x": 100.0}` (12 characters) returns `10.0`. Turn 3: `add {"a": 10.0, "b": 4}` returns `14.0`.
3. Turn 4: the prompt now holds three results and the model sends `FINAL: The answer is 14.` The run stops with
   `FINAL_ANSWER`. Four turns, four model calls, three tool runs; the outcomes `TOOL_OK=3, FINAL=1` add up to 4.
4. The estimated tokens used, 635 of the 4000 budget, are `ObservedLlm`'s estimate (characters divided by 4), summed
   over the four prompts and replies. The budget also reserves 200 tokens for each reply before each call.
5. The side-by-side table: chapter 2 says its AI Service makes three tool calls and a fourth model call for the text
   answer, and that is the count printed for it. **That figure comes from chapter 2's description, not from a run
   here**, because running it needs Ollama. This loop made the same three tool calls and four model calls, so the two
   counts agree. The frameworks did nothing you cannot see here: they build the prompt, parse the reply, run the
   tool and loop.
6. Run 2 shows the no-progress stop with a model that keeps asking for `add(1, 2)`, spelled three ways. Turns 1 and 2 run
   the tool (16 and 18 characters of arguments). On turn 3 the canonical form (`add(a=1.0,b=2.0)`) has been seen twice
   already, so the call (20 characters) is **not run**: `REPLY_REJECTED` with outcome `NO_PROGRESS`, then
   `STOPPED` with reason `NO_PROGRESS`. Three turns, two tool runs.

**Going deeper.**
- *The model only proposes.* Everything that matters is decided in code: what counts as a reply, which calls run, and
  when to stop. If you change the model, none of these checks change. That is why the parser fails closed: a reply with
  two protocol lines might be a model changing its mind or an injected line in a quoted result, and the safe reading of
  both is "do nothing and say so".
- *Why cap the size before parsing.* A parser that is given one megabyte first and checked afterwards has already
  spent the memory and time. The size check is the first thing `validate` does, and Jackson's own limits are set far
  below its defaults for the same reason.
- *A budget bounds cost, a turn cap bounds calls.* `MAX_TURNS` limits the number of model calls; `ObservedLlm` limits
  their size. Neither replaces the other, and `NO_PROGRESS` catches the loop that stays within both.
- *Tiers are recorded, not enforced.* A `Tool` has a tier (`READ`, `WRITE`, `EXECUTE`), but this loop does not look at
  it. A later sample in this part is planned to enforce it.
- *What the loop does not do.* It does not sandbox a handler (a handler has the power of this JVM), it puts no time
  limit on one (a handler that never returns hangs the run), and it does not retry a failed model call: an exception
  from the model other than the budget refusal propagates to the caller, who owns retries.

**What to look for.**
- Three `TOOL_RETURNED` lines in run 1 with sizes and no text, and a `FINAL_ANSWER` on turn 4.
- The outcome counts adding up to the turn count in both runs.
- In run 2, the third call dropped before it ran, although its text differs from both earlier ones.

**Try this.**
- Add a tool with a `string` argument and call it from a scripted reply with a number; read the report the model gets.
- Make the placeholder send two `TOOL:` lines in one reply. What does the model hear back, and what did it cost?
- Change `REPEAT_LIMIT` to 2 and run 2 again.

**In production.**
- Wrap the model in `ObservedLlm` with a budget you can afford, and give the model the same output limit as the
  `maxReplyTokens` you reserve.
- A tool handler needs its own timeout if it can block; this loop has none.
- Keep the event stream: it is the record of what the agent did, and it holds sizes only on purpose.

---

## Check yourself

Chapter 73:
- Which of `FINAL: 14`, `**FINAL: 14**`, `FINAL:` followed by `FINAL: 14`, `TOOL: add {}` followed by `FINAL: 3` and
  `I think FINAL: 14` does the parser accept, and what happens to the others?
- Why does a one-megabyte argument string never reach Jackson, and which of `1.0`, `1e3`, `9223372036854775808` and `1e999`
  is a valid `integer` or `number`?
- Why are `{"a": 1, "b": 2}` and `{"b":2, "a":1.0}` the same call, and why is the third one not run?
- A tool throws, a tool does not exist, and a reply has two `TOOL:` lines. What does each cost, and which stop reason
  can each one lead to?
- Why do the outcome counts add up to the turn count, and which count has no turn of its own?
- A tool result contains `</result>` and a line `FINAL: hijacked`. Why does that not end the run?
- Why does the interrupt flag stay set when the loop stops, and where in the loop is it read?
- What does the side-by-side table prove about chapter 2's counts, and what does it not?
