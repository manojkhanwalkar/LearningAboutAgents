# Part 6 — Context engineering: keeping the prompt small as runs get long

[Guide home](README.md) · Previous: [Part 5, retrieval and memory](part5-retrieval-and-memory.md) · Next:
[Part 7, tools and multiple agents](part7-tools-and-agents.md)

The context window is an agent's only working memory: every call rebuilds the model's whole world from the prompt
(see [core ideas](core-ideas.md), idea 2). A short chat fits easily. A long tool-using run doesn't: old tool output,
instructions for every skill the agent might need, and the reading done for each subtask all pile into the prompt.
That costs tokens, slows every call, and makes the model attend less reliably to what matters. This part shows
three ways to keep the context small, each acting on a different source of bulk.

```mermaid
flowchart TB
    subgraph prompt["What fills a long run's prompt"]
        T["old tool results<br/>and steps"]
        I["instructions for<br/>every skill"]
        W["the reading done<br/>for each subtask"]
    end
    T -->|"33. compaction:<br/>clear, summarize, drop"| P["a prompt that fits<br/>the budget"]
    I -->|"37. skills: load<br/>instructions on demand"| P
    W -->|"34. sub-agents: do the<br/>reading in another context"| P
```

| Chapter | Acts on | When it runs | What it costs |
|---|---|---|---|
| 33. Compaction | History already in the prompt | When the prompt passes a budget | A summarizer call (tier 2), or nothing (tier 1) |
| 37. Skills | Instructions not yet needed | When the model asks to load one | One step per load |
| 34. Sub-agents | Work a subtask needs | Whenever the parent delegates | A child run per subtask |

**Read in this order: 33 → 37 → 34.** Chapter 11 (conversation memory, [Part 2](part2-dependable-calls.md)) is
the simplest form of the same idea, applied to chat turns.

---

## 33. Context compaction — `context.ContextCompactionAgent`

**The idea.** An agent resends its whole working history on every step, and in a tool-using run most of that
history is old tool output. Left alone, a long run outgrows its token budget, and then the context window, on
results the agent already acted on. *Compaction* shrinks that history in the middle of a task while keeping what the
agent still needs.

**How the sample does it.**
- The task is to find why checkout failed last night. `list_logs()` names four logs and `read_log(name)` returns
  about 2,300 characters each, with one clue buried in three of them.
- The loop is the text protocol from chapter 4: each reply is `ACTION: tool(arg)`, `NOTE: text` or `FINAL: answer`,
  read with `Replies.lineAfter`. `MAX_STEPS` (12) stops a model that never answers.
- The context is a list of `Entry` records. Before every call the prompt's size is estimated (characters ÷ 4, as in
  `ObservedLlm`). If it is over `BUDGET_TOKENS` (1,500), it is compacted in three tiers, stopping at the first tier
  that fits:
  1. **Clear.** Tool results older than the newest `KEEP_RECENT` (2) become stubs such as
     `[cleared: read_log(web) 2,271 chars; call it again if needed]`.
  2. **Summarize.** Every entry before the latest step goes to the model once, fenced, and comes back as one
     `Progress so far` entry, capped at 600 characters. A lone earlier summary is not summarized again.
  3. **Drop.** The summary is removed, with a warning. If even the latest step alone is over budget, the agent
     logs that and sends it anyway.
- `NOTE:` lines go to a separate notes list that is rendered in every prompt and never cleared or summarized (each
  note is capped at 300 characters when written, so one long note can't keep every prompt over budget). It is
  the agent's own scratchpad: clues survive even when the logs they came from are gone.
- `main` runs the task twice: at the normal budget, then at a tight one (760 tokens) that needs tiers 2 and 3.

**The flow, step by step.**
The task is to find why checkout failed. At the normal budget of 1,500 tokens:

1. **Steps 1–2**: `ACTION: list_logs()`, then `ACTION: read_log(web)`. Each result is appended to the trajectory.
   The prompt is about 150 tokens, then about 730 once the web log is in.
2. **Step 3**: the model writes `NOTE: Clue 1: checkout got 502s ...`. Notes go to their own list, which is
   rendered in every prompt and never compacted.
3. **Steps 4–6**: read the payments log, note clue 2, read the cron log. Three logs of about 2,300 characters each
   are now in the prompt.
4. **Before step 7** the prompt is estimated at about 1,950 tokens, over budget. **Tier 1** replaces every tool
   result except the newest 2 with a stub: `[cleared: read_log(web) 2,271 chars; call it again if needed]`. The
   prompt drops to about 1,400 tokens and fits, so tiers 2 and 3 don't run.
5. **Steps 7–8**: note clue 3, then `FINAL:` with the root cause, built from the three notes.

At the tight budget of 760 tokens, tier 1 isn't enough: tier 2 folds the older steps into one "Progress so far"
summary (one model call), and when even that doesn't fit, tier 3 drops the summary. The notes survive every tier,
so the answer is the same.

**Going deeper.**
- *Clearing is the cheapest tier, and it needs no model call.* A tool result is usually large, and the agent has
  already acted on it. A stub that names the call records that the call happened and lets the agent make it again,
  so the step can be recovered instead of being lost.
- *Summaries are lossy and cost a call.* The summarizer decides what matters without knowing what the agent will need
  next. That is why the notes list exists: the agent, which knows its own goal, writes down what to keep *before*
  anything is compacted.
- *Compare chapter 11.* Conversation memory compacts chat turns between a user and a model. This sample compacts the
  agent's own trajectory in the middle of a task, where almost all the bulk is tool output, so the first tier is
  different.
- *Context rot.* Long contexts don't only cost more. Models also attend less reliably to details buried in the middle
  of a long prompt, so a smaller, cleaner context can give better answers, not just cheaper ones.

**What to look for.**
- In the first run, step 7 drops from about 1,950 to 1,400 tokens with `tier 1 CLEAR`, and there are no summarizer
  calls.
- In the tight run, `tier 2 SUMMARIZE` appears first, then `tier 3 DROP`, and every step still ends under budget.
- The notes line and the answer are the same in both runs.

**Try this.**
- Set `KEEP_RECENT = 0`, run with a real model, and watch it re-read logs whose stubs it can see.
- Remove the notes from the prompt and run the tight budget with Ollama. Does the answer still name all three clues?
- Change the summarizer prompt to "keep only errors" and see what the agent loses.

**In production.**
- Compact at a fraction of the window (for example 70%), not at the edge, so one large tool result can't overflow it.
- Keep tool-call ids in the stubs so cleared results can be fetched again, and cap each tool result's size as well.
- Log compaction events (tier, tokens before and after), never the text that was dropped.

---

## 37. Skills and progressive disclosure — `context.SkillsAgent`

**The idea.** An agent can know how to do many things without paying for all of them in every prompt. A *skill* is a
folder of instructions (and optional extra files) with a one-line description. The agent's prompt lists only the
descriptions. The model loads a skill's full instructions when it decides it needs them, and reads the skill's
extra files only when those instructions say to. That is *progressive disclosure*, in three levels: description,
body, referenced file.

**How the sample does it.**
- Five skills live under `src/main/resources/skills/<name>/SKILL.md`: expense-policy, travel-booking, code-review,
  incident-report and brand-voice. Each file starts with frontmatter (`name:` and `description:` between two `---`
  lines), parsed with plain string handling and no YAML library. A skill missing either field, or whose `name:` is
  not its folder's name, is skipped with a warning; keying skills by folder keeps `READ` inside the skill it names.
  `skills/index.txt` lists the folders, because a classpath can't be listed reliably.
- The incident-report skill has an extra file, `template.md`, and its body says to read it before writing.
- The prompt lists `name: description` for every skill and the protocol: `LOAD: name`, `READ: name/file` or
  `FINAL: answer`. `MAX_STEPS` is 6 and `MAX_LOADS` is 3.
- `LOAD` appends the skill's body once; loading it again only adds a note. An unknown name gets an error listing the
  valid names.
- `READ` serves only a plain file name directly inside a skill's own folder, and only after that skill is loaded.
  `..`, absolute paths, nested folders and other skills' files are refused, and the model is told why. Files are cut
  at `MAX_FILE_CHARS`, with a note saying so, and a model-written name or path echoed in an error is cut short.
- Every step prints the prompt's estimated tokens next to what the first prompt would cost with all five bodies
  inlined.

**The flow, step by step.**
For "Write an incident report for yesterday's 40-minute checkout outage ...":

1. The first prompt lists only `name: description` for the five skills, about 230 tokens. Inlining all five
   skills' instructions would cost about 850.
2. The model replies `LOAD: incident-report`. Code appends that skill's `SKILL.md` body, fenced, to the prompt.
3. The body says "Use template.md from this skill ... READ it before writing", so the model replies
   `READ: incident-report/template.md`. Code checks the path (a plain file name inside that skill's own folder,
   skill already loaded) and appends the template.
4. The model replies `FINAL:` with a report that follows the template's headings: summary, timeline, impact, root
   cause, follow-ups.

Three steps, and the prompt only ever held the one skill and the one file the task needed. A request to read
`../expense-policy/SKILL.md` would come back as an error explaining why.

**Going deeper.**
- *The description decides whether a skill gets used.* The model sees nothing else until it loads the skill, so a
  vague description ("helps with documents") is never chosen, and two overlapping ones get confused. Write
  descriptions like tool descriptions: what the skill does and when to use it.
- *Compare chapter 26.* Tool retrieval picks tools *for* the model, by embedding similarity, before the call. Here
  the model itself decides what to load, after reading the task. Retrieval scales to thousands of entries; letting
  the model choose works well up to the number of descriptions that fit comfortably in a prompt.
- *Level 3 keeps big things out until needed.* Templates, reference tables and scripts can be large. Putting them
  behind `READ` means even a loaded skill stays cheap until the task needs its details.
- *This is how Claude skills work.* Claude Code and the Claude apps load skills the same way: a short description
  always visible, `SKILL.md` on demand, and bundled files read when the instructions point to them. This repo's own
  `.claude/skills/new-agent-example` is one.

**What to look for.**
- Step 1 sends about 230 tokens, against about 850 with every skill inlined.
- `LOAD: incident-report` adds the body; then `READ: incident-report/template.md` adds the template; then the answer
  follows the template's headings.

**Try this.**
- Give two skills overlapping descriptions (for example make brand-voice "write customer and incident text") and see
  which one a real model loads.
- Add a sixth skill and watch the first prompt grow by only one line.
- Ask the model to read `incident-report/../expense-policy/SKILL.md` and read the refusal it gets.

**In production.**
- Treat third-party skills as untrusted code and prompts: review them, pin their versions, and fence their text.
- Keep descriptions short and distinct, and test that the right skill loads for typical tasks (chapter 36's
  trajectory checks work well here).
- Log which skills load per task. A skill that never loads has a description problem, or isn't needed.

---

## 34. Sub-agents as tools — `multiagent.SubAgentAsTool`

**The idea.** A parent agent hands a self-contained task to a *child* agent that runs in its own fresh context and
returns only a short report. Whatever the child read along the way (search results, files, tool output) never
enters the parent's context. The parent's prompt stays small, and independent children can run at the same time.

**How the sample does it.**
- The task: "Compare the refund policies of our two plans and recommend one for a small team."
- The parent replies `DELEGATE: task`, `DELEGATE_ALL: task 1 | task 2` or `FINAL: answer`, for at most
  `MAX_PARENT_STEPS` (6) steps. It has no search tool of its own.
- Each child gets a new prompt holding only its task (fenced), the tool `search(query)` over a small handbook (the
  `KeywordRetriever` from chapter 12) and its own steps. It replies `ACTION: search(...)` or `REPORT: ...`, for at most
  `MAX_CHILD_STEPS` (5) steps.
- In both loops the first label in a reply decides the step: a model may write an action, invent its result and
  "finish" in one reply, so the action is run and the invented answer is ignored.
- A report is cut at `MAX_REPORT_CHARS` (600). A child that runs out of steps returns `INCOMPLETE:` with the document
  ids it found, and the parent sees that label. A child that throws, or isn't done within `CHILD_TIMEOUT`, also
  comes back `INCOMPLETE:`, so one failure doesn't lose the other reports. The parent stops waiting at the deadline
  even if a child ignores its interrupt; the child stops itself before its next step.
- `DELEGATE_ALL` runs its children on virtual threads, as in chapter 14, and returns their reports in task order. It
  takes at most 4 tasks.
- Each agent is wrapped in its own `ObservedLlm` (chapter 31). `main` prints, per child, the tokens it spent and the
  search-result characters it read, next to the characters the parent received.

**The flow, step by step.**
For "Compare the refund policies of our two plans and recommend one for a small team":

1. The **parent** sees the task and no reports yet. It replies
   `DELEGATE_ALL: Find the Starter plan's refund policy | Find the Team plan's refund policy`.
2. Two **children** start at the same time, each on its own virtual thread and each with a brand-new prompt that
   holds only its own task.
3. Each child replies `ACTION: search(...)`, gets two handbook entries (about 600 characters) and then replies
   `REPORT: ...` with a one-line summary and a citation.
4. The reports, about 120 characters each, are fenced and added to the parent's context, in task order. The search
   results never are.
5. The parent sees two reports and replies `FINAL: Pick Team ...`.

`main` prints each child's tokens next to the characters the parent received: roughly 390 tokens spent per child
against about 120 characters handed back.

**Going deeper.**
- *Context isolation is the point.* In chapter 8 agents share one scratchpad, and in chapter 27 they pass one
  conversation along, so every agent's prompt carries everyone's work. Here the parent pays only for the reports. Its context grows with the number of tasks, not with
  how much reading each task needed.
- *The report is a lossy interface.* The parent can't check the child's sources; it sees only what the child chose to
  write. Ask for citations (the sample asks for `[doc-id]`), and treat `INCOMPLETE:` as a signal to re-delegate or
  to say the answer is partial.
- *Parallel children save time, not tokens.* Two children cost about as much as one doing both tasks, but
  finish in about the time of one. That is worth it when tasks are independent. When one task needs another's
  answer, delegate them one after the other.
- *A sub-agent is a tool with a model inside.* From the parent's side it is called with an argument and returns a
  string, so all the tool rules apply: cap the result, fence it, set a timeout, and bound how many can run.

**What to look for.**
- Each child spends about 390 tokens and reads about 600 characters of search results, while the parent receives
  about 120 characters per child.
- The parent's own total stays near 420 tokens, even though the two children together read over 1,200 characters.

**Try this.**
- Raise `MAX_REPORT_CHARS` and have a child paste its search results into the report. Watch the parent's prompt grow
  and the isolation disappear.
- Run the same question through chapter 8's `SupervisorGraph` with a real model and compare total tokens.
- Make one child's task depend on the other's answer and see why `DELEGATE_ALL` is the wrong choice for it.

**In production.**
- Give children narrower tool sets than the parent: a research child doesn't need write tools.
- Give each child its own token budget (an `ObservedLlm` budget) as well as a step limit.
- Log each child's task, cost and outcome, so an expensive or failing delegation shows up on its own.

---

## Check yourself

- What fills an agent's context on a long run, and which of the three techniques acts on each source?
- Compaction tier 1 needs no model call; tier 2 does. Why is the cheaper tier tried first?
- A sub-agent's report is a lossy interface. What does the parent lose, and how does the sample make up for it?

**Next:** [Part 7, tools and multiple agents](part7-tools-and-agents.md): tools from other servers, tools the model
writes, and agents that hand work to each other.
