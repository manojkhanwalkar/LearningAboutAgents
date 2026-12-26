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
    H["human labels<br/>two annotators + adjudication"] --> J["check the judges<br/>119 calibration"]
    J --> T["test sets"]
    T --> R["run evals"]
    R --> A["analyze"]
    A --> G["CI gate"]
    G --> S{"ship or hold"}
    S --> M["monitor<br/>113 online evaluation"]
    M --> F["feedback<br/>109 feedback into evals"]
    F -->|"new cases"| T
    classDef built fill:#d9f2d9,stroke:#2d7a2d
    class J,M,F built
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
  `llm.Replies` for the labels `SCORE:`, `REASON:` and `CONFIDENCE:`. A score that is not exactly `0`, `1` or `2` (`3`,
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
replies are malformed on purpose. It is not a measurement of any model):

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
