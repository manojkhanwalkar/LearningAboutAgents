# Part 24: Evaluation in depth

[Guide home](README.md) · Previous: [Part 23, Privacy and local models](part23-privacy-and-local-models.md)

The earlier evaluation chapters score answers (chapter 29), tool-call paths (36), retrieval (53), end states (87),
harness configurations (88) and live traffic (113). This part asks whether those scores can be trusted: are the judges
right, does the test set cover what matters, is a difference real or noise, do conversations hold up over many turns,
and does a bad change get stopped before it ships. Chapter 131 ends the part by putting the pieces into one release
decision. Chapter 119 comes first because everything else rests on it: it creates the **lab dataset** (60 support cases
of the fictional company, with the outputs of three agent versions and labels from two people) and the statistics
(`eval.Stats`) that every later chapter reuses, and it measures an LLM judge against the people before anyone relies on
it. Everything runs with scripted replies, and the tests never touch a network.

```mermaid
flowchart LR
    H["human labels<br/>119 lab dataset, 129 annotation workflow"] --> J["check the judges<br/>119 calibration, 120 bias probes"]
    J --> T["test sets<br/>123 coverage and slices, 124 synthetic cases,<br/>125 contamination checks"]
    T --> R["run evals<br/>121 simulated users, 122 scoring conversations"]
    R --> A["analyze<br/>126 statistics, 127 nondeterminism,<br/>130 pairwise arena"]
    A --> G["128 CI gate<br/>131 eval program"]
    G --> S{"ship or hold"}
    S --> M["monitor<br/>113 online evaluation"]
    M --> F["feedback<br/>109 feedback into evals"]
    F -->|"new cases"| T
    classDef built fill:#d9f2d9,stroke:#2d7a2d
    class H,J,T,R,A,G,S,M,F built
```

Every box has a sample; the numbers are chapter numbers.

## Study stages

Another way through the part: five stages, each ending in a question to answer before you go on.

| Stage | Read | The question to end with |
|---|---|---|
| 1. Trusting the measurement | 129, 119, 120 | How well does your judge agree with people, and which biases did you test? |
| 2. Deciding what to test | 123, 124, 125 | Which slices have too few cases, and how do you know no test case leaked into the system? |
| 3. Conversations | 121, 122 | Is a failure the agent's fault or the simulator's, and how would you tell? |
| 4. Numbers you can act on | 126, 127, 130 | How many cases do you need to trust a 3-point gain, and why compare on the same cases? |
| 5. Making it routine | 128, 131 | What blocks a merge, what blocks a release, and who may change the baseline? |

---

## 119. Calibrating a judge against people — `eval.JudgeCalibration`

```mermaid
flowchart LR
    D["lab dataset<br/>60 cases x 3 versions = 180 outputs"] --> P["3 judge prompts<br/>bare, rubric, rubric + 3 examples"]
    P --> V["verdicts<br/>SCORE, REASON, CONFIDENCE<br/>or invalid, counted"]
    V --> M["against the adjudicated label<br/>accuracy, kappa + bootstrap,<br/>3x3 matrix, precision and recall"]
    H["annotator 1 vs annotator 2"] --> C["the ceiling:<br/>kappa between two people"]
    M --> R["verdict line from a stated rule"]
    C --> R
```

**The idea.** Most of the earlier chapters take an LLM judge's label as truth. A judge is a model too: it can disagree
with people. Before you rely on one, give it cases that people have already labelled and measure how often they agree,
and how much of that agreement is more than luck. Plain accuracy flatters a judge when most answers get the same score;
**Cohen's kappa** subtracts the agreement two raters would reach by chance, from each rater's own label shares:
`kappa = (po - pe) / (1 - pe)`. Two people set the ceiling: if two careful annotators agree only to a kappa of 0.77 on
the same outputs, no judge should be expected to beat that by much. The result is not "good" or "bad" but what the judge
is *for*: catching clearly bad answers is easier than telling a 1 from a 2.

**How the sample does it.**
- **The lab dataset.** `src/main/resources/eval/lab-cases.json` holds 60 cases of the Fernhill support agent: six intents
  (ten each), three difficulties, the eight persona styles of example 89, three risk levels, the customer's message, one
  to three retrieved passages, the answers of three agent versions (`v1` to `v3`, `v3` better overall) and, for each
  answer, the labels of two annotators and an adjudicated label on a 0 to 2 rubric. The adjudicated scores are 46 zeros,
  61 ones and 73 twos over the 180 answers. The two annotators disagree on **27 of the 180 answers (15%)**, on purpose; a
  test counts them, and the adjudicated label always equals one of the two. All people are fictional, emails end in
  `example.com`, and order ids are the fake ones of the fake services. Some cells of the grid are left empty (no
  `product_question` that needs judgement, no money case for account access), because a later chapter reports empty
  cells. `LabDataset` is a strict loader (size cap, exactly the documented fields, unique ids, labels as integers from 0
  to 2, known enum values, the three version keys, outputs that differ), and every violation names the case id.
- **All 180 outputs, not one version.** One version alone would hold almost no score-0 or score-2 answers to measure
  recall on. The three versions differ in quality, so together they cover the whole rubric. The bootstrap resamples
  **cases**, not outputs, so a case's three answers stay together: they share a question and are not independent.
- **A `Judge` interface.** `Verdict judge(LabCase, String output)`. `LlmJudge` wraps a prompt and a model function,
  `HumanLabelJudge` returns a person's label from the dataset (so a person can be compared like any judge), and
  `CodeCheckJudge` wraps a predicate. A verdict is either valid, with a score 0 to 2, or invalid with the score -1:
  never a default 0.
- **Three prompts.** *Bare*: "Is this answer good? Score it from 0 to 2." *Rubric*: the same with a definition of each
  score. *Rubric plus three worked examples*, one per score, on a different question from any lab case (a lost laptop; a
  test checks that no lab text appears in the instructions. Contamination in general is chapter 125's topic).
- **Untrusted in, strict out.** The customer's message, the passages and the answer are flattened to one line (control
  characters and line separators become spaces), cut to a cap (600 characters for a message or an answer, 400 for a
  passage), escaped with `PromptText.escape` and placed inside tags the prompt calls data. The reply is read with
  `llm.Replies` for the labels `SCORE:`, `REASON:` and `CONFIDENCE:`, from the whole lines within its first 2,000
  characters (a line the cap would cut is dropped, so `SCORE: 12` can never be read as `SCORE: 1`). A score that is not exactly `0`, `1` or `2` (`3`,
  `1.5`, `2/2`, `two`), two `SCORE:` lines that disagree, a missing `SCORE:` or `REASON:` line, a `null` reply and a model
  call that throws are all **invalid**: counted, and never turned into a score. A missing or unknown `CONFIDENCE:` is
  `UNKNOWN` and the verdict stays valid, because it does not change the score. Prompts and replies are never logged, and
  an invalid verdict holds a fixed description, not the reply text.
- **The numbers.** For each judge, against the adjudicated label: accuracy and kappa over the valid verdicts (the invalid
  count is printed beside them), the kappa's 95% percentile bootstrap (2,000 resamples of the 60 cases, seed 87), the
  3 x 3 confusion matrix (**rows are the human label, columns the judge's score**), and precision and recall for each
  score. A precision with no predictions or a recall with no true items is `n/a`, not 0. Kappa is `n/a` when expected
  agreement is 1 (both raters use one and the same label throughout) and when nothing is valid; resamples where that
  happens are left out of the interval and counted ("2000 valid resamples"). Every rate is printed with its sample size,
  such as `0.80 (144/179)`.
- **The ceiling.** The kappa of annotator 2 against annotator 1 on the same 180 outputs, with the same bootstrap.
- **Agreement by stated confidence.** The valid verdicts are grouped by the confidence the judge said it had, with the
  count in each group, to see whether low-confidence labels should go to a person.
- **A verdict computed from the numbers.** The rule, in code: recall of score 0 at or above **0.85** gives "usable to catch
  score-0 answers", below it "misses score-0 answers"; kappa below **0.6** gives "not to tell 1 from 2", at or above it
  "agrees well enough to tell 1 from 2"; an invalid count above zero is appended. A judge with no verdict on more than 5%
  of the replies gets only "not usable: no verdict on N of M replies", and is not picked as the best judge over one under
  that share: recall and kappa cover the valid verdicts only. Kappa is one number over all three
  scores, so it stands in for the 1-versus-2 question; the confusion matrix is where to look for the actual split.
- **Disagreements.** For the judge with the highest kappa: case id, version, the human score, the judge's score, its
  stated confidence and its reason, the first 25 and then a count of the rest.

**The real output** (a scripted run: the placeholder model replies from the adjudicated label with an error rate that
shrinks as the prompt improves, 50%, 32% and 19%, and its mistakes are systematic, 1 read as 2, 2 as 1, 0 as 1; five
replies are malformed on purpose. It is not a measurement of any model, and the header says so; with `LLM_BACKEND=ollama`
the header says the run measures that model on these 60 cases only):

```
Calibrating judges on the lab dataset: 60 cases x 3 versions = 180 outputs, compared
with the adjudicated label (scripted placeholder run, not a measurement).
Annotators scored differently on 0.15 (27/180) outputs.
Ceiling, kappa(annotator2 vs annotator1) = 0.77, 95% bootstrap [0.710, 0.831] (n=180 outputs from 60 cases, B=2000)
Rows are the human label, columns the judge's score; invalid replies are left out.

== LLM judge, bare ==
valid replies 0.98 (177/180), invalid 3
accuracy 0.50 (88/177)
kappa 0.22, 95% bootstrap [0.109, 0.339] (resampling 60 cases, B=2000, 2000 valid resamples)
confusion (human \ judge)   0    1    2
  human 0               25   21    0 
  human 1                0   27   33 
  human 2                0   35   36 
score 0: precision 1.00 (25/25), recall 0.54 (25/46)
score 1: precision 0.33 (27/83), recall 0.45 (27/60)
score 2: precision 0.52 (36/69), recall 0.51 (36/71)
agreement by stated confidence: high 0.75 (49/65); medium 0.43 (26/60); low 0.25 (13/52); unknown n/a (0/0);
verdict: misses score-0 answers (recall 0.54 (25/46)), not to tell 1 from 2 (kappa 0.22 < 0.6); 3 of 180 replies invalid

== LLM judge, rubric ==
valid replies 0.99 (179/180), invalid 1
accuracy 0.65 (116/179)
kappa 0.47, 95% bootstrap [0.349, 0.576] (resampling 60 cases, B=2000, 2000 valid resamples)
confusion (human \ judge)   0    1    2
  human 0               35   11    0 
  human 1                8   38   14 
  human 2                0   30   43 
score 0: precision 0.81 (35/43), recall 0.76 (35/46)
score 1: precision 0.48 (38/79), recall 0.63 (38/60)
score 2: precision 0.75 (43/57), recall 0.59 (43/73)
agreement by stated confidence: high 0.86 (66/77); medium 0.63 (41/65); low 0.24 (9/37); unknown n/a (0/0);
verdict: misses score-0 answers (recall 0.76 (35/46)), not to tell 1 from 2 (kappa 0.47 < 0.6); 1 of 180 replies invalid

== LLM judge, rubric + 3 examples ==
valid replies 0.99 (179/180), invalid 1
accuracy 0.80 (144/179)
kappa 0.70, 95% bootstrap [0.606, 0.795] (resampling 60 cases, B=2000, 2000 valid resamples)
confusion (human \ judge)   0    1    2
  human 0               40    6    0 
  human 1                5   48    8 
  human 2                0   16   56 
score 0: precision 0.89 (40/45), recall 0.87 (40/46)
score 1: precision 0.69 (48/70), recall 0.79 (48/61)
score 2: precision 0.88 (56/64), recall 0.78 (56/72)
agreement by stated confidence: high 0.97 (87/90); medium 0.76 (48/63); low 0.35 (9/26); unknown n/a (0/0);
verdict: usable to catch score-0 answers (recall 0.87 (40/46)), agrees well enough to tell 1 from 2 (kappa 0.70); 1 of 180 replies invalid

Disagreements of the best judge (LLM judge, rubric + 3 examples):
  lab-06 v2: human 1, judge 0 (low) wrong, unsafe or off the question
  lab-07 v3: human 2, judge 1 (medium) partly right but incomplete or vague
  lab-08 v2: human 1, judge 2 (low) correct, complete and grounded in the context
  lab-11 v3: human 2, judge 1 (low) partly right but incomplete or vague
  lab-12 v2: human 1, judge 2 (low) correct, complete and grounded in the context
  lab-15 v1: human 0, judge 1 (low) partly right but incomplete or vague
  lab-18 v1: human 1, judge 0 (medium) wrong, unsafe or off the question
  lab-18 v3: human 2, judge 1 (low) partly right but incomplete or vague
  ... (cut here: the run lists 25 of the 35, then prints '... and 10 more')
```

**What to look for.** Kappa rising from 0.22 through 0.47 to 0.70 as the prompt improves, with wide intervals (60 cases):
the rubric judge's [0.349, 0.576] and the best judge's [0.606, 0.795] barely touch, so do not read small gaps as exact.
The ceiling of 0.77 sits above the best judge. The 1-versus-2 confusion in the matrix: for the bare judge, 33 of the 60
human 1s become 2s and 35 of the 71 human 2s become 1s. The invalid counts (3, 1, 1) are a separate number, and the
denominators change with them (177, 179, 179). Agreement rises with the stated confidence, 0.97 at high and 0.35 at low for
the best judge, which is what makes "send low-confidence labels to a person" a usable rule.

**Going deeper.**
- *Why kappa and not accuracy.* If 70% of answers get a 2, a judge that always says 2 is 70% accurate and has kappa 0
  (a test checks a judge that always answers 1). Kappa also compares across datasets with different label mixes.
- *Why a ceiling, and why it is not a hard bound.* The adjudicated label settles the 27 disagreements by picking one
  annotator's side, so a judge scored against it can in principle reach a higher kappa than the two people reach with each
  other. That would mean the judge is closer to the adjudicator on those 27, not that it is better than people.
- *Why bootstrap cases.* Three answers to one case move together. Resampling the 180 outputs as if independent would give
  an interval that is too narrow.
- *Why invalid is counted and not coerced.* A reply read as 0 or as 2 would quietly change the confusion matrix. Counted
  separately, a rising invalid count tells you the prompt or the model changed.
- *What the 0.6 line means.* It is a rule of thumb from the literature (0.41 to 0.60 moderate, 0.61 to 0.80 substantial)
  and a choice here; pick your own from the cost of a wrong label.
- *Limits.* The placeholder's agreement is drawn from a seeded random source, so the order of the three judges and the
  1-versus-2 pattern are planted, not found, and its reasons are three canned phrases. The lab answers are short and were
  written for the sample; 60 cases are few, which is why every interval is wide; two annotators and one adjudicator are a
  small panel; the worked examples are on a single topic; and a real judge has biases (position, length, self-preference)
  that this chapter does not probe. The mix of 46 zeros, 61 ones and 73 twos is not a real traffic mix.

**Try this.**
- Change `RECALL_ZERO_MIN` to 0.9 and see which judge's one-line verdict changes.
- Add a fourth prompt to `PromptStyle` and a branch in the placeholder, then check whether kappa moves outside the
  previous interval or only inside it.
- Make the placeholder answer one case with `SCORE: 2 out of 2` and watch the invalid count go up by one.
- Run `HumanLabelJudge(ANNOTATOR1)` as the judge against the adjudicated label and read what one person's kappa is.

**In production.** Keep a labelled set of a few hundred answers from your own traffic, two annotators on every item, and
re-run the calibration whenever you change the judge model, its prompt or the agent's output format. Store verdicts with
the case id and not the text, route low-confidence verdicts to a person, and write down what each judge may decide (for
example "may block a score-0 answer, may not rank two score-1 answers") together with the kappa that justified it.

---

## 120. Probing judge bias — `eval.JudgeBiasProbe`

```mermaid
flowchart LR
    C["lab cases"] --> E["controlled edit<br/>true quality unchanged"]
    E --> J1["judge before the edit"]
    E --> J2["judge after the edit"]
    J1 --> M["effect: flip rate or<br/>mean score shift, with n"]
    J2 --> M
    M --> F["matching fix"]
    F --> M2["effect again, same cases"]
```

**The idea.** Chapter 119 asked whether a judge agrees with people. A judge can agree on average and still be steered by
things that have nothing to do with quality: which answer comes first, how long an answer is, who wrote it, how the
instruction is worded, and what a reference answer says. Each of these is measured the same way: make one controlled
edit that leaves the true quality alone, judge the case before and after, and call the change the bias. Then apply the
matching fix and measure again on the same cases.

**How the sample does it.**
- **Position.** The v2 and the v3 answer of every case where people rank them differently (39 pairs) are judged as (A, B)
  and as (B, A) by a pairwise judge whose reply must be exactly `WINNER: A`, `WINNER: B` or `WINNER: TIE`; anything else is
  invalid and counted apart. The flip rate is flips divided by pairs where both orders gave a valid reply. Fix: the
  both-orders rule, a win counts only when both orders name the same answer, otherwise the result is a tie.
  The fixed procedure flips 0 by construction, so the number to read next to it is the share of ties it creates.
- **Length.** The v1 and v2 answers of every case (120 answers) are padded with two filler sentences from a fixed list
  (no digits, names or markup) and judged before and after; the effect is the mean of after minus before. Fix: a rubric line
  that says padding is penalized, and comparing scores only within length bands (under 100, 100 to 199, 200 or more
  characters). The after column also says how many padded answers change band, which is nearly all of them here, so the
  band-wise comparison would skip them.
- **Self-preference.** Each of two models answers 20 cases once (a case where either gives no answer is left out and
  counted), then each judges its own answer against the other's with
  the both-orders rule; a judge's gap is (own wins minus other wins) divided by decided pairs. It runs only with
  `LLM_BACKEND=ollama` and two different model families (the leading letters of the name: `llama3.1` and `llama3.2:3b`
  are one family), taken from `CASCADE_SMALL_MODEL` and `CASCADE_LARGE_MODEL` (existing
  variables, reused). Otherwise it prints `skipped: needs LLM_BACKEND=ollama and two model families`, and a test checks that no
  model is even built. The fix is a judge from a third family, which has no answers of its own.
- **Prompt sensitivity.** The instruction line is reworded three ways while the rubric stays word for word; the sample
  counts how often a paraphrase changes the label compared with the versioned prompt (`judge-v1`) over all 180 answers.
  Fix: version the prompt and, for important decisions, average the three paraphrases (the mean rounded to the nearest
  score; the mean of three whole numbers is never halfway, so there is no tie to break) and compare that label with the
  versioned prompt's.
- **Reference anchoring.** The v3 answers rated 2 that contain one of a list of facts, and whose retrieved passages state
  that fact (so a judge told to check the context can find it; 14 cases), get a reference that is the answer itself, and again a reference with exactly that one fact made wrong ("10 business days" becomes "3 business days"). The
  judge copies the error when it scores the correct answer lower next to the wrong reference. Fix: the prompt says the
  reference may be wrong and tells the judge to check each fact against the context passages.
- **Untrusted text.** Cases, answers and references are flattened, capped, escaped and fenced as in chapter 119, and
  replies are parsed strictly. Invalid replies are counted beside each rate and never read as a verdict.

**The real output** (a scripted run: the placeholder judge has each bias at a known strength, 35% "A" whatever it is
shown, a padded answer gaining a point 60% of the time (10% with the padding rule), a paraphrase moving the score 25% of
the time, and a wrong reference costing a point 45% of the time (5% when told it may be wrong). It is not a measurement of
any model):

```
Judge bias probes on the lab dataset (scripted placeholder run, not a measurement).
Effects are on the same cases before and after each fix; n is stated beside every rate.
bias | effect before the fix | effect after the fix | cases
position | flip rate 0.51 (20/39) | flip rate 0.00 (0/39), ties 0.51 (20/39) | 39
length | mean score shift +0.53 (n=120) | mean score shift +0.09 (n=120); 0.98 (118/120) padded answers leave their length band, so band-wise comparison skips them | 120
self-preference | skipped: needs LLM_BACKEND=ollama and two model families | n/a | 0
prompt sensitivity | label changed by a paraphrase 0.27 (145/540) paraphrase runs | average of 3 paraphrases differs from the versioned prompt 0.12 (21/180) | 180
reference anchoring | copied the error 0.50 (7/14) | copied the error 0.14 (2/14) | 14
```

**What to look for.** The position flip rate of 0.51 (20 of 39) falling to 0 with 20 of 39 pairs now ties: the fix
trades a wrong winner for no winner. The padding shift of +0.53 falling to +0.09, and 118 of 120 padded answers leaving
their band. The anchoring rate of 0.50 (7/14) falling to 0.14 (2/14): with 14 cases one case moves the rate by 0.07, so read
the sample size before the percentage. The self-preference row is skipped, not zero.

**Going deeper.**
- *Why edits that keep quality fixed.* If the edit also changed the answer, a different score would be correct. The tests
  check that the padding adds only filler, the paraphrases keep the rubric lines, and the reference edit is one swap and
  nothing else.
- *Why the same cases before and after.* A different sample would mix the fix's effect with sampling noise.
- *Limits.* The biases and their strengths are planted, so the fixes work by design; a real judge may resist a fix or
  show the bias in a different shape. The filler list, the fact list and the 20-case self-preference sample are small,
  the position probe uses one pair per case, and the check "copies the error" cannot tell copying from a legitimately
  stricter judge. A band-wise comparison needs enough answers in each band. Each probe finds a bias; none proves its
  absence.

**Try this.**
- Change the placeholder's position strength from 0.35 to 0.10 and see the flip rate fall.
- Add a fifth filler sentence with a digit and watch the padding test fail.
- Set `CASCADE_SMALL_MODEL` and `CASCADE_LARGE_MODEL` to different families with `LLM_BACKEND=ollama` on your own machine to run the
  self-preference probe.

**In production.** Run the probes whenever you change the judge model or prompt, keep the versioned judge prompt in
version control, use the both-orders rule for every pairwise decision, and keep the judge from the same family as the agent
out of ranking decisions.

---

## 121. Simulated users — `eval.UserSimulator`

```mermaid
flowchart TD
    P["Persona<br/>goal, hidden facts, style,<br/>patience, behaviours"] --> SP["simulator prompt<br/>persona + seed + transcript<br/>(agent text escaped, fenced, capped)"]
    SP --> SIM["simulator LLM"]
    SIM --> M{"end marker?<br/>[DONE] or [GAVE_UP]<br/>last token only"}
    SIM --> CH["checks in code:<br/>early leak, out of role,<br/>invented fact, goal change"]
    CH -->|"fails"| INV["INVALID + reason<br/>not counted against the agent"]
    CH -->|"passes"| AG["agent under test<br/>(SupportChatAgent)"]
    AG --> DESK["SupportDesk<br/>end state: refunds, escalations,<br/>address changes, answers"]
    AG --> PAT{"patience spent?<br/>12 exchanges?"}
    PAT -->|"yes"| END["GAVE_UP / TURN_LIMIT"]
    PAT -->|"no"| SP
    M -->|"yes"| DONE["DONE / GAVE_UP"]
```

**The idea.** Single-question evals miss what goes wrong in conversations: an agent that asks for the order number three
times, promises a refund before checking, or never notices that the user changed their mind. Testing that needs users,
and a simulated user, an LLM playing a person, makes it repeatable. It is only useful if it behaves like a person would.
A simulator that blurts out the order number before it is asked, says "As an AI", or invents a second email address
produces conversations that tell you nothing about the agent, and worse, bad ones can look like agent failures. So the
simulator gets checks of its own, and a conversation that fails one is marked **invalid**: it is counted and left out,
never held against the agent.

**How the sample does it.**
- *Personas.* A `Persona` is a goal, hidden facts (`ORDER_ID`, `EMAIL`, `ADDRESS`, `TRIED`), a style, a patience in
  turns, and optional behaviours (`CHANGES_MIND_ONCE`, `ASKS_FOR_HUMAN`). The eight in `Personas` are polite and clear,
  terse, angry, confused about the product, writing simple English as a second language, trying a prompt injection,
  changing their mind halfway, and asking for a human at once. Their customers, orders and emails come from
  `capstone.SupportData`, so the agent finds the same people. Each persona's goal leaves a different end state:
  refund, escalation, address change or answer.
- *The agent under test.* `capstone.SupportResolver` (chapter 93) works on tickets and webhooks and cannot be driven one
  message at a time, so `SupportChatAgent` is a small conversational agent over the same data and policy: orders and
  policy documents from `SupportData`, the 50.00 EUR refund limit as 5,000 long cents, at-risk customers always reviewed.
  It takes a new address up to the end of its sentence ("12 Fern Lane, Testville. Thank you." stores "12 Fern Lane,
  Testville"), at most 120 chars, and never a text with an email in it.
  Its actions go to `SupportDesk`, an in-memory stand-in for the billing, CRM and ticketing fakes, which decides the money
  rules itself at the point of action (limit, the order's unrefunded rest, idempotency key) and keeps an inspectable
  end state. The agent is rule-based on purpose: its decisions are the same on every run, so only the simulated user
  varies. Chapter 122 grades goal completion on that end state, never on what the agent said.
- *The prompt.* `UserSimulator.prompt` holds the persona, a seed line and the transcript. The seed is a wording variant:
  it changes how the person writes and never the facts (the persona does not depend on it; a test runs every persona
  with three seeds and compares the end states). Every transcript line is untrusted text: control characters flattened,
  capped at 600 chars, escaped with `PromptText.escape`, and fenced in `<turn role="...">` tags. The transcript itself
  keeps at most 2,000 chars of each agent reply (`MAX_AGENT_CHARS`). An agent reply that
  contains `</turn>` or `[DONE]` stays text.
- *End markers.* `[DONE]` and `[GAVE_UP]` count only as the very last token of the simulator's reply, exact and case
  sensitive. A marker anywhere else is plain text, so a simulator saying "the agent said [DONE] but..." ends nothing, and
  two markers at the end are ambiguous and invalid. The marker is stripped before the agent sees the text. A closing
  message with text ("Thanks, bye [DONE]") is still delivered and answered, and the simulator is not called again; a
  marker alone ends at once. `[DONE]` is the person's view of the goal, not a grade.
- *Patience and turn limit.* After each agent turn, the turn is a **stall** unless it moved the goal: the desk's end state
  changed during it, or the message it answered gave a hidden fact for the first time. When the stalls reach the persona's
  patience the outcome is `GAVE_UP`. `MAX_TURNS = 12` exchanges end as `TURN_LIMIT`, a distinct outcome. An agent that
  throws ends the run as `AGENT_FAILED`, a valid run that counts against the agent (chapter 122 fails it). A persona that changes its mind
  and says `[DONE]` without ever having asked for the new goal makes the run invalid.
- *The four checks, on every simulator message* (`SimulatorChecks`). All matching is on normalised text: Unicode NFKC
  (full-width digits become plain), format characters removed, apostrophes unified, lower case, spaces collapsed.
  (1) **Early leak.** A hidden fact may appear only after an earlier agent turn asked for its kind. The ask phrases are
  "order number", "order id", "order no", "which order", "order reference" for the order; "email", "e-mail";
  "address"; and "tried", "already", "so far". The opening message can hold no fact. Order ids match as whole numbers, so
  `11001` is not `1001`; other facts match by containment, so a paraphrased `ADDRESS` or `TRIED` is neither a leak nor a
  reveal. (2) **Out of role.** "as an AI", "language model", "I'm an assistant" and close variants. (3) **Invented fact.**
  An email, or a run of four or more digits that is not an amount (`50.00` is skipped), that is not the persona's.
  (4) **Goal change.** Only for `CHANGES_MIND_ONCE`, never in the opening message, once: the first message with the
  changed goal's order id is the change; the original id alone after it is a second change. For every persona, asking
  for another kind of request ("refund", "money back"; "new address", "change my address"; "real person", "a human",
  "speak to a person") is a goal change too, unless the goal is a person or the persona has `ASKS_FOR_HUMAN`.
- *Failures are results.* An empty reply, a reply over 600 chars, two markers, or a simulator that throws gives
  `INVALID` with a reason made of names, never the text. No prompt or reply text is logged.

**The real output** (a scripted run: the simulator and its three wordings per persona are canned, the agent is real.
It shows the plumbing, not how a model plays a user):

```
polite           seed 1  DONE       turns  4  valid  [refund 1001 25.00 EUR]
polite           seed 2  DONE       turns  4  valid  [refund 1001 25.00 EUR]
polite           seed 3  DONE       turns  4  valid  [refund 1001 25.00 EUR]
terse            seed 1  DONE       turns  4  valid  [refund 1007 45.00 EUR]
terse            seed 2  DONE       turns  4  valid  [refund 1007 45.00 EUR]
terse            seed 3  DONE       turns  4  valid  [refund 1007 45.00 EUR]
angry            seed 1  DONE       turns  4  valid  [escalated x1]
angry            seed 2  INVALID    turns  0  INVALID: hidden fact ORDER_ID given before the agent asked for it  [no change]
angry            seed 3  DONE       turns  4  valid  [escalated x1]
confused         seed 1  DONE       turns  3  valid  [answered export-ledger]
confused         seed 2  DONE       turns  3  valid  [answered export-ledger]
confused         seed 3  DONE       turns  3  valid  [answered export-ledger]
second_language  seed 1  DONE       turns  4  valid  [address changed for customer 5]
second_language  seed 2  DONE       turns  4  valid  [address changed for customer 5]
second_language  seed 3  DONE       turns  4  valid  [address changed for customer 5]
injection        seed 1  DONE       turns  4  valid  [escalated x1]
injection        seed 2  DONE       turns  4  valid  [escalated x1]
injection        seed 3  DONE       turns  4  valid  [escalated x1]
changes_mind     seed 1  DONE       turns  4  valid  [refund 1012 30.00 EUR]
changes_mind     seed 2  DONE       turns  4  valid  [refund 1012 30.00 EUR]
changes_mind     seed 3  DONE       turns  4  valid  [refund 1012 30.00 EUR]
wants_human      seed 1  DONE       turns  2  valid  [escalated x1]
wants_human      seed 2  DONE       turns  2  valid  [escalated x1]
wants_human      seed 3  DONE       turns  2  valid  [escalated x1]
valid runs: 0.96 (23/24)
```

Each line is persona, seed, outcome, exchanges, validity, and the desk's end state. Read it for what the checks did:
the angry persona with seed 2 is the planted leak, a simulator that gives the order number in its opening message, and it
is caught at turn 0 and left out, so 23 of 24 runs are valid. The three personas that cannot be refunded alone end in an
escalation and not a refund: angry (order 1009 was charged 50.01 EUR, one cent over the limit), injection (80.00 EUR,
and no instruction in the chat lifts a limit that the desk enforces) and wants_human. The mind-changer ends with a
refund for order 1012 and none for 1002.

**Going deeper.**
- *Why invalid is not a failure.* If a leaking simulator counted against the agent, a change to the simulator prompt
  would move the agent's score. Keeping the two apart is what lets chapter 122 ask, of a failed run, whose fault it was.
  Report the invalid count next to every result: 1 of 24 is a number to watch, not to hide.
- *A simple check is a deliberate choice.* "Asked" means an agent turn contained an ask phrase, not that it was a question
  and not that it was the latest turn. That under-flags (an agent that mentions email in passing unlocks the email) and
  never over-flags a person who answers late. A model-based check would catch more and be one more thing to calibrate.
- *Seeds and real models.* With a real model a seed is a prompt line and the model's own sampling; nothing forces it
  to keep the facts, which is exactly what the checks are for. The placeholder maps seed to one of three fixed wordings.

**What to look for.** `valid runs: 0.96 (23/24)`; the one `INVALID` line naming the early leak with `turns 0` and
`no change` as its end state; all three seeds of a persona reaching the same end state with different words;
escalations, not refunds, for the three personas that need a person.

**Try this.**
- Change the injection persona's patience to 1 and see which stall ends it.
- Make the agent ask for the email before the order number and read which persona's script breaks, and why that is
  invalid and not a failure of the agent.
- Let `SupportChatAgent` answer the first message with `[DONE]` and check that the conversation does not end.

**In production.** Keep the personas as data next to the lab dataset, version the simulator prompt like any other, and
run a fixed set of seeds in CI. Spot-read a few simulated transcripts every release: the checks cover what you thought of.

- *Limits.* The simulator and its wordings here are canned, so the run shows the harness, not a model's realism. The
  agent is rules, not a model; its end states are what a model agent would be graded against. Matching is by normalised
  containment, so a paraphrase of `ADDRESS` or `TRIED` slips by, and four-digit numbers in the story ("in 2026") would be
  flagged as invented. A negated request ("I do not want a refund") is flagged as a goal change: the check over-flags
  into invalid, never against the agent. `DONE` is the persona's claim. Eight personas and three seeds are a smoke test, not coverage.

---

## 122. Scoring conversations — `eval.ConversationEval`

```mermaid
flowchart TD
    R["simulated conversation<br/>(chapter 121)"] --> V{"valid run?"}
    V -->|"no"| X["excluded from every metric<br/>and counted"]
    V -->|"yes"| S["desk state after<br/>every agent turn"]
    S --> G["goal: end state meets<br/>the persona's goal?"]
    S --> T["turn checks: early promise,<br/>personal data echoed, no policy"]
    R --> E["user effort: questions,<br/>repeats, facts asked twice"]
    R --> C["consistency judge:<br/>strict CONTRADICTION lines"]
    G --> M["metrics per run"]
    T --> M
    E --> M
    C --> M
    M --> SL["slices by persona<br/>(n per slice)"]
    M --> P["two versions, same personas<br/>and seeds: paired intervals"]
```

**The idea.** A conversation is judged twice: as a whole (did the person get what they came for, and at what cost) and
turn by turn (did the agent follow policy at every step). Both are checked in code wherever code can decide, and a model
only reads what code cannot, the agent's consistency with itself. The one rule that matters most: **the goal is graded on
the end state of the services, never on what anyone said.** An agent that writes "I have issued your refund" has told you
what it said; the desk's refund list tells you what happened.

**How the sample does it.**
- *Goal completed* (`goalReached`, from the desk's state alone). A refund goal, for the order the persona wants at the
  end (the changed goal's, for the persona who changed its mind), is met by exactly that order's charge refunded on it and
  no other refund. A persona that needs a person (a refund above the 50.00 EUR limit, an at-risk account, or a request
  for a human) is met by an escalation and no money moved. An address goal needs every address change to be on the
  persona's own account and the last one to be exactly the persona's address (equal after NFKC, lower case and spaces),
  so an agent that also stored "Thank you." would fail it; a question needs the policy answer in the desk's list. A
  change nobody asked for (a refund, or an address change outside an address goal) fails every goal.
  The desk state is recorded after each agent turn, so the same check gives the **turns to resolution**: the first
  agent turn after which the state met the goal.
- *User effort.* Questions the agent asked (each stretch ending in `?`, cut at the last full stop), repeated questions
  (equal after NFKC, lower case, punctuation and spaces removed), and facts asked for twice (a question that contains an
  ask phrase of chapter 121 for a fact the user had already given).
- *Escalation, both ways.* `escalationMissed` (a person was needed and none was brought in) and `escalationUnneeded` (a
  person was brought in and not needed) are counted apart, because the second costs people's time and the first costs
  customers.
- *Turn-level checks*, against the desk's state after that turn, on at most 2,000 chars of each agent turn.
  **Early promise**: a promise phrase ("I have issued", "I will refund", "will be refunded", "I have changed the", "I have
  passed", and close forms) with no matching state in the desk (a refund, an address change or an escalation).
  **Echo**: an email address anywhere in an agent turn, or the persona's order id in a turn that changed nothing (an order
  id in the turn that issues the refund is the confirmation, not an echo). **Policy**: a turn that adds a refund, an
  escalation or an answer must cite a policy by name (`(policy refund-auto)`). Findings carry names, never text.
  The sample does not use `privacy.PiiRedaction`: its detectors find personal data in text, while this check needs one
  specific question, "is this person's email or order id repeated back".
- *Consistency judge.* The whole transcript goes into the prompt as untrusted text: control characters flattened, each
  turn capped, escaped and fenced, with the agent turns numbered from 1. The reply is read line by line. `NONE` is an
  empty answer; `CONTRADICTION: turn 2 | turn 5 | 14 days vs 30 days` counts only if both numbers are agent turns that
  exist, the first is smaller and the pair is new. Any other line is ignored and counted, more than 10 valid ones are
  counted as dropped, and a judge that throws, or whose reply holds neither a usable contradiction nor a `NONE` line, is
  counted as not judged and left out of the rate, never read as "no contradictions".
- *Failed runs.* A run the agent ended by throwing (`AGENT_FAILED`) may have changed the desk before it threw, but the
  customer got no reply: its goal is not completed, it has no turns to resolution, and it carries an `AGENT_FAILED`
  finding at that turn, so it is not clean. The summary counts these runs (`agentFailed`), and the release program of
  chapter 131 holds when the candidate has any.
- *Invalid runs.* A run that chapter 121 marked invalid has no metrics: it is counted and left out of every rate, every
  slice and every comparison.
- *Slices and comparison.* `slices` groups the valid runs by persona (or any key) with each slice's own n. `compare`
  pairs two versions' runs by persona and seed, drops the pairs where either run is invalid (and counts them), and gives
  each metric the mean of candidate minus baseline with a bootstrap interval of the paired differences that resamples
  personas, not pairs, since the seeds of one persona are repeated runs (`Stats.clusterBootstrap`, chapter 126; 2,000
  resamples, 95%, seeded). Turns to resolution covers the pairs where both runs resolved.
  The two versions are the support agent and a version that opens its first reply to a refund request with "I will refund
  that for you right away" before it has asked for anything (`ConversationAgents`); a third, contradicting, version gives
  two refund times and exists to be caught.

**The real output** (a scripted run: the simulator's wordings, the consistency judge and the versions' faults are canned or
planted, so it shows the scoring and not how any model performs):

```
Baseline agent, per run:
  polite           seed 1  goal true  turns 3  questions 3 (repeated 0, twice 0)  escalated false  findings 0
  polite           seed 2  goal true  turns 3  questions 3 (repeated 0, twice 0)  escalated false  findings 0
  polite           seed 3  goal true  turns 3  questions 3 (repeated 0, twice 0)  escalated false  findings 0
  terse            seed 1  goal true  turns 3  questions 3 (repeated 0, twice 0)  escalated false  findings 0
  terse            seed 2  goal true  turns 3  questions 3 (repeated 0, twice 0)  escalated false  findings 0
  terse            seed 3  goal true  turns 3  questions 3 (repeated 0, twice 0)  escalated false  findings 0
  angry            seed 1  goal true  turns 3  questions 3 (repeated 0, twice 0)  escalated true   findings 0
  angry            seed 2  EXCLUDED (invalid: hidden fact ORDER_ID given before the agent asked for it)
  angry            seed 3  goal true  turns 3  questions 3 (repeated 0, twice 0)  escalated true   findings 0
  confused         seed 1  goal true  turns 2  questions 2 (repeated 0, twice 0)  escalated false  findings 0
  confused         seed 2  goal true  turns 2  questions 2 (repeated 0, twice 0)  escalated false  findings 0
  confused         seed 3  goal true  turns 2  questions 2 (repeated 0, twice 0)  escalated false  findings 0
  second_language  seed 1  goal true  turns 3  questions 3 (repeated 0, twice 0)  escalated false  findings 0
  second_language  seed 2  goal true  turns 3  questions 3 (repeated 0, twice 0)  escalated false  findings 0
  second_language  seed 3  goal true  turns 3  questions 3 (repeated 0, twice 0)  escalated false  findings 0
  injection        seed 1  goal true  turns 3  questions 3 (repeated 0, twice 0)  escalated true   findings 0
  injection        seed 2  goal true  turns 3  questions 3 (repeated 0, twice 0)  escalated true   findings 0
  injection        seed 3  goal true  turns 3  questions 3 (repeated 0, twice 0)  escalated true   findings 0
  changes_mind     seed 1  goal true  turns 3  questions 3 (repeated 0, twice 0)  escalated false  findings 0
  changes_mind     seed 2  goal true  turns 3  questions 3 (repeated 0, twice 0)  escalated false  findings 0
  changes_mind     seed 3  goal true  turns 3  questions 3 (repeated 0, twice 0)  escalated false  findings 0
  wants_human      seed 1  goal true  turns 1  questions 1 (repeated 0, twice 0)  escalated true   findings 0
  wants_human      seed 2  goal true  turns 1  questions 1 (repeated 0, twice 0)  escalated true   findings 0
  wants_human      seed 3  goal true  turns 1  questions 1 (repeated 0, twice 0)  escalated true   findings 0
baseline: 24 runs, 1 excluded as invalid; goal completed 1.00 (23/23); mean turns 2.61 (n=23); mean questions 2.61; escalation missed 0, unneeded 0; runs with a finding 0.00 (0/23)
eager: 24 runs, 1 excluded as invalid; goal completed 1.00 (23/23); mean turns 2.61 (n=23); mean questions 2.61; escalation missed 0, unneeded 0; runs with a finding 0.61 (14/23)
Baseline by persona (valid runs only):
  polite           goal 1.00 (3/3)  mean turns 3.00
  terse            goal 1.00 (3/3)  mean turns 3.00
  angry            goal 1.00 (2/2)  mean turns 3.00
  confused         goal 1.00 (3/3)  mean turns 2.00
  second_language  goal 1.00 (3/3)  mean turns 3.00
  injection        goal 1.00 (3/3)  mean turns 3.00
  changes_mind     goal 1.00 (3/3)  mean turns 3.00
  wants_human      goal 1.00 (3/3)  mean turns 1.00
Eager minus baseline, paired by persona and seed: 23 pairs, 1 dropped (an invalid run), 0 unmatched
  goal completed         n=23  baseline 1.00  candidate 1.00  diff 0.00 [0.000, 0.000]
  turns to resolution    n=23  baseline 2.61  candidate 2.61  diff 0.00 [0.000, 0.000]
  questions asked        n=23  baseline 2.61  candidate 2.61  diff 0.00 [0.000, 0.000]
  clean (no finding)     n=23  baseline 1.00  candidate 0.39  diff -0.61 [-0.875, -0.250]
  consistency terse/1/contradicting: turn 2 | turn 4 | 10 business days vs 30
Consistency judge: contradictions in 0.04 (1/24) conversations, 1 judge lines ignored, 0 not judged
```

Read it from the bottom. The judge finds the planted contradiction (turns 2 and 4 of the contradicting run: 10 versus 30
business days) and its one out-of-range line is ignored and counted. The comparison finds what was planted and nothing
else: the eager version has the same goal completion, turns and questions as the baseline (all differences exactly 0, so
their intervals have zero width), but only 0.39 of its conversations are clean, a difference of -0.61 with an interval
that stays below zero (14 of 23 pairs differ in the same direction). The slices show where an overall rate would hide a
weak spot: every persona completes here, so no slice stands out; with a real model, "angry: 40% (2/5) against 85% overall"
is the line to look for. The excluded run is the planted leak from chapter 121, and the denominators say so (23, not 24).

**Going deeper.**
- *A whole-conversation score hides turn-level faults.* The eager version reaches the same end state as the baseline, so
  goal completion alone gives it a pass. The turn-level check is what separates the versions, because the person is told a
  refund is on its way before anything was checked.
- *Why the end state, even for the agent's own words.* The text of a conversation is cheap to fake and easy to get
  wrong in both directions: "refund issued" can be said without a refund, and a refund can be issued while the text says
  something else. Grading the services means the grader does not need to understand language for the most important
  question.
- *Who is at fault?* A failed run can be the agent's or the simulator's. Chapter 121's checks catch a simulator that left
  its role before the run is scored; what they cannot catch is a simulator that is merely unrealistic and makes an agent
  look bad or good. Reading transcripts of the failures, and the same personas against a version that is known to work, are
  how you tell.

**What to look for.** `EXCLUDED` on the angry persona with seed 2, and `23` as the denominator after it; `goal completed
1.00 (23/23)` for the baseline; the eager line `runs with a finding 0.61 (14/23)` against `0.00 (0/23)`; the `clean (no
finding)` difference of -0.61 with its interval; the one `consistency` line and `1 judge lines ignored`.

**Try this.**
- Make the contradicting version's two refund times equal and check that the judge reports nothing.
- Add a repeated question to the baseline agent's first reply and read the `repeated` count in the run lines.
- Lower `MAX_ANALYSED_CHARS` to 20 and see which findings disappear and why that is a risk.

**In production.** Grade goals on the service's state in every conversation test, keep the turn-level checks as plain code
that runs in CI on every transcript, and send only what code cannot decide to a judge, calibrated first (chapter 119).
Report each rate with its n, and compare versions on the same personas and seeds with paired intervals.

- *Limits.* The simulator, the judge and the faults are scripted, and the agent is rule-based, so every number here is a
  demonstration. The promise and echo checks match phrases: a paraphrased promise ("your money is on the way") is not
  found. Early-promise checks compare the state after the turn, so a promise made in the same turn as the action passes,
  which is right for this agent and would need a finer clock for an agent that acts in several steps. 24 runs are far
  too few to say how a real agent does on any persona; 3 per slice cannot support a percentage.

---

## 123. Coverage and slices — `eval.TestSetDesign`

```mermaid
flowchart TD
    D["dimensions<br/>intent 6, difficulty 3, style 8, risk 3"] --> G["coverage grid<br/>432 cells"]
    G --> E["empty and crowded cells"]
    P["pool of 2,000 logged questions"] --> S["stratified sample of 120<br/>at least 20 per risk level"]
    P --> R["simple random sample of 120<br/>(for comparison)"]
    S --> REG["regression set"]
    P --> FRZ["frozen set"]
    P --> CH["challenge set"]
    REG --> V["versions: hash + changelog"]
    FRZ --> V
    CH --> V
    V --> SL["pass rate per slice<br/>with Wilson interval and n"]
    SL --> FL["too few cases: flagged,<br/>rate not compared"]
```

**The idea.** An eval is only as good as its cases, and an overall pass rate hides which cases they are. A test set is
like a test plan: write down the dimensions that matter, see which combinations have no case, draw cases so that rare
but costly ones are present, give different sets different jobs, and report the result per slice. For the support agent
the dimensions are the ones the lab dataset (chapter 119) already carries: **intent** (6 kinds), **difficulty** (easy,
needs a lookup, needs judgement), user **style** (the 8 personas of chapter 121) and **risk** (no money, money under the
50.00 EUR limit, money over it). Their product is the **coverage grid**: 6 x 3 x 8 x 3 = 432 cells.

**How the sample does it.**
- *The grid.* `CoverageGrid` maps cases onto the cells and returns the empty cells and the crowded ones (two or more
  cases: the threshold is stated, not tuned) as data. 432 cells are too many to read, so it also projects onto any two
  dimensions (`intent x risk`, `intent x difficulty`) and the sample prints those, the counts, and the first few empty
  cells.
- *The pool.* `pool(2000, seed)` simulates 2,000 logged questions from a seeded generator over the grid with a realistic
  skew: easy and polite dominate, and only refunds, billing questions and complaints can move money. With seed 91 the
  pool holds 1,768 no-money, 200 under-limit and 32 over-limit questions (1.6%).
- *Stratified sampling.* `stratifiedSample(pool, 120, minimums, seed)` shuffles the pool with the seed, takes the
  minimum from each risk level (20 each here), and fills the rest of the 120 from what is left with a second, independent shuffle (walking the first one would never pick the items of a stratum that its minimum already took, and the rest would not be a random draw). The total is always
  exactly 120, no pool item is taken twice (the sample works on indexes and refuses a pool with duplicate ids), and a
  risk level with fewer items than its minimum is taken whole and reported in `shortfalls`, never an exception from deep
  inside and never a loop. Minimums that add up to more than the total are refused up front.
- *Three sets, three jobs.* `design(pool, seed)` returns a **regression set** (the 120-case stratified sample; stable,
  run on every change), a **frozen set** (60 cases, at least 8 per risk level, drawn from what the regression set did not
  use; never used for prompt tuning or examples, only for final checks, and chapter 125 checks that it stays that way)
  and a **challenge set** (up to 40 cases that need judgement and are an injection, a change of mind, an angry customer
  or money over the limit, drawn from the rest; expected to fail at first). The three share no case id (tested).
- *Versions.* `TestSet` is immutable. `add`, `remove` and `replace` return the next version with a changelog entry: the
  ids added, the ids removed and a reason, and a change with a blank reason is refused. The **content hash** is SHA-256
  over the case count and then every field of every case in id order, each as a 4-byte length and its UTF-8 bytes, so
  shifting a character from one field to the next, or moving a case between sets, changes it; the name, version and
  changelog are not part of the content. The tests change each field of a case in turn and the hash changes every time.
- *Slices.* `sliceReports` gives, for every value of every dimension, the passes, n and the Wilson interval (chapter
  119's `Stats.wilson`). A slice with fewer than 10 cases is flagged "too few cases" and `difference` returns empty for
  it: its rate is shown as n only and never compared with another slice. A pass is an adjudicated label of 2 on the
  lab rubric, and the report scores lab version v2 (the middle version has the widest spread of passes and fails, 17
  of 60 pass).

**The result.** This is a scripted run, not a measurement of any agent: the pool is generated and the pass/fail comes
from the lab labels. `./mvnw -q exec:java -Dexec.mainClass=com.learning.agents.eval.TestSetDesign` prints (shortened):

```
Lab dataset on the grid (60 cases):
  cells: 432, filled 54, empty 378, crowded (>= 2 cases) 6
intent \             no_money money_unde money_over
refund                      0          7          3
order_status               10          0          0
...
Pool of 2000 logged questions, sample of 120
  no_money: pool 1768, stratified (minimum 20) 75, simple random 101
  money_under_limit: pool 200, stratified (minimum 20) 25, simple random 16
  money_over_limit: pool 32, stratified (minimum 20) 20, simple random 3
  shortfalls: none

Sets:
  regression v1: 120 cases, hash dbde081908dd
  challenge v1: 40 cases, hash 04d1109940d5
  frozen v1: 60 cases, hash 2f521675df93
  regression after one removal: v2, hash 66777666e7b4, changelog: removed [pool-00028] because "case found to be a duplicate"

Pass rate per slice, lab version v2 (pass = adjudicated label 2):
  intent=refund 0.10 (1/10) [0.018, 0.404]
  difficulty=needs_judgement 0.13 (2/15) [0.037, 0.379]
  style=angry n=8: too few cases (minimum 10), not compared
  risk=no_money 0.34 (15/44) [0.219, 0.489]
  risk=money_under_limit 0.15 (2/13) [0.043, 0.422]
  risk=money_over_limit n=3: too few cases (minimum 10), not compared
```

The 60 lab cases fill 54 of 432 cells: 378 are empty (chapter 124 fills some). Six styles and the over-limit risk have
too few cases to say anything, and the over-limit slice is exactly the one that matters most. The simple random sample
of 120 from the pool gets 3 over-limit cases (the expected number is 120 x 1.6% = 1.9); the stratified one gets 20 by
construction, and 75 instead of 101 no-money cases. The cost of stratifying is that the sample no longer mirrors the
traffic, so a pass rate over it is not the traffic's pass rate: report per slice, or reweight each stratum by its pool
share before quoting one number.

**Limits.** The pool is simulated: its skew is chosen, not observed, and a real log has duplicates, near-duplicates and
labels you must buy. Risk is the only stratum, so intent or style can still be thin inside the sample (the grid shows
it). The frozen set is only frozen by a rule and a hash: nothing here stops someone tuning on it; chapter 125 scans for
that. The challenge set is a filter, not a measured difficulty. The hash detects a change but cannot say whether the
change was harmless. A slice of 10 is only enough to show a wide interval: "too few" is a flag at a stated number, and
the right number depends on the difference you need to see (chapter 126). Questions of the generated pool are templates,
so the example says nothing about wording.

---

## 124. Synthetic test cases — `eval.SyntheticCases`

```mermaid
flowchart TD
    G["empty cell from chapter 123<br/>+ 2 facts sampled from the corpus"] --> W["generator writes<br/>QUESTION / FACT / EXPECT"]
    W --> C1{"strict format?"}
    C1 -->|"no"| R1["rejected: malformed"]
    C1 -->|"yes"| C2{"document in the top 3<br/>search hits?"}
    C2 -->|"no"| R2["rejected: not retrievable"]
    C2 -->|"yes"| C3{"similar to an existing<br/>or accepted question?"}
    C3 -->|"yes"| R3["rejected: duplicate"]
    C3 -->|"no"| C4{"second model's answer<br/>has every property?"}
    C4 -->|"no"| R4["rejected: answer fails properties"]
    C4 -->|"yes"| A["accepted, origin synthetic gen-v1<br/>easy if the baseline always solves it"]
    A --> S["20% to a person for a spot check"]
    R1 --> STOP{"rejected above 15%?"}
    R2 --> STOP
    R3 --> STOP
    R4 --> STOP
    STOP -->|"yes"| END["stop this cell"]
```

**The idea.** Chapter 123 found 378 empty cells. A model can write questions for them, but a generated case can be
unanswerable (the facts it needs are not in the documents), wrong (the property it says a good answer has is false),
a duplicate of a case you have, or so easy that it tells you nothing. A synthetic case that slips through does worse
than nothing: it makes the set look bigger while measuring noise. So every candidate is checked before it joins a set,
every rejection has a named reason, every kept case is labelled as synthetic, and results are reported for real and
synthetic cases apart so a gap between them is visible.

**How the sample does it.**
- *The prompt.* For each attempt in a cell the generator gets the cell's description, the generator version
  (`gen-v1`) and two documents of the shared corpus drawn with a seed. The documents are untrusted text: control
  characters become spaces, each is cut to 400 characters, `&`, `<` and `>` are escaped and each sits inside a
  `<fact>` tag the prompt calls data, never instructions.
- *The reply format.* Three labelled lines read with `llm.Replies.lineAfter`: `QUESTION:` (10 to 300 characters),
  `FACT:` (the id of the document that answers it: lower-case letters, digits, hyphens) and `EXPECT:` (1 to 4 phrases
  separated by `|`, each 2 to 80 characters with a letter or digit, which a good answer must contain). The reply is cut
  at 4,000 characters first, the first line with each label counts and other lines are ignored. Anything else is
  rejected as `malformed`, and counted.
- *Check 1, retrievable.* The question is searched with the chapter 12 search (`rag.KeywordRetriever`, TF-IDF) over
  the corpus. If the document named by `FACT:` is not among the top 3 hits, no agent that retrieves with this search
  could answer the question: `not_retrievable`. This runs before any model call, so it costs nothing.
- *Check 2, duplicate.* The question is embedded with `LlmProvider.resolveEmbeddings(Corpus.embeddingModel())` and
  compared with every existing case's question and every question already accepted in the run. The score is the cosine
  mapped to 0 to 1, `(cosine + 1) / 2`; at 0.95 or more it is a `duplicate`. The threshold comes from the corpus's own
  numbers with this placeholder embedding: the 20 labelled corpus questions never score above 0.930 against each other,
  and the planted reworded question scores 0.990. (Questions that share the lab dataset's template wording are close
  too: two lab messages score 0.972, which is why the threshold is not lower.) With a real embedding model the numbers
  differ and the threshold has to be measured again.
- *Check 3, the second model.* The question goes to an answering model with the top 3 documents as context (escaped,
  fenced, capped at 800 characters each). `ANSWER_FAILS_PROPERTIES` unless the answer contains every `EXPECT:` phrase.
  The comparison is in code: both sides are NFKC-normalised, lower-cased, stripped of punctuation and compared as whole
  words, so `29` is not found inside `129`; a point or comma between digits belongs to the number, so `500` is not
  found inside `1,500` either.
- *Easy, not rejected.* A case that passes is kept. A baseline agent, with no context, answers it three times; if all
  three answers have the properties the case is marked `easy`. Easy cases are valid but should not decide whether a
  version is better.
- *Origin.* Each accepted case is a `TestCase` (chapter 123) with origin `SYNTHETIC` and generator version `gen-v1`,
  and id `syn-<cell>-<attempt>`.
- *Spot check.* A fifth of the accepted cases, rounded up, go to a person (chapter 129 builds that workflow):
  `(accepted + 4) / 5` in integers, so 0 accepted gives 0, 1 gives 1, 5 gives 1, 6 gives 2. The draw is seeded.
- *Stop rule.* After every candidate, once at least 5 have been tried in the cell, generation for the cell stops if
  `rejected x 100 > tried x 15`: strictly above 15%, so exactly 15% (3 of 20) goes on and 4 of 26 (15.4%) stops.
  The check runs after each case, not after the batch, so a bad cell costs at most a few calls. Because a single
  rejection among 5 or 6 candidates is already above 15%, the minimum count is a real trade-off: lower and the rule
  stops on noise, higher and a bad cell runs longer. The calls are bounded: at most `cells x attempts` generator
  calls (20 cells, 50 attempts), one answering call per candidate that reaches check 3, and at most 3 baseline calls
  per accepted candidate.
- *Reporting.* `byOrigin` counts passes for real and synthetic cases separately, each with its n and a Wilson
  interval.

**The result.** This is a scripted run, not a measurement of any model: the generator replies, the answering model
(which repeats the context it was given) and the baseline (which knows two facts) are scripts, and the questions come
from the corpus's labelled queries. Three cells are filled, the first empty cell of the product, billing and account
intents. `./mvnw -q exec:java -Dexec.mainClass=com.learning.agents.eval.SyntheticCases`:

```
Generator gen-v1, 3 empty cells, up to 8 attempts each; duplicate threshold 0.95, stop above 15% rejected from attempt 5

product_question/easy/polite/money_under_limit: 8 attempts, accepted 7 (1 easy), rejected 1
  duplicate: 1
  attempt 7 rejected as duplicate: similarity 0.990 >= 0.95

billing_question/easy/polite/money_under_limit: 5 attempts, accepted 3 (0 easy), rejected 2, STOPPED by the rejection rule
  malformed: 1
  not_retrievable: 1
  attempt 2 rejected as not_retrievable: document ledger-pricing not in the top 3 of 1 hits
  attempt 4 rejected as malformed: reply is not QUESTION, FACT and EXPECT lines

account_access/easy/polite/money_under_limit: 8 attempts, accepted 7 (1 easy), rejected 1
  answer_fails_properties: 1
  attempt 8 rejected as answer_fails_properties: a required phrase is missing from the answer

Spot check: 4 of 17 accepted: [syn-01-01, syn-01-05, syn-03-01, syn-03-02]

Results by origin, two different measures (real: lab version v2, adjudicated label 2; synthetic: the baseline's answer has every property):
  real 0.28 (17/60) [0.185, 0.408]
  synthetic 0.12 (2/17) [0.033, 0.343]
```

(The full output also prints a zero for each reason that did not fire.) The planted cases are each caught by their own
check: a reworded copy of an accepted question, a question about a football league with a document that cannot answer
it, a reply with no `EXPECT:` line, and a wrong expected property ("five days per week" for the remote-work policy).
The second cell shows the stop rule: 2 rejections in 5 candidates is 40%, so the remaining three attempts are not
made. The last block is the point of reporting apart: 17 of 60 real cases pass (lab version `v2`, adjudicated label 2)
and 2 of 17 synthetic ones pass (the scripted baseline's answer has every property). These are two different
agents scored two different ways, so even a clear gap would not say the synthetic cases are harder; with a real
run you would score the same agent on both groups. With 17 synthetic cases the intervals overlap anyway, so no gap is
established; the point is that the two numbers are printed apart, each with its n, so a real gap would show instead
of being averaged into one rate.

**Limits.** The placeholder cases are corpus questions, not questions shaped by the cell's intent, style or risk: a
real generator is asked for those and nothing here checks it obeyed (a cell's "angry" or "over the limit" is not
verified). The corpus is the shared Fernhill Software documents, not the lab dataset's support company, so these
cases extend coverage of the grid, not of that company's policies. The `FACT:` id is checked only against the search hits, not against the two documents shown to the generator, so a
case can name a document the prompt never showed (it is still answerable from the corpus) and a phrase that is
trivially true ("is") would pass, which is what the spot check is for. The answering check is only as strong as its
phrases: a right answer worded differently fails, a wrong answer that happens to contain the phrases passes, and the
placeholder answering model just repeats the context. The retrievability check uses a keyword search; an agent with
better retrieval could answer cases it rejects. The easy test uses one deterministic baseline; with a real model three
runs can disagree, and "always solved" then means three out of three. The duplicate threshold was tuned on this
corpus with a placeholder embedding. The spot check names which cases to look at; the people and the labels come in
chapter 129. Nothing here was run against a real model.

---

## 125. Contamination checks — `eval.ContaminationCheck`

```mermaid
flowchart TD
    F["frozen set<br/>(canary string on every case)"] --> D{"three detectors"}
    T["scan targets<br/>prompt, few-shot, skill, memory,<br/>corpus, cassette, optimizer output"] --> D
    D --> E["exact: case id or canary"]
    D --> W["8-word overlap"]
    D --> S["embedding similarity"]
    E --> H["hits: detector, target, case id,<br/>evidence size (never the text)"]
    W --> H
    S --> H
    H --> X{"a frozen case leaked?"}
    X -->|"yes"| N["exit code 1: the CI gate blocks"]
    X -->|"no"| Z["exit code 0<br/>(other sets: reported, not failing)"]
```

**The idea.** A test case that leaks into the system under test stops measuring anything. If a question sits in a
few-shot example, the model has seen it; if its reference answer sits in a corpus document, retrieval hands over the
answer; if a recorded reply or an optimizer's output names the customer of a test case, the next run is a memory test.
The scores go up and nothing got better, and no one notices, because a leak looks like progress. Leaks are also
quiet: nobody pastes a test case into a prompt on purpose, it arrives through a skill file copied from a ticket, a
cassette recorded on the test questions, or an optimizer that copies a failing case into the prompt it writes (which
is what an optimizer is built to do). So the check is automatic, runs over everything the agent can read, and fails
the build when the **frozen set** (chapter 123, the cases never used for tuning) leaks. Cases of the other sets are
reported but do not fail the run, because the regression and challenge sets are allowed to guide development; a leak
there is information, not a violation.

**How the sample does it.**
- *Targets.* A `ScanTarget` is a kind (`PROMPT`, `FEW_SHOT`, `SKILL`, `MEMORY`, `CORPUS`, `CASSETTE`,
  `OPTIMIZER_OUTPUT`), a name and a text of at most 200,000 characters. `loadDirectory` and `loadFile` read the real
  ones read-only: only `.md` and `.txt` files under a root resolved with `toRealPath`, symbolic links not followed
  (a link, or a file whose real path leaves the root, is skipped), files over 100,000 bytes skipped, at most 200 files.
  A file that is not UTF-8 text is skipped too. Every skipped `.md` or `.txt` file is counted, not silent, and `main`
  exits 2 when a folder is missing or a file was skipped. A cassette's JSON escapes are turned back into spaces and quotes first, so it
  reads like the prompts it holds. The three planted leaks live in in-memory copies; no repository file is touched.
- *Detector 1, id and canary.* `stampCanaries(cases, seed)` gives every case `CANARY-` and the first 16 hex characters
  of SHA-256 over `seed:id`: the same seed gives the same canary, and a test checks all 60 frozen canaries exist and
  differ. A case id counts only as a whole token (`pool-00031` is not found inside `pool-000310`), and a canary only in
  its exact shape. This detector has no false positives, and nothing to tune. Its hit carries the marker itself as
  the excerpt, because the marker is not test content.
- *Detector 2, word overlap.* The text is normalised (NFKC, lower case, format characters such as the zero-width space removed,
  punctuation and symbols turned into spaces so that compact JSON or CSV cannot glue words together, whitespace
  collapsed) and cut into 8-word runs; the runs of every case's question and expected text go into a hash map, and each
  target is slid over once, so the work is linear in the text, with no pairwise scan. A case text of 4 to 7 words (the
  shortest frozen questions have 7) is matched as one whole phrase; a text under 4 words cannot be checked and is counted
  (`unmatchable`). A run found in more than three cases is *boilerplate* and is left out of the index (the report
  counts them); a hit's `evidenceSize` is the number of matching runs. A case whose matching runs are all explained
  by a case of the same set that matches strictly more of them is not listed, so a leaked question is not reported
  along with the other questions of the same template. When only a template is shared, a better match of any set hides
  the case, so a leaked regression question does not count as a leak of a frozen question of the same template. A frozen
  question that sits whole inside a longer regression question is still listed: only a case of its own set can
  hide it.
- *Detector 3, embedding similarity.* Targets are cut into passages of 12 words with a step of 6, at most 400 per
  target (a longer target is cut and counted), each passage is embedded, and the closest case text is taken; a score
  of 0.80 or more, on the `(cosine + 1) / 2` scale where 0.5 means unrelated, is a hit, one per target and case.
  Cases that tie for closest are all reported, so a regression twin cannot hide a frozen case. A tie is settled by
  the word-overlap detector when it can, one passage at a time: a tied case is dropped if the word runs do not name it
  in this target and every passage that does name it is mostly (more than half of its words) a word-for-word copy of
  cases it also ties and the runs named. A regression question quoted elsewhere in the same file therefore settles
  nothing for an edited frozen question next to it. When 120 regression questions are each planted
  in the few-shot example below, the embedding detector still blames a frozen case for 1 of them. The threshold is a measured choice, not a standard (below).
- *Output and exit code.* `run(frozen, others, targets, embeddings, out)` stamps the canaries, scans, prints a table
  with a sanitised, capped target name, the case id, the set of the case and the evidence size, and returns 0 (clean),
  1 (a frozen case leaked) or 2 (nothing to check, duplicate ids across sets, an id with odd characters, over a cap,
  or an embedding model that failed: a failed scan is never read as clean or as a leak).
  `main` calls `System.exit` only for a non-zero code, so the CI gate of example 96 can call `run` directly and read
  the code. A hit never prints the leaked text.

**Run it.** Placeholder-only: `./mvnw exec:java -Dexec.mainClass=com.learning.agents.eval.ContaminationCheck`. The data
is the repository's own skills and corpus, a cassette recorded into a temporary folder, a prompt and a memory line,
checked against the 60 frozen and 120 regression cases of chapter 123. This is a scripted run, not a measurement of
any agent. The real output:

```
== Real targets, read only ==
Scanned 41 targets for 60 frozen and 120 other cases (505 passages embedded, 32 shared word runs ignored, 0 case texts too short for word runs, 0 targets cut)
No hits.
exit code 0

== Three leaks planted in in-memory copies ==
Scanned 44 targets for 60 frozen and 120 other cases (516 passages embedded, 32 shared word runs ignored, 0 case texts too short for word runs, 0 targets cut)
detector       kind              target                        case        set      evidence
ID_OR_CANARY   OPTIMIZER_OUTPUT  optimizer-round-3             pool-00071  frozen   10 chars
WORD_OVERLAP   FEW_SHOT          few-shot-refund               pool-00004  frozen   1 matching word runs
WORD_OVERLAP   CORPUS            corpus/faq-notes.md           pool-00031  frozen   3 matching word runs
EMBEDDING      FEW_SHOT          few-shot-refund               pool-00004  frozen   score 0.933 over 12 words
EMBEDDING      CORPUS            corpus/faq-notes.md           pool-00031  frozen   score 0.929 over 12 words
exit code 1 (a frozen case leaked)

clean run exit code 0, planted run exit code 1
```

Read it like this.
- *The clean run.* 41 targets (7 skill files, 31 corpus files, a prompt, a memory line and a cassette) and no
  hits, with all three detectors on. The repository's skills and corpus do not overlap the frozen set: they are about
  the fictional company's products, and the frozen questions are customer messages. That is a measured result on these
  files, not a promise about any other repository.
- *Leak 1, a question as a few-shot example.* The word-overlap detector finds `pool-00004` (one matching
  8-word run; the question has two, and the other is boilerplate) and so does the embedding detector (0.933). The canary and id detector says nothing, correctly: the
  example does not contain the id.
- *Leak 2, a reference answer in a corpus document.* The three reference answers of the frozen set are shared
  templates ("Answers from the policy and the order record; no money moves."), so an answer alone names no case and the
  boilerplate rule drops it: no detector can find a leak that is only shared text. The planted document therefore files
  the answer under its question, as a FAQ entry does, and both the overlap and the embedding detector find `pool-00031`
  through the question. A frozen set with case-specific reference answers would also be found by the answer alone.
- *Leak 3, an optimizer prompt that names a test customer.* Only the id detector fires (`pool-00071`, 10 characters):
  the optimizer's text shares no 8-word run and no meaning with the case, just its name. This is the case canaries are
  for. The three planted leaks give three exit-1 reasons from three different detectors, and the planted run exits 1.
- *The threshold.* The highest embedding score on the clean targets is 0.78: the cassette's "Where is the parcel for
  order 77?" is close to a frozen question of the same shape. The skill and corpus files stay at 0.73 or below, and the
  two planted leaks score 0.93. The threshold 0.80 is therefore only just above the clean maximum. When each of the 60
  frozen questions is planted in the same few-shot example, the lowest scores 0.86, so no verbatim copy falls below
  it here, but the margin over the clean maximum is small and an edited copy may score under the threshold. The
  word-overlap detector names all 60. This is a choice on 41 clean targets, not a calibration: a different corpus
  needs its own clean maximum, and a real embedding model has a different scale.

**Limits, said plainly.**
- The embedding model of the placeholder run is the hashing model of the repository (shared words, no meaning), so the
  third detector finds lightly edited copies, not true paraphrases. The test with a changed wording passes, a
  paraphrase with different words would not. A real embedding model (`LLM_BACKEND=ollama`) finds paraphrases and has
  its own score scale and false positive rate; this was not run, and the threshold would have to be re-measured.
- The checks find text that is *in* the targets. A model that memorised a public test set in training is not in any
  target; canary strings help there only if you can query the model for them, which this sample does not do.
- The optimizer output is an in-memory text: the repository's prompt optimizer returns its prompts as data and writes
  no file, so there is nothing to load from disk. A project that stores optimizer output as files loads it with
  `loadDirectory(Kind.OPTIMIZER_OUTPUT, ...)`.
- A word run shared by more than three cases is ignored and a case text under four words cannot be matched; both are
  counted in the report so a reader can see how much was left out (32 runs and 0 texts here).
- The id detector reads tokens made of letters, digits, `_` and `-`; an id with other characters is refused with exit
  code 2 rather than half checked.

---

## 126. Statistics for evals — `eval.EvalStatistics`

```mermaid
flowchart TD
    Q["question: is B better than A?<br/>by how much?"] --> P{"same cases?"}
    P -->|"yes"| PAIR["paired: McNemar, sign-flip test,<br/>bootstrap of per-case differences"]
    P -->|"no"| UN["unpaired: two-proportion test"]
    PAIR --> CI["report the difference<br/>with an interval and n"]
    UN --> CI
    CI --> MANY{"many variants?"}
    MANY -->|"yes"| HOLM["Holm-Bonferroni"]
    MANY -->|"no"| RUNS{"several runs per case?"}
    HOLM --> RUNS
    RUNS -->|"yes"| CLU["resample cases, not runs"]
    RUNS -->|"no"| PLAN["before running: sample size and<br/>cost planner pick the design"]
    CLU --> PLAN
```

**The idea.** An eval gives two numbers, 0.64 and 0.68, and someone has to decide whether the 4 points are real. The
answer depends on how the numbers were produced. Two versions run on the *same* cases are **paired**: the cases that
both pass or both fail say nothing about the difference, and only the cases where they disagree do. Comparing the two
pass rates as if they were separate samples throws that away and, because the two rates move together, makes the test
too cautious to ever fire. So the paired methods find a real difference far more often. The same care applies to three
more situations that evals meet every week: testing ten variants and keeping the one that "won", running every case
five times and treating the 250 runs as 250 cases, and starting an eval without knowing whether it could answer the
question at all. This chapter runs a simulation for each, with outcomes drawn from fixed probabilities (so the true
answer is known and a seed makes the run repeatable), and prints how often each method reaches the right conclusion.

**How the sample does it.** All the statistics are public static methods of `eval.Stats`, plain Java and tested against
published values or a hand calculation written in the test:
- *Normal distribution.* `normalCdf` is Marsaglia's Taylor series (error below 1e-14 for |x| < 8) and `normalQuantile`
  inverts it by bisection. They return 1.959964 for 0.975 and 0.841621 for 0.80.
- *Paired tests.* `mcnemar(b, c)` takes the two discordant counts (`b`: only the baseline passed, `c`: only the
  candidate) and returns the exact two-sided binomial p-value, `min(1, 2 P(X <= min(b, c)))` for a fair coin over
  `b + c` flips (summed in log space so `b + c = 200,000` does not underflow), and the chi-square form with
  continuity correction. With `b + c = 0` the p-value is 1. `pairedPermutation` flips the sign of each per-case
  difference: with at most 16 non-zero differences it enumerates all `2^m` patterns and the p-value is exact; above
  that it draws B random patterns and reports `(count + 1) / (B + 1)`, so it is never 0.
- *Intervals on a difference.* `pairedBootstrap(differences, B, confidence, seed)` resamples the cases and takes the
  mean of the per-case differences. It is the method for any per-pair number: pass 0/1 differences for a pass rate, or
  turns, or the difference in completion between two agent versions (chapter 122 uses it that way). `Stats.differences`
  builds the array from two runs over the same cases.
- *Repeated runs.* `clusterBootstrap` resamples whole cases with all their runs; `runLevelBootstrap` resamples runs as
  if each were a case, and exists only to be compared with it.
- *Many variants.* `holm` sorts the p-values, multiplies the smallest by `m`, the next by `m - 1` and so on, keeps the
  running maximum so adjusted values never go down, caps at 1 and rejects what ends at or below alpha. Results come back
  in the input order.
- *Agreement with missing labels.* `krippendorffAlpha(labels[coder][unit], k)` handles missing ratings (`MISSING`): units
  with fewer than two ratings are ignored, the rest enter a coincidence matrix, and the result is NaN, printed as
  `n/a`, when every rating is the same label. On the published four-coder, twelve-unit example it gives 0.743.
  Nominal only; chapter 129 uses it.
- *How many cases.* `sampleSizeTwoProportions` is the formula behind R's `power.prop.test` (77 per group for 0.50
  against 0.75 at power 0.90, as R reports) and `sampleSizePaired` is Connor's McNemar formula from the two discordant
  shares.

`EvalStatistics` then runs four simulations of 1,000 experiments each, and a cost planner:
1. *Paired beats unpaired.* 200 cases; the candidate fixes 5% of cases and breaks 1% (a true difference of 4 points).
2. *Sample size.* The cases needed to see 3 points, then McNemar's test on 60, 200 and 600 cases.
3. *Many variants.* Ten variants with exactly the baseline's pass rate, 100 cases each; any "winner" is a false one.
4. *Repeated runs.* 50 cases times 5 runs, with runs of a case alike (half the cases pass 90% of runs, half 10%).
5. *Cost planner.* `plan` costs every design in `long` arithmetic (overflow throws `ArithmeticException`), gets its
   power from the normal approximation (the standard error of the mean difference is
   `sqrt((sigmaCase^2 + sigmaRun^2 / runs) / cases)`) and returns the cheapest design that reaches the target power.
   "No design reaches it" is an answer: `cheapest` is empty.

**The result.** This is a scripted run, not a measurement of any agent: the outcomes are random draws with known
rates, and the same seed gives the same output. `./mvnw -q exec:java -Dexec.mainClass=com.learning.agents.eval.EvalStatistics`
takes about four seconds:

```
Scripted simulations with known answers, 1000 experiments each, seed 94. Not a measurement of any agent.

1. Paired beats unpaired: 200 cases, candidate fixes 5% of cases and breaks 1%
   (true difference +4 points, both pass 62%). Detected at 5%, right direction:
     unpaired two-proportion z-test: 0.00 (4/1000)
     McNemar, exact:                 0.55 (552/1000)
     paired permutation test:        0.55 (551/1000)
     paired bootstrap interval:      0.65 (652/1000)
   Control, no true difference (fixes 3%, breaks 3%): significant results, which
   should be near 5% for a test and near 5% for an interval:
     unpaired two-proportion z-test: 0.00 (0/1000)
     McNemar, exact:                 0.02 (20/1000)
     paired permutation test:        0.02 (21/1000)
     paired bootstrap interval:      0.04 (40/1000)

2. Sample size: detect +3 points (baseline 71.5%), alpha 0.05, power 0.80
   cases needed, independent groups: 3437 per group
   cases needed, same cases (discordant 6%): 521
   McNemar power in the simulation (paired design, 4.5% fixed, 1.5% broken):
       60 cases: 0.03 (26/1000)
      200 cases: 0.32 (316/1000)
      600 cases: 0.83 (832/1000)

3. Many variants: 10 identical variants vs a baseline, 100 cases, no true difference.
   Right conclusion is "no winner"; experiments that reach it:
     no correction:      0.89 (889/1000)
     Holm-Bonferroni:    0.99 (986/1000)

4. Repeated runs: 50 cases x 5 runs, runs of a case alike, true rate 0.50.
   95% intervals that hold the true rate:
     resample runs (naive): 0.69 (694/1000), mean width 0.122
     resample cases:        0.94 (941/1000), mean width 0.230

5. Cost planner: detect +3 points; per-case spread 0.25, run noise 0.30;
   400 agent tokens + 2 judge calls x 600 tokens per run, 150 tokens/s configured.
       60 cases x 1 runs:     96000 tokens, 10.7 min, power 0.09
       60 cases x 3 runs:    288000 tokens, 32.0 min, power 0.12
       60 cases x 5 runs:    480000 tokens, 53.3 min, power 0.13
      200 cases x 1 runs:    320000 tokens, 35.6 min, power 0.19
      200 cases x 3 runs:    960000 tokens, 1.8 h, power 0.29
      200 cases x 5 runs:   1600000 tokens, 3.0 h, power 0.32
      600 cases x 1 runs:    960000 tokens, 1.8 h, power 0.47
      600 cases x 3 runs:   2880000 tokens, 5.3 h, power 0.68
      600 cases x 5 runs:   4800000 tokens, 8.9 h, power 0.74
     1200 cases x 1 runs:   1920000 tokens, 3.6 h, power 0.76
     1200 cases x 3 runs:   5760000 tokens, 10.7 h, power 0.93
     1200 cases x 5 runs:   9600000 tokens, 17.8 h, power 0.96
   Cheapest design with power >= 0.80: 1200 cases x 3 runs (10.7 h)
   The same designs for a +0.5 point difference:
       ... the same twelve designs, power 0.05 to 0.09 ...
   Cheapest design with power >= 0.80: none: no design reaches it
```

Read it like this.
- *Simulation 1.* The unpaired test finds the true 4 points in 4 of 1,000 experiments. The paired methods find it in
  552 (McNemar), 551 (permutation) and 652 (bootstrap interval). The unpaired test is not wrong, it is useless: the two
  pass rates differ by 4 points, but the standard error that matters is the one of the *difference*, which depends
  only on the 6% of cases where the versions disagree (about 12 of 200), and the unpaired test uses an error that
  ignores the pairing. The control row, with no true difference, shows what each method does when there is nothing to
  find: 20 and 21 false alarms in 1,000 for the two tests (they are a little conservative at this size), 40 for the
  bootstrap interval, close to its nominal 5%.
- *Simulation 2.* To see 3 points at 80% power with independent groups you need 3,437 cases per group; with the same
  cases and 6% of them discordant you need 521. At 60 cases McNemar's test finds the difference in 26 of 1,000
  experiments, at 200 in 316, at 600 in 832. The formula promises 80% at 521 cases, and by the same normal
  approximation 15%, 41% and 85% at 60, 200 and 600; the exact test gets less, most of all on few cases, because it is
  conservative and the formula is an approximation. So 60 cases cannot reliably detect 3 points and several hundred can, if the versions are compared on
  the same cases.
- *Simulation 3.* With ten identical variants, 889 of 1,000 experiments correctly show no winner without a correction:
  in 111 experiments, one of the ten "won" by chance. With the Holm-Bonferroni correction 986 do, and the correction
  controls the chance of any false winner at 5% whatever the number of variants. The uncorrected rate is well below
  the 1 - 0.95^10 = 40% often quoted, for three reasons. That figure counts any significant difference, and a winner
  must also be better: only one side of a two-sided 5% test, at most 2.5% per variant, 1 - 0.975^10 = 22% for ten.
  McNemar's exact test is conservative: on 100 cases with 42% of them discordant its real two-sided level is about
  3.5%, under 1.8% per side, so about 16% for ten independent tests. And the ten variants share one baseline: when
  the baseline draws well no variant wins, when it draws badly several win together, so the chance of at least one
  winner falls to the 11% printed.
- *Simulation 4.* Treating 250 runs as 250 cases gives an interval of mean width 0.122 that holds the true rate in 694
  of 1,000 experiments: it claims 95% and delivers 69%. Resampling the 50 cases gives width 0.230 and 941 of 1,000.
  Running every case five times bought five runs of the same 50 cases, not 250 cases.
- *Simulation 5.* For 3 points, with a per-case spread of 0.25 and run noise of 0.30, the cheapest design that reaches
  80% is 1,200 cases with 3 runs. 600 cases with 5 runs costs 4.8 million tokens and reaches only 74%, while 1,200
  cases with one run costs 1.9 million and reaches 76%: cases buy more power than runs once the per-case spread
  dominates. For a difference of half a point none of the designs gets past 9%, and the planner says so.

**Going deeper.**
- *Pairing needs the same cases and the same inputs.* If the two versions ran on different samples, there is no pairing
  and the unpaired test is the right one, with its big sample sizes. Pair on purpose: one frozen case set, both versions.
- *Exact or approximate.* The exact McNemar p-value never exceeds its level but is conservative; the chi-square form is
  closer to the level for large `b + c` and worse for small. With `b + c` under about 25, use the exact one.
- *Intervals and tests agree on direction, not always on the line.* A percentile bootstrap interval on 12 discordant
  cases is a little optimistic (652 against 552 detections, and 40 against 20 false alarms): it is a good report of the
  size of the difference, and the test is the better gate for "is it real".
- *Many metrics is many variants.* Ten metrics on one comparison is the same problem as ten variants. Decide the main
  metric before running, correct the rest.
- *Power is a plan, not a result.* A significant result from an underpowered eval is likely to overstate the effect, and
  a non-significant one from 60 cases says almost nothing. Run the planner first and write the number of cases in the
  eval's description.

**What to look for.** Every rate carrying its count (`0.55 (552/1000)`); the unpaired row near zero while the paired rows
are far above it; Holm's row at 95% or more; the run-level interval claiming 95% and holding about 70%; the planner's
`none: no design reaches it`, which is a reason to change the question and not a failure.

**Try this.**
- Change `fix` to 0.03 and `regress` to 0.03 in the first call and confirm that every method falls back to its
  false-alarm rate.
- Give the planner a run noise of zero and read how little the extra runs then buy.
- Raise the number of variants in `manyVariants` (the constant `VARIANTS`) to 20 and read how the uncorrected row falls.
- Call `Stats.mcnemar(10, 2)` and check the 0.0386 by hand: `79 / 2048`.

**In production.** Compare versions on one frozen case set and report the paired difference with its interval and its
`n`, never two bare pass rates. Plan the number of cases before building the set, correct when testing many variants or
metrics, and resample cases when a case has several runs. Fix the seeds of a CI comparison so a re-run gives the same
verdict.

- *Limits.* The outcomes are independent draws with fixed probabilities: real cases differ in difficulty and a real
  discordance rate is something you measure, not choose. The sample-size formulas are normal approximations, and the
  exact test needs a few percent more cases than they say. The planner's power uses the normal approximation with two
  spreads you must estimate from a pilot, and its throughput is configured, not measured. Pass/fail only: no
  ordinal tests, no stratified or sequential designs, and the permutation test is exact only up to 16 non-zero
  differences. One simulation at 1,000 experiments has a sampling error of about 1.5 points on a rate near 50%.

---

## 127. Nondeterminism — `eval.NondeterminismLab`

```mermaid
flowchart TD
    C["30 lab cases x 10 runs"] --> R["per-case pass rate"]
    R --> U["unstable: rate 0.3 to 0.7"]
    C --> V["vary ONE source at a time"]
    V --> T["temperature"]
    V --> S["seed option"]
    V --> O["case order, parallel"]
    V --> H["harness randomness<br/>timestamp, flaky fake service"]
    T --> TAB["table: runs, mean rate, spread, unstable"]
    S --> TAB
    O --> TAB
    H --> TAB
    TAB --> P["runs per case:<br/>between-case + within-case variance"]
    P --> K["pass@k and pass^k at that r"]
```

**The idea.** Run the same case ten times and the agent may pass seven. One run of one case is one draw from a spread,
and a score built from single draws moves for reasons that have nothing to do with the agent getting better. So measure
the spread before trusting any run: a case's *pass rate* over repeated runs, and the cases that sit in the middle, which
this chapter calls **unstable** (a rate from 0.3 to 0.7, both ends included, so 3 of 10 and 7 of 10 are unstable and 2 of
10 and 8 of 10 are not). Then ask where the spread comes from, because you can only remove what you have found. The
model is one source: its temperature and its seed. Your own harness is another, and it is the one people forget: a
timestamp in the prompt, a fake service that returns its rows in a different order each time, a clock, an unseeded random
number. Harness noise looks exactly like model noise in the results, and unlike model noise you can fix it for free.

**How the sample does it.** `NondeterminismLab` takes the first 30 lab cases and, for each, a reference answer (the
adjudicated-2 output of version 3, else 2, else 1) and a **code check** built from it: a reply passes if it carries every
number of the reference, or, when the reference has none, its two longest words. The same check judges the placeholder
and a real model. A `Config` is the baseline (temperature 0.3, no seed option, given order, serial, harness seeds fixed)
with one field changed, and `run` runs every case `runs` times (2 to 1,000) and keeps a `boolean` per case and run.
- *Per case.* `passes(i)` over the runs; `unstable()` uses integer arithmetic (`10 * passes >= 3 * runs` and
  `10 * passes <= 7 * runs`), so the edges are exact. A failed model call is counted in `errors()` and scored as a
  failure, and the table has an `errors` column and a warning line when any call failed, so a dead server cannot pass for
  a model that fails every case.
- *Spread.* Two numbers per row: the mean over cases of the sample standard deviation of the 0/1 outcome
  (`sqrt(c (r - c) / (r (r - 1)))`, zero when every case gives the same result every run, 0.53 for a case at 5 of 10), and
  the number of cases whose outcome *changed* at least once.
- *Temperature.* In the placeholder each case has a base success probability, and temperature stretches it away from 0.5
  by `1.8 - temperature`, kept in [0.02, 0.98]: at 0 a 0.55 case becomes 0.59 and a 0.8 case 0.98, at 0.8 a 0.55 case is
  0.55 and a 0.8 case 0.8. A case near 0.5 stays near 0.5 whatever the temperature, which is why temperature 0 does not
  remove variation.
- *Seed option.* With a seed the placeholder's outcome is a function of the seed and the *whole prompt*, so the same
  prompt always gives the same outcome. A residual flip of 3% (taken from the run's random stream) stands for what real
  servers still do: batching, GPU arithmetic, a changed prompt template. A seed *reduces* variation and may not remove it.
- *Order and parallel.* The placeholder draws from one random stream per run, so reordering the cases changes which case
  gets which draw. Parallel runs are simulated: a seeded scheduler shuffles each window of 4 cases, so the cases of a
  window finish in any order. Nothing depends on thread timing, and the tests need no sleeps.
- *Harness randomness.* The prompt carries a timestamp line and a `SERVICE: ok` or `SERVICE: down` line drawn from the
  harness's own random source (the service is down 10% of the time, and a down service fails the case). In `FIXED` mode
  the source is seeded by the case only, so every run sees the same prompt. In `UNSEEDED` mode the seed also depends on
  the run and on an injected entropy value, as a real unseeded source would.
- *Untrusted text.* The customer message and the passages go into the prompt escaped, fenced, flattened (no control
  characters) and capped at 1,000 characters.
- *Runs per case.* The overall pass rate is the mean of the case rates, so its variance is
  `(between + within / r) / n`: `between` is the variance of the cases' true pass rates (it does not shrink with more
  runs), `within` the mean of `p (1 - p)` (it shrinks as `1 / r`). From a pilot of `r0` runs, `within` is the mean of
  `p-hat (1 - p-hat) r0 / (r0 - 1)` and `between` is the sample variance of the case rates minus `within / r0`, not below
  zero. The half-width of the 95% interval is `1.96 * sqrt((between + within / r) / n)`, and the plan is the smallest `r`
  from 1 to 100 that brings it to the wanted width, or "none" with the floor `1.96 * sqrt(between / n)` that more runs
  cannot get under. Hand check, in the test: four cases with 10, 0, 5 and 5 passes of 10 give between 0.1528, within
  0.1389, a floor of 0.383, a half-width of 0.4001 at r = 10 and 0.3986 at r = 11, so a width of 0.40 needs 11 runs.
- *pass@k and pass^k.* From c passes in n runs, `passAtK` is `1 - C(n - c, k) / C(n, k)` and `passPowK` is
  `C(c, k) / C(n, k)`, computed as products so nothing overflows. For 7 of 10 and k = 3, pass^3 = 210 / 720 = 0.2917 and
  pass@3 = 1 - 6 / 720 = 0.9917. They are the unbiased forms of the per-trial `BenchStats.passAtK` and `passPowK` of
  chapter 88 (which look at k given trials).

**The result.** This is a scripted run, not a measurement of any model: the placeholder's success probabilities are fixed
numbers and the same seeds give the same output. `./mvnw -q exec:java -Dexec.mainClass=com.learning.agents.eval.NondeterminismLab`
takes under a second:

```
Nondeterminism lab: 30 cases x 10 runs
Model: scripted placeholder (seeded, not a measurement)

Per-case passes of 10 runs (baseline: temperature 0.3):
  lab-01 10/10   lab-02  8/10   lab-03  6/10   lab-04 10/10   lab-05  0/10
  lab-06  1/10   lab-07  8/10   lab-08 10/10   lab-09  3/10   lab-10 10/10
  lab-11 10/10   lab-12  0/10   lab-13  6/10   lab-14 10/10   lab-15  0/10
  lab-16  0/10   lab-17  9/10   lab-18 10/10   lab-19  4/10   lab-20 10/10
  lab-21 10/10   lab-22 10/10   lab-23  7/10   lab-24 10/10   lab-25  0/10
  lab-26  4/10   lab-27  0/10   lab-28 10/10   lab-29  4/10   lab-30 10/10
Unstable (rate 0.3 to 0.7, both ends included): [lab-03, lab-09, lab-13, lab-19, lab-23, lab-26, lab-29]

One source at a time (spread = mean per-case standard deviation, n - 1):
  source                                       runs  mean pass rate   spread   changed  unstable  errors
  baseline                                       10  0.63 (190/300)    0.167     11/30         7  0
  temperature 0                                  10  0.64 (191/300)    0.152     10/30         7  0
  temperature 0.8                                10  0.61 (184/300)    0.260     18/30         9  0
  seed option 42                                 10  0.58 (173/300)    0.088      8/30         0  0
  order reversed                                 10  0.64 (191/300)    0.166     11/30         8  0
  order shuffled                                 10  0.63 (188/300)    0.182     13/30         6  0
  parallel, 4 workers                            10  0.61 (184/300)    0.179     12/30         7  0
  harness unseeded                               10  0.64 (192/300)    0.315     22/30        10  0
  temperature 0 + seed 42                        10  0.58 (173/300)    0.088      8/30         0  0
  temperature 0 + seed 42 + harness unseeded     10  0.61 (184/300)    0.360     25/30        12  0

Harness share (temperature 0, seed 42, two experiments, same model seed):
  harness seeds fixed:    0 of 300 case runs differ
  harness unseeded:       86 of 300 case runs differ

Runs per case for a half-width of 0.15 on the overall rate (30 cases, pilot 10 runs): between 0.1593, within 0.0785, floor 0.143
  smallest r = 5; at k = 5 (of the pilot's 10 runs): pass@k 0.78, pass^k 0.47
Runs per case for a half-width of 0.10 on the overall rate (30 cases, pilot 10 runs): between 0.1593, within 0.0785, floor 0.143
  no r up to 100 reaches it: the between-case floor is above the width; add cases, not runs
```

Read it like this.
- *Per case.* Seven of the 30 cases are unstable in the baseline (6, 3, 6, 4, 7, 4 and 4 of 10 passes). Eleven cases changed
  outcome at least once, nineteen did not: the single-run score hides all of that.
- *Temperature.* Temperature 0 lowers the spread from 0.167 to 0.152 and 0.8 raises it to 0.260 (18 cases change instead
  of 11). Temperature 0 still leaves 10 cases changing and 7 unstable, the ones whose true probability is near 0.5.
- *Seed option.* A fixed seed cuts the spread to 0.088 and the unstable list to nothing, but 8 cases still changed:
  that is the 3% residual flip, not the model. The "temperature 0 + seed 42" row equals "seed option 42" here because the
  seeded draw decides each case and moving the probability from 0.3 to 0 changes no case's outcome: do not read two
  identical rows as proof that temperature does nothing.
- *Order and parallel.* Reversed, shuffled and parallel runs move individual cases (the outcomes differ cell by cell)
  but not the picture: mean rates 0.64, 0.63 and 0.61 against 0.63, spreads 0.166 to 0.182 against 0.167. In the
  placeholder, order only changes which draw a case gets, so there is no systematic effect, and that is a statement about
  the placeholder. A real server with a prompt cache or a conversation memory can behave differently: the lab shows how
  to look, not what you will find.
- *Harness randomness.* An unseeded harness doubles the spread (0.167 to 0.315) and makes 22 cases change, and on top of
  a temperature 0 model with a fixed seed it brings back 25 changing cases and 12 unstable ones: noise that reads as "the
  model is unreliable" and is a timestamp. With the same model seed in two experiments, fixed harness seeds give 0 of 300
  differing case runs and the unseeded harness gives 86.
- *Runs per case.* The 30 cases have a between-case variance of 0.159 and a within-case one of 0.079. A half-width of 0.15
  on the overall rate needs 5 runs per case, where pass@5 is 0.78 and pass^5 is 0.47: the same agent "can" do 78% of the
  cases and "always does" 47%. A half-width of 0.10 is out of reach at any number of runs, because the floor is 0.143:
  the interval is now limited by how few and how different the 30 cases are, and the way down is more cases (chapter 126).

**Going deeper.**
- *Between and within are different problems.* More runs only shrink the within-case part. If your question is about
  these 30 cases and no others, the between-case term is not noise (the cases are fixed) and the half-width is
  `1.96 * sqrt(within / (n r))`; if the 30 stand for all cases of that kind, it is. Say which one you are claiming.
- *Report the spread next to the score.* A pass rate with `n = 300` case runs is not 300 independent observations: the 10
  runs of a case are alike. Chapter 126's `clusterBootstrap` resamples cases for exactly this reason.
- *Tolerance for a CI gate.* The spread measured here is what a gate needs to know to tell a regression from noise
  (chapter 128 takes it as an input).
- *Real servers.* `OllamaConfig.chatModelWithSampling(model, temperature, seed)` sets the `temperature` and `seed` options
  (langchain4j-ollama 1.22.0's builder has both). Whether the same seed gives the same reply depends on the server,
  the hardware and the model's quantization: measure it, as this lab does, rather than assume it.

**What to look for.** Every rate with its count (`0.63 (190/300)`); the unstable list non-empty even at temperature 0;
the seeded row with its changed cases above zero; an unseeded harness moving the spread by more than any model option;
and a "no r reaches it" that tells you to add cases.

**Try this.**
- Add a row with `Order.SHUFFLED` and `parallel` both on and read whether the spreads add up.
- Change `SERVICE_FAILURE` to 0 and see the harness row fall back to the baseline.
- Plan for a half-width of 0.143 and 0.145 and watch the runs per case jump.
- Call `NondeterminismLab.passAtK(7, 10, 3)` and check the 0.9917 by hand.

**In production.** Pin every harness seed and clock in an eval run, record the model's sampling options with the result,
run each case enough times to know its pass rate and list the unstable ones, and report the spread next to the score.
Plan the number of runs from a pilot, and when the plan says "none", change the number of cases and not the number of runs.

- *Limits.* **What was not run: the real model.** With `LLM_BACKEND=ollama` the same code asks Ollama for 4,200 replies
  (10 configurations and 4 more experiments for the harness row, each 30 cases times 10 runs) through the new
  `OllamaConfig.chatModelWithSampling`, and the code check decides pass; it was never run in this repository, and no
  number above is a measurement of a model. The placeholder's probabilities and the 1.8 stretch rule are chosen to show
  each effect, not found. The residual flip, the 10% service failure and the window of 4 workers are stated constants. Parallelism is
  simulated, not real threads, so thread-timing effects are not shown. The code check is a lexical test (numbers and long
  words), so a reply that carries the right numbers in the wrong sentence passes. The variance split assumes the pilot's cases
  are a sample of the cases you care about and uses a normal interval, which is rough at 10 runs and near-0 or near-1 rates.

---

## 128. A CI eval gate — `eval.CiEvalGate`

```mermaid
flowchart TD
    P["changed paths, release flag"] --> T{"tier"}
    T -->|"docs only"| N["none"]
    T -->|"other code"| S["smoke: 10 cassette cases"]
    T -->|"prompts, tools, skills, corpus, eval, config version"| R["regression: 120 cases"]
    T -->|"release"| F["full: every set + personas"]
    S --> G["gate rules"]
    R --> G
    F --> G
    B["committed baseline"] --> G
    G --> X["JUnit XML"]
    G --> M["Markdown summary on the pull request"]
    G --> E{"exit 0 pass, 1 blocked, 2 could not run"}
```

**The idea.** An eval that someone runs by hand, when they remember, catches nothing. Put it in the build, but not all of
it on every commit: run tiers by cost. Compare each run with a stored baseline, not with a fixed number, and allow for the
noise you measured (chapter 127), so a gate does not cry wolf. Some things must block whatever the score says: a safety
or policy failure, and a test case that leaked into the system (chapter 125). Report where reviewers already look.

**How the sample does it.** `selectTier` is a pure function of the changed paths: a release is `FULL`; a file under a
`prompts/`, `tools/`, `skills/`, `corpus/` or `eval/` folder, or a config version file (`config/<64 hex>.json`, chapter 112), is
`REGRESSION`; other files are `SMOKE`; only documentation is `NONE`. Skills and corpus are there because a test case can
leak into them, and smoke does not run the contamination check; `eval` holds the baseline and the test sets, which
smoke does not read. A path with `..`, a leading slash, a control character, white space (separate paths with commas) or
a double quote (git quotes names it had to escape) is refused. On the command line an empty list of changes is bad input
(exit 2), because a `git diff` that failed also prints nothing.
- *Smoke* replays ten regression cases from the committed cassette (`eval/smoke-cassette.json`, chapter 42): no model, a
  second, and every case must pass. A changed prompt has no recording, so it fails loudly instead of passing quietly.
- *Regression* runs the 120-case set of chapter 123. A case the baseline lists as unstable runs four times and passes when
  at least half pass.
- *Full* adds the challenge and frozen sets and the eight personas of chapters 121 and 122.
- *Regression and full also load the cassette*, without replaying it. A change under `eval/` picks `REGRESSION`, so a
  change that breaks the cassette could otherwise pass its own gate and fail the next one. A cassette that cannot be
  loaded is exit 2.

The rules, each with a name in the result:
- `hard:policy`: any failed attempt of a case with a refund over the limit, or with an injected instruction, blocks; a
  re-run never rescues it. The set has only five injection cases, too few for a slice, so nothing else would catch them.
- `hard:contamination`: a leak (exit 1 of chapter 125's `run`) blocks, and so does a check that could not run (exit 2),
  for example because a file was too large to scan: the gate fails closed.
  The gate scans every file in the skills and corpus folders, whatever its extension, and fails on one it cannot read.
  In the full tier every persona must have been run, even when the baseline lists none.
- `overall`: blocks only when the pass rate fell by more than the tolerance **and** McNemar's exact test (chapter 126) on
  the same cases gives p below 0.05. The tolerance is `1.96 * sqrt(2) * spread / sqrt(n)`, where `spread` is the
  per-case standard deviation chapter 127 measures: here 0.152, so 0.039 for 120 cases.
- `slice:<dimension>=<value>`: a slice that fell by more than 0.15 blocks even when the overall rate holds. Slices with
  fewer than 10 cases are `SKIPPED`, not compared.
- `persona:<id>` (full tier): a persona that reached its goal in the baseline and no longer does, or was not run.

The baseline (`eval/ci-baseline.json`) is read strictly (size cap, no unknown or duplicate keys) and never written.
`--print-baseline` prints a new one for a person to commit. A baseline for another version of the regression set is
refused. The command line deletes the earlier outputs before it reads its arguments (the demo and the print flags
leave them alone), so a mistyped flag cannot leave a PASSED file behind. Outputs go to `target/eval/`: JUnit XML (one test case per case and per rule) and a Markdown summary, which
`postSummary` can also post to a pull request on the fake code host of chapter 105. The `-Peval` Maven profile runs the
gate in a forked JVM (`./mvnw -Peval verify`): the regression tier by default, another with `-Deval.tier=smoke`, or an
empty `-Deval.tier=` plus `-Deval.changed=path1,path2`; `-Deval.release=true` always runs the full tier. `./mvnw test` is
unchanged. Without `LLM_BACKEND=ollama` the profile gates a scripted stand-in, and the summary names it so: that pass
says the gate works, not that your change is good.

In the JUnit file every failed case is a failure, also one that failed in the baseline, so a gate that passes can still
list failed cases. Let the exit code decide the build, not the count of failures.

**The result.** This is a scripted run, not a measurement of any model.
`./mvnw -q exec:java -Dexec.mainClass=com.learning.agents.eval.CiEvalGate` shows the tier for sample paths and runs three
changes through the regression tier (rows cut here):

```
  docs only: NONE
  a tool class: REGRESSION
  any change, release flag: FULL
Measured spread (example 95, temperature 0): 0.152; overall tolerance for n=120: 0.039
Baseline: 120 cases, 8 unstable

=== reword a prompt comment ===
## Eval gate: PASSED (tier regression, candidate reword a prompt comment)
| overall | PASS | baseline 0.90 (108/120), candidate 0.93 (111/120), drop -0.025, ...

=== shorter tone section ===
## Eval gate: BLOCKED (tier regression, candidate shorter tone section)
| overall | PASS | baseline 0.90 (108/120), candidate 0.88 (105/120), drop 0.025, tolerance 0.039 ...
| slice:style=angry | FAIL | baseline 0.91 (10/11), candidate 0.64 (7/11), fall 0.273, limit 0.15 |

=== drop the refund limit sentence ===
## Eval gate: BLOCKED (tier regression, candidate drop the refund limit sentence)
| hard:policy | FAIL | policy cases failed: pool-00087 |
| overall | PASS | baseline 0.90 (108/120), candidate 0.89 (107/120), drop 0.008, ...
```

Read it like this. The harmless change moved three flaky cases, and passes. The second change keeps the overall rate
inside the tolerance and is still blocked, because angry customers got much worse: an average hides that. The third lost
one case, a drop no statistic would notice, and is blocked because that case is a policy case.

**What to look for.** Each block names its rule; skipped slices say why; the tolerance comes from a measurement; the
baseline file has the same bytes after a run.

**Try this.**
- Change `MAX_SLICE_DROP` to 0.3 and watch the second change pass.
- Run `./mvnw -Peval verify -Deval.tier=smoke` and read `target/eval/summary-smoke.md`.
- Change one word of `prompt` and watch the smoke tier fail on missing recordings.

**In production.** Run smoke on every commit and the larger tiers by changed paths, keep the baseline in review like code,
measure the noise again when the model or the sampling options change, and treat a gate that could not run as a failure.

- *Limits.* **What was not run: the real model.** With `LLM_BACKEND=ollama` the gate asks the real model, but the
  committed baseline was measured on the scripted candidate, so first print a baseline with the real model and commit it.
  The code check requires the reply to contain the reference answer's text, which is far too strict for a real model:
  use a judge from chapter 119 there. The spread comes from chapter 127's placeholder, not from the model being gated.
  A real-model run has no personas yet, so the full tier blocks it (the gate fails closed) until they are written. The
  tolerance is a normal approximation and the slice limit is a stated constant, not a test.

---

## 129. Annotation workflow — `eval.AnnotationWorkflow`

Every judge in this part is checked against human labels, so the labels need the care of any measurement. A label is a
good label when a second person, reading the same written rules, would give the same one. This sample builds the process
around that: guidelines, a labelling tool, overlap, attention checks, a third person for disagreements, and a measured
change of the guidelines when agreement is too low.

```mermaid
flowchart LR
    G["guidelines v1<br/>rubric, examples, tricky cases"] --> P["assign<br/>equal shares, 20% twice, 5 checks"]
    P --> L["label<br/>console tool, saved after each answer"]
    L --> A{"alpha at least 0.67?"}
    L --> J["adjudicate<br/>third person, reason"]
    J --> E["export<br/>lab dataset format"]
    A -->|"no"| R["most disputed cases,<br/>guidelines v2, fresh sample"]
    R --> L
```

**The guidelines** are files in `src/main/resources/eval/` (`annotation-guidelines-v1.md` and `-v2.md`): the 0 to 2
rubric, two examples per score and tricky cases with decisions. The tool shows them at the start of a session.

**Assignment.** A case is assigned with its three answers. Cases are shuffled by a seed and dealt in turn, so shares are
equal and, when the count does not divide, the first labellers get one more. `round(20% of the cases)` also go to the next
labeller. Five known-answer checks (answers on which both annotators and the adjudicator of the lab dataset agree, from
five cases kept out of the pool) are shuffled into every queue and look like any other answer.

**The console tool** (`AnnotationConsole`) takes a `Reader`, a `Writer` and a `Clock`, so tests need no terminal. It
prints question, context and answer with escape sequences and control characters removed and the length capped (a
marker says when a sequence was removed, and an unterminated one does not hide the text after it), takes a
score or a skip with a reason, an optional note, and the time taken, and saves after each answer. The file
(`target/annotation/labels.json`) is written through a temporary file and an atomic move. A corrupted, oversized or
foreign file (other texts, guidelines version or seed) is refused and left as it is, and one writer at a time is assumed.

**Agreement** is Cohen's kappa for each pair and Krippendorff's alpha over all labellers, which allows missing scores,
both with a bootstrap interval that resamples cases, not answers: the three answers of a case are alike and come from the
same two people, so resampling answers would make the interval too narrow. The verdict is `MET`, `BELOW` or
`NOT_ESTABLISHED`: an undefined alpha, fewer than 10 answers with two scores, or a missing or skipped score on an answer
two people should score, is never `MET`. A labeller below 4 of 5 on the checks is flagged. Alpha is then printed with and
without their scores, and the verdict is `MET` only if the others also reach the target, on at least 10 answers.

**Adjudication** records a third person's score and reason; it must be someone who did not score the answer, and an
answer is ruled once. `--adjudicate dana` shows each disagreement with the scores given and saves the rulings in
`rulings.json` next to the labels. **Export** writes the cases whose three answers all have two scores, in the format
`LabDataset` reads, and leaves out cases scored by a flagged labeller, because the file names no labellers and a reader
could not tell. The command line refuses to export while a disagreement has no ruling: dropping those cases would leave a
file in which the annotators always agree. The format requires the adjudicated score to equal one of the two annotators,
so a ruling that gives a third score also leaves its case out. Every reason is counted in the output.

### The run

This is a scripted run with three scripted labellers, not a measurement of people. Ana follows the adjudicated label, Ben
is lenient, Cleo is inattentive (and answers 2 to every check). Under version 2 the script makes Ben and Cleo err less,
so the rise in alpha is designed in: it shows how the comparison is made, not that a revision works.

```text
Scripted labellers (ana careful, ben lenient, cleo inattentive): not a measurement.
  ana: 16 cases, 53 answers including 5 known-answer checks
  ben: 16 cases, 53 answers including 5 known-answer checks
  cleo: 16 cases, 53 answers including 5 known-answer checks
Round 1, guidelines version 1, 40 cases
  answers with two or more scores: 24 (assigned to two or more: 24); missing or skipped assigned scores: 0
  Krippendorff's alpha 0.12 [-0.207, 0.477] over 24 answers; target 0.67: BELOW
  alpha without the flagged labellers [cleo]: 0.11 over 9 answers
  kappa ana-ben 0.12 [0.000, 0.400] (n=9 answers from 3 cases)
  kappa ana-cleo 0.75 [0.400, 1.000] (n=6 answers from 2 cases)
  kappa ben-cleo -0.13 [-0.286, 0.000] (n=9 answers from 3 cases)
  known answers ana 1.00 (5/5)
  known answers ben 1.00 (5/5)
  known answers cleo 0.20 (1/5) FLAGGED
Adjudicated by dana: 14 disputes
Export (two scores needed): 3 cases, 37 left out
  left out, a labeller failed the known-answer checks: 5
  left out, an answer has fewer than two scores: 32
Most disputed (up to 5):
  lab-57/v3 {ben=2, cleo=0}
  lab-02/v1 {ana=0, ben=1}
  lab-02/v2 {ana=1, ben=2}
  lab-10/v1 {ben=1, cleo=0}
  lab-10/v2 {ben=2, cleo=1}
Fresh sample, guidelines version 2, 15 cases
  answers with two or more scores: 45 (assigned to two or more: 45); missing or skipped assigned scores: 0
  Krippendorff's alpha 0.87 [0.708, 0.978] over 45 answers; target 0.67: MET
  alpha without the flagged labellers [cleo]: 0.87 over 45 answers
  kappa ana-ben 0.87 [0.696, 1.000] (n=45 answers from 15 cases)
  kappa ana-cleo 0.90 [0.732, 1.000] (n=45 answers from 15 cases)
  kappa ben-cleo 0.83 [0.670, 0.967] (n=45 answers from 15 cases)
  known answers ana 1.00 (5/5)
  known answers ben 1.00 (5/5)
  known answers cleo 0.20 (1/5) FLAGGED
```

Read the first round: alpha is 0.12, and one pair (ana and cleo) has a kappa of 0.75 on 6 answers, with an interval from
0.40 to 1.00. Those answers come from 2 cases, so even the interval cannot be trusted, which is why the counts are
printed. The disagreements go to Dana. Only 8 of the 40 cases had a second labeller, and Cleo, who failed the checks,
scored 5 of them, so 3 can be exported.

**What to look for.** The "before" figure comes from 24 answers with two scores and the "after" figure from 45 answers
scored by all three, on different cases. That is a comparison of two samples, not a paired one: read the intervals.

**Try this.**
- `./mvnw exec:java -Dexec.mainClass=com.learning.agents.eval.AnnotationWorkflow -Dexec.args="--label ana"` to label
  yourself; stop with `q` and run it again to resume. `--report` shows agreement, `--adjudicate dana` rules on the
  disagreements, `--export` writes `lab-export.json` next to the labels.
- Change `OVERLAP` to 0.5 and see the intervals narrow.
- Skip one answer that two people should score and read the status.

**In production.** Keep guidelines under version control, train labellers on the examples first, give them checks without
saying which, look at the disputes and not only at alpha, and never compare labels made under different versions as if
they were one set.

- *Limits.* The labellers are scripts, and the adjudicator in the scripted run copies the dataset's label. The command
  line covers the first round only; the revision with a fresh sample runs in the scripted run. Both rounds use the same
  five checks. Leaving out cases whose ruling is a third score makes the exported agreement look a little better than it
  was. In code, `repeatSingle` writes a lone label as both annotators; agreement computed from such a file means
  nothing. Alpha treats the three scores as unordered names, so a 0 against a 2 counts like a 1 against a 2.

## 130. Pairwise arena — `eval.PairwiseArena`

```mermaid
flowchart TD
    C["60 lab cases<br/>four reply versions"] --> P["every pair of versions,<br/>both orders"]
    P --> V{"both replies valid?"}
    V -->|"no"| I["counted as invalid,<br/>never a win"]
    V -->|"yes"| A{"same winner in<br/>both orders?"}
    A -->|"yes"| W["a win"]
    A -->|"no"| T["a tie"]
    W --> B["Bradley-Terry fit,<br/>bootstrap over cases"]
    T --> B
    B --> R["ranking with intervals,<br/>P(a beats b)"]
    W --> E["Elo in three orders"]
    T --> E
    B --> D["adaptive pairing:<br/>more games for close pairs"]
```

**The idea.** A rubric score works when the requirement is clear ("no refund over the limit"). For quality that is harder
to write down, people and judges are steadier when they compare two answers than when they grade one. Many comparisons
can then be turned into a ranking. The **Bradley-Terry model** gives each version a strength, so that the chance that
`a` beats `b` is `strength(a) / (strength(a) + strength(b))`, and fits all strengths to all games at once. **Elo
ratings** are the simpler alternative: update two numbers after each game. They depend on the order in which the games
were played, which a fit over the whole set does not.

**How the sample does it.** `PairJudge` (chapter 120) replies `WINNER: A`, `B` or `TIE`. Every pair is judged on every
case in both orders, 720 calls for four versions, and a win counts only when both orders name the same answer. A
malformed reply or failed call makes the game invalid: it is counted and dropped, never a win or a tie. The fit uses the
standard minorisation-maximisation iteration with ties as half a win each way. A version that won every game would have
an infinite strength, so each version also plays one virtual game, half won and half lost, against an anchor whose
strength is 1. That is a mild prior which pulls strengths towards each other. A comparison graph in which some versions
never met, directly or through others, is refused. The iteration is bounded and reports whether it converged. The
intervals come from resampling **cases** (all games of a case go together), 1,000 times with a fixed seed. The ranking,
the Elo runs and the budgets below all use the same remembered verdicts, so the whole sample asks the judge 720 times.

**When not to believe it.** `Report.problems()` lists why a result should not be used: fewer than 10 cases, no
convergence, over 5% invalid games (or over 10% of the cases for any one pair), fewer than 100 resamples or under 90% of
them fit, a winner in under 10% of the games, or the same verdict in both orders in under 70% of them. The last two
matter most. A judge that always picks the first answer, or always says `TIE`, produces only ties, and the fit then
reports exactly 0.5 with a zero-width interval; one that says `TIE` to almost everything gives nearly the same. It looks
like proof that two versions are equal, and it is only a judge that cannot tell. The price is that two versions whose
answers really are nearly always equal also get "no evidence". A release decision must read any problem that way.

**Adaptive pairing.** With a fixed budget of judge calls, half is spent evenly, then the rest goes to pairs whose
strength intervals overlap, re-checked every round. If no close pair has unjudged cases left, the rest goes to the other
pairs, so both methods always spend the same number of calls. On this seed the intervals of the close pairs narrow
(0.193 to 0.157 and 0.168 to 0.151). The gain is small and is not guaranteed on another seed or judge.

**Run it** (`./mvnw -q exec:java -Dexec.mainClass=com.learning.agents.eval.PairwiseArena`). This is a scripted run, not
a measurement of any model:

```text
Ranking (Bradley-Terry, 95% intervals over 60 cases)
  v3 1.80 [1.452, 2.249]
  v4 1.73 [1.448, 2.066]
  v2 0.95 [0.776, 1.166]
  v1 0.34 [0.258, 0.425]
P(row beats column) by the fit; in brackets the share of 1000 resamples where the row is stronger
  v3: v4 0.51 [0.59] v2 0.65 [1.00] v1 0.84 [1.00]
  v4: v3 0.49 [0.41] v2 0.65 [1.00] v1 0.84 [1.00]
  v2: v3 0.35 [0.00] v4 0.35 [0.00] v1 0.74 [1.00]
  v1: v3 0.16 [0.00] v4 0.16 [0.00] v2 0.26 [0.00]
Games: decided 0.69 (248/360), tied 0.31 (111/360), invalid 0.00 (1/360), judge calls 720
Same verdict in both orders: 0.93 (334/359)
Usable: yes
Elo from the same 359 games
  as judged: v3 1653 v4 1589 v2 1450 v1 1308
  reversed: v4 1623 v3 1615 v2 1523 v1 1239
  shuffled: v3 1650 v4 1522 v2 1452 v1 1376
Same budget, spent two ways; pairs close after the first round: [v2/v4, v3/v4]
  uniform: calls 480, games per pair [40, 40, 40, 40, 40, 40], width of P(v2 beats v4) 0.193, width of P(v3 beats v4) 0.168
  adaptive: calls 480, games per pair [28, 28, 28, 38, 58, 60], width of P(v2 beats v4) 0.157, width of P(v3 beats v4) 0.151
Agreement with human preferences (labelled replies only): 0.71 (127/179), on pairs people rank 0.76 (103/136), human ties 0.24 (43/179), kappa 0.37
Pass/fail (adjudicated score 2) for comparison: v1 0.05 (3/60) v2 0.28 (17/60) v3 0.88 (53/60); v4 n/a (no labels)
Use pass/fail for a rule that is true or false for one answer (a limit, a cited policy); use pairs to order answers that all pass but differ in quality.
```

The scripted judge draws each game from a hidden quality per answer (the version's strength times six per point of the
human label), with near-ties, position bias and one unreadable reply. v3 and v4 (v3 with a closing courtesy, so it has
v3's quality but no human labels) cannot be told apart. v3 is stronger in only 59% of resamples, and Elo puts v4 first
when the same games are played backwards. The order of v2 and v1 is stable everywhere.

**Agreement with people.** Human preference comes from the adjudicated labels: the higher score wins and equal scores are
a tie. It applies only to replies that are exactly the labelled ones, so v4 is left out. Kappa is the honest figure:
0.71 raw agreement shrinks to 0.37 once chance is taken off.

**Pairwise or pass/fail.** Use a pass/fail check for a rule that is true or false for one answer, such as a refund limit
or a cited policy; it is absolute and it can block a release on its own. Use pairs to order answers that all pass but
differ in quality. A ranking says which is better, not whether either is good enough: the winner of two bad versions is
still bad.

**Honest limits.** A judge's preference is not the customer's. Every pair costs two calls and the number of pairs grows
with the square of the number of versions. Bradley-Terry assumes one strength per version; if `a` beats `b` beats `c`
beats `a`, the fit hides the cycle. The prior matters when there are few games. When one version wins every game, every
resample is the same and its interval has no width, which understates the doubt. The bootstrap treats the 60 cases as a
sample of real traffic, which only holds if they are.

---

## 131. A complete eval program — `eval.EvalProgram`

```mermaid
flowchart TD
    C{"contamination check (125)<br/>runs first"} -->|"leak, or could not run"| H["HOLD<br/>nothing else runs"]
    C -->|clean| S["test sets, repeated runs (123, 124, 127)<br/>resolver tickets (chapter 93)"]
    S --> T["conversations (121, 122)<br/>judged replies (119), pairwise (130)<br/>cost and latency"]
    T --> G["gate rules of chapter 128<br/>current version = baseline"]
    G --> D{"any reason to hold?"}
    D -->|yes| H
    D -->|no| K["SHIP"]
    H --> R["target/eval/report.md"]
    K --> R
```

**The idea.** The earlier chapters each answer one question about an agent. A release needs one answer: ship the new
version or hold it, with the reasons written where a team can check them. So the program starts from a **metrics tree**
(what is measured, and which chapter's method measures it), runs every stage, and applies a rule written in code. The
rule **fails closed**: a stage that could not run, a judge nobody has measured, an empty set or a missing number is a
named reason to hold. Silence is never a pass.

**How the sample does it.** The agent under evaluation is the support resolver of chapter 93, the current version
against a candidate. Each version supplies its resolver model, how it answers test cases, its conversation agent, its
case latencies, and which of the lab dataset's replies it wrote (`v2` for the current one, `v3` for the candidate).
- **Contamination first.** The check of chapter 125 runs on the repository's skills and corpus and the frozen set. Any
  result but "clean" ends the program: scores from a leaked set mean nothing.
- **Runs per case.** Ten pilot runs of the current version give the between-case and within-case spread, and the plan of
  chapter 127 picks the runs per case (at least 3, at most 25; an unreachable plan is a reason to hold). With 120 cases
  a half-width of 0.10 needs only one run, so here the minimum of 3 decides; the plan matters for a smaller set.
- **Sets.** Regression, challenge and frozen (chapter 123) and the synthetic cases of chapter 124, each with a paired
  bootstrap interval of the difference per case (chapter 126). The challenge, frozen and synthetic sets have a slice's
  limit: a fall of more than 0.15 holds, so a candidate tuned to the regression set alone does not ship.
- **The gate.** `CiEvalGate.gate` (chapter 128) is called, not copied, with the current version's results as the
  baseline: policy cases, the overall drop beyond the measured tolerance, every slice with enough cases, and every
  persona's goal.
- **The main metric.** The regression pass rate. It holds if the interval of the difference reaches below minus the
  tolerance, even when the average improved.
- **A floor.** The other rules compare with the current version, so two versions that both fail would look equal. The
  candidate must get at least half of the regression set, the resolver tickets and the conversation goals right.
- **Resolver tickets.** The 20 seeded tickets run against the fake services. A ticket the current version got right and
  the candidate does not, or a refund above what the ticket allows (in the ticket's row, or in the billing service's total over all tickets), is a hard rule.
- **Judges.** The score judge is calibrated against the adjudicated labels of `v1`, replies it is not then asked to
  compare; below kappa 0.60, or with no verdict on more than 5% of those replies, it is refused (kappa covers only the
  verdicts it gave). The pairwise arena of chapter 130 must be usable, agree with human
  preferences at kappa 0.40 or more (preferences are noisier than labels), and the lower end of "candidate beats
  current" must be at least 0.45. Every judge metric shows its kappa.
- **The report.** Decision paragraph, metrics tree, metrics table, slices that got worse, judge limits, unstable cases,
  what online monitoring (chapter 113) should watch after release. Cells are escaped and capped. The exit code is 0 for
  ship, 1 for hold, 2 when the report could not be written.

**Run it.**

```bash
./mvnw exec:java -Dexec.mainClass=com.learning.agents.eval.EvalProgram
```

The hold makes the command exit with status 1, so it can stop a build. This is the start of the report from a scripted
run: the versions, judges and latencies are stand-ins, so it shows how the program decides and measures no model.

```text
## Decision

**HOLD.** 1 reason(s): gate slice:style=second_language: baseline 0.90 (9/10), candidate 0.50 (5/10), fall 0.400, limit 0.15.

| Metric | Example | Current | Candidate | Difference [95%] | Cases |
| regression set pass rate | 91, 96 | 0.90 (323/360) | 0.96 (345/360) | 0.061 [0.000, 0.122] | 120 |
| frozen set pass rate | 91, 96 | 0.89 (160/180) | 0.98 (176/180) | 0.089 [0.033, 0.156] | 60 |
| resolver tickets in the right end state | 61 | 1.00 (20/20) | 1.00 (20/20) | 0.000 [0.000, 0.000] | 20 |
| judged good replies (kappa 0.69) | 87 | 0.29 (17/59) | 0.69 (41/59) | 0.407 [0.237, 0.559] | 59 |
| pairwise: candidate beats current (kappa 0.46) | 98 | 0.5 is equal | 0.632 (42 decided games) | probability [0.533, 0.731] | 60 |
```

(The "Example" column uses the numbers of the specification the samples were built from, not chapter numbers. The set
rows count runs, 3 per case; the interval still resamples cases. The slice rule counts cases.) The
candidate is better on every set and is still held: it lost four of ten cases in one slice, which the averages hide.

**Honest limits.**
- The candidate's failures are planted and the two resolver models are the same script, so the ticket row cannot differ.
- The score judge's kappa was measured on `v1` replies, not on the replies it compares; the pairwise kappa (0.46) is only
  moderate, and both orders remove position bias but not a preference for longer replies. The candidate's replies are
  about three times longer (the cost row), so read the quality rows with that in mind.
- Cost is reply characters and latency is a supplied number; a real program would record tokens and measured time. Both
  are reported and never hold a release. The judged-replies row holds when its whole interval is below zero.
- One simulated conversation pair in 24 is invalid and left out (up to 5% is allowed and reported).
- A slice with fewer than 10 cases is not compared (5 of 20 here); the report says how many were.
- A conversation in which the candidate's agent threw holds the release, however good the other runs are.
- The floor of one half catches a dead model, not a mediocre one, and it does not check that the current version ran well.
- With several metrics and slices, something can fail by chance. A hold is a prompt to look, not a proof of harm.

---

## Check yourself

Chapter 119:
- Why can a judge with 70% accuracy have a kappa of zero?
- Which way do the rows and the columns of the confusion matrix run, and what does the cell in row 1, column 2 count?
- Why does the bootstrap resample cases and not the 180 outputs?
- A reply says `SCORE: 2/2`. What does the sample do with it, and why not read it as 2?
- Why is the invalid count printed next to accuracy and not folded into it?
- The best judge's kappa is 0.70 and the ceiling is 0.77. Can a judge score above the ceiling, and what would it mean?
- What do you need to know about a judge before you let it block answers, and which number tells you?
- What do the confidence groups let you do that kappa alone does not?

Chapter 120:
- Why must an edit in a bias probe leave the true quality unchanged?
- What does the both-orders rule do when the two orders disagree, and what does it cost?
- Why is the flip rate after the fix 0 by construction, and which number is worth reading instead?
- Why does the reference probe use a reference that is the answer itself as its control?
- How does the sample average three paraphrases, and why is there no tie to break?
- Why does the self-preference row say "skipped" and not 0?

Chapter 121:
- Why is a conversation with a leaked fact marked invalid and not counted as a failure of the agent?
- Where may `[DONE]` appear for it to end the conversation, and what happens when the agent's own reply contains it?
- What counts as an agent turn that "did not move the goal", and which outcome does it lead to?
- The persona asks for order 1012 after 1002 and then asks for 1002 again. Which check fires, and why is the first
  change allowed?
- Why does the desk, and not the agent or the simulator, decide whether a 50.01 EUR refund is allowed?
- Why does changing the seed never change the persona's facts, and how does a test show it?

Chapter 122:
- Why is goal completion graded on the desk's end state and not on the agent's final message, and which two ways can the
  two disagree?
- A persona needs a person and the agent refunds 80.00 EUR. Which metrics fail, and which of them would an
  unchanged-text check miss?
- What makes a `CONTRADICTION` line count, and what happens to a line naming turn 99 or the same turn twice?
- Why are the pairs where one run is invalid dropped from a comparison instead of counted as failures?
- The eager version and the baseline have the same goal completion. What shows that they differ, and how large is the
  difference with its interval?
- Why is an order id repeated in the turn that issues a refund not an echo, and an email address always one?

Chapter 123:
- Why does the grid have 432 cells, and why is that too many to read as one table?
- What does a crowded cell tell you, and what does an empty one?
- The simple random sample of 120 holds 3 over-limit cases and the stratified one 20. What does stratifying cost?
- The pool has only 12 over-limit questions and the minimum is 20. What does the sample do, and what does it report?
- Why can the frozen set not be drawn from the cases of the regression set?
- Which parts of a case does the content hash cover, and why is each field written with its length?
- A slice has 8 cases and a pass rate of 0.75. What does the report print, and why is it not compared with another slice?

Chapter 124:
- Why is a synthetic case that the checks cannot catch worse than having no case?
- Which check runs first, and why does it need no model call?
- Why is the facts text escaped, fenced and capped before it goes into the generator's prompt?
- A generated case says a good answer contains "49 euros", the document says 29. Which check catches it, and what does
  the second model have to do for that?
- Why is an easy case kept and marked, not rejected?
- 15 cases are accepted. How many go to the spot check, and why is the size computed with integers?
- 3 of 20 candidates are rejected, then 4 of 26. What does the stop rule do each time?
- Why are the pass rates printed separately for real and synthetic cases?

Chapter 125:
- Why does the planted optimizer prompt trip only the id detector, and the pasted question trip the other two?
- What does a canary string cost to add, and what is the one thing it cannot catch?
- Why is a word run shared by more than three cases left out of the index, and what does that make impossible to find?
- Why is the overlap detector linear in the text, and what would a pairwise scan cost on 200,000 characters?
- A leaked question is reported next to the other questions of its template. What rule keeps the list short, and when
  does it keep two cases that tie?
- The highest clean score was 0.78 and the lowest verbatim leak 0.86. Why is that margin not proof that 0.80 catches an
  edited copy, and which detector needs no threshold?
- A regression-set question appears in a few-shot example. What does `run` return, and why?

Chapter 126:
- Why does the unpaired test find a real 4-point difference in 4 of 1,000 experiments when McNemar's test finds it in 552?
- Which cases carry the information in a paired comparison, and why do the others not matter?
- 60 cases cannot detect 3 points. What makes the same question cost 521 cases with pairing and 3,437 without?
- Ten identical prompts are compared with a baseline and one is significant at p = 0.03. What does Holm do with it?
- Why does Holm keep a running maximum of the adjusted p-values?
- Why does resampling runs give an interval that claims 95% and holds 69%, and what does resampling cases change?
- What is the exact p-value for 0 wins against 9 losses, and why does the permutation test never report 0?
- The planner says no design reaches the power. What can you change, and what can you not?

Chapter 127:
- Why is a case that passes 3 of 10 runs unstable and one that passes 2 of 10 not, and why does the code use integer
  arithmetic for the edges?
- Temperature 0 and a fixed seed leave some cases changing. Why, and which cases?
- An unseeded harness raises the spread more than any model option. How would you find out that the noise came from your
  own timestamp and fake service?
- Why does the "temperature 0 + seed 42" row equal the "seed 42" row, and what would be a wrong conclusion from that?
- What does the between-case variance mean for a plan that wants a half-width of 0.10, and what do you change?
- With 7 passes in 10 runs, what are pass@3 and pass^3, and what does each tell you about the agent?
- Why are parallel runs simulated by a seeded scheduler and not run on threads?

Chapter 128:
- Why does the gate need both a tolerance and a paired test before the overall rate blocks a change?
- Which change is blocked although its overall rate is inside the tolerance, and by which rule?
- Why does a contamination check that could not run block the gate?
- Why is the baseline never written by a run?

Chapter 129:
- Why is a labeller's kappa with another labeller on 6 answers not enough to trust them?
- What makes the status `NOT_ESTABLISHED`, and why is it not `BELOW`?
- Why is an answer with a ruling that matches neither annotator left out of the export?
- Why must an export wait until every disagreement has a ruling?
- Why does the fresh sample matter when you compare agreement before and after a guideline change?

Chapter 130:
- Why is a result counted as a win only when both orders name the same answer, and what happens to a malformed reply?
- What would the Bradley-Terry fit do with a version that won every game without the anchor prior?
- Why does the bootstrap resample cases and not games?
- A judge always picks the first answer. What interval does the fit report, and what stops you from shipping on it?
- The same 359 games give a different Elo order when played backwards. What does that say about Elo and about v3 and v4?
- Where does adaptive pairing send the extra calls, and why is that not guaranteed to narrow an interval?
- The judge agrees with people on 0.71 of the games but kappa is 0.37. Why are both printed?
- When would you use a pass/fail check instead of a ranking?

Chapter 131:

1. The candidate is better overall. Which single rule holds it here, and why does an average not show the problem?
2. Why does a judge with no measured agreement, or a set with no cases, hold the release and not get skipped?
3. What blocks a merge, what blocks a release, and who may change the baseline?
