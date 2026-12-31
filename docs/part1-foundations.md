# Part 1 — Foundations: what an agent is

[Guide home](README.md) · Next: [Part 2, making one call dependable](part2-dependable-calls.md)

An LLM on its own is a function from text to text. It has no memory, it can't act, and it can't check its own work.
Everything people call an "agent" is ordinary code wrapped around that function: code that decides what goes into
the prompt, what to do with the reply, and whether to call the model again. This part builds that idea up in four
steps, each adding one thing to the step before.

```mermaid
flowchart LR
    A["1. One call<br/>prompt → reply"] --> B["2. Tools<br/>the model asks your code<br/>to run a function"]
    B --> C["4. The loop, visible<br/>Thought → Action →<br/>Observation, repeat"]
    C --> D["3. The loop as a graph<br/>state, nodes, edges,<br/>a hard limit"]
```

**Read in this order: 1 → 2 → 4 → 3.** Chapter 4 shows the agent loop as plain text first, so that chapter 3's graph
then reads as the same loop drawn as nodes and edges. If you haven't yet, skim
[how the samples are built](how-the-samples-are-built.md) first: it explains the `Function<String, String>` model,
the placeholder replies and how to switch to a real Ollama model.

**What you should be able to explain at the end:** why an agent is "an LLM in a loop with tools", what the loop's
state is, and what stops it.

---

## 1. Calling a model — `chat.HelloOllama`

**The idea.** The smallest possible program: build a chat model client, send one prompt, and print the reply.
Everything else in this repository is code around this one call.

**How the sample does it.** `OllamaConfig.chatModel()` builds a LangChain4j `OllamaChatModel` from environment
variables, with a low temperature (0.2), a 10-second connect timeout and a 2-minute reply timeout.
`model.chat(prompt)` returns the reply text.

**The flow, step by step.**
1. `main` takes the prompt from the command line, or uses its default question.
2. `OllamaConfig.chatModel()` reads `OLLAMA_BASE_URL` and `OLLAMA_MODEL` and builds a client. Nothing is sent yet.
3. `model.chat(prompt)` sends one HTTP request to Ollama. The server reads the whole prompt (prefill), then
   generates the reply one token at a time (decode) until it emits an end-of-reply token.
4. The client returns the reply text, and `main` prints it. Nothing is remembered: a second call starts from
   nothing again.

**Going deeper.**
- *Two phases, two costs.* The server first reads the whole prompt in one parallel pass (*prefill*), then writes
  the reply one token at a time (*decode*). Decoding dominates the wait: a 500-token reply takes far longer than
  reading a 500-token prompt. That is why streaming (24) helps so much, and why budgets reserve room for the reply
  (31).
- *What temperature does.* The model's scores for each candidate token are divided by the temperature before being
  turned into probabilities. Below 1 the favourite becomes more of a favourite; above 1 the choice spreads out. A
  low temperature makes the *most likely* answer more likely. That helps only when the most likely answer is right.
- *Roles are text too.* A chat API's system, user and assistant messages are rendered into one prompt with special
  markers. The model was trained to give the system message weight, but nothing enforces it. This is part of why
  prompt injection works.
- *Cold start.* Ollama loads a model into memory on first use and unloads it after a few idle minutes, so the first
  call after a pause is much slower than the rest. Keep that in mind when you time things.

**What to look for.** The model name and the reply. Run it twice: with temperature 0.2 the answers are similar but
rarely identical.

**Try this.**
- Change the temperature in `OllamaConfig` to 1.0 and compare a few runs.
- Ask the same question to two different models (`OLLAMA_MODEL=...`).

**In production.** Every outbound call needs a timeout; this one has 2 minutes. Give connecting its own short limit
(LangChain4j's `timeout(...)` sets both to one value, so an unreachable host would hold each retry for the full 2
minutes). Never hard-code the URL or the model name; here they come from the environment.

---

## 2. Native tool calling — `tools.ToolCallingAgent`

**The idea.** Models are bad at arithmetic and know nothing after their training date. *Tools* let the model ask
your code to do something, such as compute, search or look up data, and then use the result. With *native* tool
calling, the model API itself supports it: you send tool descriptions with the prompt, and the model replies with a
structured "call `multiply(12.5, 8)`" request instead of text.

**How the sample does it.** `Calculator` has methods annotated with `@Tool("...")`, and each parameter has a `@P`
description. The model reads those descriptions, so write them for the model. `AiServices.builder(MathAssistant.class)`
generates an implementation of the `MathAssistant` interface. It sends the system message and the tool schemas,
runs any tool calls the model asks for, feeds the results back, and repeats until the model gives a text answer.
`MessageWindowChatMemory.withMaxMessages(20)` keeps the last 20 messages as conversation memory.

**The flow, step by step.**
Take the default question, "What is the square root of (12.5 multiplied by 8) plus 4?":

1. `AiServices` sends the system message, the question and the schemas of the three tools (`add`, `multiply`,
   `sqrt`), each with its `@Tool` description.
2. The model doesn't reply with text. It replies with a structured request: call `multiply(12.5, 8)`.
3. LangChain4j runs `Calculator.multiply`, which prints `[tool] ...` and returns `100.0`. The result goes back to the
   model as a tool-result message.
4. The model asks for `sqrt(100.0)` and gets `10.0`, then asks for `add(10.0, 4)` and gets `14.0`.
5. With nothing left to compute, the model replies in text, "The answer is 14", and the call returns.

Each round trip is a full model call that resends the conversation so far, so this question costs four model calls.

**Going deeper.**
- *The model never runs anything.* Tool-calling models are fine-tuned to emit a special structured reply when tools
  are offered. The framework parses that reply, runs your Java method and sends the result back as a new message.
  This is the ReAct loop of chapter 4, with the text format hidden inside the API.
- *Tool schemas are prompt tokens.* Each tool's name, description and parameters are inserted into the prompt on
  every call. The model chooses a tool by *reading* those descriptions, so a description is a prompt. Writing it
  well matters more than the method name. Chapter 26 takes this further and searches over descriptions.
- *Why models need a calculator.* Tokenizers split numbers into chunks that don't line up with digits, and the
  model learned arithmetic as patterns rather than as an algorithm. It gets common sums right and unusual ones
  subtly wrong, which is the worst kind of error. Pushing exact work into code is a theme of the whole guide.
- *The confused deputy.* The model calls tools with *its* authority, but text from users or documents can steer
  which tool and which arguments. Each tool should validate its inputs as if a stranger had typed them.

**What to look for.** The answer to "square root of (12.5 × 8) plus 4" should be 14. `Calculator` prints a
`[tool] ...` line each time the model calls a tool. Turn on `logRequests(true)` in `OllamaConfig` to see the raw
model traffic as well.

**Try this.**
- Add a `@Tool` for powers and ask "what is 2 to the 10th?".
- Make one tool's description vague and watch the model misuse it.

**In production.**
- Not every model supports native tool calling. Gemma, for example, often doesn't, which is why the other samples
  use plain-text protocols (chapter 4).
- Tools that change things (send, delete, pay) need a human check (chapter 9).
- Treat tool arguments as untrusted input, because the model chose them.

---

## 4. ReAct: reason, act, observe — `graph.ReActAgentGraph`

**The idea.** ReAct (Yao et al., 2022) is the classic agent loop. The model writes a **Thought** about what it
knows, picks an **Action** (a tool and its input), and the code runs the tool and appends an **Observation**. This
repeats until the model writes a **Final Answer**. It works with any instruction-following model because the
"protocol" is plain text, so native tool calling isn't needed.

**How the sample does it.**
- The `reason` node sends the question, the tool list and the whole transcript so far.
- The reply is parsed with regexes for `Thought:`, `Action: tool[input]` and `Final Answer:`.
- An action written before a final answer wins. An action that already ran without an error, restated with a final answer,
  gives that answer, but not the one that was written before the action ran.
- The `act` node looks up the tool in `ReActTools` and appends `Observation: <result>`. The tools are `lookup` (a
  small fact table) and `calculate` (one `+ - * /` operation in `BigDecimal`; division is rounded).
- Two defences against real model behaviour:
  - `truncateAtObservation` discards any Observation the model invents for itself.
  - An unparseable reply produces an "Invalid action..." observation that tells the model the format again.
- `MAX_STEPS` (6) caps the loop.

```
START → reason ─┬─ Final Answer / step limit → END
           ↑    └─ Action → act
           └──── Observation ──┘
```

**The flow, step by step.**
Take "How many times taller is the Burj Khalifa than the Eiffel Tower?":

1. **reason**: the prompt holds the instructions, the two tool descriptions and the question. The model replies
   `Thought: I need both heights.` and `Action: lookup[Burj Khalifa]`.
2. The edge sees an Action and goes to **act**, which runs `lookup("Burj Khalifa")` and appends
   `Observation: The Burj Khalifa is 828 metres tall.` to the transcript.
3. **reason** again: the prompt now includes step 1 and its observation. The model asks for
   `lookup[Eiffel Tower]`, and **act** appends "330 metres".
4. **reason**: `Action: calculate[828 / 330]`; **act** appends `Observation: 2.5091`.
5. **reason**: the model writes `Final Answer: about 2.5 times`. The edge sees a final answer and goes to `END`.

Four model calls, each with a longer prompt than the last. If the model never wrote a final answer, the edge would
stop the run at `MAX_STEPS` (6).

**Going deeper.**
- *Why interleave thinking and acting.* Reasoning alone (chain of thought) works from memory and can build a chain
  on an invented fact. Acting alone has no plan. Interleaving grounds each next thought in a real observation, so
  the environment corrects the model's mistakes as it goes.
- *The transcript is the agent's whole state.* There is no hidden memory: what the model saw at each step is
  exactly the prompt. Save it and you can replay any decision. That property is worth keeping in any agent you build.
- *Why the model invents observations.* It has seen many Thought/Action/Observation transcripts, and after an
  Action the most likely next text is an Observation, so it writes one. `truncateAtObservation` cuts it off. Real
  frameworks pass a *stop sequence* (`"Observation:"`) so the server stops generating at that point.
- *Cost grows quadratically.* Step *k* resends the *k − 1* steps before it, so a run of *n* steps sends roughly
  *n²/2* steps' worth of prompt. Doubling the step limit roughly quadruples the prompt tokens. This is why
  `MAX_STEPS` matters for cost and not only for termination, and why chapter 31 adds a token budget.

**What to look for.** The printed transcript is the Thought/Action/Observation part of what the model saw on each
step; the prompt adds the instructions, the tool list and the question above it. This is the best place in the
repository to build an intuition for how agents "think".

**Try this.**
- Add a tool, such as a unit converter, to `ReActTools.defaults()` and ask a question that needs it.
- Compare this with chapter 2: the same idea, with the protocol visible instead of hidden inside the framework.

**In production.** Text protocols break when a model formats a reply slightly differently, so parse leniently and
answer bad output with a corrective message. Keep the transcript bounded, because long loops overflow the context
window.

---

## 3. Your first graph: evaluator and optimizer — `graph.WriterReviewerGraph`

**The idea.** One model call writes a draft and another critiques it. The draft is revised until the critic
approves or a revision limit is reached. This *evaluator-optimizer* loop is the simplest way to get better output
than a single call gives.

**How the sample does it.** Two nodes, `writer` and `reviewer`, share a `WriterState`. The reviewer replies with
exactly `APPROVED` or with feedback. The conditional edge after `reviewer` calls `isDone(state)`, which is true when
the feedback's first line is `APPROVED` (a remark after `.` or `!` is fine, a condition such as "but" is not) or `MAX_REVISIONS` (2) drafts have been written. If it is false, the graph goes
back to `writer`, whose prompt now includes the feedback.

```
START → writer → reviewer ─┬─ approved / limit → END
           ↑               │
           └──── revise ───┘
```

**The flow, step by step.**
1. **writer** gets the topic and writes draft 1 ("Write a short paragraph (max 80 words) about ..."). `revisions`
   becomes 1.
2. **reviewer** sees the draft and replies either exactly `APPROVED` or with feedback, such as "Too long; cut the
   second sentence."
3. The conditional edge calls `isDone(state)`: approved, or 2 drafts written? If not, it goes back to **writer**.
4. **writer** now gets the topic, the previous draft and the feedback, and writes draft 2. `revisions` becomes 2.
5. **reviewer** reviews draft 2. Whatever it says, `isDone` is now true because the limit is reached, and the graph
   ends with the latest draft.

The worst case is fixed at two writer calls and two reviewer calls, whatever the model does.

**Going deeper.**
- *Why a second call to the same model helps.* Writing asks the model to get everything right in one left-to-right
  pass. Reviewing asks a narrower question ("what is wrong with this?") about text the model can now see all at
  once. Same model, different conditioning, different strengths. This is the generator–verifier gap (idea 3) in its
  cheapest form.
- *Its limits.* The reviewer shares the writer's knowledge and blind spots, and models tend to rate text that looks
  like their own output kindly (*self-preference bias*). Most of the gain comes in the first revision. Later ones
  often just churn, or drift away from the original request.
- *Feedback quality decides everything.* "Make it better" produces change, not improvement. Feedback that names a
  specific defect ("the second sentence repeats the first") gives the writer something to act on.
- *The cap turns an open loop into a known cost.* Here the worst case is two drafts and two reviews. Without the
  cap, the worst case is unbounded.

**What to look for.** The log has one `writer: produced draft #n` line per draft and the reviewer's feedback after
each draft, then the final draft. Note that the limit, not the model, guarantees the loop ends.

**Try this.**
- Make the reviewer stricter ("reject anything over 50 words") and watch the revision count.
- Set `MAX_REVISIONS` to 5.

**In production.**
- A model reviewing its own output shares its own blind spots. Where you can, use a code check instead (a test, a
  validator, a word count), as chapters 5 and 10 do.
- Cap the revisions, because each one costs a model call.

---

## Check yourself

- Why is an agent "an LLM in a loop with tools", and where does the loop's state live? (In the prompt: chapter 4's
  transcript, or chapter 3's graph state.)
- What stops each loop in this part? (A final answer or approval, and always a hard limit in code.)
- Chapter 2 and chapter 4 solve the same problem. What does each one hide or show?

**Next:** [Part 2, making one call dependable](part2-dependable-calls.md): before building bigger workflows, learn
to trust a single step.
