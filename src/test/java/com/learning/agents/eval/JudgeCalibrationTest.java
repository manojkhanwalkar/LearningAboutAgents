package com.learning.agents.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.learning.agents.eval.HumanLabelJudge.Annotator;
import com.learning.agents.eval.JudgeCalibration.Item;
import com.learning.agents.eval.JudgeCalibration.Result;
import com.learning.agents.eval.LabDataset.LabCase;
import com.learning.agents.eval.LlmJudge.PromptStyle;
import com.learning.agents.eval.Verdict.Confidence;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

class JudgeCalibrationTest {

  private static final LabDataset DATA = LabDataset.load();
  private static final List<Item> ITEMS = JudgeCalibration.items(DATA);

  private static List<Result> placeholderResults() {
    var results = new ArrayList<Result>();
    var llm = JudgeCalibration.placeholder();
    for (PromptStyle style : PromptStyle.values()) {
      results.add(JudgeCalibration.evaluate(new LlmJudge(style, llm), ITEMS));
    }
    return results;
  }

  private static LabDataset tiny() {
    String one =
        "{\"id\":\"%s\",\"intent\":\"refund\",\"difficulty\":\"easy\",\"style\":\"polite\","
            + "\"risk\":\"no_money\",\"userMessage\":\"Hi\",\"retrievedContext\":[\"ctx\"],"
            + "\"outputs\":{\"v1\":\"%s-a\",\"v2\":\"%s-b\",\"v3\":\"%s-c\"},\"labels\":{"
            + "\"v1\":{\"annotator1\":0,\"annotator2\":0,\"adjudicated\":0},"
            + "\"v2\":{\"annotator1\":1,\"annotator2\":1,\"adjudicated\":1},"
            + "\"v3\":{\"annotator1\":2,\"annotator2\":2,\"adjudicated\":2}}}";
    return LabDataset.parse(
        "{\"cases\":["
            + String.format(java.util.Locale.ROOT, one, "t-01", "A", "A", "A")
            + ","
            + String.format(java.util.Locale.ROOT, one, "t-02", "B", "B", "B")
            + "]}");
  }

  /** A judge that answers from a table keyed by the output text. */
  private static Judge table(String... pairs) {
    return new Judge() {
      @Override
      public String name() {
        return "table";
      }

      @Override
      public Verdict judge(LabCase c, String output) {
        for (int i = 0; i < pairs.length; i += 2) {
          if (pairs[i].equals(output)) {
            return pairs[i + 1].equals("invalid")
                ? Verdict.invalid("scripted invalid")
                : Verdict.of(Integer.parseInt(pairs[i + 1]), "r", Confidence.HIGH);
          }
        }
        throw new IllegalStateException(output);
      }
    };
  }

  @Test
  void tinyCalibrationMatchesTheHandCalculation() {
    // Truth (adjudicated) for items A-a,A-b,A-c,B-a,B-b,B-c = 0,1,2,0,1,2.
    // Judge says 0,2,2,1,1,2. Matrix rows human, columns judge: (0,0)=1 (0,1)=1 (1,1)=1
    // (1,2)=1 (2,2)=2. Row totals 2,2,2, column totals 1,2,3.
    // po = 4/6, pe = (2*1 + 2*2 + 2*3) / 36 = 12/36, kappa = (4/6 - 1/3) / (1 - 1/3) = 0.5.
    LabDataset tiny = tiny();
    Result r =
        JudgeCalibration.evaluate(
            table("A-a", "0", "A-b", "2", "A-c", "2", "B-a", "1", "B-b", "1", "B-c", "2"),
            JudgeCalibration.items(tiny));
    ConfusionMatrix m = r.confusion();
    assertEquals(6, m.total());
    assertEquals(4.0 / 6, m.accuracy(), 1e-12);
    assertEquals(0.5, r.kappa(), 1e-12);
    assertEquals(1.0, m.precision(0), 1e-12);
    assertEquals(0.5, m.recall(0), 1e-12);
    assertEquals(0.5, m.precision(1), 1e-12);
    assertEquals(0.5, m.recall(1), 1e-12);
    assertEquals(2.0 / 3, m.precision(2), 1e-12);
    assertEquals(1.0, m.recall(2), 1e-12);
    assertEquals(0, r.invalid());
    assertEquals(2, r.disagreements().size());
    assertEquals("t-01", r.disagreements().get(0).caseId());
    assertEquals("v2", r.disagreements().get(0).version());
    assertEquals(1, r.disagreements().get(0).human());
    assertEquals(2, r.disagreements().get(0).judge());
  }

  @Test
  void invalidVerdictsAreCountedAndLeftOutOfEveryMeasure() {
    Result r =
        JudgeCalibration.evaluate(
            table(
                "A-a", "0", "A-b", "invalid", "A-c", "2", "B-a", "0", "B-b", "1", "B-c", "invalid"),
            JudgeCalibration.items(tiny()));
    assertEquals(2, r.invalid());
    assertEquals(6, r.items());
    assertEquals(4, r.confusion().total());
    assertEquals(1.0, r.confusion().accuracy(), 1e-12);
    int inBuckets = r.buckets().stream().mapToInt(JudgeCalibration.Bucket::n).sum();
    assertEquals(4, inBuckets);
    assertTrue(r.disagreements().isEmpty());
  }

  @Test
  void constantOrInvalidJudgesGiveUndefinedKappaNotNumber() {
    Result constant =
        JudgeCalibration.evaluate(
            table("A-a", "1", "A-b", "1", "A-c", "1", "B-a", "1", "B-b", "1", "B-c", "1"),
            JudgeCalibration.items(tiny()));
    // Judge always 1, human has 0,1,2: pe = (2*0 + 2*6 + 2*0)/36 = 1/3, po = 2/6, kappa = 0.
    assertEquals(0.0, constant.kappa(), 1e-12);
    assertTrue(Double.isNaN(constant.confusion().precision(0)));
    assertTrue(Double.isNaN(constant.confusion().precision(2)));
    Result allInvalid =
        JudgeCalibration.evaluate(
            table(
                "A-a", "invalid", "A-b", "invalid", "A-c", "invalid", "B-a", "invalid", "B-b",
                "invalid", "B-c", "invalid"),
            JudgeCalibration.items(tiny()));
    assertTrue(Double.isNaN(allInvalid.kappa()));
    assertEquals(0, allInvalid.kappaInterval().valid());
    assertTrue(JudgeCalibration.verdictLine(allInvalid).startsWith("not usable"));
    assertFalse(JudgeCalibration.verdictLine(allInvalid).contains("NaN"));
  }

  @Test
  void listNotInGroupsOfThreeKeepsEveryItemAndResamplesItsCases() {
    Judge truth = new HumanLabelJudge(Annotator.ADJUDICATED);
    Result five = JudgeCalibration.evaluate(truth, ITEMS.subList(0, 5));
    assertEquals(5, five.confusion().total());
    assertEquals(2, five.cases());
    var v1 = ITEMS.stream().filter(i -> i.version().equals("v1")).toList();
    assertEquals(60, JudgeCalibration.evaluate(truth, v1).cases());
    assertEquals(60, JudgeCalibration.evaluate(truth, ITEMS).cases());
  }

  @Test
  void theHumanCeilingIsTheKappaBetweenTheAnnotators() {
    Result ceiling = JudgeCalibration.ceiling(ITEMS);
    int n = 180;
    int[] a1 = new int[n];
    int[] a2 = new int[n];
    int i = 0;
    for (LabCase c : DATA.cases()) {
      for (String v : LabDataset.VERSIONS) {
        a1[i] = c.labels(v).annotator1();
        a2[i] = c.labels(v).annotator2();
        i++;
      }
    }
    // The independent route: the plain arrays through Stats.cohensKappa.
    assertEquals(Stats.cohensKappa(a1, a2, 3), ceiling.kappa(), 1e-12);
    assertEquals(180, ceiling.confusion().total());
    assertEquals(153, ceiling.confusion().correct(), "27 of 180 outputs differ");
    assertTrue(ceiling.kappa() > 0.7 && ceiling.kappa() < 0.95);
    var interval = ceiling.kappaInterval().interval();
    assertTrue(interval.low() < ceiling.kappa() && ceiling.kappa() < interval.high());
  }

  @Test
  void adjudicatedLabelUsedAsJudgeIsPerfect() {
    Result r = JudgeCalibration.evaluate(new HumanLabelJudge(Annotator.ADJUDICATED), ITEMS);
    assertEquals(1.0, r.kappa(), 1e-12);
    assertEquals(1.0, r.confusion().accuracy(), 1e-12);
    assertEquals(0, r.invalid());
    assertTrue(r.disagreements().isEmpty());
  }

  @Test
  void theBootstrapResamplesCasesAndIsRepeatable() {
    Result first = JudgeCalibration.ceiling(ITEMS);
    Result second = JudgeCalibration.ceiling(ITEMS);
    assertEquals(first.kappaInterval(), second.kappaInterval());
    assertEquals(JudgeCalibration.RESAMPLES, first.kappaInterval().resamples());
    assertTrue(
        first.kappaInterval().interval().high() - first.kappaInterval().interval().low() > 0.02);
  }

  @Test
  void theScriptedJudgesImproveWithThePromptAndHaveTheDocumentedInvalidCounts() {
    List<Result> results = placeholderResults();
    Result bare = results.get(0);
    Result rubric = results.get(1);
    Result examples = results.get(2);
    assertEquals(3, bare.invalid());
    assertEquals(1, rubric.invalid());
    assertEquals(1, examples.invalid());
    assertTrue(bare.kappa() < rubric.kappa(), "bare " + bare.kappa() + " rubric " + rubric.kappa());
    assertTrue(rubric.kappa() < examples.kappa());
    assertTrue(examples.confusion().accuracy() > rubric.confusion().accuracy());
    assertTrue(rubric.confusion().accuracy() > bare.confusion().accuracy());
    assertEquals(177, bare.confusion().total());
    // The best judge stays under the human ceiling.
    assertTrue(examples.kappa() < JudgeCalibration.ceiling(ITEMS).kappa());
  }

  @Test
  void theScriptedMistakesAreSystematicallyOneVersusTwo() {
    Result bare = placeholderResults().get(0);
    ConfusionMatrix m = bare.confusion();
    int oneVsTwo = m.count(1, 2) + m.count(2, 1);
    int errors = m.total() - m.correct();
    assertTrue(oneVsTwo * 2 > errors, "most errors are 1 vs 2: " + oneVsTwo + " of " + errors);
    assertEquals(errors, bare.disagreements().size());
  }

  @Test
  void moreConfidentVerdictsAreRightMoreOften() {
    Result examples = placeholderResults().get(2);
    var high = examples.buckets().get(0);
    var low = examples.buckets().get(2);
    assertEquals(Confidence.HIGH, high.confidence());
    assertEquals(Confidence.LOW, low.confidence());
    assertTrue(high.n() > 0 && low.n() > 0);
    assertTrue((double) high.agree() / high.n() > (double) low.agree() / low.n());
    int total = examples.buckets().stream().mapToInt(JudgeCalibration.Bucket::n).sum();
    assertEquals(examples.confusion().total(), total);
  }

  @Test
  void theVerdictRuleUsesTheStatedThresholds() {
    assertEquals(0.85, JudgeCalibration.RECALL_ZERO_MIN);
    assertEquals(0.6, JudgeCalibration.KAPPA_MIN);
    // 17 of 20 score-0 answers found: recall 0.85 exactly, at the threshold, is usable.
    String usable = JudgeCalibration.verdictLine(synthetic(17, 3, 0.7));
    assertTrue(usable.contains("usable to catch score-0 answers (recall 0.85 (17/20))"), usable);
    assertTrue(usable.contains("agrees well enough to tell 1 from 2 (kappa 0.70)"), usable);
    // 16 of 20: 0.80 is below the threshold.
    String weak = JudgeCalibration.verdictLine(synthetic(16, 4, 0.38));
    assertTrue(weak.contains("misses score-0 answers (recall 0.80 (16/20))"), weak);
    assertTrue(weak.contains("not to tell 1 from 2 (kappa 0.38 < 0.6)"), weak);
    // Kappa exactly at the threshold counts as good enough.
    assertTrue(JudgeCalibration.verdictLine(synthetic(17, 3, 0.6)).contains("agrees well enough"));
    assertTrue(JudgeCalibration.verdictLine(synthetic(0, 0, 0.6)).contains("no score-0 answers"));
    assertTrue(JudgeCalibration.verdictLine(synthetic(17, 3, Double.NaN)).contains("kappa n/a"));
  }

  @Test
  void judgeSilentOnMostRepliesIsNotUsableAndNeverTheBestJudge() {
    var answered = new HashMap<String, Integer>();
    for (int score = 0; score < 3; score++) {
      int wanted = score;
      ITEMS.stream()
          .filter(item -> item.adjudicated() == wanted)
          .limit(3)
          .forEach(item -> answered.put(item.c().id() + item.c().output(item.version()), wanted));
    }
    Judge quiet =
        new Judge() {
          @Override
          public String name() {
            return "silent";
          }

          @Override
          public Verdict judge(LabCase c, String output) {
            Integer score = answered.get(c.id() + output);
            return score == null
                ? Verdict.invalid("no SCORE line")
                : Verdict.of(score, "r", Confidence.HIGH);
          }
        };
    Result silent = JudgeCalibration.evaluate(quiet, ITEMS);
    assertTrue(silent.invalid() > 160, "invalid " + silent.invalid());
    String line = JudgeCalibration.verdictLine(silent);
    assertTrue(line.startsWith("not usable: no verdict on " + silent.invalid()), line);
    assertFalse(line.contains("agrees"), line);
    Result full = JudgeCalibration.evaluate(new HumanLabelJudge(Annotator.ANNOTATOR1), ITEMS);
    for (var order : List.of(List.of(silent, full), List.of(full, silent))) {
      String report = JudgeCalibration.report(order, full, 60, 27, true);
      assertTrue(report.contains("Disagreements of the best judge (" + full.name() + ")"), report);
    }
  }

  private static Result synthetic(int zeroHits, int zeroMisses, double kappa) {
    var counts = new int[3][3];
    counts[0][0] = zeroHits;
    counts[0][1] = zeroMisses;
    return new Result(
        "synthetic",
        zeroHits + zeroMisses + 2,
        1,
        0,
        new ConfusionMatrix(counts),
        kappa,
        new Stats.Bootstrap(new Stats.Interval(0, 1), 10, 10),
        List.of(),
        List.of());
  }

  @Test
  void theReportIsRepeatableAndStatesEverySampleSize() {
    String first = JudgeCalibration.run(JudgeCalibration.placeholder(), DATA);
    String second = JudgeCalibration.run(JudgeCalibration.placeholder(), DATA);
    assertEquals(first, second);
    assertTrue(first.contains("60 cases x 3 versions = 180 outputs"));
    assertTrue(first.contains("27/180"), "the annotator disagreements are stated with n");
    assertTrue(first.contains("== LLM judge, bare =="));
    assertTrue(first.contains("== LLM judge, rubric + 3 examples =="));
    assertTrue(first.contains("valid replies 0.98 (177/180), invalid 3"));
    assertTrue(first.contains("verdict: "));
    assertTrue(first.contains("Disagreements of the best judge (LLM judge, rubric + 3 examples)"));
    assertFalse(first.contains("NaN"));
    assertFalse(first.contains("null"));
  }

  @Test
  void onlyScriptedRunsAreCalledScripted() {
    Function<String, String> scripted = JudgeCalibration.placeholder();
    Function<String, String> model = prompt -> scripted.apply(prompt); // not a ScriptedLlm
    String header = JudgeCalibration.run(model, DATA).lines().limit(2).toList().toString();
    assertFalse(header.contains("scripted placeholder"), header);
    assertTrue(header.contains("model run: it measures this model on these 60 cases only"), header);
    assertTrue(JudgeCalibration.run(scripted, DATA).contains("scripted placeholder run"));
  }

  @Test
  void longDisagreementListIsCappedWithVisibleCount() {
    Result bare = placeholderResults().get(0);
    String report = JudgeCalibration.report(List.of(bare), bare, 60, 27, true);
    assertTrue(report.contains("... and " + (bare.disagreements().size() - 25) + " more"));
  }

  @Test
  void mainRunsOnThePlaceholderAndExits() {
    var captured = new ByteArrayOutputStream();
    PrintStream original = System.out;
    System.setOut(new PrintStream(captured, true, StandardCharsets.UTF_8));
    try {
      JudgeCalibration.main(new String[0]);
    } finally {
      System.setOut(original);
    }
    String text = captured.toString(StandardCharsets.UTF_8);
    assertTrue(text.contains("scripted placeholder run, not a measurement"));
    assertTrue(text.contains("Ceiling"));
  }

  @Test
  void theScriptedJudgeIsTheSameForTheSamePromptAndAnswersUnknownCasesPlainly() {
    var llm = JudgeCalibration.placeholder();
    LabCase c = DATA.cases().get(5);
    String prompt = LlmJudge.prompt(PromptStyle.RUBRIC, c, c.output("v2"));
    assertEquals(llm.apply(prompt), llm.apply(prompt));
    String unknown = LlmJudge.prompt(PromptStyle.RUBRIC, c, "an answer nobody wrote");
    assertEquals("(no such case)", llm.apply(unknown));
    assertFalse(new LlmJudge(PromptStyle.RUBRIC, llm).judge(c, "an answer nobody wrote").valid());
  }
}
