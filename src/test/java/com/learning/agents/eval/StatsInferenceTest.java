package com.learning.agents.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.learning.agents.eval.Stats.Bootstrap;
import com.learning.agents.eval.Stats.Holm;
import com.learning.agents.eval.Stats.McNemar;
import com.learning.agents.eval.Stats.PermutationTest;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Tests of the inference additions to {@link Stats} (chapter 126). */
class StatsInferenceTest {

  private static final double Z_975 = 1.959964;
  private static final double Z_80 = 0.841621;

  @Test
  void normalCdfMatchesPublishedValues() {
    // Standard normal table values to 7 digits.
    assertEquals(0.5, Stats.normalCdf(0.0), 1e-12);
    assertEquals(0.8413447, Stats.normalCdf(1.0), 1e-7);
    assertEquals(0.9750021, Stats.normalCdf(1.96), 1e-7);
    assertEquals(0.0249979, Stats.normalCdf(-1.96), 1e-7);
    assertEquals(0.9986501, Stats.normalCdf(3.0), 1e-7);
    assertEquals(1.0, Stats.normalCdf(9.0), 0.0);
    assertEquals(0.0, Stats.normalCdf(-9.0), 0.0);
    assertTrue(Double.isNaN(Stats.normalCdf(Double.NaN)));
  }

  @Test
  void normalCdfIsSymmetricAndIncreasing() {
    double previous = -1.0;
    for (double x = -7.5; x <= 7.5; x += 0.25) {
      double cdf = Stats.normalCdf(x);
      assertTrue(cdf > previous, "not increasing at " + x);
      assertEquals(1.0, cdf + Stats.normalCdf(-x), 1e-13);
      previous = cdf;
    }
  }

  @Test
  void normalQuantileMatchesKnownQuantiles() {
    assertEquals(Z_975, Stats.normalQuantile(0.975), 1e-6);
    assertEquals(Z_80, Stats.normalQuantile(0.80), 1e-6);
    assertEquals(-Z_975, Stats.normalQuantile(0.025), 1e-6);
    assertEquals(0.0, Stats.normalQuantile(0.5), 1e-12);
    assertEquals(1.281552, Stats.normalQuantile(0.90), 1e-6);
    assertEquals(2.326348, Stats.normalQuantile(0.99), 1e-6);
  }

  @Test
  void normalQuantileInvertsTheCdfAndRejectsOutOfRange() {
    for (double x = -5.0; x <= 5.0; x += 0.5) {
      assertEquals(x, Stats.normalQuantile(Stats.normalCdf(x)), 1e-7);
    }
    assertThrows(IllegalArgumentException.class, () -> Stats.normalQuantile(0.0));
    assertThrows(IllegalArgumentException.class, () -> Stats.normalQuantile(1.0));
    assertThrows(IllegalArgumentException.class, () -> Stats.normalQuantile(Double.NaN));
  }

  @Test
  void mcnemarMatchesHandCalculation() {
    // b = 10, c = 2, n = 12. P(X <= 2) = (1 + 12 + 66) / 4096 = 79/4096, so exact p = 79/2048.
    // chi-square = (|10 - 2| - 1)^2 / 12 = 49/12 = 4.0833, p = 0.043308 (one degree of freedom).
    McNemar result = Stats.mcnemar(10, 2);
    assertEquals(79.0 / 2048.0, result.exactP(), 1e-12);
    assertEquals(49.0 / 12.0, result.chiSquare(), 1e-12);
    assertEquals(0.043308, result.chiSquareP(), 1e-6);
    assertEquals(10, result.baselineOnly());
    assertEquals(2, result.candidateOnly());
    // The test is symmetric in which version wins.
    assertEquals(result.exactP(), Stats.mcnemar(2, 10).exactP(), 1e-15);
  }

  @Test
  void mcnemarHandlesNoDiscordantPairsAndOneSidedExtremes() {
    McNemar none = Stats.mcnemar(0, 0);
    assertEquals(1.0, none.exactP(), 0.0);
    assertEquals(0.0, none.chiSquare(), 0.0);
    assertEquals(1.0, none.chiSquareP(), 0.0);
    // 0 against 9: p = 2 * (1/512) = 0.00390625.
    assertEquals(2.0 / 512.0, Stats.mcnemar(0, 9).exactP(), 1e-15);
    // An even split: exact p is 1 and the corrected chi-square is 0, not negative.
    McNemar even = Stats.mcnemar(5, 5);
    assertEquals(1.0, even.exactP(), 1e-12);
    assertEquals(0.0, even.chiSquare(), 0.0);
    assertEquals(1.0, even.chiSquareP(), 1e-12);
    assertThrows(IllegalArgumentException.class, () -> Stats.mcnemar(-1, 3));
  }

  @Test
  void mcnemarDoesNotUnderflowOnLargeCounts() {
    // 2^-200000 is 0 as a double; the log-space sum still gives the right answer.
    assertEquals(1.0, Stats.mcnemar(100_000, 100_000).exactP(), 0.0);
    double p = Stats.mcnemar(100_000, 100_700).exactP();
    assertTrue(p > 0.0 && p < 1.0, "p was " + p);
    // The normal approximation gives about the same: z = 700 / sqrt(200700) = 1.5626 -> 0.118.
    assertEquals(0.118, p, 0.005);
  }

  @Test
  void mcnemarCountsDiscordantPairsFromRuns() {
    boolean[] baseline = {true, true, false, false, true, false};
    boolean[] candidate = {true, false, true, true, false, false};
    McNemar result = Stats.mcnemar(baseline, candidate);
    assertEquals(2, result.baselineOnly());
    assertEquals(2, result.candidateOnly());
    assertThrows(
        IllegalArgumentException.class, () -> Stats.mcnemar(new boolean[2], new boolean[3]));
  }

  @Test
  void twoProportionProbabilityMatchesHandCalculation() {
    // 60/100 against 40/100: pooled 0.5, se = sqrt(0.25 * 0.02) = 0.070711, z = 2.828427, p =
    // 0.004678.
    assertEquals(0.004678, Stats.twoProportionP(60, 100, 40, 100), 1e-5);
    assertEquals(1.0, Stats.twoProportionP(50, 100, 50, 100), 1e-12);
    assertEquals(1.0, Stats.twoProportionP(0, 10, 0, 10), 0.0);
    assertEquals(1.0, Stats.twoProportionP(10, 10, 10, 10), 0.0);
    assertEquals(1.0, Stats.twoProportionP(0, 0, 3, 10), 0.0);
    assertThrows(IllegalArgumentException.class, () -> Stats.twoProportionP(11, 10, 1, 10));
    assertThrows(IllegalArgumentException.class, () -> Stats.twoProportionP(1, 10, -1, 10));
  }

  @Test
  void permutationTestIsExactForSmallSamples() {
    // Differences 1, 2, 3: the eight sign patterns give |sum| 6, 0, 2, 4, 4, 2, 0, 6.
    // Observed 6, so 2 of 8 patterns reach it: p = 0.25.
    PermutationTest three = Stats.pairedPermutation(new double[] {1, 2, 3}, 1_000, 1L);
    assertTrue(three.exact());
    assertEquals(0.25, three.probability(), 1e-12);
    assertEquals(8L, three.permutations());
    assertEquals(2.0, three.meanDifference(), 1e-12);
    // Five +1 differences: only all-plus and all-minus reach |5|: 2/32.
    PermutationTest five = Stats.pairedPermutation(new double[] {1, 1, 1, 1, 1}, 1_000, 1L);
    assertEquals(0.0625, five.probability(), 1e-12);
  }

  @Test
  void permutationTestLeavesZeroDifferencesOut() {
    PermutationTest withZeros =
        Stats.pairedPermutation(new double[] {0, 0, 1, 1, 1, 1, 1, 0}, 1_000, 1L);
    assertEquals(0.0625, withZeros.probability(), 1e-12);
    assertEquals(32L, withZeros.permutations());
    assertEquals(5.0 / 8.0, withZeros.meanDifference(), 1e-12);
    PermutationTest allZero = Stats.pairedPermutation(new double[] {0, 0, 0}, 1_000, 1L);
    assertEquals(1.0, allZero.probability(), 0.0);
    assertTrue(allZero.exact());
  }

  @Test
  void permutationTestUsesMonteCarloWithThePlusOneCorrection() {
    // Twenty +1 differences: the exact p is 2 / 2^20, but 999 draws never reach |20|, so the
    // estimate is (0 + 1) / (999 + 1) = 0.001 and never 0.
    double[] twenty = new double[20];
    java.util.Arrays.fill(twenty, 1.0);
    PermutationTest result = Stats.pairedPermutation(twenty, 999, 7L);
    assertFalse(result.exact());
    assertEquals(0.001, result.probability(), 1e-12);
    assertEquals(999L, result.permutations());
    // Ten +1 and ten -1: the observed sum is 0, every pattern reaches it, p = 1.
    double[] balanced = new double[20];
    for (int i = 0; i < 20; i++) {
      balanced[i] = i % 2 == 0 ? 1.0 : -1.0;
    }
    assertEquals(1.0, Stats.pairedPermutation(balanced, 500, 7L).probability(), 1e-12);
  }

  @Test
  void permutationTestIsRepeatableAndValidated() {
    double[] differences = new double[30];
    for (int i = 0; i < differences.length; i++) {
      differences[i] = (i % 3 == 0 ? -1.0 : 1.0) * (1 + i % 4);
    }
    assertEquals(
        Stats.pairedPermutation(differences, 400, 5L),
        Stats.pairedPermutation(differences, 400, 5L));
    assertThrows(
        IllegalArgumentException.class, () -> Stats.pairedPermutation(new double[0], 10, 1));
    assertThrows(
        IllegalArgumentException.class,
        () -> Stats.pairedPermutation(new double[] {Double.NaN}, 10, 1));
    assertThrows(
        IllegalArgumentException.class, () -> Stats.pairedPermutation(new double[] {1}, 0, 1));
  }

  @Test
  void differencesAndOutcomesFeedThePairedMethods() {
    double[] candidate = Stats.outcomes(new boolean[] {true, true, false});
    double[] baseline = Stats.outcomes(new boolean[] {true, false, false});
    assertEquals(
        List.of(0.0, 1.0, 0.0),
        java.util.Arrays.stream(Stats.differences(candidate, baseline)).boxed().toList());
    assertThrows(
        IllegalArgumentException.class, () -> Stats.differences(new double[2], new double[3]));
  }

  @Test
  void pairedBootstrapIntervalsTheMeanDifference() {
    // 60 cases improved by 1, 40 unchanged: mean 0.6, normal approximation 0.6 +- 1.96 *
    // sqrt(0.24 / 100) = 0.6 +- 0.096.
    double[] differences = new double[100];
    for (int i = 0; i < 60; i++) {
      differences[i] = 1.0;
    }
    Bootstrap result = Stats.pairedBootstrap(differences, 2_000, 0.95, 11L);
    assertEquals(0.504, result.interval().low(), 0.02);
    assertEquals(0.696, result.interval().high(), 0.02);
    assertEquals(2_000, result.valid());
    assertEquals(result, Stats.pairedBootstrap(differences, 2_000, 0.95, 11L));
    // Turns work the same way: constant differences give a point interval.
    Bootstrap turns = Stats.pairedBootstrap(new double[] {-2, -2, -2}, 100, 0.95, 1L);
    assertEquals(-2.0, turns.interval().low(), 1e-12);
    assertEquals(-2.0, turns.interval().high(), 1e-12);
    assertThrows(
        IllegalArgumentException.class, () -> Stats.pairedBootstrap(new double[0], 10, 0.95, 1));
    assertThrows(
        IllegalArgumentException.class,
        () -> Stats.pairedBootstrap(new double[] {1, Double.POSITIVE_INFINITY}, 10, 0.95, 1));
  }

  @Test
  void clusterBootstrapIsWiderThanTheRunLevelOne() {
    // 50 cases of 5 runs; a case passes all of its runs or none. Treating 250 runs as independent
    // gives 0.5 +- 1.96 * sqrt(0.25 / 250) = +-0.062; the truth is 0.5 +- 1.96 * 0.5 / sqrt(50) =
    // +-0.139.
    double[][] runs = new double[50][5];
    for (int i = 0; i < 25; i++) {
      java.util.Arrays.fill(runs[i], 1.0);
    }
    Bootstrap byCase = Stats.clusterBootstrap(runs, 2_000, 0.95, 3L);
    Bootstrap byRun = Stats.runLevelBootstrap(runs, 2_000, 0.95, 3L);
    double caseWidth = byCase.interval().high() - byCase.interval().low();
    double runWidth = byRun.interval().high() - byRun.interval().low();
    assertEquals(0.28, caseWidth, 0.03);
    assertEquals(0.124, runWidth, 0.02);
    assertTrue(caseWidth > 2 * runWidth);
  }

  @Test
  void clusterBootstrapHandlesRaggedCasesAndRejectsBadInput() {
    // One case: every resample is that case, so the interval is its mean, 2/3.
    Bootstrap single = Stats.clusterBootstrap(new double[][] {{1, 0, 1}}, 50, 0.9, 1L);
    assertEquals(2.0 / 3.0, single.interval().low(), 1e-12);
    assertEquals(2.0 / 3.0, single.interval().high(), 1e-12);
    // Cases with 1 and 3 runs pool by run count: [1] and [0, 0, 0] give 1/4 when both are drawn.
    Bootstrap ragged = Stats.clusterBootstrap(new double[][] {{1}, {0, 0, 0}}, 500, 0.95, 1L);
    assertEquals(0.0, ragged.interval().low(), 1e-12);
    assertEquals(1.0, ragged.interval().high(), 1e-12);
    assertThrows(
        IllegalArgumentException.class, () -> Stats.clusterBootstrap(new double[0][], 10, 0.9, 1));
    assertThrows(
        IllegalArgumentException.class,
        () -> Stats.clusterBootstrap(new double[][] {{1}, {}}, 10, 0.9, 1));
    assertThrows(
        IllegalArgumentException.class, () -> Stats.runLevelBootstrap(new double[0][], 10, 0.9, 1));
    assertThrows(
        IllegalArgumentException.class,
        () -> Stats.runLevelBootstrap(new double[][] {{1}, {}}, 10, 0.9, 1));
  }

  @Test
  void holmMatchesHandCalculation() {
    // Sorted: 0.005 (x4 = 0.02), 0.01 (x3 = 0.03), 0.03 (x2 = 0.06), 0.04 (x1 = 0.04, raised to
    // the running maximum 0.06). Input order is 0.01, 0.04, 0.03, 0.005.
    Holm result = Stats.holm(new double[] {0.01, 0.04, 0.03, 0.005}, 0.05);
    assertEquals(0.03, result.adjusted().get(0), 1e-12);
    assertEquals(0.06, result.adjusted().get(1), 1e-12);
    assertEquals(0.06, result.adjusted().get(2), 1e-12);
    assertEquals(0.02, result.adjusted().get(3), 1e-12);
    assertEquals(List.of(true, false, false, true), result.rejected());
  }

  @Test
  void holmCapsAtOneKeepsTiesAndAcceptsNoTests() {
    Holm capped = Stats.holm(new double[] {0.6, 0.7}, 0.05);
    assertEquals(List.of(1.0, 1.0), capped.adjusted());
    assertEquals(List.of(false, false), capped.rejected());
    Holm single = Stats.holm(new double[] {0.049}, 0.05);
    assertEquals(0.049, single.adjusted().get(0), 1e-12);
    assertEquals(List.of(true), single.rejected());
    assertTrue(Stats.holm(new double[0], 0.05).adjusted().isEmpty());
    Holm ties = Stats.holm(new double[] {0.02, 0.02}, 0.05);
    assertEquals(List.of(0.04, 0.04), ties.adjusted());
  }

  @Test
  void holmRejectsBadInput() {
    assertThrows(IllegalArgumentException.class, () -> Stats.holm(new double[] {Double.NaN}, 0.05));
    assertThrows(IllegalArgumentException.class, () -> Stats.holm(new double[] {1.2}, 0.05));
    assertThrows(IllegalArgumentException.class, () -> Stats.holm(new double[] {-0.1}, 0.05));
    assertThrows(IllegalArgumentException.class, () -> Stats.holm(new double[] {0.1}, 0.0));
    assertThrows(IllegalArgumentException.class, () -> Stats.holm(new double[] {0.1}, 1.0));
  }

  @Test
  void holmRemovesTheFalseWinnerAmongIdenticalVariants() {
    // Ten raw p-values with one under 0.05 (0.03): uncorrected it "wins", with Holm it does not.
    double[] p = {0.03, 0.2, 0.35, 0.4, 0.5, 0.55, 0.6, 0.7, 0.8, 0.9};
    assertTrue(p[0] < 0.05);
    assertEquals(0.30, Stats.holm(p, 0.05).adjusted().get(0), 1e-12);
    assertFalse(Stats.holm(p, 0.05).rejected().get(0));
  }

  @Test
  void krippendorffAlphaMatchesThePublishedExample() {
    // Krippendorff's reliability example (Wikipedia, "Krippendorff's alpha"): four coders,
    // twelve units, values 1 to 5, missing entries; nominal alpha = 0.743.
    int m = Stats.MISSING;
    int[][] labels = {
      {1, 2, 3, 3, 2, 1, 4, 1, 2, m, m, m},
      {1, 2, 3, 3, 2, 2, 4, 1, 2, 5, m, 3},
      {m, 3, 3, 3, 2, 3, 4, 2, 2, 5, 1, m},
      {1, 2, 3, 3, 2, 4, 4, 1, 2, 5, 1, m}
    };
    // Labels are 1..5; shift them to 0..4 for this API.
    for (int[] row : labels) {
      for (int i = 0; i < row.length; i++) {
        if (row[i] != m) {
          row[i]--;
        }
      }
    }
    assertEquals(0.743, Stats.krippendorffAlpha(labels, 5), 1e-3);
  }

  @Test
  void krippendorffAlphaIgnoresUnitsWithOneRatingAndHandlesMissingValues() {
    // Coder A: 0 1 0 1; coder B: 0 1 1 missing. Unit 4 has one rating and is ignored.
    // Coincidences: o00 = 2, o11 = 2, o01 = o10 = 1; n0 = n1 = 3, n = 6.
    // alpha = 1 - (6 - 1) * 2 / (3 * 3 * 2) = 1 - 10/18 = 0.4444.
    int m = Stats.MISSING;
    int[][] labels = {{0, 1, 0, 1}, {0, 1, 1, m}};
    assertEquals(4.0 / 9.0, Stats.krippendorffAlpha(labels, 2), 1e-12);
  }

  @Test
  void krippendorffAlphaHandlesPerfectDisagreementAndUndefinedCases() {
    assertEquals(1.0, Stats.krippendorffAlpha(new int[][] {{0, 1, 2}, {0, 1, 2}}, 3), 1e-12);
    // Two units, the coders always disagree: n = 4, alpha = 1 - 3 * 4 / 8 = -0.5.
    assertEquals(-0.5, Stats.krippendorffAlpha(new int[][] {{0, 1}, {1, 0}}, 2), 1e-12);
    // Everyone gives the same label: expected disagreement is 0, alpha is undefined.
    assertTrue(Double.isNaN(Stats.krippendorffAlpha(new int[][] {{1, 1}, {1, 1}}, 2)));
    // No unit has two ratings.
    int m = Stats.MISSING;
    assertTrue(Double.isNaN(Stats.krippendorffAlpha(new int[][] {{0, m}, {m, 1}}, 2)));
    assertTrue(Double.isNaN(Stats.krippendorffAlpha(new int[0][], 2)));
  }

  @Test
  void krippendorffAlphaRejectsBadInput() {
    assertThrows(
        IllegalArgumentException.class, () -> Stats.krippendorffAlpha(new int[][] {{0}}, 1));
    assertThrows(
        IllegalArgumentException.class,
        () -> Stats.krippendorffAlpha(new int[][] {{0, 1}, {0}}, 2));
    assertThrows(
        IllegalArgumentException.class,
        () -> Stats.krippendorffAlpha(new int[][] {{0, 2}, {0, 1}}, 2));
    assertThrows(
        IllegalArgumentException.class,
        () -> Stats.krippendorffAlpha(new int[][] {{0, -2}, {0, 1}}, 2));
  }

  @Test
  void sampleSizeForTwoProportionsMatchesRsPowerPropTest() {
    // R documentation: power.prop.test(p1 = .50, p2 = .75, power = .90) gives n = 76.7 per group.
    assertEquals(77L, Stats.sampleSizeTwoProportions(0.5, 0.75, 0.05, 0.90));
    // Same rates at power 0.80, by hand with z = 1.959964 and 0.841621: n = 57.67, rounded up.
    assertEquals(58L, Stats.sampleSizeTwoProportions(0.5, 0.75, 0.05, 0.80));
    // The order of the two rates does not matter.
    assertEquals(58L, Stats.sampleSizeTwoProportions(0.75, 0.5, 0.05, 0.80));
  }

  @Test
  void sampleSizeForTwoProportionsRejectsBadInput() {
    assertThrows(
        IllegalArgumentException.class, () -> Stats.sampleSizeTwoProportions(0.5, 0.5, 0.05, 0.8));
    assertThrows(
        IllegalArgumentException.class, () -> Stats.sampleSizeTwoProportions(-0.1, 0.5, 0.05, 0.8));
    assertThrows(
        IllegalArgumentException.class, () -> Stats.sampleSizeTwoProportions(0.4, 0.5, 0.0, 0.8));
    assertThrows(
        IllegalArgumentException.class, () -> Stats.sampleSizeTwoProportions(0.4, 0.5, 0.05, 1.0));
  }

  @Test
  void pairedSampleSizeMatchesHandCalculation() {
    // psi = 0.15 + 0.05 = 0.20, delta = 0.05 - 0.15 in size 0.05... here p01 - p10 = 0.05 with
    // p10 = 0.075, p01 = 0.125: (1.959964 * sqrt(0.2) + 0.841621 * sqrt(0.2 - 0.0025))^2 / 0.0025
    // = (0.876553 + 0.374021)^2 / 0.0025 = 625.55, rounded up to 626.
    assertEquals(626L, Stats.sampleSizePaired(0.075, 0.125, 0.05, 0.80));
    // psi = 0.06, delta = 0.03: (0.480 + 0.2046)^2 / 0.0009 = 520.9, rounded up to 521.
    assertEquals(521L, Stats.sampleSizePaired(0.015, 0.045, 0.05, 0.80));
    // Order of the two shares does not matter.
    assertEquals(521L, Stats.sampleSizePaired(0.045, 0.015, 0.05, 0.80));
  }

  @Test
  void pairedSampleSizeRejectsBadInput() {
    assertThrows(IllegalArgumentException.class, () -> Stats.sampleSizePaired(0.1, 0.1, 0.05, 0.8));
    assertThrows(IllegalArgumentException.class, () -> Stats.sampleSizePaired(0.6, 0.5, 0.05, 0.8));
    assertThrows(
        IllegalArgumentException.class, () -> Stats.sampleSizePaired(-0.1, 0.5, 0.05, 0.8));
    assertThrows(IllegalArgumentException.class, () -> Stats.sampleSizePaired(0.1, 0.2, 1.0, 0.8));
  }
}
