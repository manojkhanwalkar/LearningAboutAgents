# How the samples are built

[Guide home](README.md) · Next: [core ideas](core-ideas.md)

Read this page once before the chapters. It explains the conventions the samples share, so that each chapter can
focus on its one new idea.

## What an "agent" means here, and how the samples run

**What an "agent" means here.** An LLM is a function from text to text. It has no memory, cannot act, and cannot
check its own work. An *agent* is ordinary code wrapped around that function. The code decides what to put in the
prompt, what to do with the reply, and whether to call the model again. Every sample is a different answer to those
three questions.

**The LLM is usually just a `Function<String, String>`.** After chapters 1–4, a sample that needs a model takes it as
a plain function (prompt in, reply out) or, where it needs more, such as token streaming or images, a small interface
of its own, and `main` mostly gets it through `LlmProvider`. A few samples need no model at all (for example 116 and
126). This has two benefits:

- *Tests and placeholders.* A lambda can stand in for the model, so these samples are tested and run without a
  server. Each ships a scripted stand-in, usually a `placeholder()` returning a `ScriptedLlm` with canned replies keyed
  to its own prompts.
  `SelfConsistencyAgent` uses a plain function instead, because its replies must vary between calls.
- *Swapping models is configuration.* `LlmProvider.resolve(placeholder())` returns the placeholder unless
  `LLM_BACKEND=ollama` is set. In that case it returns a real Ollama model, picked by `OLLAMA_BASE_URL` and
  `OLLAMA_MODEL`. Most use plain-text prompts, so small open models such as Gemma work.

```bash
./mvnw exec:java -Dexec.mainClass=com.learning.agents.graph.RouterGraph            # placeholder
LLM_BACKEND=ollama OLLAMA_BASE_URL=http://<box>:11434 OLLAMA_MODEL=gemma3 \
  ./mvnw exec:java -Dexec.mainClass=com.learning.agents.graph.RouterGraph          # real model
```

Placeholder replies are keyed to the default prompts, so try your own prompts (`-Dexec.args="..."`) with a real
model.

**Chapters 1–4 are the exception** ([Part 1](part1-foundations.md)). These original samples call Ollama directly from `main` and have no placeholder,
so running them needs a server: `HelloOllama`, `ToolCallingAgent`, `WriterReviewerGraph` and `ReActAgentGraph`.
`ToolCallingAgent` also needs a model with native tool calling, such as `llama3.1` or `qwen3`. The two graphs still
take a `Function` in `build(...)`, so their tests run on fakes.

**Embeddings.** Samples that search by meaning take a LangChain4j `EmbeddingModel`. With the placeholder backend
that is `HashingEmbeddingModel`, which hashes words into a 512-number vector, so texts that share words come out
similar. With `LLM_BACKEND=ollama` it is `OLLAMA_EMBEDDING_MODEL` (default `nomic-embed-text`), which also links
words with similar meanings.

**Graphs in five lines.** The `graph/` samples (and several others) use [LangGraph4j](https://github.com/langgraph4j/langgraph4j):

- **State**: a typed map shared by all steps. Each sample has its own `XxxState extends AgentState` with key constants
  and accessors. A key is either *overwritten* by each update or *appended to* (a "channel", such as
  `Channels.appender`).
- **Nodes**: steps. Each one reads the state and returns a map of updates.
- **Edges**: what runs next. A plain edge always goes to the same node. A *conditional* edge calls a small Java
  function that picks the next node from the state.
- **Loops** are edges that point backwards. Every loop in this repository has a hard limit (`MAX_...`), so a confused
  model can never make it run forever.
- **Routing decisions are code**, not model output taken on trust. The model's reply is parsed and checked against
  the allowed choices, and anything unexpected takes a safe default.

Two LangGraph4j details that trip people up:
- `Channels.appender` silently drops a value that is already in the list, so keys that may repeat use
  `appenderWithDuplicate`.
- Every value stored in state must be `Serializable`.

## The anatomy of one agent run

Almost every sample is the same loop with different contents. Once you can see the loop, each chapter reads as an
answer to "what goes in each box?"

```mermaid
flowchart TD
    S["Build the prompt<br/>instructions + fenced data + history"] --> M(("Model"))
    M --> R["Reply (untrusted text)"]
    R --> P{"Parse a labelled line<br/>ACTION: · FINAL: · DELEGATE: ..."}
    P -->|"an action"| C["Code checks it<br/>(allow-list, policy, limits)"]
    C --> T["Run the tool / node<br/>in code"]
    T --> H["Append the result,<br/>fenced, to the history"]
    H --> L{"Step limit<br/>reached?"}
    L -->|"no"| S
    L -->|"yes"| E["Stop with what you have"]
    P -->|"a final answer"| F["Return it"]
    P -->|"unreadable"| X["Tell the model what<br/>went wrong"] --> H
```

The labels change from sample to sample (`ACTION:`, `CALL`, `SQL:`, `CODE:`, `DELEGATE:`, `LOAD:`), but four things
are always true:

1. **The prompt is rebuilt on every call.** The model keeps nothing between calls, so the history the code chooses
   to resend *is* the agent's memory.
2. **The reply is parsed, not trusted.** Labelled lines are read with `llm.Replies`, which tolerates Markdown
   decoration (`**FINAL:**`, `> ACTION:`) and a sentence before the label.
3. **Code decides what actually happens.** A tool runs only if code allows it; a route is taken only if it is on
   the list; a result is reported only if code produced it.
4. **Every loop has a hard limit** (`MAX_STEPS`, `MAX_ATTEMPTS`, ...), so a model that never answers still stops.

## The anatomy of a prompt

Most prompts in the repository have the same four parts, in this order:

```
You are a ... . Reply with exactly one line, one of:          ← instructions and the reply protocol
ACTION: tool(arg)
FINAL: your answer
Task: <task>the user's request, escaped</task>                ← untrusted input, fenced
So far:                                                        ← history: earlier steps and results,
ACTION: read_log(web)                                            each result fenced and escaped
RESULT read_log(web):
<result>...</result>
Your next reply:                                               ← where the model continues
```

Untrusted text (the user's request, documents, tool results, other agents' replies) goes inside tags such as
`<task>`, `<doc>` or `<result>`, escaped with `PromptText.escape` so it can't close its own tag and pose as
instructions. That lowers the risk of prompt injection without removing it; [Part 8](part8-safety.md) covers the
defenses that don't depend on the model.

## The shape of every sample class

Each sample is one self-contained class you can read top to bottom:

| Part of the class | What it is for |
|---|---|
| Class Javadoc, often with an ASCII diagram | What the sample teaches, in 1–3 sentences |
| `static final` limits (`MAX_STEPS`, `TOP_K`, ...) | Every bound in one place, named |
| The constructor or `build(llm, ...)` | Takes the model (usually a `Function<String, String>`), so tests can pass a fake |
| `run(...)` / `ask(...)` / the graph's nodes | The agent loop itself |
| Package-private helpers (`parse`, `route`, `check`) | Small decisions, tested on their own |
| `static ScriptedLlm placeholder()` (or a scripted stand-in) | Canned replies keyed to the default prompt, so the sample runs without a model |
| `main(String[] args)` | Joins `args` into a prompt (or uses a default), resolves the model, prints what happened |

Each sample's tests live in the mirrored package under `src/test/java` (all but chapters 1 and 2, which only call
Ollama); a few packages share one test class, such as `langgraph.LangGraphFeaturesTest`. The tests use the
placeholder or a lambda as the model, so none of them needs Ollama.
