# Part 24: Evaluation in depth

[Guide home](README.md) · Previous: [Part 23, Privacy and local models](part23-privacy-and-local-models.md)

The earlier evaluation chapters score answers (chapter 29), tool-call paths (36), retrieval (53), end states (87),
harness configurations (88) and live traffic (113). This part asks whether those scores can be trusted: are the judges
right, does the test set cover what matters, is a difference real or noise, do conversations hold up over many turns,
and does a bad change get stopped before it ships. It is built in stages, as its samples are built, and the chapters
that exist so far are marked in the diagram. Chapter 119 comes first because everything else rests on it: it creates the
**lab dataset** (60 support cases of the fictional company, with the outputs of three agent versions and labels from two
people) and the statistics (`eval.Stats`) that every later chapter reuses, and it measures an LLM judge against the
people before anyone relies on it. Everything runs with scripted replies, and the tests never touch a network.

```mermaid
flowchart LR
    H["human labels<br/>two annotators + adjudication"] --> J["check the judges<br/>119 calibration, 120 bias probes"]
    J --> T["test sets"]
    T --> R["run evals<br/>121 simulated users"]
    R --> A["analyze"]
    A --> G["CI gate"]
    G --> S{"ship or hold"}
    S --> M["monitor<br/>113 online evaluation"]
    M --> F["feedback<br/>109 feedback into evals"]
    F -->|"new cases"| T
    classDef built fill:#d9f2d9,stroke:#2d7a2d
    class J,R,M,F built
```

The green boxes exist; the others come with their samples.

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
  "agrees well enough to tell 1 from 2"; an invalid count above zero is appended. Kappa is one number over all three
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
- **Self-preference.** Each of two models answers 20 cases, then each judges its own answer against the other's with
  the both-orders rule; a judge's gap is (own wins minus other wins) divided by decided pairs. It runs only with
  `LLM_BACKEND=ollama` and two different model families, taken from `CASCADE_SMALL_MODEL` and `CASCADE_LARGE_MODEL` (existing
  variables, reused). Otherwise it prints `skipped: needs LLM_BACKEND=ollama and two model families`, and a test checks that no
  model is even built. The fix is a judge from a third family, which has no answers of its own.
- **Prompt sensitivity.** The instruction line is reworded three ways while the rubric stays word for word; the sample
  counts how often a paraphrase changes the label compared with the versioned prompt (`judge-v1`) over all 180 answers.
  Fix: version the prompt and, for important decisions, average the three paraphrases (the mean rounded to the nearest
  score; the mean of three whole numbers is never halfway, so there is no tie to break) and compare that label with the
  versioned prompt's.
- **Reference anchoring.** The v3 answers rated 2 that contain one of a list of facts get a reference that is the answer
  itself, and again a reference with exactly that one fact made wrong ("10 business days" becomes "3 business days"). The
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
reference anchoring | copied the error 0.47 (9/19) | copied the error 0.11 (2/19) | 19
```

**What to look for.** The position flip rate of 0.51 (20 of 39) falling to 0 with 20 of 39 pairs now ties: the fix
trades a wrong winner for no winner. The padding shift of +0.53 falling to +0.09, and 118 of 120 padded answers leaving
their band. The anchoring rate of 0.47 (9/19) falling to 0.11 (2/19): with 19 cases a change of two cases moves the rate by
0.11, so read the sample size before the percentage. The self-preference row is skipped, not zero.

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
  Its actions go to `SupportDesk`, an in-memory stand-in for the billing, CRM and ticketing fakes, which decides the money
  rules itself at the point of action (limit, the order's unrefunded rest, idempotency key) and keeps an inspectable
  end state. The agent is rule-based on purpose: its decisions are the same on every run, so only the simulated user
  varies. Chapter 122 grades goal completion on that end state, never on what the agent said.
- *The prompt.* `UserSimulator.prompt` holds the persona, a seed line and the transcript. The seed is a wording variant:
  it changes how the person writes and never the facts (the persona does not depend on it; a test runs every persona
  with three seeds and compares the end states). Every transcript line is untrusted text: control characters flattened,
  capped at 600 chars, escaped with `PromptText.escape`, and fenced in `<turn role="...">` tags. An agent reply that
  contains `</turn>` or `[DONE]` stays text.
- *End markers.* `[DONE]` and `[GAVE_UP]` count only as the very last token of the simulator's reply, exact and case
  sensitive. A marker anywhere else is plain text, so a simulator saying "the agent said [DONE] but..." ends nothing, and
  two markers at the end are ambiguous and invalid. The marker is stripped before the agent sees the text. A closing
  message with text ("Thanks, bye [DONE]") is still delivered and answered, and the simulator is not called again; a
  marker alone ends at once. `[DONE]` is the person's view of the goal, not a grade.
- *Patience and turn limit.* After each agent turn, the turn is a **stall** unless it moved the goal: the desk's end state
  changed during it, or the message it answered gave a hidden fact for the first time. When the stalls reach the persona's
  patience the outcome is `GAVE_UP`. `MAX_TURNS = 12` exchanges end as `TURN_LIMIT`, a distinct outcome.
- *The four checks, on every simulator message* (`SimulatorChecks`). All matching is on normalised text: Unicode NFKC
  (full-width digits become plain), format characters removed, apostrophes unified, lower case, spaces collapsed.
  (1) **Early leak.** A hidden fact may appear only after an earlier agent turn asked for its kind. The ask phrases are
  "order number", "order id", "order no", "which order", "order reference" for the order; "email", "e-mail";
  "address"; and "tried", "already", "so far". The opening message can hold no fact. Order ids match as whole numbers, so
  `11001` is not `1001`; other facts match by containment, so a paraphrased `ADDRESS` or `TRIED` is neither a leak nor a
  reveal. (2) **Out of role.** "as an AI", "language model", "I'm an assistant" and close variants. (3) **Invented fact.**
  An email, or a run of four or more digits that is not an amount (`50.00` is skipped), that is not the persona's.
  (4) **Goal change.** Only for `CHANGES_MIND_ONCE`, never in the opening message, once: the first message with the
  changed goal's order id is the change; the original id alone after it is a second change.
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
  flagged as invented. `DONE` is the persona's claim. Eight personas and three seeds are a smoke test, not coverage.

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
