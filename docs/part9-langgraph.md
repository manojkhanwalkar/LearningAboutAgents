# Part 9 — LangGraph4j features: the framework's power tools

[Guide home](README.md) · Previous: [Part 8, safety](part8-safety.md) · Next:
[Part 10, running agents in production](part10-production.md)

Parts 1 and 3 used graphs as a way to draw an agent: state, nodes, edges and a loop with a limit. Once graphs grow,
the framework's other features start to matter: steps that can run at the same time, graphs built from smaller
graphs, a saved history you can rewind, progress you can show while the model is still writing, and runs that
survive a crash.

```mermaid
flowchart LR
    C["Checkpointer<br/>(saves state after<br/>every node)"] --> H["23. history, replay,<br/>fork"]
    C --> D["43. durable resume<br/>after a crash"]
    C --> HI["9. pause for a<br/>person (Part 3)"]
    G["Graph structure"] --> P["21. parallel<br/>branches"]
    G --> S["22. subgraphs"]
    E["Execution"] --> ST["24. streaming<br/>events and tokens"]
```

The checkpointer is the feature behind three of these. Chapter 9 ([Part 3](part3-workflows.md)) used it to pause for
a person; here it lets you inspect and rewind a run (23) and resume one in a new process (43).

Each chapter here also documents a trap the samples found the hard way: branches that don't really run in parallel,
a compiled subgraph that appends a list twice, a fork that overwrites history, and a checkpoint history that comes
back empty. They are worth reading even if you never use the feature.

**Read in this order: 21 → 22 → 23 → 24 → 43.**

---

## 21. Parallel branches — `langgraph.ParallelBranchesGraph`

**The idea.** When steps don't depend on each other, run them at the same time. In a graph that is a *fan-out*:
several edges leave one node, so their targets form one parallel step. It ends in a *fan-in*: all of them lead into
one join node, which runs once every branch has finished. Three model calls of 2 seconds each then take about 2
seconds instead of 6.

**How the sample does it.**
- Three analysts (optimist, skeptic, economist) each get an edge from `START` and an edge to `judge`. Adding a branch
  is one `ANALYSTS` entry.
- Each branch returns one entry for `VIEWS`. That key is an appender channel, so the branches' results are merged
  rather than overwriting each other. The judge sorts them, because branch order isn't guaranteed.
- **The catch.** LangGraph4j runs the branches *one after another* unless you give the fan-out node an executor:
  `RunnableConfig.builder().addParallelNodeExecutor(START, executor)`. `main` runs both ways, with a simulated
  300 ms per call (`withLatency`), and prints the time each took.

```
         ┌─ optimist ──┐
  START ─┼─ skeptic ───┼─→ judge → END
         └─ economist ─┘
```

**The flow, step by step.**
1. `START` has three outgoing edges, to **optimist**, **skeptic** and **economist**, so those three form one
   parallel step.
2. **Without an executor** for `START`, LangGraph4j runs them one after another: 3 × 300 ms of simulated latency,
   about 900 ms.
3. **With** `addParallelNodeExecutor(START, executor)`, all three are submitted at once and the step takes about as
   long as the slowest, about 300 ms.
4. Each branch returns one entry for `VIEWS`. The appender channel merges the three entries instead of letting one
   overwrite another.
5. **judge** runs once all three have finished. It sorts the views (branch order isn't guaranteed) and writes the
   verdict.

`main` prints the time of each whole run. The judge's call adds another 300 ms to both, and the first run also pays
for JVM warm-up, so expect roughly 1.2–1.4 s against 0.6 s rather than exactly 900 ms against 300 ms.

**Going deeper.**
- *Latency is the critical path.* A run takes as long as its longest chain of dependent steps, not the sum of all
  steps. Fan-out shortens the chain. It doesn't reduce the work.
- *The server sets the real limit.* A local Ollama box handles only a few requests at once (`OLLAMA_NUM_PARALLEL`)
  and queues the rest. Ten parallel branches on a server that runs two at a time take five rounds, not one.
- *Merging is defined by reducers.* Two branches writing the same plain key would race, and the last write would
  win. An appender channel defines how concurrent updates combine. That is the same problem as a shared variable
  in threaded code, solved by declaring the merge rule up front.
- *Independence improves quality.* The analysts don't see each other's views, so none of them anchors on another.
  Compare debate (28), where seeing the other side is the point.

**What to look for.** The three views and the verdict, then the two timings: the default run takes about four call
times (three branches plus the judge), the parallel run about two.

**Try this.**
- Add a fourth analyst and watch the default time grow while the parallel time stays flat.
- Compare with chapter 14, which parallelises calls inside one node; here the graph itself is parallel.

**In production.**
- Parallel calls multiply the load on your model server, so a small local box may queue them anyway. Size the
  executor to what the server can handle.
- Every branch must write to its own entry or to an appender key, never to the same plain key.

---

## 22. Subgraphs — `langgraph.SubgraphGraph`

**The idea.** Big agent systems are built from smaller ones. A *subgraph* is a complete compiled graph, with its own
nodes, edges and loops, used as a single node of a parent graph. The parent sees one step ("research"), and the
subgraph can be built and tested on its own.

**How the sample does it.**
- `research(llm)` is a standalone graph. `gather` adds up to two facts per round, and `afterGather` loops until there
  are `MIN_NOTES` (3) notes or `MAX_ROUNDS` (3) rounds have run. Then `summarize` condenses the notes.
- `build(llm)` is the parent, outline → research → write. It plugs the subgraph in with
  `addNode("research", research(llm))`.
- Parent and subgraph share **one state type** (`ReportState`). The subgraph reads the parent's outline and leaves
  notes and a summary for the parent's `write` step.

**Compiled or not: the pitfall this sample found.** LangGraph4j accepts a subgraph in two forms:
- `addNode(id, stateGraph)`, used here, **inlines** the subgraph: its nodes update the shared state exactly like the
  parent's own nodes.
- `addNode(id, compiledGraph)` runs it as a separate graph and merges its *whole* final state back when it finishes.
  Any list the parent had already filled then gets appended a **second time**. The first version of this sample
  printed the parent's "outline: done" twice.

If you must use a compiled subgraph, give it keys the parent never writes, or use the de-duplicating
`Channels.appender` on shared lists. That plain appender also drops legitimate repeats, so it is a fallback, not the
default.

**The flow, step by step.**
For the topic "small open models for agents":

1. **outline** (parent) writes a one-line outline into the shared `ReportState`.
2. **research** is the whole research graph, inlined: **gather** adds up to two facts, and `afterGather` loops
   back until there are 3 notes or 3 rounds have run.
3. Still inside research, **summarize** condenses the notes into a summary in the same state.
4. **write** (parent) reads the outline, notes and summary and writes the report.

The parent sees one step called research. The research graph can be built, run and tested on its own, with the same
state type.

**Going deeper.**
- *Subgraphs are functions for graphs.* They bring encapsulation (the parent sees one step), reuse (one research
  graph, several parents) and testing in isolation. The state keys a subgraph reads and writes are its parameters
  and return value.
- *Inlined versus compiled is like macro versus call.* Inlining pastes the nodes into the parent, so they behave
  exactly like the parent's own. A compiled subgraph runs separately and hands back a whole state to merge. The
  duplication bug comes from merge rules: an appender applied to a state that *already* contains the parent's
  entries appends them again.

**What to look for.** The `[report]` lines (outline, write) and the `[research]` lines (two gather rounds and
summarize), each printed once, then the notes and the report.

**Try this.**
- Reuse the research subgraph in a second parent graph.
- Make `gather` find nothing and watch `MAX_ROUNDS` end the subgraph's loop.

**In production.**
- Treat a subgraph's state keys as its interface: document which keys it reads and which it writes.
- When the shared-state coupling gets awkward, call the subgraph from a normal node with its own state type instead,
  and map the keys by hand.

---

## 23. Time travel with checkpoints — `langgraph.TimeTravelGraph`

**The idea.** With a checkpointer (chapter 9), every step of a run is saved. That makes runs inspectable and
rewindable:
- **history** lists every saved step;
- **replay** resumes from a past step as it was, re-running the nodes after it;
- **fork** changes the state saved at a past step, then runs on from the changed copy, while the original run stays
  in the history.

Use this to debug "why did it do that?", to retry from just before a bad step, or to let a person correct the state.

**How the sample does it.**
- The graph (draft → polish) compiles with `MemorySaver` and **`releaseThread(false)`**. Without that flag, a finished
  thread's checkpoints are released and the history comes back empty.
- `history()` reverses `getStateHistory`, which returns newest first. Each snapshot's `nextNodeId()` says which node
  would run if you resumed from it, and `checkpointBefore("draft")` finds the right checkpoint that way.
- `replay(id)` invokes `GraphInput.resume()` with `checkPointId(id)` in the config.
- `fork(id, changes)` copies the saved checkpoint (`Checkpoint.copyOf`), applies the changes to the copy, saves the
  copy as a new checkpoint (`saver.put` with a config that names only the thread), and resumes from it. Why not
  `graph.updateState(config, changes)`? Given a checkpoint id, LangGraph4j **rewrites that checkpoint in place**, so
  the step you forked from would be gone and could no longer be replayed. The first version of this sample made
  exactly that mistake.

**The flow, step by step.**
For the product "a note-taking app":

1. **Original run**: `draft` writes a tagline, then `polish` shortens it. With `MemorySaver` and
   `releaseThread(false)`, a checkpoint is saved after every step and kept after the run ends.
2. **History**: `history()` lists the snapshots oldest first. Each shows the node that just ran, the node that would
   run next, and the draft at that point.
3. **Replay**: `checkpointBefore("draft")` finds the snapshot whose next node is `draft`. Resuming from it re-runs
   draft and polish with the same input.
4. **Fork**: the same checkpoint is *copied*, the copy's `tone` is set to "playful", the copy is saved as a new
   checkpoint, and the run resumes from it. The result is a playful tagline.
5. The history now holds the original run, the replay and the fork. The checkpoint the fork started from is
   unchanged, so it can still be replayed.

**Going deeper.**
- *A checkpoint per step is an event log.* Like event sourcing in databases, the saved history lets you inspect any
  past state, re-run from it, or branch from it, without touching what happened.
- *Replay isn't deterministic by default.* Re-running a node calls the model again, and a real model may answer
  differently. For exact reproduction, record the model's replies and replay *those*. The placeholder here is
  deterministic, which hides the difference.
- *Debugging by bisection.* When a long run ends badly, inspect the state halfway through. If it already looks
  wrong there, the fault is earlier; if not, it is later. A few looks find the node where things went wrong.
- *Fixing state beats restarting.* Forking with corrected state keeps all the work before the bad step. That is how
  a human operator can steer an agent mid-run.

**What to look for.**
- The history: `__START__`, `draft`, `polish`.
- The replay gives the same tagline, because the placeholder is deterministic. A real model would likely vary.
- The fork with `tone = "playful"` gives a different tagline.
- The checkpoint count grows, because the fork added steps, and the original "before draft" step is still there.

**Try this.**
- Fork from *before polish* instead, and edit the draft itself.
- Use a real model and replay several times to see run-to-run variation.

**In production.** Use a persistent checkpointer (a database) so history survives restarts. History grows with
every run, so decide how long to keep it.

---

## 24. Streaming — `langgraph.StreamingAgent`

**The idea.** A local model may take many seconds to answer. Streaming shows progress as it happens, at two levels:
- **node events**: tell the user which step is running;
- **tokens**: show the answer as it is written.

The first words appear in well under a second, so the wait feels much shorter.

**How the sample does it.**
- **Node events.** `run` iterates over `graph.stream(...)` instead of calling `invoke`. Each `NodeOutput` arrives
  when its node finishes, with the state so far. LangGraph4j also emits its own events (`__START__`, `__END__`),
  which `isUserNode` filters out.
- **Tokens.** The `answer` node calls a `StreamingLlm`, which hands each piece of the reply to a callback.
  - With the placeholder, `StreamingLlm.fromReplies` splits a canned reply into words.
  - With Ollama, `OllamaStreamingLlm` wraps LangChain4j's `OllamaStreamingChatModel`. Its callbacks arrive on another
    thread, so the adapter waits for the final one (at most 2 minutes) and turns an error callback into an exception.

**The flow, step by step.**
For "Why do chat apps stream their answers?":

1. `run` iterates over `graph.stream(...)`. **plan** runs, and when it finishes a `NodeOutput` event arrives;
   `main` prints `[event] plan finished:` with the plan's key points from the state, then
   `[event] answer streaming:`.
2. **answer** starts. It calls a `StreamingLlm`, which hands each piece of the reply to a callback as it is written,
   and `main` prints each piece immediately.
3. When the reply is complete, the `answer` event arrives and `main` prints `[event] answer finished (201 chars)`.
   LangGraph4j's own `__START__` and `__END__` events also come through the stream; `isUserNode` filters them out.

The user sees the first words long before the full reply exists. With Ollama, the pieces are real tokens arriving
over HTTP; with the placeholder, they are the words of a canned reply.

**Going deeper.**
- *Perceived speed is time to first token.* Users judge responsiveness by how soon something appears, not by when
  the answer is complete. Generation is sequential anyway (see chapter 1), so streaming changes what the user sees
  without making anything slower.
- *Callbacks arrive on another thread.* The model client delivers tokens on its own thread, so the adapter needs
  safe hand-off and a bounded wait for the final callback. If the consumer goes away, cancel the generation.
  Otherwise the server keeps writing a reply nobody will read.
- *Shown text can't be taken back.* That is the tension with output guardrails (13): you can stream fast or check
  first, not both. Buffering per sentence is a common compromise.

**What to look for.**
- `[event] plan finished`, then the answer printed piece by piece, then `[event] answer finished (201 chars)`.
- With the placeholder the words arrive all at once. With `LLM_BACKEND=ollama` you'll see them trickle in.

**Try this.**
- Print a spinner while waiting for the first token.
- Stream the `plan` step too.

**In production.**
- Streamed text can't be validated until it's complete, so run output guardrails (chapter 13) on the final text, or
  buffer per sentence.
- Always put a timeout on the wait for the final callback.

---

## 43. Durable resume — `langgraph.DurableResumeGraph`

**The idea.** Every other sample keeps its checkpoints in `MemorySaver`, which disappears when the process ends. A
*durable* agent saves a checkpoint to disk after every node, so a run that crashes halfway resumes in a new process
from the last finished step, instead of starting over and paying for every model call again. There is one catch:
a node that was interrupted mid-way runs again on resume, so its side effects must be safe to repeat.

**How the sample does it.**
- A five-step pipeline over a short product announcement:
  `extract -> summarize -> translate -> review -> publish`. Each step except `publish` is one model call; `publish`
  appends the result to `target/durable/published.txt`.
- Checkpoints go to LangGraph4j's own `FileSystemSaver` with an `ObjectStreamStateSerializer`, one file per thread
  (`thread-announcement-1-saver.bin`). The graph is compiled with that saver and
  `CompileConfig.builder().releaseThread(false)`, and runs with a fixed thread id in `RunnableConfig`.
- A crash is injected: `crashAfter = "translate"` makes the next node throw a `SimulatedCrash` before it does
  anything.
- `main` runs two phases with completely new graph, saver and model objects, as a restarted process would. Phase 1
  crashes after translate. Phase 2 resumes the same thread id from disk with `graph.invoke(GraphInput.resume(),
  config)`, as chapter 9 resumes after its interrupt. `--phase=crash` and `--phase=resume` run one phase each, so
  you can kill a real JVM in between.
- Each phase wraps the model in an `ObservedLlm` (chapter 31) and prints its calls: 3 in phase 1, then only the
  review call in phase 2.
- `publish` writes with an idempotency key (the thread id): a line already starting with `[announcement-1]` means
  an earlier attempt published, so a crash inside `publish` followed by a resume still publishes once. Every line
  break in the model's text (`\r` as well as `\n`) becomes a space, so a reply can't start a line with another
  key's marker and make that key look published. A last line that a crash cut off in the
  middle of this record is removed and written again; any other unfinished line is kept.

**The flow, step by step.**
For a short product announcement, in two phases with brand-new objects:

1. **Phase 1**: **extract**, **summarize** and **translate** each make one model call, and `FileSystemSaver` writes a
   checkpoint to `target/durable/` after each.
2. `crashAfter = "translate"` makes **review** throw before doing anything. The process "dies"; the file holds the
   checkpoint saved after translate, whose next node is review.
3. **Phase 2**: a new saver, graph and model are built, as a restarted process would. `invoke(GraphInput.resume(),
   config)` with the same thread id loads the checkpoint from disk.
4. The run continues at **review** (one model call), then **publish**, which appends `[announcement-1] ...` to the
   output file unless a line with that key is already there.
5. Phase 1 made 3 model calls and phase 2 made 1. The finished steps were never repeated.

`--phase=crash` and `--phase=resume` run the two phases in separate JVMs, so you can kill a real process in between.

**Going deeper.**
- *At-least-once execution.* A checkpoint is written *after* a node finishes. If the process dies inside a node, the
  last checkpoint still points at that node, so it runs again. Every durable workflow engine has this property,
  so nodes with side effects need idempotency keys or must check whether their work is already done.
- *Model calls are side effects too.* A rerun review call costs tokens again and may give a different answer. That
  is usually fine for a model call and never fine for a payment, which is why only `publish` carries a key.
- *What gets saved.* The whole state, serialized with Java serialization, which is why AGENTS.md insists that state
  values are `Serializable`. A value that can't be serialized fails at the first checkpoint, not at the crash.
- *Compare chapter 23.* Time travel replays checkpoint history inside one process. Here the history outlives the
  process.

**What to look for.**
- `Phase 1: simulated crash after translate (3 model calls)`. LangGraph4j also logs the exception's stack trace,
  which is expected.
- `Phase 2: resumed from disk, 1 model call(s); published (announcement-1)`, then the published line.
- Run `--phase=crash`, look at `target/durable/`, then run `--phase=resume` in a new JVM.

**Try this.**
- Crash inside `publish` (`crashAfter = "publish"`) with the idempotency check removed, resume, and look at the
  output file: two lines.
- Crash after `extract` instead and count phase 2's model calls.
- Resume a thread id that was never started and read the error.

**In production.**
- Use a database-backed saver (LangGraph4j has PostgreSQL support) so any instance can resume any thread.
- Set a cleanup policy for old threads: checkpoints hold full state, often including user data.
- Make every side-effecting node idempotent, and test the crash-and-resume path, not just the happy one.
- Let one worker resume a thread at a time (a lease or lock per thread id). Two workers resuming the same thread
  both pass the "already published?" check and both write; a file check can't stop that, a unique key in the
  target store can.
- Write checkpoints and records atomically (write a temp file, then rename, or use a database). `FileSystemSaver`
  rewrites the thread's file in place, so a kill during that write leaves a file that no longer loads, and a torn
  append in `publish` would count as published with truncated text.
- Treat checkpoint files as code: they are read back with Java deserialization, so anyone who can write to the
  checkpoint directory can run code in the process that resumes. Keep the directory private to the service, or use
  a serializer that only reads data (JSON).

---

## Check yourself

- When do branches really run in parallel, and what does the join node need from the state's channels?
- Why does chapter 9 already need a checkpointer, and what does chapter 43 add to it?
- A node that crashed halfway runs again on resume. Which node in chapter 43 has a side effect, and how is it made
  safe to repeat?

**Next:** [Part 10, running agents in production](part10-production.md): measure quality, cost and speed.
