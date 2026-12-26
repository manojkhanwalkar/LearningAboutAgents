package com.learning.agents.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.learning.agents.eval.Stats.Bootstrap;
import com.learning.agents.eval.Stats.Interval;
import org.junit.jupiter.api.Test;

class StatsTest {

  @Test
  void wilsonMatchesPublishedValues() {
    // 8 of 10 at 95%: [0.490, 0.943] (the standard worked example for the Wilson interval).
    Interval eightOfTen = Stats.wilson(8, 10);
    assertEquals(0.490, eightOfTen.low(), 1e-3);
    assertEquals(0.943, eightOfTen.high(), 1e-3);
    assertEquals("[0.490, 0.943]", eightOfTen.format());
    // 0 of 5: lower end 0, upper end z^2 / (n + z^2) = 3.8416 / 8.8416 = 0.4345.
    Interval none = Stats.wilson(0, 5);
    assertEquals(0.0, none.low(), 1e-12);
    assertEquals(0.4345, none.high(), 1e-3);
    Interval all = Stats.wilson(5, 5);
    assertEquals(0.5655, all.low(), 1e-3);
    assertEquals(1.0, all.high(), 1e-12);
  }

  @Test
  void wilsonWithNoDataIsTheWholeRangeAndRejectsImpossibleCounts() {
    Interval empty = Stats.wilson(0, 0);
    assertEquals(0.0, empty.low());
    assertEquals(1.0, empty.high());
    assertThrows(IllegalArgumentException.class, () -> Stats.wilson(6, 5));
    assertThrows(IllegalArgumentException.class, () -> Stats.wilson(-1, 5));
    assertThrows(IllegalArgumentException.class, () -> Stats.wilson(0, -1));
  }

  @Test
  void intervalsOverlapOnSharedPointsOnly() {
    assertTrue(new Interval(0.2, 0.5).overlaps(new Interval(0.5, 0.9)));
    assertTrue(new Interval(0.5, 0.9).overlaps(new Interval(0.2, 0.5)));
    assertFalse(new Interval(0.2, 0.49).overlaps(new Interval(0.5, 0.9)));
    assertFalse(new Interval(0.5, 0.9).overlaps(new Interval(0.2, 0.49)));
    assertFalse(new Interval(Double.NaN, Double.NaN).overlaps(new Interval(0.0, 1.0)));
  }

  /** Builds label arrays from a 2 x 2 table of counts: both 0, 0 then 1, 1 then 0, both 1. */
  private static int[][] pairs(int both0, int a0b1, int a1b0, int both1) {
    int n = both0 + a0b1 + a1b0 + both1;
    var a = new int[n];
    var b = new int[n];
    int i = 0;
    for (int j = 0; j < both0; j++, i++) {
      a[i] = 0;
      b[i] = 0;
    }
    for (int j = 0; j < a0b1; j++, i++) {
      a[i] = 0;
      b[i] = 1;
    }
    for (int j = 0; j < a1b0; j++, i++) {
      a[i] = 1;
      b[i] = 0;
    }
    for (int j = 0; j < both1; j++, i++) {
      a[i] = 1;
      b[i] = 1;
    }
    return new int[][] {a, b};
  }

  @Test
  void kappaMatchesTheWikipediaExample() {
    // Wikipedia, "Cohen's kappa": 50 items, 20 both yes, 5 (A yes, B no), 10 (A no, B yes), 15
    // both no. po = 35/50 = 0.70, pe = 0.5 * 0.6 + 0.5 * 0.4 = 0.50, kappa = 0.20 / 0.50 = 0.40.
    int[][] ab = pairs(15, 10, 5, 20);
    assertEquals(0.40, Stats.cohensKappa(ab[0], ab[1], 2), 1e-9);
    assertEquals(0.40, Stats.cohensKappa(ab[1], ab[0], 2), 1e-9);
  }

  @Test
  void kappaForThreeClassesMatchesHandCalculation() {
    // Rows = rater A, columns = rater B: [[2,1,0],[0,2,1],[1,0,3]], n = 10, po = 7/10, row totals
    // 3,3,4, column totals 3,3,4, pe = (9 + 9 + 16) / 100 = 0.34, kappa = 0.36 / 0.66 = 0.5454.
    int[] a = {0, 0, 0, 1, 1, 1, 2, 2, 2, 2};
    int[] b = {0, 0, 1, 1, 1, 2, 0, 2, 2, 2};
    assertEquals(0.36 / 0.66, Stats.cohensKappa(a, b, 3), 1e-9);
  }

  @Test
  void kappaOfPerfectAgreementIsOneAndOfChanceLevelIsZero() {
    int[] same = {0, 1, 2, 2, 1, 0};
    assertEquals(1.0, Stats.cohensKappa(same, same.clone(), 3), 1e-12);
    // Both 50% yes, independent: po = 0.5, pe = 0.5, kappa = 0.
    int[][] chance = pairs(5, 5, 5, 5);
    assertEquals(0.0, Stats.cohensKappa(chance[0], chance[1], 2), 1e-12);
  }

  @Test
  void kappaIsNanWhenUndefinedAndNeverCoercedToNumber() {
    // Both raters give every item label 1: pe = 1, so (po - pe) / (1 - pe) is 0 / 0.
    assertTrue(Double.isNaN(Stats.cohensKappa(new int[] {1, 1, 1}, new int[] {1, 1, 1}, 3)));
    assertTrue(Double.isNaN(Stats.cohensKappa(new int[0], new int[0], 3)));
    assertEquals("n/a", Stats.number(Stats.cohensKappa(new int[0], new int[0], 3)));
  }

  @Test
  void kappaRejectsBadInput() {
    assertThrows(
        IllegalArgumentException.class,
        () -> Stats.cohensKappa(new int[] {0}, new int[] {0, 1}, 3));
    assertThrows(
        IllegalArgumentException.class, () -> Stats.cohensKappa(new int[] {3}, new int[] {0}, 3));
    assertThrows(
        IllegalArgumentException.class, () -> Stats.cohensKappa(new int[] {0}, new int[] {-1}, 3));
    assertThrows(
        IllegalArgumentException.class, () -> Stats.cohensKappa(new int[] {0}, new int[] {0}, 1));
  }

  @Test
  void confusionMatrixCountsRowsAsHumanAndColumnsAsJudge() {
    // Human 0,0,0,1,1,1,2,2,2,2 against judge 0,0,1,1,1,2,0,2,2,2.
    int[] human = {0, 0, 0, 1, 1, 1, 2, 2, 2, 2};
    int[] judge = {0, 0, 1, 1, 1, 2, 0, 2, 2, 2};
    ConfusionMatrix m = Stats.confusion(human, judge, 3);
    assertEquals(3, m.classes());
    assertEquals(2, m.count(0, 0));
    assertEquals(1, m.count(0, 1));
    assertEquals(0, m.count(0, 2));
    assertEquals(1, m.count(1, 2));
    assertEquals(1, m.count(2, 0));
    assertEquals(10, m.total());
    assertEquals(7, m.correct());
    assertEquals(0.7, m.accuracy(), 1e-12);
    assertEquals(3, m.rowTotal(1));
    assertEquals(4, m.columnTotal(2));
    // Label 0: judge gave it 3 times, 2 right; human gave it 3 times, judge found 2.
    assertEquals(2.0 / 3, m.precision(0), 1e-12);
    assertEquals(2.0 / 3, m.recall(0), 1e-12);
    // Label 2: judge gave it 4 times, 3 right; human gave it 4 times, judge found 3.
    assertEquals(0.75, m.precision(2), 1e-12);
    assertEquals(0.75, m.recall(2), 1e-12);
  }

  @Test
  void precisionAndRecallAreNanWhenTheDenominatorIsZero() {
    // The judge never says 1: precision of 1 has no predictions. The human never says 1 in the
    // second matrix: recall of 1 has no true items.
    ConfusionMatrix noPredictions = Stats.confusion(new int[] {0, 1}, new int[] {0, 0}, 2);
    assertTrue(Double.isNaN(noPredictions.precision(1)));
    assertEquals(0.0, noPredictions.recall(1), 1e-12);
    ConfusionMatrix noTrue = Stats.confusion(new int[] {0, 0}, new int[] {0, 1}, 2);
    assertTrue(Double.isNaN(noTrue.recall(1)));
    assertEquals(0.0, noTrue.precision(1), 1e-12);
    ConfusionMatrix empty = Stats.confusion(new int[0], new int[0], 3);
    assertTrue(Double.isNaN(empty.accuracy()));
    assertEquals(0, empty.total());
  }

  @Test
  void confusionMatrixIsImmutableAndValidated() {
    int[][] source = {{1, 0}, {0, 1}};
    var m = new ConfusionMatrix(source);
    source[0][0] = 99;
    assertEquals(1, m.count(0, 0));
    assertThrows(IllegalArgumentException.class, () -> new ConfusionMatrix(new int[][] {{1}}));
    assertThrows(
        IllegalArgumentException.class, () -> new ConfusionMatrix(new int[][] {{1, 0}, {0}}));
    assertThrows(
        IllegalArgumentException.class, () -> new ConfusionMatrix(new int[][] {{1, -1}, {0, 1}}));
  }

  @Test
  void bootstrapOfConstantIsThatConstant() {
    Bootstrap b = Stats.bootstrap(7, 200, 0.95, 1L, drawn -> 5.0);
    assertEquals(5.0, b.interval().low());
    assertEquals(5.0, b.interval().high());
    assertEquals(200, b.resamples());
    assertEquals(200, b.valid());
  }

  @Test
  void bootstrapOfTheFirstDrawnIndexSpansTheWholeRange() {
    // With 4 units the first drawn index is uniform on 0..3; with 2,000 resamples the 2.5% and
    // 97.5% percentiles are the extremes 0 and 3 (each value has 25% of the mass).
    Bootstrap b = Stats.bootstrap(4, 2_000, 0.95, 7L, drawn -> drawn[0]);
    assertEquals(0.0, b.interval().low());
    assertEquals(3.0, b.interval().high());
  }

  @Test
  void bootstrapOfMeanIsCloseToNormalApproximation() {
    // Data 0..9: mean 4.5, sd 2.872 (n-1: 3.028), standard error of the mean about 0.91 (0.96),
    // so the 95% interval is near 4.5 +- 1.8 = [2.7, 6.3].
    Bootstrap b =
        Stats.bootstrap(
            10,
            4_000,
            0.95,
            11L,
            drawn -> {
              double sum = 0;
              for (int index : drawn) {
                sum += index;
              }
              return sum / drawn.length;
            });
    assertEquals(2.7, b.interval().low(), 0.35);
    assertEquals(6.3, b.interval().high(), 0.35);
    Bootstrap narrow =
        Stats.bootstrap(
            10,
            4_000,
            0.5,
            11L,
            drawn -> {
              double sum = 0;
              for (int index : drawn) {
                sum += index;
              }
              return sum / drawn.length;
            });
    assertTrue(
        narrow.interval().high() - narrow.interval().low()
            < b.interval().high() - b.interval().low());
  }

  @Test
  void bootstrapUsesTheRequestedPercentiles() {
    // The first drawn index is uniform on 0..99, so the 2.5% quantile is 2 or 3 and the 97.5%
    // quantile is 97; a 90% interval would put them at about 5 and 94.
    Bootstrap b = Stats.bootstrap(100, 20_000, 0.95, 5L, drawn -> drawn[0]);
    assertEquals(2.5, b.interval().low(), 1.0);
    assertEquals(97.0, b.interval().high(), 1.0);
    Bootstrap ninety = Stats.bootstrap(100, 20_000, 0.90, 5L, drawn -> drawn[0]);
    assertEquals(5.0, ninety.interval().low(), 1.0);
    assertEquals(94.0, ninety.interval().high(), 1.0);
  }

  @Test
  void bootstrapIsRepeatableWithTheSameSeed() {
    var statistic = (java.util.function.ToDoubleFunction<int[]>) drawn -> drawn[0] + drawn[1] * 0.5;
    Bootstrap first = Stats.bootstrap(9, 500, 0.9, 42L, statistic);
    Bootstrap second = Stats.bootstrap(9, 500, 0.9, 42L, statistic);
    assertEquals(first, second);
    Bootstrap other = Stats.bootstrap(9, 500, 0.9, 43L, drawn -> drawn[0] * 1.0 + 0.001 * drawn[1]);
    assertNotEquals(first.interval(), other.interval());
  }

  @Test
  void bootstrapLeavesNanResamplesOutAndCountsThem() {
    Bootstrap half = Stats.bootstrap(2, 400, 0.95, 3L, drawn -> drawn[0] == 0 ? Double.NaN : 1.0);
    assertTrue(half.valid() < 400 && half.valid() > 100);
    assertEquals(1.0, half.interval().low());
    assertEquals(1.0, half.interval().high());
    Bootstrap none = Stats.bootstrap(2, 10, 0.95, 3L, drawn -> Double.NaN);
    assertEquals(0, none.valid());
    assertTrue(Double.isNaN(none.interval().low()));
    assertEquals("[n/a, n/a]", none.interval().format());
  }

  @Test
  void bootstrapRejectsBadParameters() {
    assertThrows(IllegalArgumentException.class, () -> Stats.bootstrap(0, 10, 0.95, 1L, d -> 1.0));
    assertThrows(IllegalArgumentException.class, () -> Stats.bootstrap(3, 0, 0.95, 1L, d -> 1.0));
    assertThrows(
        IllegalArgumentException.class,
        () -> Stats.bootstrap(3, Stats.MAX_RESAMPLES + 1, 0.95, 1L, d -> 1.0));
    assertThrows(IllegalArgumentException.class, () -> Stats.bootstrap(3, 10, 0.0, 1L, d -> 1.0));
    assertThrows(IllegalArgumentException.class, () -> Stats.bootstrap(3, 10, 1.0, 1L, d -> 1.0));
    assertThrows(
        IllegalArgumentException.class, () -> Stats.bootstrap(3, 10, Double.NaN, 1L, d -> 1.0));
  }

  @Test
  void ratesAndNumbersStateTheirSampleSizeAndNeverPrintNan() {
    assertEquals("0.83 (50/60)", Stats.rate(50, 60));
    assertEquals("n/a (0/0)", Stats.rate(0, 0));
    assertEquals("0.00 (0/5)", Stats.rate(0, 5));
    assertEquals("n/a", Stats.number(Double.NaN));
    assertEquals("0.50", Stats.number(0.5));
    assertEquals("0.5000", Stats.number(0.5, 4));
  }
}
