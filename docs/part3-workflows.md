# Part 3 — Workflow patterns: who decides what happens next

[Guide home](README.md) · Previous: [Part 2, making one call dependable](part2-dependable-calls.md) · Next:
[Part 4, reasoning and planning](part4-reasoning.md)

Once a single call is dependable, the next question is how to combine calls. The five patterns in this part answer
one question in five different ways: **who decides which step runs next?** Moving down the list, that decision moves
from your code to the model, which buys flexibility and costs predictability.

```mermaid
flowchart LR
    A["5. Chaining<br/>code fixes every step"] --> B["6. Routing<br/>code picks one branch<br/>from a model's label"]
    B --> C["7. Orchestrator<br/>the model writes the plan,<br/>code runs it"]
    C --> D["8. Supervisor<br/>the model picks<br/>every next step"]
    D --> E["9. Human in the loop<br/>a person approves<br/>the risky step"]
```

| Pattern | Steps known in advance? | Who picks the next step | Typical cost |
|---|---|---|---|
| Chaining (5) | Yes | Code | A fixed number of calls |
| Routing (6) | One choice, then fixed | Code, from a label the model gives | 2 calls |
| Orchestrator (7) | No, written at run time | Code, following the model's plan | 2 + one per subtask |
| Supervisor (8) | No | The model, every turn | 2 per agent turn, up to a cap |
| Human in the loop (9) | Any of the above | A person, at one point | Unbounded wait for a person |

**Read in this order: 5 → 6 → 7 → 8 → 9.** Start at the left of the diagram and move right only when the task
really varies at run time (see [core ideas](core-ideas.md), idea 5). All five are LangGraph4j graphs; if graphs are
new to you, read "Graphs in five lines" in [how the samples are built](how-the-samples-are-built.md) first.

---

## 5. Prompt chaining — `graph.PromptChainingGraph`

**The idea.** Split a task into a *fixed* sequence of small steps, each working on the previous step's output:
outline → draft → polish. Small prompts are easier for a model to follow than one big prompt. Between steps, a
*gate* written in plain code checks the intermediate result before passing it on.

**How the sample does it.**
- The `outline` node asks for 3–5 bullet points.
- The conditional edge `gate(state)` counts list items in code with `countPoints`, which accepts `-`, `*`, `•`, `1.`
  and `1)`.
- With 3 or more points, the graph continues to `draft` and then `polish`. Otherwise it retries the outline, and the
  retry prompt says what was wrong ("only 1 point(s)"). After `MAX_OUTLINE_ATTEMPTS` (2) it gives up instead of
  drafting from a bad outline.

```
START → outline → gate ─┬─ valid → draft → polish → END
           ↑            ├─ invalid, retry ┘
           └────────────┘
                        └─ invalid, limit → END
```

**The flow, step by step.**
For the topic "why agents chain small prompts":

1. **outline** asks for 3–5 bullet points. The model returns three `-` lines.
2. The **gate** (code, no model call) counts the list items: 3, which is enough, so the graph goes on.
3. **draft** gets only the outline and writes a draft that follows it.
4. **polish** gets only the draft and returns the final text.

Had the outline come back with one point, the gate would have sent it back to **outline** with "only 1 point(s)"
in the prompt, and after a second bad outline it would have ended the run rather than draft from it. Three calls on
the happy path, at most four.

**Going deeper.**
- *Why small steps beat one big prompt.* Each call has one goal, so instructions don't compete for the model's
  attention. Each intermediate result can be inspected and checked. Each step can also use its own temperature or
  model: low for the outline, higher for the prose.
- *What it costs.* Latency adds up, because the steps run one after another. Information can also get lost: a later
  step sees only what you pass it. If `polish` needs the original request, it has to be in `polish`'s prompt.
- *Gates catch errors where they are cheapest.* A bad outline caught by the gate costs one retry. Caught by a human
  after `polish`, it costs the whole run. This is idea 4, compounding errors, applied directly.
- *Why the retry prompt says what was wrong.* At low temperature the same prompt gives nearly the same reply, so a
  blind retry mostly reproduces the failure. Adding the error changes the input, which is the only thing that
  changes the output.

**What to look for.** The log lines `outline: attempt 1, 3 point(s)`, `draft: written`, `polish: done`.

**Try this.**
- Make the placeholder return a single-line outline on the first call and a good one on the second (for example with
  an `AtomicInteger`), and watch the retry with feedback. A placeholder that always returns a bad outline shows the
  give-up path instead.
- Add a `fact_check` step between `draft` and `polish`.

**In production.**
- Use gates in code wherever the check can be expressed in code: length, format, required sections, a JSON schema.
  They are free, fast and deterministic.
- Retrying with the identical prompt usually gets the identical answer, so say what was wrong.

---

## 6. Routing — `graph.RouterGraph`

**The idea.** Classify the input first, then send it to a specialist with its own focused prompt (or its own model,
or its own tools). Routing beats one do-everything prompt because each specialist prompt can be short and precise.

**How the sample does it.**
- `classify` asks for one word: billing, technical or general.
- `normalizeRoute` takes the model's reply and returns a label only when the reply names *exactly one* known route.
  A reply that names none, or several ("technical, not billing"), goes to `general`.
- Each specialist node prepends its own instructions from `SPECIALISTS`.

```
                  ┌─ billing ──┐
START → classify ─┼─ technical ┼→ END
                  └─ general ──┘
```

**The flow, step by step.**
For "I was charged twice this month":

1. **classify** asks for one word. The model replies "Billing".
2. `normalizeRoute` lower-cases the reply and looks for exactly one known label. It finds `billing`.
3. The conditional edge sends the state to the **billing** node, which prepends the billing specialist's
   instructions to the message and calls the model.
4. The specialist's reply is the answer, and the graph ends.

"The app shows error 500 on login" goes to **technical** the same way. A classifier reply such as "technical, not
billing" names two labels, so it goes to the safe default, **general**. Two calls per message, whatever the
route.

**Going deeper.**
- *Classification is the easiest job you can give a model.* The answer is one label from a short, closed list.
  Small, cheap models do it well, and that is where routing saves the most money: classify with a small model, then
  spend a big one only where it is needed. A classic text classifier or an embedding nearest-neighbour lookup can
  also do this job deterministically with no generation at all.
- *Why specialists win.* A do-everything prompt grows long and its rules start to conflict ("be brief", "explain
  in detail"). A specialist prompt is short and coherent. Each route can also get only *its* tools, which is least
  privilege per route: a billing question can never reach a tool that changes server settings.
- *Why "exactly one label".* A naive `contains` check on "technical, not billing" matches whichever label it tests
  first. Requiring exactly one known label turns ambiguity into the default route instead of a coin toss.
- *Choose the default for when it's wrong.* Misroutes are certain to happen, so make the default the route that does
  the least harm when it's wrong. A general assistant that can answer anything a little is a safer default than any
  specialist.

**What to look for.** Three demo queries, each printed with its route and its answer.

**Try this.**
- Add a `sales` route. It needs three edits: a `SPECIALISTS` entry (which adds the node and teaches `normalizeRoute`
  the label), the category list in the classifier prompt, and the conditional-edge map. A good refactor is to build
  the last two from `SPECIALISTS.keySet()`, so one entry is enough.
- Route by cost instead: easy questions to a small model, hard ones to a big one.

**In production.**
- Never let raw model output pick a code path. Map it onto an allow-list and have a default.
- Log the chosen route; misroutes are the most common bug in routed systems.

---

## 7. Orchestrator and workers — `graph.OrchestratorWorkersGraph`

**The idea.** Unlike prompt chaining, the steps aren't known in advance. An *orchestrator* call breaks the task into
subtasks **at run time**, a *worker* handles each subtask with only the context it needs, and a *synthesizer* merges
the results.

**How the sample does it.**
- The orchestrator's reply is parsed by `parsePlan`, which strips list markers, drops preamble lines such as "Here
  are the subtasks:", and keeps at most `MAX_SUBTASKS` (4). A plan with no usable line falls back to one subtask, the
  task itself, so the synthesizer is never asked to combine nothing.
- `NEXT_INDEX` in the state points at the next subtask. The `worker` node handles one subtask and advances the index.
- The conditional edge loops back to `worker` until all subtasks are done, then goes to `synthesizer`.
- `RESULTS` uses `appenderWithDuplicate`, so two workers that return the same text don't leave the results shorter
  than the plan.

```
START → orchestrator → worker ─┬─ subtasks left → worker
                                └─ all done → synthesizer → END
```

**The flow, step by step.**
For "Should a small team run LLMs locally or use a hosted API?":

1. **orchestrator** asks the model to break the task into subtasks. It replies with a numbered list of three.
2. `parsePlan` strips the numbers and any preamble line, and keeps at most 4 subtasks. `NEXT_INDEX` is 0.
3. **worker** handles subtask 0 ("List the costs of running a model locally"). Its prompt names the overall task
   for context but asks for this one subtask only, in at most three sentences. The worker appends the result and
   sets `NEXT_INDEX` to 1.
4. The edge sees subtasks left and loops back to **worker**, twice more.
5. With all three done, the edge goes to **synthesizer**, which gets every subtask and result and writes the final
   report.

The number of calls (here 5) depends on the plan, which isn't known until the first call returns. The
`MAX_SUBTASKS` cap keeps that number bounded.

**Going deeper.**
- *Open loop versus closed loop.* The orchestrator plans once and never looks back. That is *open-loop* control,
  like a toaster timer. Chapter 18 adds feedback: it replans after each step, which is *closed-loop* control, like a
  thermostat. Open loop is cheaper and predictable. Closed loop copes with surprises.
- *The plan bounds the result.* Workers can't fix a bad decomposition. Overlapping subtasks produce duplicated
  work that the synthesizer then has to reconcile. A missing subtask leaves a hole nobody notices. Most of the
  quality comes from the planning prompt.
- *Why isolated workers.* Each worker sees only its subtask. Prompts stay small, workers can't distract each other,
  and they could run in parallel (21) or on different models.
- *The cost is easy to predict.* One plan, *n* workers and one synthesis: *n + 2* calls, with *n* capped at
  `MAX_SUBTASKS`.

**What to look for.** The numbered list "subtask → result", then the combined report.

**Try this.**
- Make the placeholder plan 7 subtasks and watch the cap keep 4.
- The workers here run one after another. Real systems often run them in parallel because they are independent.

**In production.**
- Cap the plan size, because a verbose model can plan 30 subtasks and spend 30 calls.
- Give workers only the context they need; smaller prompts are cheaper and less confused.

---

## 8. Multi-agent supervisor — `graph.SupervisorGraph`

**The idea.** Several specialist "agents" (here, a researcher, a writer and a critic, each defined by a persona
prompt) share a scratchpad. A *supervisor* reads the scratchpad and decides who acts next, or says `FINISH`. Control
always returns to the supervisor, so the order is decided at run time, not fixed in code.

**How the sample does it.**
- `AGENTS` is an ordered list of `Agent(name, persona)` records. The graph adds one node per agent, each with an edge
  back to `supervisor`.
- The supervisor replies "NEXT: writer" or "FINISH". `parseNext` takes the first agent name or `finish` after `NEXT:`, so
  "NEXT: call the writer" and "**NEXT:** writer" both work. Anything else means finish.
- `MAX_TURNS` (6) stops a supervisor that never finishes.
- `WORK` keeps every contribution as "agent: output", duplicates included.

**The flow, step by step.**
For "Explain how to run Gemma locally":

1. **supervisor** sees an empty scratchpad and replies `NEXT: researcher`.
2. **researcher** adds two facts to the scratchpad as `researcher: ...`, and control returns to the supervisor.
3. **supervisor** sees the research and replies `NEXT: writer`. **writer** reads the scratchpad and adds a draft.
4. **supervisor** replies `NEXT: critic`. **critic** reads the draft and replies `LGTM`.
5. **supervisor** sees the critic's approval and replies `FINISH`. The answer is the latest `writer:` entry.

Seven calls, in an order the model chose at run time. If the supervisor never said FINISH, `MAX_TURNS` (6) would
end the run. Every prompt carries the whole scratchpad, so prompts grow with every turn.

**Going deeper.**
- *A supervisor is routing in a loop.* Each supervisor turn is chapter 6 again: classify the situation and choose a
  specialist. The difference is that the input is a growing scratchpad, and the route can be "done".
- *The "agents" are one model wearing different hats.* Each one is the same LLM with a different persona prompt.
  Multi-agent design is mostly about *separating instructions and context*, not about different minds. That's why
  one agent with tools is often enough.
- *The shared scratchpad has a price.* Every agent sees everything, which helps collaboration but makes prompts
  grow every turn. It also spreads mistakes and injected text: one agent's bad output reaches all the others.
  The supervisor's choices tend to get worse as the scratchpad grows.
- *Count the calls.* Each agent turn costs two calls, one for the supervisor and one for the agent. A handoff design
  (27) saves the supervisor's call at the cost of losing the global view.

**What to look for.** The scratchpad: researcher facts, the writer's draft, the critic's "LGTM". Then the turn
count (4) and the answer, which is the writer's latest draft.

**Try this.**
- Add a `fact_checker` agent: one list entry.
- Make the supervisor never say `FINISH`: the placeholder finishes as soon as the critic has spoken, so change the
  supervisor rules, not just the critic. Then watch `MAX_TURNS` end the run.

**In production.**
- Multi-agent systems are expensive and hard to debug. Use them when the roles really need different instructions
  or tools; otherwise one agent with tools is simpler.
- Always cap the turns, and keep the agent names on an allow-list.

---

## 9. Human in the loop — `graph.HumanApprovalGraph`

**The idea.** Before an agent does something irreversible or outward-facing, such as sending an email, spending
money or deleting data, *pause* and let a person approve or reject the action. The run must be able to stop, wait
indefinitely, and resume exactly where it left off.

**How the sample does it.** Two LangGraph4j features:
- a **checkpointer** (`MemorySaver`), which saves the state after every node, keyed by a *thread id*;
- `interruptBefore("human_review")`, which stops the run just before that node.

`run(...)` invokes the graph, which stops after `propose`. It then shows the proposal to a reviewer, records the
decision with `graph.updateState(config, Map.of(APPROVED, true/false))`, and resumes with `GraphInput.resume()`. The
edge after `human_review` goes to `execute` only if approved. Missing state means "not approved", so a forgotten
decision never triggers the action. `execute` runs `performAction` in code, and its result is what really happened.
The LLM is never asked to *say* the action succeeded.

```
START → propose → ⏸ human_review ─┬─ approved → execute → END
                                  └─ rejected → cancel ──→ END
```

A person can only approve what they can see. The proposal is the reply's one `ACTION:` line, read with
`llm.Replies` and normalised; text around it is dropped. With no such line, two of them or a blank one, the run ends
with "No valid proposal" and nobody is asked. The console prints the proposal with control and format characters replaced,
so it cannot erase or redraw the line, and rejects one over `MAX_PROPOSAL_CHARS` (500) instead of showing it cut.

**The flow, step by step.**
For "The staging site is slow, fix it":

1. **propose** asks the model for one line starting with `ACTION:`, for example `ACTION: restart the staging web
   server`. The checkpointer saves the state.
2. The graph reaches `human_review`, which has `interruptBefore`, so `invoke` *returns* with the state saved under
   the thread id. The run is paused; nothing is waiting in memory.
3. `run(...)` shows the proposal on the console: "The agent wants to: ...". The person types `y` or `n`.
4. The decision is written into the saved state with `updateState(config, Map.of(APPROVED, ...))`.
5. `invoke(GraphInput.resume(), config)` continues from the checkpoint. The edge after `human_review` goes to
   **execute** if approved, and to **cancel** otherwise.
6. **execute** performs the action in code and records what really happened ("Executed (simulated): ...").

Between steps 2 and 5 the run could wait for hours. With a durable checkpointer (chapter 43) it could even wait
across a restart.

**Going deeper.**
- *Approve before, not after.* Approval after an action is an audit, not a control. The interrupt has to sit
  *before* the node with the side effect.
- *Pausing makes the run durable.* The checkpointer saves the whole state at the pause, so in principle the process
  could exit and a different one could resume tomorrow. Time travel (23) uses the same mechanism.
- *Bind the approval to what was shown.* If the proposal can change between "shown" and "executed", the approval
  covers something the person never saw. This is a *time-of-check to time-of-use* bug. A hash of the proposal,
  stored with the approval and checked before `execute`, closes it.
- *Approval fatigue.* If every step asks for approval, people stop reading and click yes. Gate only the irreversible
  or outward-facing actions, and show exactly what will happen ("send this email to these 3 people"), not the
  model's reasoning.

**What to look for.** "Approve? [y/N]". Answer `y`, `n`, or press Ctrl-D, which counts as a rejection.

**Try this.**
- Let the reviewer edit the proposal before approving: update `PROPOSAL` with `updateState`.
- Swap `MemorySaver` for a persistent checkpointer, so the approval can come from a web page hours later.

**In production.**
- Bind the approval to the exact proposal that was shown.
- Default to "no".
- Log who approved what.
- Never let model text stand in for the result of an action.

---

## Check yourself

- For a task you care about, which of these five patterns would you pick, and why not a fully autonomous agent?
- In each pattern, where can the model's reply change the next step, and what does code do if the reply is
  unexpected?
- Why does chapter 9 already need a checkpointer?

**Next:** [Part 4, reasoning and planning](part4-reasoning.md): spend more calls to get better answers.
