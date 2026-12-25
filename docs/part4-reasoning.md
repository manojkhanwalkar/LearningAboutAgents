# Part 4 — Reasoning and planning: spending calls to get better answers

[Guide home](README.md) · Previous: [Part 3, workflow patterns](part3-workflows.md) · Next:
[Part 5, retrieval and memory](part5-retrieval-and-memory.md)

A model generates its answer left to right, one token at a time, and never goes back. An early mistake is carried
forward instead of noticed (see [core ideas](core-ideas.md), idea 1). The techniques in this part get around that by
spending more model calls: look at more than one answer, plan before acting, learn from a failed attempt, or search
through options. Each one is worth its cost only on problems where a single pass often goes wrong.

```mermaid
flowchart TD
    Q["A hard problem"] --> S14["14. Self-consistency<br/>answer N times, vote<br/>(Part 2)"]
    Q --> P18["18. Plan-and-execute<br/>plan, do one step,<br/>rewrite the rest"]
    Q --> R19["19. Reflexion<br/>try, get a verdict,<br/>write a lesson, retry"]
    Q --> T20["20. Tree of Thoughts<br/>propose steps, rate them,<br/>keep the best few"]
    Q --> B91["91. Thinking budgets<br/>how much to reason,<br/>and where"]
```

| Technique | What it fixes | Calls per run | Needs |
|---|---|---|---|
| Self-consistency (14) | One unlucky line of reasoning | N (parallel) | An answer you can compare |
| Plan-and-execute (18) | Acting without a plan, or with a stale one | ~2 per step | Steps that reveal new information |
| Reflexion (19) | Repeating the same mistake | 2 per failed attempt (try, reflect), plus a check in code | An objective checker |
| Tree of Thoughts (20) | Committing to a bad first step | Many per depth | A way to rate partial solutions |
| Thinking budgets (91) | Answering too fast, or thinking far past what pays | 1 to 2 per question, with a cap on thinking tokens | A checker, to learn where the budget stops paying |

**Read in this order: 14 (in Part 2) → 18 → 19 → 20 → 91.** The common thread is the generator–verifier gap
([core ideas](core-ideas.md), idea 3): every technique here works better the stronger its checker is, and
Reflexion and Tree of Thoughts use code as the checker.

---

## 18. Plan-and-execute with replanning — `reasoning.PlanExecuteGraph`

**The idea.** Chapter 7 planned once and then executed blindly. In the real world a step often reveals something
that changes the plan: you call the restaurant and it's closed. *Plan-and-execute with replanning* writes a plan,
does **one** step, and then asks the model to rewrite the *remaining* plan in light of what it learned, or to
declare the goal met.

**How the sample does it.**
- `planner` writes a numbered plan, parsed by `TextLists.items` and capped at `MAX_PLAN_STEPS` (5).
- `executor` does only the first step and records "step → result" in `PAST_STEPS`.
- `replanner` sees the goal, everything done so far and the old remaining steps. It replies either `FINAL: <answer>`
  or a new numbered list of remaining steps. Each plan version is kept in `PLAN_HISTORY`, so you can see how the plan
  changed.
- `afterReplan` routes on: an answer goes to END; otherwise more steps go back to `executor`; and an empty plan, or
  `MAX_STEPS` (6) executed, goes to `finish`, which always writes a summary answer, so a run never ends with nothing.

```
START → planner → executor → replanner ─┬─ FINAL: answer → END
                     ↑                  ├─ new plan → executor
                     └──────────────────┘
                                        └─ plan empty / step limit → finish → END
```

**The flow, step by step.**
For "Organise a team lunch for 8 people this Friday":

1. **planner** writes three steps: ask about dietary needs, book Steak Corner for 8, send the invite.
2. **executor** does only step 1. Its result, "Two of the eight people are vegan", is recorded in `PAST_STEPS`.
3. **replanner** sees the goal, the result and the old remaining steps. A steak house no longer fits, so it writes a
   new plan: book Green Fork (good vegan options), then send the invite. The old plan is kept in `PLAN_HISTORY`.
4. **executor** books Green Fork; **replanner** cuts the plan to "send the invite"; **executor** sends it.
5. **replanner** sees "Invite sent" and replies `FINAL: Lunch for 8 is booked at Green Fork ...`. The edge goes to
   `END`.

A plan made once at the start (chapter 7) would have booked the steak house. If the steps had run out or
`MAX_STEPS` (6) been reached first, **finish** would have written an answer from what had been done.

**Going deeper.**
- *Why plan at all.* ReAct (4) decides one step at a time and never looks ahead. An explicit plan gives lookahead,
  something a person can review *before* anything runs, and a commitment the next steps can be held to.
- *Replanning is a feedback controller.* After each step the replanner compares where things are with where they
  should be and corrects course. It costs a call per step, which is chapter 7's open-loop/closed-loop trade made
  concrete.
- *A cheaper variant.* Replan only when a step's result is surprising, and otherwise follow the existing plan. That
  saves most of the replanning calls when the plan is good.
- *Plan drift.* Over several rewrites a model can quietly drop part of the goal. Repeating the original goal in
  every replan prompt, as this sample does, anchors it.

**What to look for.**
- Plan v1 books "Steak Corner".
- The first step finds that two people are vegan.
- Plan v2 switches to "Green Fork". Two steps later the replanner says `FINAL:`.

**Try this.**
- Make the booking step fail ("Green Fork is full") and write a replanner rule that recovers.
- Compare the number of model calls with chapter 7: replanning costs one extra call per step.

**In production.**
- Replanning is what makes long tasks robust, but each step now costs two calls (execute and replan). Cap the steps.
- Keep the past-steps list compact, because it grows with every step.

---

## 19. Reflexion — `reasoning.ReflexionGraph`

**The idea.** Reflexion (Shinn et al., 2023) is learning from failure, *in words*. After a failed attempt the model
writes a short lesson ("15 is not prime, check for divisors"), and every later attempt is shown all the lessons so
far. The key ingredient is an **objective judge**, here a checker in code, so the agent learns from facts rather
than from its own opinion.

**How the sample does it.**
- The task: list three primes above 10, in ascending order.
- `checkPrimes` checks, in plain Java: exactly three whole numbers, each above 10, each prime, strictly ascending. It
  returns a precise error message.
- `attempt` lists every lesson so far in the prompt. `check` runs the checker and logs the verdict. On failure,
  `reflect` turns the error into one general lesson.
- `MAX_ATTEMPTS` (3) caps the loop.
- `run(..., priorLessons)` starts a new task with lessons from earlier tasks. This is the "memory" half of Reflexion:
  lessons outlive the task.

```
START → attempt → check ─┬─ passed / attempt limit → END
           ↑             └─ failed → reflect ─┐
           └──────────────────────────────────┘
```

**The flow, step by step.**
For "list three primes above 10, in ascending order":

1. **attempt** (no lessons yet): the model answers "11, 15, 13".
2. **check** runs `checkPrimes` in code: 15 is not prime. The verdict is logged.
3. **reflect** turns the error into a general lesson: "Check every number for divisors; odd numbers like 15 can
   still be composite."
4. **attempt** sees that lesson and answers "13, 11, 17". **check**: all prime, but not ascending.
5. **reflect** adds a second lesson: "Sort the numbers from smallest to largest before answering."
6. **attempt** sees both lessons and answers "11, 13, 17". **check** passes, and the graph ends.

Three attempts, the `MAX_ATTEMPTS` limit. The lessons are plain text, so they can be saved and passed to the next
task (`run(..., priorLessons)`): that is the "learning" in Reflexion, and it happens without changing the model.

**Going deeper.**
- *Learning without training.* The paper calls this *verbal reinforcement learning*. No weights change: the lesson
  text is what is learned, and it lives in the prompt. It is cheap and readable, but it is limited by how much fits
  in context and by how well the model follows its own advice.
- *Why lessons beat raw errors.* "15 is divisible by 3" fixes one attempt. "Check each number for small divisors"
  fixes a class of mistakes and carries over to a new task. The reflection step turns a specific error into a
  general rule.
- *Why the judge must be objective.* If the model grades itself, it can accept a wrong answer, or "learn" a wrong
  lesson from a right one. Then the loop makes things worse with confidence. Reflexion's reported gains are
  largest where tests or environments give real feedback.
- *Lessons need housekeeping.* They accumulate, they can contradict each other, and they can over-fit one task.
  Treat them like stored memory (17): cap them, merge them, and retire ones that stop helping.

**What to look for.**
- Attempt 1 includes 15 ("15 is not prime").
- Attempt 2 has right numbers in the wrong order.
- Attempt 3 passes. You will see two lessons, each fixing one mistake.

**Try this.**
- Pass the lessons from one run into a second, similar task and see it pass first time.
- Replace the checker with an LLM judge and notice how much less reliable the loop becomes.

**In production.**
- Reflexion shines where a reliable checker exists: unit tests for code, a schema for data, a simulator for plans.
- Keep the lessons list short, or summarise it, because it is in every prompt.

---

## 20. Tree of Thoughts — `reasoning.TreeOfThoughtsAgent`

**The idea.** A chain of thought commits to one line of reasoning, and if an early step is wrong, everything after it
is wasted. *Tree of Thoughts* (Yao et al., 2023) explores several partial solutions at once: generate a few next
steps, evaluate how promising each one looks, keep the best, and repeat. It is search, with the model as both the
move generator and the evaluator.

**How the sample does it** on the Game of 24 (use 4, 9, 10 and 13 with + − × ÷ to make 24):
- **Propose.** For each kept position, the model suggests up to `MAX_PROPOSALS` (5) steps like "10 - 4 = 6".
- **Verify.** `parseStep` re-computes each step in code. The operands must be available numbers, the claimed result
  must be right, and division must be exact. The placeholder deliberately proposes "9 * 10 = 99", which is rejected.
- **Rate.** The model rates each new position as "sure" (3), "likely" (2) or "impossible" (0, pruned). Positions with
  the same numbers, reached by different paths, are rated once.
- **Select.** The best `BEAM_WIDTH` (2) positions go on to the next depth. After three steps one number is left, and
  code checks whether it is 24.

**The flow, step by step.**
For the numbers 4, 9, 10 and 13:

1. **Depth 1, propose.** For the start position {4, 9, 10, 13}, the model proposes up to 5 steps, such as
   "13 - 9 = 4", "10 - 4 = 6" and "9 * 10 = 99".
2. **Verify.** `parseStep` recomputes each step in code. "9 * 10 = 99" is wrong and is dropped; the others produce
   new positions, such as {4, 4, 10} and {6, 9, 13}.
3. **Rate.** The model rates each new position: can 24 still be reached? "sure" scores 3, "likely" 2, "impossible"
   0 (pruned). A position reached by two paths is rated once.
4. **Select.** The 2 best positions (`BEAM_WIDTH`) survive; the rest are dropped.
5. **Depths 2 and 3** repeat propose → verify → rate → select from the survivors. After three steps each position
   is a single number, and code checks whether it is 24. The winning path is, for example, 13 − 9 = 4,
   10 − 4 = 6, 4 × 6 = 24.

The model is never trusted with arithmetic: it suggests moves and judges promise, and code checks every step.

**Going deeper.**
- *It is classic search with a model inside.* The states are partial solutions, proposing is the move generator,
  and rating is the heuristic. Beam search with width 1 is ordinary chain of thought. Wider beams, breadth-first or
  depth-first search with backtracking are all options.
- *What search adds.* A model writing left to right can't take back a bad early step. Search keeps alternatives
  alive, so a mistake at depth 1 doesn't doom the whole attempt.
- *The ratings are fallible.* A mis-rated position can prune the branch that held the answer. Beam width is
  insurance against rating errors: wider is more robust and more expensive.
- *Merging equal positions saves calls.* Different move orders often reach the same numbers (`10 - 4` then `13 - 9`,
  or the reverse). Rating each distinct position once removes those repeats.
- *Where it pays.* Search pays off when a cheap, exact verifier exists to check the end result (here, "is it 24?").
  Without one, you are searching on the model's opinion all the way down.

**What to look for.** One trace line per depth, showing how many steps survived verification and which positions were
kept with their scores, then the solution: `10 - 4 = 6`, `13 - 9 = 4`, `4 * 6 = 24` (the first two in either order).

**Try this.**
- Set `BEAM_WIDTH` to 1, which is a plain greedy chain, and find a puzzle where that fails but width 2 succeeds.
- Count the model calls; search is expensive.

**In production.**
- Tree search multiplies cost: proposals × positions × depth. Use it for hard problems with a cheap verifier (puzzles,
  code that must compile, plans that a simulator can check).
- Let code do everything code can do: verification, bookkeeping and the final check.

---

## 91. Thinking budgets — `reasoning.ThinkingBudget`

**The idea.** Letting a model reason before it answers usually helps on multi-step problems, and the reasoning is
paid for in tokens. The harness, not the model, decides how much thinking to allow, where it happens (before the
answer, or between tool calls) and whether old thinking stays in the context. The sample runs the same eight
questions (six arithmetic word problems and two small scheduling puzzles, each answer computed in code) in five
ways and prints accuracy and mean tokens for each.

**How the sample does it.**
- **`direct`.** The model answers at once: `ANSWER: <number>`.
- **`think`.** The model writes `THINK:` lines, then `ANSWER:`. `ThinkingBudget.parse` reads the answer only from
  the `ANSWER:` line. A reply with no answer label has no answer and counts as wrong: the thinking is never shown or
  used as the answer.
- **`think tool`.** The model may reply `CALL think: <thought>` up to 4 times before it answers. The tool only
  records the thought. The thought is untrusted text, so it goes back into the prompt flattened to one line, capped
  at 400 characters and escaped inside a `<thought>` tag. A reply with neither a call nor an answer stops the run.
- **`budget 50`, `200`, `800`.** Call 1 asks for thinking only. Code cuts it to the budget (one token is about four
  characters), and call 2 gets the cut thinking, flattened, fenced and escaped, and must answer. The cost counted
  is the tokens kept plus the answer, which is what a generation stopped at the cap would cost. The sample cuts
  after call 1 returns, so a real model still generates its whole thinking; to save those tokens, cap the
  generation too (Ollama's `numPredict`).
- **`native`.** The pinned LangChain4j (1.22.0) does expose Ollama's own thinking mode: the builder has `think(true)`
  and `returnThinking(true)`, and the reply carries the reasoning in `AiMessage.thinking()`.
  `OllamaConfig.thinkingModel()` turns both on; set `THINKING_MODEL` to a model that supports it (for example
  `qwen3`). It is the fifth row. The sample builds it only behind `LLM_BACKEND=ollama`; by default a scripted
  stand-in fills the row.
- **Keeping only the last turn's thinking.** `contextSize` compares a conversation that keeps all thinking with one
  that keeps thinking only for the last turn, and the sample prints the tokens saved.

```mermaid
flowchart LR
    Q["Question"] --> D["direct<br/>ANSWER"]
    Q --> T["think<br/>THINK, ANSWER"]
    Q --> TT["think tool<br/>CALL think x N, ANSWER"]
    Q --> B["budget N<br/>THINK, cut at N,<br/>then ANSWER"]
    Q --> N["native<br/>server-side thinking"]
    D --> C["check against<br/>computed truth"]
    T --> C
    TT --> C
    B --> C
    N --> C
```

**The flow, step by step.** A scripted run (the placeholder model, no Ollama), not a measurement:

```
Token counts are estimates (4 characters per token); budget rows count only the thinking kept, as if generation stopped at the cap.
direct       accuracy 6/8 (75%)  mean tokens 3.0
think        accuracy 8/8 (100%)  mean tokens 62.3
think tool   accuracy 8/8 (100%)  mean tokens 25.5
budget 50    accuracy 7/8 (88%)  mean tokens 50.4
budget 200   accuracy 8/8 (100%)  mean tokens 62.3
budget 800   accuracy 8/8 (100%)  mean tokens 62.3
native       accuracy 8/8 (100%)  mean tokens 62.3
Context after 8 turns: 649 tokens with all thinking, 246 with only the last turn's (saved 403, 62%)
```

1. **Direct** misses questions 7 and 8, the two scheduling puzzles, at a cost of 3 tokens each.
2. **Think** gets all eight at about twenty times the tokens.
3. **The think tool** also gets all eight for fewer tokens here, because the scripted thoughts are short.
4. **Budget 50** cuts question 7's thinking (it needs about 120 tokens) and misses it again. Question 8 needs only 40, so
   the same cut does no harm. Budgets 200 and 800 are identical: nothing was cut at 200, so the extra room was
   never used.
5. **The context line** shows the cost of keeping every turn's thinking: 403 of 649 tokens are old thinking that
   later turns do not need.

**Going deeper.**
- *More thinking stops paying once the question is solved.* The accuracy column flattens after 200 tokens while a
  budget is still a ceiling. A budget is insurance against a model that rambles, not a target.
- *Where the thinking goes matters.* Thinking before the answer helps a problem that is hard as a whole. A think tool
  helps when the problem is a series of tool results to digest, since the reflection lands after the evidence.
- *A cut thought is a guess.* Truncation can stop the model before it reaches the answer; the second call then
  answers from half a thought. That is why the sample reports what was cut.
- *Old thinking is mostly dead weight.* Keeping the last turn's thinking helps the next step continue; older
  thinking is rarely read again but is paid for in every later call.

**What to look for.** Accuracy rising from `direct` to the thinking rows, then flat; `budget 50` missing exactly one
question; `budget 200` and `budget 800` costing the same; and the context line.

**Try this.**
- Change a need in `NEEDED` so that question 6 needs 60 tokens, and see `budget 50` miss two.
- Allow only one think-tool call (`MAX_THINK_CALLS`) and watch both scheduling puzzles fail.

**In production.**
- Pick the budget from a measured accuracy-and-cost curve on your own questions, as the table does, not from a
  default.
- Treat thinking as untrusted text: do not show it as the answer, escape it when it goes back into a prompt, and
  cap its size.
- Hosted thinking models count thinking tokens as output tokens, so a budget that caps the generation is also a
  cost cap.

**Honest limits.** The token counts are an estimate (four characters per token) and the placeholder's thinking
lengths are scripted, so the run shows the harness, not how a model behaves. The native row in the scripted run is
a stand-in; its real behaviour, and which models support thinking, depend on the Ollama model you pick, and this
sample has not been run against one. The think tool echoes the thought and does no work of its own, and the sample has no other tools, so the
thoughts come before the answer rather than between real tool results.

---

## Check yourself

- What does each technique cost in model calls, and what kind of problem justifies that cost?
- Which of the three has the strongest checker, and why does that matter for how well it works?
- Chapter 18's replanner and chapter 7's orchestrator both write plans. What can the replanner do that the
  orchestrator can't?
- In the scripted run `budget 200` and `budget 800` cost the same. Why, and what does that say about choosing a
  budget?
- Why is a reply with thinking but no `ANSWER:` line scored as wrong instead of reading the answer out of the
  thinking?
- Why keep only the last turn's thinking in the context, and what is lost by doing so?

**Next:** [Part 5, retrieval and memory](part5-retrieval-and-memory.md): get the right knowledge into the prompt.
