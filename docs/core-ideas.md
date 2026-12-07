# Core ideas that run through every chapter

[Guide home](README.md) · Previous: [how the samples are built](how-the-samples-are-built.md) · Start reading:
[Part 1, foundations](part1-foundations.md)

Numbers in parentheses are chapter numbers; the [chapter map](README.md#chapter-map) says which part each one is in.

The 46 chapters are variations on a handful of ideas. Once you can see these, each new pattern reads as a
recombination of them rather than something to memorise.

**1. The model predicts text; it doesn't look things up.** An LLM turns the prompt into tokens, computes a
probability for every possible next token, picks one, appends it, and repeats. Three consequences follow:
- Everything the model "knows" in a call comes from one of two places: its *weights* (frozen at training time,
  fuzzy, impossible to cite) or the *prompt* (fresh, specific, checkable). RAG (12, 15, 16), memory (11, 17) and
  tool results (2, 4, 25) are all ways of moving knowledge out of the weights and into the prompt.
- A fluent wrong answer and a right one come out of the same process. Confident tone tells you nothing.
- Each token is conditioned on the tokens before it, so an early mistake is carried forward rather than noticed.
  Self-consistency (14), Reflexion (19) and Tree of Thoughts (20) all exist to escape that.

**2. The context window is the only working memory.** The model is stateless: every call rebuilds its whole world
from the prompt. So most of agent design is *context engineering*, which means deciding what goes into the prompt, in
what order, fenced how, and what gets left out. More is not better. Every token costs money and time, and models
pay less attention to the middle of long prompts than to their start and end ("lost in the middle", Liu et al.,
2023). Chapters 11, 15, 17, 26 and 31 are about keeping the context small and relevant.

**3. Checking is easier than generating.** Confirming that `13 - 9 = 4` is trivial; finding the path to 24 is not.
Confirming that JSON parses is trivial; writing a correct review summary is not. This *generator–verifier gap* is
behind most reliability patterns: let the model generate, and put a checker after it. The stronger the checker, the
more a retry loop is worth. In order of strength:

| Checker | Example chapters | Why it is that strong |
|---|---|---|
| Code that computes the answer | 19 (`checkPrimes`), 20 (`parseStep`) | Exact and repeatable |
| Code that checks the shape | 5 (gate), 10 (schema), 6 (allow-list) | Exact, but blind to meaning |
| A separate model call as judge | 16 (grader), 28 (judge), 29 (LLM judge) | Understands meaning, has biases |
| The same model critiquing itself | 3 (reviewer), 30 (self-rated confidence) | Shares the generator's blind spots |

**4. Errors compound.** If each step of a run is right 95% of the time, a 10-step run is fully right only about 60%
of the time (0.95¹⁰ ≈ 0.60). Long autonomous runs fail for this reason, not because any one step is bad. The
remedies recur throughout the guide: use fewer steps, check between steps so an error is caught at step 2 rather
than step 10 (5, 16), replan when reality diverges (18), and put a person in front of irreversible steps (9).

**5. Choose the least autonomy that does the job.** The patterns sit on a spectrum of who decides what happens next:

```
fixed steps ──── code picks a branch ──── model plans within limits ──── model decides every step
 chaining (5)      routing (6)              orchestrator (7), plan (18)    ReAct (4), supervisor (8), handoffs (27)
```

Moving right buys flexibility and pays for it with predictability, cost, latency and testability. Anthropic's
*Building effective agents* (2024) draws the same line between *workflows*, where code fixes the path, and
*agents*, where the model chooses it. Start at the left and move right only when the task really varies at run time.

**6. The model proposes; code decides.** Treat model output like user input, as untrusted text to be parsed and
checked. In every sample, a route is mapped onto an allow-list with a safe default, a loop has a hard cap, and the
result of an action comes from code, never from the model saying it happened. Untrusted text going *into* the
prompt (from users, documents, tool results, memory or other agents) is fenced and escaped. Fencing lowers the risk
but can't remove it: a model reads instructions and data through the same channel, which is the root cause of
prompt injection. That is why the real defence is limiting what the agent *can* do.

**7. Cost is calls × tokens; latency is calls in sequence.** You can price any pattern on paper before running it:
count the model calls per request, estimate each prompt's size, and note which calls have to wait for each other.
Calls in sequence add up their latency. Parallel calls (14, 21) add load on the server but not wall-clock time. Loops
that resend a growing transcript (4, 8) cost more than their call count suggests, because each prompt is longer than
the last.
