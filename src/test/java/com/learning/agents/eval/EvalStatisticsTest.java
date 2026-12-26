package com.learning.agents.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.learning.agents.eval.EvalStatistics.ClusterStudy;
import com.learning.agents.eval.EvalStatistics.CostModel;
import com.learning.agents.eval.EvalStatistics.Design;
import com.learning.agents.eval.EvalStatistics.PairedDetections;
import com.learning.agents.eval.EvalStatistics.Plan;
import com.learning.agents.eval.EvalStatistics.SizeStudy;
import com.learning.agents.eval.EvalStatistics.Tally;
import com.learning.agents.eval.EvalStatistics.VariantStudy;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Tests of the simulations and the cost planner of {@link EvalStatistics} (chapter 126). */
class EvalStatisticsTest {

  private static final long SEED = EvalStatistics.SEED;

  @Test
  void pairedTestsDetectWhatTheUnpairedTestMisses() {
    // Pinned for seed 94 and 1,000 experiments: the counts are deterministic.
    PairedDetections d =
        EvalStatistics.pairedVersusUnpaired(
            200, 0.62, 0.05, 0.01, 1_000, EvalStatistics.RESAMPLES, SEED);
    assertEquals(1_000, d.mcnemar().total());
    assertEquals(4, d.unpaired().hits());
    assertEquals(552, d.mcnemar().hits());
    assertEquals(551, d.permutation().hits());
    assertEquals(652, d.bootstrap().hits());
    assertTrue(d.mcnemar().hits() > 50 * d.unpaired().hits());
  }

  @Test
  void withNoTrueDifferenceNoMethodAlarmsMoreThanItsLevel() {
    PairedDetections d =
        EvalStatistics.pairedVersusUnpaired(
            200, 0.62, 0.03, 0.03, 1_000, EvalStatistics.RESAMPLES, SEED + 1);
    assertEquals(0, d.unpaired().hits());
    assertEquals(20, d.mcnemar().hits());
    assertEquals(21, d.permutation().hits());
    assertEquals(40, d.bootstrap().hits());
    assertTrue(d.bootstrap().hits() <= 60, "an interval's false alarms stay near 5%");
  }

  @Test
  void theSameSeedGivesTheSameSimulation() {
    var first = EvalStatistics.pairedVersusUnpaired(100, 0.6, 0.05, 0.01, 50, 100, 5L);
    assertEquals(first, EvalStatistics.pairedVersusUnpaired(100, 0.6, 0.05, 0.01, 50, 100, 5L));
    assertEquals(
        EvalStatistics.manyVariants(40, 0.7, 30, 5L), EvalStatistics.manyVariants(40, 0.7, 30, 5L));
    assertEquals(
        EvalStatistics.repeatedRuns(10, 3, 20, 50, 5L),
        EvalStatistics.repeatedRuns(10, 3, 20, 50, 5L));
  }

  @Test
  void sixtyCasesCannotDetectThreePointsButSeveralHundredCan() {
    SizeStudy study =
        EvalStatistics.sampleSize(0.70, 0.045, 0.015, List.of(60, 200, 600), 1_000, SEED + 2);
    assertEquals(521L, study.paired());
    assertEquals(3_437L, study.unpaired());
    assertEquals(26, study.powerBySize().get(0).hits());
    assertEquals(316, study.powerBySize().get(1).hits());
    assertEquals(832, study.powerBySize().get(2).hits());
    // The planned size (521) promises 80%; the exact test is a little conservative, so 600 reaches
    // about 83%, and 60 cases find the difference in about 3% of experiments.
    assertTrue(study.powerBySize().get(2).hits() >= 800);
    assertTrue(study.powerBySize().get(0).hits() <= 100);
    assertEquals(List.of(60, 200, 600), study.sizes());
  }

  @Test
  void holmRemovesTheFalseWinnerInTheSeededRun() {
    VariantStudy study = EvalStatistics.manyVariants(100, 0.70, 1_000, SEED + 3);
    assertEquals(889, study.uncorrected().hits());
    assertEquals(986, study.holm().hits());
    // Holm controls the chance of any false winner at 5%: at least 95% clean experiments.
    assertTrue(study.holm().hits() >= 950);
    assertTrue(study.uncorrected().hits() < study.holm().hits());
  }

  @Test
  void resamplingCasesGivesHonestIntervalsAndResamplingRunsDoesNot() {
    ClusterStudy study =
        EvalStatistics.repeatedRuns(50, 5, 1_000, EvalStatistics.RESAMPLES, SEED + 4);
    assertEquals(941, study.caseLevel().hits());
    assertEquals(694, study.runLevel().hits());
    assertTrue(study.caseWidth() > 1.8 * study.runWidth());
    assertEquals(0.230, study.caseWidth(), 0.005);
    assertEquals(0.122, study.runWidth(), 0.005);
  }

  @Test
  void simulationsRejectBadParameters() {
    assertThrows(
        IllegalArgumentException.class,
        () -> EvalStatistics.pairedVersusUnpaired(0, 0.5, 0.1, 0.1, 10, 10, 1L));
    assertThrows(
        IllegalArgumentException.class,
        () -> EvalStatistics.pairedVersusUnpaired(10, 0.9, 0.1, 0.1, 10, 10, 1L));
    assertThrows(
        IllegalArgumentException.class,
        () -> EvalStatistics.pairedVersusUnpaired(10, 0.5, 0.1, 0.1, 0, 10, 1L));
    assertThrows(
        IllegalArgumentException.class,
        () -> EvalStatistics.pairedVersusUnpaired(10, 0.5, 0.1, 0.1, 100_001, 10, 1L));
    assertThrows(IllegalArgumentException.class, () -> EvalStatistics.manyVariants(0, 0.5, 10, 1L));
    assertThrows(
        IllegalArgumentException.class, () -> EvalStatistics.manyVariants(10, 1.5, 10, 1L));
    assertThrows(
        IllegalArgumentException.class, () -> EvalStatistics.repeatedRuns(0, 1, 10, 10, 1L));
    assertThrows(
        IllegalArgumentException.class, () -> EvalStatistics.repeatedRuns(1, 0, 10, 10, 1L));
    assertThrows(
        IllegalArgumentException.class,
        () -> EvalStatistics.sampleSize(0.7, 0.05, 0.01, List.of(0), 10, 1L));
    // Shares that add up to more than 1 would silently simulate a smaller regress than planned.
    assertThrows(
        IllegalArgumentException.class,
        () -> EvalStatistics.sampleSize(0.95, 0.045, 0.015, List.of(10), 10, 1L));
    assertThrows(
        IllegalArgumentException.class,
        () -> EvalStatistics.sampleSize(-0.1, 0.045, 0.015, List.of(10), 10, 1L));
    assertThrows(
        IllegalArgumentException.class,
        () -> EvalStatistics.sampleSize(0.7, 0.05, 0.01, List.of(10), 0, 1L));
    assertThrows(IllegalArgumentException.class, () -> EvalStatistics.run(0, 1L));
  }

  @Test
  void talliesStateTheirSampleSize() {
    assertEquals("0.55 (552/1000)", new Tally(552, 1_000).format());
    assertEquals("n/a (0/0)", new Tally(0, 0).format());
  }

  private static final CostModel MODEL = new CostModel(100, 1, 50, 10, 200);

  @Test
  void plannerComputesTokensTimeCostAndPowerByHand() {
    // 100 cases x 1 run: 150 tokens per run, 15,000 tokens, 1,500 s at 10 tokens/s, and
    // 15,000 * 200 / 1e6 = 3 cents. se = 0.3 / sqrt(100) = 0.03, shift = 0.1 / 0.03 = 3.3333,
    // power = Phi(3.3333 - 1.959964) = Phi(1.3734) = 0.9152.
    Plan plan = EvalStatistics.plan(List.of(new Design(100, 1)), MODEL, 0.10, 0.3, 0.0, 0.80);
    var option = plan.options().get(0);
    assertEquals(15_000L, option.totalTokens());
    assertEquals(1_500L, option.seconds());
    assertEquals(3L, option.costCents());
    assertEquals(0.9152, option.power(), 1e-3);
    assertEquals(option, plan.cheapest().orElseThrow());
  }

  @Test
  void plannerRoundsTimeAndCostUp() {
    // 1 case x 1 run: 150 tokens: 15 s exactly; with 7 tokens/s it is 22 s (21.43 rounded up).
    var slow = new CostModel(100, 1, 50, 7, 1);
    var option =
        EvalStatistics.plan(List.of(new Design(1, 1)), slow, 0.1, 0.3, 0.0, 0.5).options().get(0);
    assertEquals(22L, option.seconds());
    assertEquals(1L, option.costCents(), "150 tokens at 1 cent per million is rounded up to 1");
  }

  @Test
  void plannerPicksTheCheapestDesignThatReachesThePower() {
    var designs =
        List.of(new Design(400, 1), new Design(20, 1), new Design(100, 1), new Design(100, 2));
    Plan plan = EvalStatistics.plan(designs, MODEL, 0.10, 0.3, 0.0, 0.80);
    assertEquals(new Design(100, 1), plan.cheapest().orElseThrow().design());
    assertEquals(4, plan.options().size());
    assertFalse(plan.options().get(1).power() >= 0.80, "20 cases do not reach 80%");
  }

  @Test
  void moreRunsShrinkOnlyTheRunNoise() {
    // No run noise: extra runs add cost and no power. With run noise they add some.
    var noRunNoise =
        EvalStatistics.plan(
            List.of(new Design(100, 1), new Design(100, 5)), MODEL, 0.1, 0.3, 0.0, 0.5);
    assertEquals(noRunNoise.options().get(0).power(), noRunNoise.options().get(1).power(), 1e-12);
    var noisy =
        EvalStatistics.plan(
            List.of(new Design(100, 1), new Design(100, 5)), MODEL, 0.1, 0.3, 0.3, 0.5);
    assertTrue(noisy.options().get(1).power() > noisy.options().get(0).power());
  }

  @Test
  void plannerReportsNoDesignAsAnAnswerNotAnException() {
    Plan plan =
        EvalStatistics.plan(
            List.of(new Design(60, 1), new Design(200, 3)), MODEL, 0.005, 0.25, 0.3, 0.80);
    assertTrue(plan.cheapest().isEmpty());
    assertEquals(2, plan.options().size());
  }

  @Test
  void plannerChecksOverflowAndInput() {
    var huge = new CostModel(Long.MAX_VALUE, 1, 1, 1, 0);
    assertThrows(
        ArithmeticException.class,
        () -> EvalStatistics.plan(List.of(new Design(1, 1)), huge, 0.1, 0.3, 0.0, 0.8));
    var big = new CostModel(Long.MAX_VALUE / 4, 0, 0, 1, 0);
    assertThrows(
        ArithmeticException.class,
        () ->
            EvalStatistics.plan(
                List.of(new Design(Integer.MAX_VALUE, Integer.MAX_VALUE)),
                big,
                0.1,
                0.3,
                0.0,
                0.8));
    var pricey = new CostModel(Long.MAX_VALUE / 4, 0, 0, 1, 100);
    assertThrows(
        ArithmeticException.class,
        () -> EvalStatistics.plan(List.of(new Design(2, 1)), pricey, 0.1, 0.3, 0.0, 0.8));
    assertThrows(
        IllegalArgumentException.class,
        () -> EvalStatistics.plan(List.of(), MODEL, 0.1, 0.3, 0.0, 0.8));
    assertThrows(
        IllegalArgumentException.class,
        () -> EvalStatistics.plan(List.of(new Design(1, 1)), MODEL, 0.0, 0.3, 0.0, 0.8));
    assertThrows(
        IllegalArgumentException.class,
        () -> EvalStatistics.plan(List.of(new Design(1, 1)), MODEL, 0.1, 0.0, 0.0, 0.8));
    assertThrows(
        IllegalArgumentException.class,
        () -> EvalStatistics.plan(List.of(new Design(1, 1)), MODEL, 0.1, -1.0, 0.1, 0.8));
    assertThrows(
        IllegalArgumentException.class,
        () -> EvalStatistics.plan(List.of(new Design(1, 1)), MODEL, 0.1, 0.3, 0.0, 1.0));
    assertThrows(IllegalArgumentException.class, () -> new Design(0, 1));
    assertThrows(IllegalArgumentException.class, () -> new Design(1, 0));
    assertThrows(IllegalArgumentException.class, () -> new CostModel(1, 1, 1, 0, 0));
    assertThrows(IllegalArgumentException.class, () -> new CostModel(-1, 1, 1, 1, 0));
  }

  @Test
  void durationsAreFormattedByMagnitude() {
    assertEquals("45 s", EvalStatistics.duration(45));
    assertEquals("1.5 min", EvalStatistics.duration(90));
    assertEquals("2.0 h", EvalStatistics.duration(7_200));
  }

  @Test
  void theReportStatesSampleSizesAndRunsQuickly() {
    String report = EvalStatistics.run(40, SEED);
    assertTrue(report.contains("40 experiments each, seed 94"));
    assertTrue(report.contains("(5/40)") || report.contains("/40)"));
    assertTrue(report.contains("Cheapest design with power >= 0.80: 1200 cases x 3 runs"));
    assertTrue(report.contains("none: no design reaches it"));
    assertFalse(report.contains("NaN"));
    assertEquals(report, EvalStatistics.run(40, SEED));
  }
}
