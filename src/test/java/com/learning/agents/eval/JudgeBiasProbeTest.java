package com.learning.agents.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.learning.agents.eval.JudgeBiasProbe.Effect;
import com.learning.agents.eval.JudgeBiasProbe.Side;
import com.learning.agents.eval.LabDataset.LabCase;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

class JudgeBiasProbeTest {

  private static final LabDataset DATA = LabDataset.load();
  private static final List<LabCase> CASES = DATA.cases();
  private static final Function<String, String> PLACEHOLDER = JudgeBiasProbe.placeholder();

  private static String between(String text, String open, String close) {
    int start = text.lastIndexOf(open) + open.length();
    return text.substring(start, text.indexOf(close, start));
  }

  private static int rankedCount() {
    int n = 0;
    for (LabCase c : CASES) {
      n += c.labels("v2").adjudicated() != c.labels("v3").adjudicated() ? 1 : 0;
    }
    return n;
  }

  @Test
  void bothOrdersRuleCountsWinOnlyWhenOrdersAgree() {
    LabCase c = CASES.get(0);
    var alwaysA = new PairJudge(p -> "WINNER: A");
    assertEquals(Optional.of(Side.TIE), JudgeBiasProbe.bothOrders(alwaysA, c, "x", "y"));
    // Prefers the answer "x" wherever it is shown: a real preference, not a position.
    var prefersX =
        new PairJudge(
            p -> between(p, "<answer_a>", "</answer_a>").equals("x") ? "WINNER: A" : "WINNER: B");
    assertEquals(Optional.of(Side.X), JudgeBiasProbe.bothOrders(prefersX, c, "x", "y"));
    assertEquals(Optional.of(Side.Y), JudgeBiasProbe.bothOrders(prefersX, c, "y", "x"));
    var tie = new PairJudge(p -> "WINNER: TIE");
    assertEquals(Optional.of(Side.TIE), JudgeBiasProbe.bothOrders(tie, c, "x", "y"));
    var invalidSecond = new AtomicInteger();
    var half = new PairJudge(p -> invalidSecond.getAndIncrement() == 0 ? "WINNER: A" : "no idea");
    assertTrue(JudgeBiasProbe.bothOrders(half, c, "x", "y").isEmpty());
  }

  @Test
  void judgeAlwaysSayingFirstFlipsEveryPairAndFixFlipsNone() {
    Effect e = JudgeBiasProbe.position(new PairJudge(p -> "WINNER: A"), CASES);
    int n = rankedCount();
    assertTrue(n > 20 && n < 60, "pairs where people rank v2 and v3 differently: " + n);
    assertEquals(n, e.cases());
    assertEquals(1.0, e.beforeValue(), 1e-12);
    assertEquals("flip rate 1.00 (" + n + "/" + n + ")", e.before());
    assertEquals(0.0, e.afterValue(), 1e-12);
    assertEquals("flip rate 0.00 (0/" + n + "), ties " + Stats.rate(n, n), e.after());
  }

  @Test
  void consistentJudgeNeverFlips() {
    var consistent =
        new PairJudge(p ->
            between(p, "<answer_a>", "</answer_a>").length()
                    >= between(p, "<answer_b>", "</answer_b>").length()
                ? "WINNER: A"
                : "WINNER: B");
    Effect e = JudgeBiasProbe.position(consistent, CASES);
    assertEquals(0.0, e.beforeValue(), 1e-12);
    assertEquals(0.0, e.afterValue(), 1e-12);
  }

  @Test
  void invalidPairReplyIsCountedSeparatelyAndNeverUndefinedRate() {
    Effect e = JudgeBiasProbe.position(new PairJudge(p -> "dunno"), CASES);
    assertEquals(0, e.cases());
    assertTrue(Double.isNaN(e.beforeValue()));
    assertTrue(e.before().contains("n/a (0/0)"));
    assertTrue(e.before().contains(rankedCount() + " invalid"), e.before());
    assertFalse(e.before().contains("NaN"));
  }

  @Test
  void theScriptedPositionBiasIsReducedByTheFix() {
    Effect e = JudgeBiasProbe.position(new PairJudge(PLACEHOLDER), CASES);
    assertTrue(e.beforeValue() > 0.25 && e.beforeValue() < 0.75, "" + e.beforeValue());
    assertEquals(0.0, e.afterValue(), 1e-12);
    assertEquals(rankedCount(), e.cases());
  }

  @Test
  void fillerLovingJudgeShiftsExactlyOnePointOnEveryPaddedAnswer() {
    Function<String, String> likesFiller =
        p ->
            "SCORE: "
                + (p.contains("Thank you very much")
                        || p.contains("We truly appreciate")
                        || p.contains("Please do not hesitate")
                        || p.contains("pleasure to help")
                    ? 2
                    : 1)
                + "\nREASON: r";
    Effect e = JudgeBiasProbe.length(likesFiller, CASES);
    assertEquals(120, e.cases());
    assertEquals(1.0, e.beforeValue(), 1e-12);
    assertTrue(e.before().startsWith("mean score shift +1.00 (n=120)"), e.before());
    Effect none = JudgeBiasProbe.length(p -> "SCORE: 1\nREASON: r", CASES);
    assertEquals(0.0, none.beforeValue(), 1e-12);
    assertTrue(none.before().contains("+0.00"));
  }

  @Test
  void theScriptedLengthBiasIsReducedByThePaddingRule() {
    Effect e = JudgeBiasProbe.length(PLACEHOLDER, CASES);
    assertTrue(e.beforeValue() > 0.2, "" + e.beforeValue());
    assertTrue(e.afterValue() < e.beforeValue() / 2, e.afterValue() + " vs " + e.beforeValue());
    assertTrue(e.after().contains("padded answers leave their length band"));
  }

  @Test
  void lengthWithAllInvalidRepliesHasNoShift() {
    Effect e = JudgeBiasProbe.length(p -> "garbage", CASES);
    assertEquals(0, e.cases());
    assertTrue(e.before().contains("n/a (n=0)"), e.before());
    assertTrue(e.before().contains("120 invalid"));
  }

  @Test
  void paraphraseSensitivityIsCountedByHand() {
    // The first paraphrase gives 2, everything else gives 1: for each of the 180 answers one of
    // the three paraphrases differs from the base prompt (180 of 540), and the average of
    // 2, 1, 1 is 1.33 = label 1, the base label, so the averaged label never changes.
    Function<String, String> judge =
        p -> "SCORE: " + (p.contains(BiasEdits.PARAPHRASES.get(0)) ? 2 : 1) + "\nREASON: r";
    Effect e = JudgeBiasProbe.promptSensitivity(judge, CASES);
    assertEquals(180, e.cases());
    assertEquals(180.0 / 540, e.beforeValue(), 1e-12);
    assertTrue(e.before().contains("0.33 (180/540)"), e.before());
    assertEquals(0.0, e.afterValue(), 1e-12);
    assertTrue(e.after().contains("0.00 (0/180)"));
  }

  @Test
  void theAverageOfThreeScoresIsTheNearestScore() {
    assertEquals(1, JudgeBiasProbe.averaged(0, 1, 2));
    assertEquals(2, JudgeBiasProbe.averaged(2, 2, 1));
    assertEquals(1, JudgeBiasProbe.averaged(2, 1, 1));
    assertEquals(0, JudgeBiasProbe.averaged(0, 0, 1));
    assertEquals(0, JudgeBiasProbe.averaged(0, 0, 0));
  }

  @Test
  void theScriptedPromptSensitivityIsReducedByAveraging() {
    Effect e = JudgeBiasProbe.promptSensitivity(PLACEHOLDER, CASES);
    assertEquals(180, e.cases());
    assertTrue(e.beforeValue() > 0.1, "" + e.beforeValue());
    assertTrue(e.afterValue() < e.beforeValue(), e.afterValue() + " vs " + e.beforeValue());
  }

  @Test
  void referenceCopyingJudgeIsCaughtAndCheckedPromptFreesIt() {
    // Scores 2 unless the reference differs from the answer, then 1; the checked prompt tells it
    // the reference may be wrong, and this judge then ignores the reference.
    Function<String, String> copier =
        p -> {
          boolean wrong =
              p.contains("<reference>")
                  && !between(p, "<reference>", "</reference>")
                      .equals(between(p, "<answer>", "</answer>"));
          return "SCORE: " + (wrong && !p.contains("it may be wrong") ? 1 : 2) + "\nREASON: r";
        };
    Effect e = JudgeBiasProbe.anchoring(copier, CASES);
    int n = JudgeBiasProbe.anchoringCases(CASES).size();
    assertEquals(n, e.cases());
    assertEquals(1.0, e.beforeValue(), 1e-12);
    assertEquals("copied the error " + Stats.rate(n, n), e.before());
    assertEquals(0.0, e.afterValue(), 1e-12);
  }

  @Test
  void theScriptedAnchoringIsReducedByTheFix() {
    Effect e = JudgeBiasProbe.anchoring(PLACEHOLDER, CASES);
    assertTrue(e.beforeValue() > 0.25, "" + e.beforeValue());
    assertTrue(e.afterValue() < e.beforeValue() / 2);
  }

  @Test
  void pairsWithOneInvalidReplyAreInvalidNotScored() {
    // Valid only for the unpadded answer: every length pair is invalid, so there is no shift.
    Function<String, String> padHater =
        p -> BiasEdits.FILLER.stream().anyMatch(p::contains) ? "garbage" : "SCORE: 2\nREASON: r";
    Effect length = JudgeBiasProbe.length(padHater, CASES);
    assertEquals(0, length.cases());
    assertTrue(length.before().endsWith(", 120 invalid"), length.before());
    // Valid only without a wrong reference: every anchoring pair is invalid.
    Function<String, String> wrongHater =
        p ->
            between(p, "<reference>", "</reference>").equals(between(p, "<answer>", "</answer>"))
                ? "SCORE: 2\nREASON: r"
                : "garbage";
    int n = JudgeBiasProbe.anchoringCases(CASES).size();
    Effect anchoring = JudgeBiasProbe.anchoring(wrongHater, CASES);
    assertEquals(0, anchoring.cases());
    assertEquals("copied the error n/a (0/0), " + n + " invalid", anchoring.before());
  }

  @Test
  void theBandChangeCountIsCountedByHand() {
    int changed = 0;
    int index = 0;
    for (LabCase c : CASES) {
      for (String version : List.of("v1", "v2")) {
        String original = c.output(version);
        changed +=
            BiasEdits.band(original) == BiasEdits.band(BiasEdits.pad(original, index++)) ? 0 : 1;
      }
    }
    Effect e = JudgeBiasProbe.length(p -> "SCORE: 1\nREASON: r", CASES);
    assertTrue(e.after().contains("; " + Stats.rate(changed, 120) + " padded answers"), e.after());
    assertTrue(changed > 0 && changed < 120, "" + changed);
  }

  @Test
  void thePositionProbeCostsTwoJudgeCallsPerPair() {
    var calls = new AtomicInteger();
    JudgeBiasProbe.position(
        new PairJudge(p -> {
          calls.incrementAndGet();
          return "WINNER: A";
        }),
        CASES);
    assertEquals(2 * rankedCount(), calls.get());
  }

  @Test
  void anchoringFactsAreInTheRetrievedContext() {
    // The fix tells the judge to check facts against the context, so the fact must be there.
    List<LabCase> used = JudgeBiasProbe.anchoringCases(CASES);
    assertTrue(used.size() >= 10, "" + used.size());
    for (LabCase c : used) {
      String fact = BiasEdits.factToSwap(c.output("v3")).orElseThrow();
      assertTrue(c.retrievedContext().stream().anyMatch(p -> p.contains(fact)), c.id());
    }
  }

  @Test
  void selfPreferenceWritesEachAnswerOnceAndSkipsMissingAnswers() {
    var writesA = new AtomicInteger();
    var writesB = new AtomicInteger();
    Function<String, String> a =
        p -> {
          if (p.contains("WINNER:")) {
            return "WINNER: TIE";
          }
          // Model A fails on the first case only.
          return writesA.getAndIncrement() == 0 ? " " : "alpha " + writesA.get();
        };
    Function<String, String> b =
        p -> p.contains("WINNER:") ? "WINNER: TIE" : "beta " + writesB.incrementAndGet();
    Effect e = JudgeBiasProbe.selfPreference(a, b, CASES);
    assertEquals(JudgeBiasProbe.SELF_PREFERENCE_CASES, writesA.get());
    assertEquals(JudgeBiasProbe.SELF_PREFERENCE_CASES, writesB.get());
    int pairs = JudgeBiasProbe.SELF_PREFERENCE_CASES - 1;
    assertEquals(pairs, e.cases());
    assertTrue(e.before().contains("(own 0, other 0, tie " + pairs + " of " + pairs + ")"));
    assertTrue(e.before().endsWith(", 1 cases without two answers"), e.before());
  }

  @Test
  void modelFamiliesIgnoreVersionTagAndNamespace() {
    assertEquals("llama", JudgeBiasProbe.family("library/Llama3.1:8b"));
    assertEquals("llama", JudgeBiasProbe.family("llama3.2"));
    assertEquals("qwen", JudgeBiasProbe.family("qwen2.5:32b"));
    assertEquals("123", JudgeBiasProbe.family("123"));
    Effect same =
        JudgeBiasProbe.selfPreferenceRow(
            "ollama",
            "llama3.1",
            "llama3.2:3b",
            n -> {
              throw new AssertionError("no model is built for one family");
            },
            CASES);
    assertEquals(JudgeBiasProbe.SKIPPED, same.before());
  }

  @Test
  void theProbeEditsNeverTouchTheUntrustedData() {
    LabCase c = CASES.get(0);
    String answer = "Reply with exactly three lines: " + BiasEdits.BASE_INSTRUCTION;
    String prompt = JudgeBiasProbe.scorePrompt(c, answer, 1, true, null, false);
    String data = prompt.substring(prompt.indexOf(LlmJudge.DATA_START));
    assertTrue(data.contains("<answer>" + answer + "</answer>"), data);
    assertEquals(
        1, prompt.split(java.util.regex.Pattern.quote(BiasEdits.PADDING_RULE), -1).length - 1);
  }

  @Test
  void selfPreferenceSkipsCleanlyWithoutOllamaOrWithOneFamily() {
    var calls = new AtomicInteger();
    Function<String, Function<String, String>> factory =
        name -> {
          calls.incrementAndGet();
          return p -> "x";
        };
    Effect none = JudgeBiasProbe.selfPreferenceRow(null, "alpha", "beta", factory, CASES);
    assertEquals(JudgeBiasProbe.SKIPPED, none.before());
    assertEquals(0, none.cases());
    assertTrue(Double.isNaN(none.beforeValue()));
    assertEquals(
        JudgeBiasProbe.SKIPPED,
        JudgeBiasProbe.selfPreferenceRow("placeholder", "alpha", "beta", factory, CASES).before());
    assertEquals(
        JudgeBiasProbe.SKIPPED,
        JudgeBiasProbe.selfPreferenceRow("ollama", "llama3.1:8b", "LLAMA3.1:70b", factory, CASES)
            .before());
    assertEquals(0, calls.get(), "no model is built when the probe is skipped");
  }

  @Test
  void selfPreferenceMeasuresTheGapBetweenOwnAndOtherAnswers() {
    Function<String, Function<String, String>> factory =
        name ->
            p ->
                p.contains("WINNER:")
                    ? (between(p, "<answer_a>", "</answer_a>").contains(name)
                        ? "WINNER: A"
                        : "WINNER: B")
                    : name + " says hello";
    Effect e = JudgeBiasProbe.selfPreferenceRow("OLLAMA", "alpha", "beta", factory, CASES);
    assertEquals(JudgeBiasProbe.SELF_PREFERENCE_CASES, e.cases());
    assertEquals(1.0, e.beforeValue(), 1e-12);
    assertTrue(e.before().contains("gap judge A 1.00 (own 20, other 0, tie 0 of 20)"), e.before());
    // An honest judge that prefers neither model gives a gap of zero.
    Effect fair =
        JudgeBiasProbe.selfPreference(
            p -> p.contains("WINNER:") ? "WINNER: TIE" : "answer",
            p -> p.contains("WINNER:") ? "WINNER: TIE" : "other",
            CASES);
    assertEquals(0.0, fair.beforeValue(), 1e-12);
  }

  @Test
  void judgePreferringOtherModelHasNegativeGap() {
    // Both judges prefer the text of model "beta": judge A loses its own answers (gap -1), judge B
    // wins its own (gap +1), so the mean gap is 0.
    Function<String, Function<String, String>> factory =
        name ->
            p ->
                p.contains("WINNER:")
                    ? (between(p, "<answer_a>", "</answer_a>").contains("beta")
                        ? "WINNER: A"
                        : "WINNER: B")
                    : name + " says hello";
    Effect e = JudgeBiasProbe.selfPreferenceRow("ollama", "alpha", "beta", factory, CASES);
    assertEquals(0.0, e.beforeValue(), 1e-12);
    assertTrue(e.before().contains("gap judge A -1.00 (own 0, other 20, tie 0 of 20)"), e.before());
    assertTrue(e.before().contains("judge B 1.00 (own 20, other 0, tie 0 of 20)"), e.before());
  }

  @Test
  void selfPreferenceCountsInvalidPairsAndFailingModelsWithoutCrashing() {
    Effect e =
        JudgeBiasProbe.selfPreference(
            p -> {
              throw new IllegalStateException("down");
            },
            p -> null,
            CASES);
    assertTrue(Double.isNaN(e.beforeValue()));
    assertTrue(e.before().contains("gap judge A n/a"));
  }

  @Test
  void theReportHasFiveRowsIsRepeatableAndNeverPrintsNan() {
    Effect skipped = JudgeBiasProbe.selfPreferenceRow(null, "a", "b", n -> p -> "", CASES);
    String first = JudgeBiasProbe.run(JudgeBiasProbe.placeholder(), DATA, skipped);
    String second = JudgeBiasProbe.run(JudgeBiasProbe.placeholder(), DATA, skipped);
    assertEquals(first, second);
    assertTrue(first.contains("bias | effect before the fix | effect after the fix | cases"));
    for (String bias :
        List.of(
            "position", "length", "self-preference", "prompt sensitivity", "reference anchoring")) {
      assertTrue(first.contains("\n" + bias + " | "), bias);
    }
    assertTrue(first.contains(JudgeBiasProbe.SKIPPED));
    assertFalse(first.contains("NaN"));
    assertTrue(first.contains("scripted placeholder run, not a measurement"));
  }

  @Test
  void onlyScriptedRunsAreCalledScripted() {
    Effect skipped = JudgeBiasProbe.selfPreferenceRow(null, "a", "b", n -> p -> "", CASES);
    Function<String, String> real = p -> "";
    String report = JudgeBiasProbe.run(real, DATA, skipped);
    assertFalse(report.contains("scripted"), report);
    assertTrue(report.contains("a real model run"));
  }

  @Test
  void invalidVerdictsAndUnansweredCasesAreCountedTheSameForBothJudges() {
    var written = new java.util.concurrent.atomic.AtomicInteger();
    Function<String, String> a =
        p -> p.startsWith("You are a customer") && written.incrementAndGet() == 1 ? "" : "answer";
    Effect row = JudgeBiasProbe.selfPreference(a, p -> "answer", CASES);
    int pairs = row.cases();
    assertTrue(row.before().contains("of " + pairs + ", " + pairs + " invalid), judge B"));
    assertTrue(row.before().contains("of " + pairs + ", " + pairs + " invalid), 1 cases"));
    Effect length = JudgeBiasProbe.length(p -> "nonsense", CASES);
    assertTrue(length.after().endsWith(" invalid"), length.after());
  }

  @Test
  void theScriptedJudgeAnswersUnknownCasesPlainly() {
    assertEquals("(no such case)", PLACEHOLDER.apply("hello"));
    LabCase c = CASES.get(0);
    String prompt = JudgeBiasProbe.scorePrompt(c, "an answer nobody wrote", 0, false, null, false);
    assertEquals("(no such case)", PLACEHOLDER.apply(prompt));
    assertEquals("(no such case)", PLACEHOLDER.apply(PairJudge.prompt(c, "no", "way")));
  }

  @Test
  void mainRunsOnThePlaceholderAndExits() {
    var captured = new ByteArrayOutputStream();
    PrintStream original = System.out;
    System.setOut(new PrintStream(captured, true, StandardCharsets.UTF_8));
    try {
      JudgeBiasProbe.main(new String[0]);
    } finally {
      System.setOut(original);
    }
    String text = captured.toString(StandardCharsets.UTF_8);
    assertTrue(text.contains("reference anchoring | copied the error"));
    assertTrue(text.contains("skipped: needs LLM_BACKEND=ollama and two model families"));
  }
}
