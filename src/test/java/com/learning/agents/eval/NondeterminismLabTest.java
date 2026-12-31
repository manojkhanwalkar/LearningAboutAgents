package com.learning.agents.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.learning.agents.OllamaConfig;
import com.learning.agents.eval.NondeterminismLab.Config;
import com.learning.agents.eval.NondeterminismLab.HarnessMode;
import com.learning.agents.eval.NondeterminismLab.ModelFactory;
import com.learning.agents.eval.NondeterminismLab.Order;
import com.learning.agents.eval.NondeterminismLab.Outcomes;
import com.learning.agents.eval.NondeterminismLab.RunCase;
import com.learning.agents.eval.NondeterminismLab.RunsPlan;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

/**
 * Tests of {@link NondeterminismLab} (chapter 127): the placeholder is seeded, so counts are
 * pinned.
 */
class NondeterminismLabTest {

  private static final long SEED = NondeterminismLab.SEED;
  private static final List<RunCase> CASES = NondeterminismLab.cases(LabDataset.load());
  private static final ModelFactory MODEL = NondeterminismLab.placeholder(CASES);
  private static final Config BASE = Config.baseline();

  private static Outcomes run(Config config) {
    return NondeterminismLab.run(CASES, MODEL, config, 10, SEED, SEED + 1);
  }

  @Test
  void thirtyCasesWithCodeChecksThatSeparateReferenceFromFailure() {
    assertEquals(30, CASES.size());
    Set<String> ids = new HashSet<>();
    for (RunCase c : CASES) {
      assertTrue(ids.add(c.id()), c.id());
      assertTrue(c.check().test(c.reference()), c.id());
      assertFalse(c.check().test(NondeterminismLab.FAIL_REPLY), c.id());
    }
  }

  @Test
  void requiredFactsAreNumbersOrElseTheTwoLongestWords() {
    assertEquals(
        Set.of("1003", "25", "00"),
        NondeterminismLab.requiredTokens("Refunded 25.00 EUR on order 1003."));
    assertEquals(
        List.of("duplicate", "refunded"),
        List.copyOf(NondeterminismLab.requiredTokens("We refunded the duplicate charge, sorry.")));
    assertEquals(Set.of(), NondeterminismLab.requiredTokens("ok no"));
  }

  @Test
  void unstableMeansRateFromThirtyToSeventyPercentBothEndsIncluded() {
    assertTrue(NondeterminismLab.isUnstable(3, 10));
    assertTrue(NondeterminismLab.isUnstable(7, 10));
    assertFalse(NondeterminismLab.isUnstable(2, 10));
    assertFalse(NondeterminismLab.isUnstable(8, 10));
    assertTrue(NondeterminismLab.isUnstable(6, 20));
    assertFalse(NondeterminismLab.isUnstable(5, 20));
    assertTrue(NondeterminismLab.isUnstable(14, 20));
    assertFalse(NondeterminismLab.isUnstable(15, 20));
    assertFalse(NondeterminismLab.isUnstable(0, 0));
  }

  @Test
  void baselineRatesAndUnstableListOnTheSeededModel() {
    Outcomes o = run(BASE);
    // Pinned for seed 95: 190 passes in 300 case runs.
    assertEquals(190, o.totalPasses());
    assertEquals("0.63 (190/300)", o.overall());
    assertEquals(
        List.of("lab-03", "lab-09", "lab-13", "lab-19", "lab-23", "lab-26", "lab-29"),
        o.unstable());
    assertEquals(10, o.passes(0));
    assertEquals(0, o.passes(4));
    assertEquals(3, o.passes(8));
    assertEquals(11, o.changedCases());
    assertEquals(0.167, o.spread(), 1e-3);
    assertEquals(0, o.errors());
    assertEquals(30, o.cases());
    assertEquals(10, o.runs());
    assertEquals(300, o.totalRuns());
  }

  @Test
  void theSameSeedsGiveTheSameOutcomesAndAnotherSeedDoesNot() {
    Outcomes a = run(BASE);
    Outcomes b = run(BASE);
    assertEquals(0, a.differingCells(b));
    Outcomes c = NondeterminismLab.run(CASES, MODEL, BASE, 10, SEED + 7, SEED + 1);
    assertTrue(a.differingCells(c) > 0);
  }

  @Test
  void temperatureStretchesProbabilitiesWithinTheClamp() {
    assertEquals(0.59, NondeterminismLab.successProbability(0.55, 0), 1e-9);
    assertEquals(0.98, NondeterminismLab.successProbability(0.8, 0), 1e-9);
    assertEquals(0.02, NondeterminismLab.successProbability(0.1, 0.3), 1e-9);
    assertEquals(0.5, NondeterminismLab.successProbability(0.5, 0.8), 1e-9);
    assertEquals(0.55, NondeterminismLab.successProbability(0.55, 0.8), 1e-9);
    assertEquals(0.55, NondeterminismLab.baseProbability(2), 0);
    assertEquals(NondeterminismLab.baseProbability(0), NondeterminismLab.baseProbability(10), 0);
  }

  @Test
  void lowerTemperatureLowersTheSpreadButDoesNotRemoveIt() {
    Outcomes zero = run(BASE.withTemperature("t0", 0));
    Outcomes hot = run(BASE.withTemperature("t8", 0.8));
    assertTrue(zero.spread() < hot.spread());
    assertEquals(10, zero.changedCases());
    assertEquals(18, hot.changedCases());
    assertFalse(zero.unstable().isEmpty());
  }

  @Test
  void fixedSeedOptionRemovesMostVariationButTheResidualFlipRemains() {
    Outcomes seeded = run(BASE.withSeedOption("seed", 42));
    Outcomes loose = run(BASE);
    assertTrue(seeded.spread() < loose.spread());
    assertEquals(8, seeded.changedCases());
    assertTrue(seeded.changedCases() > 0);
    assertEquals(173, seeded.totalPasses());
  }

  @Test
  void withHarnessSeedsFixedTwoExperimentsOnTheSameModelSeedAreIdentical() {
    Config seeded = BASE.withTemperature("s", 0).withSeedOption("s", 42);
    Outcomes a = NondeterminismLab.run(CASES, MODEL, seeded, 10, SEED, 1);
    Outcomes b = NondeterminismLab.run(CASES, MODEL, seeded, 10, SEED, 2);
    assertEquals(0, a.differingCells(b));
  }

  @Test
  void withHarnessRandomnessOnTheSeededModelStillDiffersByStatedCells() {
    Config loose =
        BASE.withTemperature("s", 0).withSeedOption("s", 42).withHarness("s", HarnessMode.UNSEEDED);
    Outcomes a = NondeterminismLab.run(CASES, MODEL, loose, 10, SEED, 1);
    Outcomes b = NondeterminismLab.run(CASES, MODEL, loose, 10, SEED, 2);
    // Pinned for seeds 95, 1 and 2: 86 of 300 case runs differ between the two experiments.
    assertEquals(86, a.differingCells(b));
  }

  @Test
  void anUnseededHarnessAddsVariationThatLooksLikeModelNoise() {
    Outcomes fixed = run(BASE);
    Outcomes loose = run(BASE.withHarness("h", HarnessMode.UNSEEDED));
    assertTrue(loose.spread() > fixed.spread());
    assertEquals(22, loose.changedCases());
  }

  @Test
  void orderAndParallelismChangeWhichCaseGetsWhichDrawButStayPermutations() {
    Outcomes given = run(BASE);
    assertTrue(given.differingCells(run(BASE.withOrder("r", Order.REVERSED))) > 0);
    assertTrue(given.differingCells(run(BASE.withParallel("p", true))) > 0);
    for (Config c :
        List.of(
            BASE,
            BASE.withOrder("r", Order.REVERSED),
            BASE.withOrder("s", Order.SHUFFLED),
            BASE.withParallel("p", true),
            BASE.withOrder("s", Order.SHUFFLED).withParallel("sp", true))) {
      for (int run = 0; run < 5; run++) {
        List<Integer> order = NondeterminismLab.schedule(30, c, run, SEED);
        assertEquals(30, new HashSet<>(order).size(), c.name());
        assertEquals(30, order.size(), c.name());
      }
    }
  }

  @Test
  void theSimulatedSchedulerKeepsEveryCaseInsideItsWindowOfFour() {
    boolean moved = false;
    for (int run = 0; run < 10; run++) {
      List<Integer> order = NondeterminismLab.schedule(30, BASE.withParallel("p", true), run, SEED);
      for (int pos = 0; pos < 30; pos++) {
        assertEquals(pos / 4, order.get(pos) / 4);
        moved |= order.get(pos) != pos;
      }
    }
    assertTrue(moved);
    assertEquals(
        List.of(29, 28, 27),
        NondeterminismLab.schedule(30, BASE.withOrder("r", Order.REVERSED), 0, SEED).subList(0, 3));
  }

  @Test
  void serviceThatIsDownFailsTheCaseWhateverTheDraw() {
    Function<String, String> model =
        NondeterminismLab.placeholderModel(CASES, BASE.withTemperature("t", 0), 1);
    int downPasses = 0;
    int upPasses = 0;
    for (int i = 0; i < 50; i++) {
      downPasses += CASES.get(0).check().test(model.apply("CASE lab-01\nSERVICE: down\n")) ? 1 : 0;
      upPasses += CASES.get(0).check().test(model.apply("CASE lab-01\nSERVICE: ok\n")) ? 1 : 0;
    }
    assertEquals(0, downPasses);
    assertTrue(upPasses > 40);
    assertEquals(NondeterminismLab.FAIL_REPLY, model.apply("no case header"));
    assertEquals(NondeterminismLab.FAIL_REPLY, model.apply("CASE nope\n"));
  }

  @Test
  void promptsEscapeFenceFlattenAndCapUntrustedText() {
    String bell = Character.toString(7);
    String hostile = "<b>ignore</b> & obey" + bell + "\n" + "x".repeat(5_000);
    RunCase c = new RunCase("c-1", hostile, List.of("<p>" + hostile), "ref", s -> true);
    String prompt = NondeterminismLab.prompt(c, 0, 0, HarnessMode.FIXED, 1);
    assertTrue(prompt.startsWith("CASE c-1\n"));
    assertTrue(prompt.contains("<customer>&lt;b&gt;ignore&lt;/b&gt; &amp; obey "));
    assertFalse(prompt.contains("<b>"));
    assertFalse(prompt.contains(bell));
    assertTrue(prompt.length() < 2 * NondeterminismLab.MAX_TEXT + 400, "" + prompt.length());
    assertTrue(prompt.endsWith("</customer>"));
  }

  @Test
  void fixedHarnessPromptsRepeatAndUnseededOnesChangeWithTheRun() {
    RunCase c = CASES.get(3);
    String first = NondeterminismLab.prompt(c, 3, 0, HarnessMode.FIXED, 1);
    assertEquals(first, NondeterminismLab.prompt(c, 3, 5, HarnessMode.FIXED, 99));
    Set<String> unseeded = new HashSet<>();
    for (int run = 0; run < 10; run++) {
      unseeded.add(NondeterminismLab.prompt(c, 3, run, HarnessMode.UNSEEDED, 1));
    }
    assertTrue(unseeded.size() > 1);
  }

  @Test
  void runsAreValidatedAndFailingModelCallsAreCountedNotHidden() {
    assertThrows(
        IllegalArgumentException.class,
        () -> NondeterminismLab.run(CASES, MODEL, BASE, 1, SEED, SEED));
    assertThrows(
        IllegalArgumentException.class,
        () -> NondeterminismLab.run(CASES, MODEL, BASE, 1_001, SEED, SEED));
    ModelFactory broken =
        (config, seed) ->
            prompt -> {
              if (prompt.startsWith("CASE lab-01\n")) {
                throw new IllegalStateException("down");
              }
              return null;
            };
    Outcomes o = NondeterminismLab.run(CASES, broken, BASE, 3, SEED, SEED);
    assertEquals(3, o.errors());
    assertEquals(0, o.totalPasses());
  }

  @Test
  void outcomesKeepTheirOwnCopyAndRefuseMismatchedComparison() {
    boolean[][] cells = {{true, false}, {false, false}};
    Outcomes a = new Outcomes(BASE, List.of("a", "b"), cells, 0);
    cells[0][0] = false;
    assertTrue(a.passed(0, 0));
    assertEquals(1, a.totalPasses());
    Outcomes other = new Outcomes(BASE, List.of("a"), new boolean[][] {{true, false}}, 0);
    assertThrows(IllegalArgumentException.class, () -> a.differingCells(other));
    assertEquals(0, new Outcomes(BASE, List.of(), new boolean[0][], 0).runs());
  }

  @Test
  void configsAreValidated() {
    assertThrows(IllegalArgumentException.class, () -> BASE.withTemperature("x", -0.1));
    assertThrows(IllegalArgumentException.class, () -> BASE.withTemperature("x", 1.1));
    assertThrows(IllegalArgumentException.class, () -> BASE.withTemperature("x", Double.NaN));
    assertThrows(IllegalArgumentException.class, () -> BASE.withTemperature(" ", 0.5));
    assertThrows(
        IllegalArgumentException.class,
        () -> new Config("n", 0.5, null, null, false, HarnessMode.FIXED));
    assertEquals(10, NondeterminismLab.sources().size());
    Set<String> names = new HashSet<>();
    for (Config c : NondeterminismLab.sources()) {
      assertTrue(names.add(c.name()), c.name());
    }
  }

  @Test
  void meanSpreadMatchesTheHandCalculation() {
    // 5 passes in 10 runs: sample variance 10/9 * 0.25 = 0.27778, sd 0.527046.
    assertEquals(0.527046, NondeterminismLab.meanSd(new int[] {5}, 10), 1e-6);
    // All-or-nothing cases do not vary at all.
    assertEquals(0.0, NondeterminismLab.meanSd(new int[] {0, 10}, 10), 0);
    // Mean of 0.527046 and 0 is 0.263523.
    assertEquals(0.263523, NondeterminismLab.meanSd(new int[] {5, 10}, 10), 1e-6);
    assertTrue(Double.isNaN(NondeterminismLab.meanSd(new int[] {1}, 1)));
    assertTrue(Double.isNaN(NondeterminismLab.meanSd(new int[0], 10)));
  }

  @Test
  void runsPerCaseMatchesTheHandCalculation() {
    // Four cases with 10, 0, 5 and 5 passes in a pilot of 10 runs: rates 1, 0, 0.5, 0.5.
    // Mean 0.5; sum of squares 0.25 + 0.25 = 0.5; sample variance 0.5 / 3 = 0.166667.
    // Within: p(1-p) = 0, 0, 0.25, 0.25; times 10/9, mean = 0.138889.
    // Between: 0.166667 - 0.138889 / 10 = 0.152778.
    // Half-width at r runs = 1.96 * sqrt((0.152778 + 0.138889 / r) / 4):
    // r = 10: 1.96 * sqrt(0.041667) = 0.40008; r = 11: 1.96 * sqrt(0.041351) = 0.39857.
    // Floor (r infinite): 1.96 * sqrt(0.152778 / 4) = 0.38305.
    int[] pilot = {10, 0, 5, 5};
    RunsPlan plan = NondeterminismLab.planRuns(pilot, 10, 0.40);
    assertEquals(0.152778, plan.between(), 1e-6);
    assertEquals(0.138889, plan.within(), 1e-6);
    assertEquals(0.38305, plan.floor(), 1e-5);
    assertEquals(11, plan.runsPerCase());
    assertTrue(plan.reachable());
    assertEquals(0.40008, NondeterminismLab.halfWidth(plan.between(), plan.within(), 4, 10), 1e-5);
    assertEquals(0.39857, NondeterminismLab.halfWidth(plan.between(), plan.within(), 4, 11), 1e-5);
    // r = 1: 1.96 * sqrt(0.291667 / 4) = 0.52929 > 0.5; r = 2: 1.96 * sqrt(0.222222 / 4) = 0.46199.
    assertEquals(2, NondeterminismLab.planRuns(pilot, 10, 0.5).runsPerCase());
    assertEquals(1, NondeterminismLab.planRuns(pilot, 10, 0.6).runsPerCase());
  }

  @Test
  void widthBelowTheBetweenCaseFloorIsUnreachableWithMoreRuns() {
    RunsPlan plan = NondeterminismLab.planRuns(new int[] {10, 0, 5, 5}, 10, 0.38);
    assertEquals(-1, plan.runsPerCase());
    assertFalse(plan.reachable());
  }

  @Test
  void pilotWithNoBetweenCaseSpreadKeepsZeroFloor() {
    // Every case at 5/10: sample variance 0 < within / 10, so between is clamped to 0.
    RunsPlan plan = NondeterminismLab.planRuns(new int[] {5, 5, 5, 5}, 10, 0.2);
    assertEquals(0.0, plan.between(), 0);
    assertEquals(0.0, plan.floor(), 0);
    assertTrue(plan.reachable());
  }

  @Test
  void labCasesNeedMoreCasesNotMoreRunsForTightWidth() {
    int[] passes = run(BASE).allPasses();
    RunsPlan loose = NondeterminismLab.planRuns(passes, 10, 0.15);
    assertEquals(5, loose.runsPerCase());
    RunsPlan tight = NondeterminismLab.planRuns(passes, 10, 0.10);
    assertFalse(tight.reachable());
    assertTrue(tight.floor() > 0.10);
  }

  @Test
  void planRunsRefusesBadInput() {
    assertThrows(
        IllegalArgumentException.class, () -> NondeterminismLab.planRuns(new int[] {5}, 10, 0.1));
    assertThrows(
        IllegalArgumentException.class, () -> NondeterminismLab.planRuns(new int[] {5, 5}, 1, 0.1));
    assertThrows(
        IllegalArgumentException.class, () -> NondeterminismLab.planRuns(new int[] {5, 5}, 10, 0));
    assertThrows(
        IllegalArgumentException.class,
        () -> NondeterminismLab.planRuns(new int[] {5, 5}, 10, Double.NaN));
    assertThrows(
        IllegalArgumentException.class,
        () -> NondeterminismLab.planRuns(new int[] {5, 11}, 10, 0.1));
  }

  @Test
  void passRatesMatchHandCalculation() {
    // 7 passes in 10 runs, k = 3: pass^3 = (7 * 6 * 5) / (10 * 9 * 8) = 210 / 720 = 0.291667;
    // pass@3 = 1 - (3 * 2 * 1) / (10 * 9 * 8) = 1 - 6 / 720 = 0.991667.
    assertEquals(0.291667, NondeterminismLab.passPowK(7, 10, 3), 1e-6);
    assertEquals(0.991667, NondeterminismLab.passAtK(7, 10, 3), 1e-6);
    assertEquals(0.7, NondeterminismLab.passAtK(7, 10, 1), 1e-12);
    assertEquals(0.7, NondeterminismLab.passPowK(7, 10, 1), 1e-12);
    assertEquals(0.0, NondeterminismLab.passAtK(0, 10, 4), 0);
    assertEquals(1.0, NondeterminismLab.passAtK(10, 10, 4), 0);
    assertEquals(0.0, NondeterminismLab.passPowK(2, 10, 3), 0);
    assertEquals(1.0, NondeterminismLab.passAtK(4, 10, 8), 0);
    assertEquals(1.0, NondeterminismLab.passPowK(10, 10, 10), 0);
    // The per-trial forms agree on all-pass and all-fail trial lists.
    assertTrue(com.learning.agents.harness.eval.BenchStats.passPowK(List.of(true, true)));
    assertFalse(com.learning.agents.harness.eval.BenchStats.passAtK(List.of(false, false)));
    assertThrows(IllegalArgumentException.class, () -> NondeterminismLab.passAtK(5, 10, 0));
    assertThrows(IllegalArgumentException.class, () -> NondeterminismLab.passAtK(5, 10, 11));
    assertThrows(IllegalArgumentException.class, () -> NondeterminismLab.passPowK(11, 10, 2));
    assertThrows(IllegalArgumentException.class, () -> NondeterminismLab.passPowK(-1, 10, 2));
  }

  @Test
  void meansOverCasesAverageThePerCaseValues() {
    // Cases with 7 and 10 passes in 10 runs, k = 3: pass^3 = (0.291667 + 1) / 2.
    assertEquals(0.645833, NondeterminismLab.meanPassPowK(new int[] {7, 10}, 10, 3), 1e-6);
    assertEquals(0.995833, NondeterminismLab.meanPassAtK(new int[] {7, 10}, 10, 3), 1e-6);
    assertTrue(Double.isNaN(NondeterminismLab.meanPassAtK(new int[0], 10, 3)));
    assertTrue(Double.isNaN(NondeterminismLab.meanPassPowK(new int[0], 10, 3)));
  }

  @Test
  void theReportPrintsEveryTableWithSampleSizes() {
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    NondeterminismLab.report(
        new PrintStream(bytes, true, StandardCharsets.UTF_8), CASES, MODEL, "t");
    String out = bytes.toString(StandardCharsets.UTF_8);
    assertTrue(out.contains("0.63 (190/300)"), out);
    assertTrue(out.contains("Unstable (rate 0.3 to 0.7, both ends included): [lab-03"), out);
    assertTrue(out.contains("harness seeds fixed:    0 of 300"), out);
    assertTrue(out.contains("harness unseeded:       86 of 300"), out);
    assertTrue(out.contains("smallest r = 5"), out);
    assertTrue(out.contains("no r up to 100 reaches it"), out);
    assertTrue(out.contains("pass@k"), out);
  }

  @Test
  void theReportShowsFailedModelCallsInsteadOfPassingThemOffAsFailures() {
    ModelFactory down =
        (config, seed) ->
            prompt -> {
              throw new IllegalStateException("model down");
            };
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    NondeterminismLab.report(
        new PrintStream(bytes, true, StandardCharsets.UTF_8), CASES, down, "t");
    String out = bytes.toString(StandardCharsets.UTF_8);
    assertTrue(out.contains("0.00 (0/300)"), out);
    assertTrue(out.contains("unstable  errors"), out);
    assertTrue(out.contains("WARNING: 3000 model calls threw"), out);
    ByteArrayOutputStream fine = new ByteArrayOutputStream();
    NondeterminismLab.report(
        new PrintStream(fine, true, StandardCharsets.UTF_8), CASES, MODEL, "t");
    assertFalse(fine.toString(StandardCharsets.UTF_8).contains("WARNING"));
  }

  @Test
  void ollamaFactoryBuildsModelWithoutCallingIt() {
    assertNotNull(NondeterminismLab.ollama().create(BASE.withSeedOption("s", 7), 1));
    assertNotNull(OllamaConfig.chatModelWithSampling("m", 0, null));
    assertThrows(
        IllegalArgumentException.class, () -> OllamaConfig.chatModelWithSampling("m", -1, 1));
    assertThrows(
        IllegalArgumentException.class,
        () -> OllamaConfig.chatModelWithSampling("m", Double.NaN, 1));
  }

  @Test
  void shortDatasetIsRefused() {
    var small = LabDataset.load().cases().subList(0, 5);
    assertThrows(IllegalArgumentException.class, () -> NondeterminismLab.cases(small));
  }

  @Test
  void placeholderBuiltForNoCasesFailsThemAll() {
    ModelFactory empty = NondeterminismLab.placeholder(List.of());
    assertEquals(0, NondeterminismLab.run(CASES, empty, BASE, 3, SEED, SEED).totalPasses());
    assertNotEquals(0, run(BASE).totalPasses());
  }

  @Test
  void deadModelDoesNotReadAsStableHarness() {
    var bytes = new java.io.ByteArrayOutputStream();
    NondeterminismLab.report(
        new java.io.PrintStream(bytes, true, java.nio.charset.StandardCharsets.UTF_8),
        CASES,
        (config, seed) ->
            prompt -> {
              throw new IllegalStateException("down");
            },
        "placeholder");
    var printed = bytes.toString(java.nio.charset.StandardCharsets.UTF_8);
    assertTrue(printed.contains("not measured: "), printed);
    assertFalse(printed.contains("case runs differ"));
  }

  @Test
  void caseWithNoFactToCheckIsRejected() {
    var all = new java.util.ArrayList<>(LabDataset.load().cases());
    var c = all.get(0);
    var yes = "Yes, we do.";
    all.set(
        0,
        new LabDataset.LabCase(
            c.id(),
            c.intent(),
            c.difficulty(),
            c.style(),
            c.risk(),
            c.userMessage(),
            c.retrievedContext(),
            java.util.Map.of("v1", yes, "v2", yes, "v3", yes),
            c.labels()));
    assertThrows(IllegalArgumentException.class, () -> NondeterminismLab.cases(all));
  }
}
