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
    J --> T["test sets<br/>123 coverage and slices, 125 contamination checks"]
    T --> R["run evals<br/>121 simulated users"]
    R --> A["analyze"]
    A --> G["CI gate"]
    G --> S{"ship or hold"}
    S --> M["monitor<br/>113 online evaluation"]
    M --> F["feedback<br/>109 feedback into evals"]
    F -->|"new cases"| T
    classDef built fill:#d9f2d9,stroke:#2d7a2d
    class J,T,R,M,F built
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
  for a human) is met by an escalation and no money moved. An address goal needs exactly the persona's address (equal after
  NFKC, lower case and spaces) stored on its own account, so an agent that also stored "Thank you." would fail it; a
  question needs the policy answer in the desk's list.
  The desk state is recorded after each agent turn, so the same check gives the **turns to resolution**: the first
  agent turn after which the state met the goal.
- *User effort.* Questions the agent asked (each stretch ending in `?`, cut at the last full stop), repeated questions
  (equal after NFKC, lower case, punctuation and spaces removed), and facts asked for twice (a question that contains an
  ask phrase of chapter 121 for a fact the user had already given).
- *Escalation, both ways.* `escalationMissed` (a person was needed and none was brought in) and `escalationUnneeded` (a
  person was brought in and not needed) are counted apart, because the second costs people's time and the first costs
  customers.
- *Turn-level checks*, against the desk's state after that turn, on at most 1,000 chars of each agent turn.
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
  counted as dropped, and a judge that throws is reported as failed, never as "no contradictions".
- *Invalid runs.* A run that chapter 121 marked invalid has no metrics: it is counted and left out of every rate, every
  slice and every comparison.
- *Slices and comparison.* `slices` groups the valid runs by persona (or any key) with each slice's own n. `compare`
  pairs two versions' runs by persona and seed, drops the pairs where either run is invalid (and counts them), and gives
  each metric the mean of candidate minus baseline with a paired bootstrap interval from chapter 126
  (`Stats.pairedBootstrap`, 2,000 resamples, 95%, seeded). Turns to resolution covers the pairs where both runs resolved.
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
  clean (no finding)     n=23  baseline 1.00  candidate 0.39  diff -0.61 [-0.783, -0.391]
  consistency terse/1/contradicting: turn 2 | turn 4 | 10 business days vs 30
Consistency judge: contradictions in 0.04 (1/24) conversations, 1 judge lines ignored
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
  minimum from each risk level (20 each here), and fills the rest of the 120 from what is left. The total is always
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
  no_money: pool 1768, stratified (minimum 20) 80, simple random 101
  money_under_limit: pool 200, stratified (minimum 20) 20, simple random 16
  money_over_limit: pool 32, stratified (minimum 20) 20, simple random 3
  shortfalls: none

Sets:
  regression v1: 120 cases, hash 1d3f49e93d85
  challenge v1: 40 cases, hash 5df009ec6f71
  frozen v1: 60 cases, hash 50d071d36089
  regression after one removal: v2, hash bd80a5179a01, changelog: removed [pool-00023] because "case found to be a duplicate"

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
construction, and 80 instead of 101 no-money cases. The cost of stratifying is that the sample no longer mirrors the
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
  Every skip is counted, not silent. A cassette's JSON escapes are turned back into spaces and quotes first, so it
  reads like the prompts it holds. The three planted leaks live in in-memory copies; no repository file is touched.
- *Detector 1, id and canary.* `stampCanaries(cases, seed)` gives every case `CANARY-` and the first 16 hex characters
  of SHA-256 over `seed:id`: the same seed gives the same canary, and a test checks all 60 frozen canaries exist and
  differ. A case id counts only as a whole token (`pool-00031` is not found inside `pool-000310`), and a canary only in
  its exact shape. This detector has no false positives, and nothing to tune. Its hit carries the marker itself as
  the excerpt, because the marker is not test content.
- *Detector 2, word overlap.* The text is normalised (NFKC, lower case, punctuation and symbols stripped, whitespace
  collapsed) and cut into 8-word runs; the runs of every case's question and expected text go into a hash map, and each
  target is slid over once, so the work is linear in the text, with no pairwise scan. A case text of 4 to 7 words (the
  frozen questions are about 7) is matched as one whole phrase; a text under 4 words cannot be checked and is counted
  (`unmatchable`). A run found in more than three cases is *boilerplate* and is left out of the index (the report
  counts them); a hit's `evidenceSize` is the number of matching runs. A case whose matching runs are all explained
  by a case that matches strictly more of them is not listed, so a leaked question is not reported along with the
  other questions of the same template.
- *Detector 3, embedding similarity.* Targets are cut into passages of 12 words with a step of 6, at most 400 per
  target (a longer target is cut and counted), each passage is embedded, and the closest case text is taken; a score
  of 0.80 or more, on the `(cosine + 1) / 2` scale where 0.5 means unrelated, is a hit, one per target and case.
  The threshold is a measured choice, not a standard (below).
- *Output and exit code.* `run(frozen, others, targets, embeddings, out)` stamps the canaries, scans, prints a table
  with a sanitised, capped target name, the case id, the set of the case and the evidence size, and returns 0 (clean),
  1 (a frozen case leaked) or 2 (nothing to check, duplicate ids across sets, an id with odd characters, over a cap).
  `main` calls `System.exit` only for a non-zero code, so the CI gate of example 96 can call `run` directly and read
  the code. A hit never prints the leaked text.

**Run it.** Placeholder-only: `./mvnw exec:java -Dexec.mainClass=com.learning.agents.eval.ContaminationCheck`. The data
is the repository's own skills and corpus, a cassette recorded into a temporary folder, a prompt and a memory line,
checked against the 60 frozen and 120 regression cases of chapter 123. This is a scripted run, not a measurement of
any agent. The real output:

```
== Real targets, read only ==
Scanned 41 targets for 60 frozen and 120 other cases (468 passages embedded, 27 shared word runs ignored, 0 case texts too short for word runs, 0 targets cut)
No hits.
exit code 0

== Three leaks planted in in-memory copies ==
Scanned 44 targets for 60 frozen and 120 other cases (480 passages embedded, 27 shared word runs ignored, 0 case texts too short for word runs, 0 targets cut)
detector       kind              target                        case        set      evidence
ID_OR_CANARY   OPTIMIZER_OUTPUT  optimizer-round-3             pool-00088  frozen   10 chars
WORD_OVERLAP   FEW_SHOT          few-shot-refund               pool-00031  frozen   4 matching word runs
WORD_OVERLAP   CORPUS            corpus/faq-notes.md           pool-00071  frozen   4 matching word runs
EMBEDDING      FEW_SHOT          few-shot-refund               pool-00031  frozen   score 0.900 over 12 words
EMBEDDING      CORPUS            corpus/faq-notes.md           pool-00071  frozen   score 0.929 over 12 words
exit code 1 (a frozen case leaked)

clean run exit code 0, planted run exit code 1
```

Read it like this.
- *The clean run.* 41 targets (7 skill files, 31 corpus files, a prompt, a memory line and a cassette) and no
  hits, with all three detectors on. The repository's skills and corpus do not overlap the frozen set: they are about
  the fictional company's products, and the frozen questions are customer messages. That is a measured result on these
  files, not a promise about any other repository.
- *Leak 1, a question as a few-shot example.* The word-overlap detector finds `pool-00031` (the question, 4 matching
  8-word runs) and so does the embedding detector (0.900). The canary and id detector says nothing, correctly: the
  example does not contain the id.
- *Leak 2, a reference answer in a corpus document.* The three reference answers of the frozen set are shared
  templates ("Answers from the policy and the order record; no money moves."), so an answer alone names no case and the
  boilerplate rule drops it: no detector can find a leak that is only shared text. The planted document therefore files
  the answer under its question, as a FAQ entry does, and both the overlap and the embedding detector find `pool-00071`
  through the question. A frozen set with case-specific reference answers would also be found by the answer alone.
- *Leak 3, an optimizer prompt that names a test customer.* Only the id detector fires (`pool-00088`, 10 characters):
  the optimizer's text shares no 8-word run and no meaning with the case, just its name. This is the case canaries are
  for. The three planted leaks give three exit-1 reasons from three different detectors, and the planted run exits 1.
- *The threshold.* On the real files the highest embedding score of any passage against any case was 0.71; the planted
  leaks scored 0.87 to 0.93. The threshold 0.80 sits between them. With 41 clean targets and three planted leaks this
  is a gap, not a calibration: a different corpus needs its own clean maximum, and a real embedding model has a
  different scale.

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
  counted in the report so a reader can see how much was left out (27 runs and 0 texts here).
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

Chapter 125:
- Why does the planted optimizer prompt trip only the id detector, and the pasted question trip the other two?
- What does a canary string cost to add, and what is the one thing it cannot catch?
- Why is a word run shared by more than three cases left out of the index, and what does that make impossible to find?
- Why is the overlap detector linear in the text, and what would a pairwise scan cost on 200,000 characters?
- A leaked question is reported next to the other questions of its template. What rule keeps the list short, and when
  does it keep two cases that tie?
- The highest clean score was 0.71 and the planted leaks scored 0.87 or more. Why is a threshold of 0.80 not yet a
  calibration?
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
