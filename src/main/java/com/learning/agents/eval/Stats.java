package com.learning.agents.eval;

import java.util.Arrays;
import java.util.Locale;
import java.util.SplittableRandom;
import java.util.function.ToDoubleFunction;

/**
 * The statistics of the evaluation chapters (119 onwards): the Wilson interval, a seeded percentile
 * bootstrap, Cohen's kappa, and the confusion matrix with its per-class measures. Plain Java, no
 * dependencies; every method is tested against a value computed by hand or published.
 *
 * <p>Degenerate samples are handled explicitly and never turn into a silent number: a rate with a
 * zero denominator and a kappa whose expected agreement is 1 are {@link Double#NaN}, which {@link
 * #number(double)} prints as {@code n/a}.
 */
public final class Stats {

  /** The z value of a two-sided 95% interval. */
  public static final double Z_95 = 1.96;

  /** The most bootstrap resamples one call may ask for, so a typo cannot run for hours. */
  public static final int MAX_RESAMPLES = 100_000;

  private static final double EDGE = 1e-9;

  private Stats() {}

  /**
   * A confidence interval.
   *
   * @param low the lower end
   * @param high the upper end, not below low (both NaN when there is no data)
   */
  public record Interval(double low, double high) {

    /** Returns whether the two intervals share at least one point; false when either is NaN. */
    public boolean overlaps(Interval other) {
      return low <= other.high && other.low <= high;
    }

    /** Returns the interval as {@code [0.490, 0.943]}, or {@code [n/a, n/a]} without data. */
    public String format() {
      return "[" + number(low, 3) + ", " + number(high, 3) + "]";
    }
  }

  /**
   * The outcome of a bootstrap.
   *
   * @param interval the percentile interval over the valid resamples
   * @param resamples how many resamples were drawn
   * @param valid how many of them gave a number (a statistic such as kappa can be NaN on a resample
   *     that holds one class only; those resamples are left out and counted here)
   */
  public record Bootstrap(Interval interval, int resamples, int valid) {}

  /**
   * The Wilson score interval (95%) for {@code successes} out of {@code n}. Unlike the plain "p
   * plus or minus" interval it stays inside 0 to 1 and is not zero-width at 0/n or n/n. With {@code
   * n == 0} there is no data and the interval is the whole range, [0, 1], not NaN.
   *
   * @throws IllegalArgumentException if {@code successes} is not between 0 and {@code n}
   */
  public static Interval wilson(int successes, int n) {
    if (n < 0 || successes < 0 || successes > n) {
      throw new IllegalArgumentException("need 0 <= successes <= n");
    }
    if (n == 0) {
      return new Interval(0.0, 1.0);
    }
    double p = (double) successes / n;
    double z2 = Z_95 * Z_95;
    double denominator = 1 + z2 / n;
    double centre = (p + z2 / (2.0 * n)) / denominator;
    double half = Z_95 * Math.sqrt(p * (1 - p) / n + z2 / (4.0 * n * n)) / denominator;
    return new Interval(Math.max(0.0, centre - half), Math.min(1.0, centre + half));
  }

  /**
   * A seeded percentile bootstrap. It draws {@code resamples} samples of {@code n} indices with
   * replacement, applies {@code statistic} to each, drops the NaN results and returns the interval
   * between the {@code (1 - confidence) / 2} and {@code 1 - (1 - confidence) / 2} percentiles of
   * the rest: with {@code m} valid values sorted, the value at 0-based position {@code
   * floor(alpha/2 * m)} and the one at {@code ceil((1 - alpha/2) * m) - 1}. Resampling indices lets
   * the caller choose the unit: resample cases, not outputs, when one case has several outputs. The
   * same seed gives the same result.
   *
   * @param n the number of units to resample from, at least 1
   * @param resamples how many resamples to draw, from 1 to {@link #MAX_RESAMPLES}
   * @param confidence the interval's level, strictly between 0 and 1
   * @param seed the seed of the random source
   * @param statistic computes the statistic from the {@code n} drawn indices (it may keep the array
   *     for the duration of the call only)
   * @throws IllegalArgumentException for empty input or an out-of-range parameter
   */
  public static Bootstrap bootstrap(
      int n, int resamples, double confidence, long seed, ToDoubleFunction<int[]> statistic) {
    if (n < 1) {
      throw new IllegalArgumentException("bootstrap needs at least one unit, got " + n);
    }
    if (resamples < 1 || resamples > MAX_RESAMPLES) {
      throw new IllegalArgumentException("resamples must be 1 to " + MAX_RESAMPLES);
    }
    if (!(confidence > 0.0 && confidence < 1.0)) {
      throw new IllegalArgumentException("confidence must be between 0 and 1 exclusive");
    }
    var random = new SplittableRandom(seed);
    double[] values = new double[resamples];
    int valid = 0;
    int[] drawn = new int[n];
    for (int b = 0; b < resamples; b++) {
      for (int i = 0; i < n; i++) {
        drawn[i] = random.nextInt(n);
      }
      double value = statistic.applyAsDouble(drawn);
      if (!Double.isNaN(value)) {
        values[valid++] = value;
      }
    }
    if (valid == 0) {
      return new Bootstrap(new Interval(Double.NaN, Double.NaN), resamples, 0);
    }
    Arrays.sort(values, 0, valid);
    double tail = (1.0 - confidence) / 2.0;
    int lowIndex = (int) Math.floor(tail * valid + EDGE);
    int highIndex = Math.max(lowIndex, (int) Math.ceil((1.0 - tail) * valid - EDGE) - 1);
    return new Bootstrap(
        new Interval(values[lowIndex], values[Math.min(valid - 1, highIndex)]), resamples, valid);
  }

  /**
   * Cohen's kappa (unweighted) for two raters who labelled the same items with labels 0 to {@code k
   * - 1}: {@code (po - pe) / (1 - pe)}, where {@code po} is the share of items they label alike and
   * {@code pe} the agreement expected by chance from each rater's own label shares.
   *
   * @return kappa, or NaN when there are no items, or when {@code pe} is 1 (both raters use one and
   *     the same label for every item, so the chance correction is undefined)
   * @throws IllegalArgumentException for unequal lengths, {@code k < 2}, or a label outside range
   */
  public static double cohensKappa(int[] a, int[] b, int k) {
    return cohensKappa(confusion(a, b, k));
  }

  /**
   * Cohen's kappa from a confusion matrix of two raters; see {@link #cohensKappa(int[], int[],
   * int)}.
   */
  public static double cohensKappa(ConfusionMatrix matrix) {
    int n = matrix.total();
    if (n == 0) {
      return Double.NaN;
    }
    double expected = 0.0;
    for (int c = 0; c < matrix.classes(); c++) {
      expected += ((double) matrix.rowTotal(c) / n) * ((double) matrix.columnTotal(c) / n);
    }
    if (expected >= 1.0 - EDGE) {
      return Double.NaN;
    }
    double observed = (double) matrix.correct() / n;
    return (observed - expected) / (1.0 - expected);
  }

  /**
   * Counts how often each (row label, column label) pair occurs. By convention in this package the
   * rows are the human (the truth) and the columns the judge.
   *
   * @throws IllegalArgumentException for unequal lengths, {@code k < 2}, or a label outside range
   */
  public static ConfusionMatrix confusion(int[] rows, int[] columns, int k) {
    if (rows.length != columns.length) {
      throw new IllegalArgumentException("the two label arrays differ in length");
    }
    if (k < 2) {
      throw new IllegalArgumentException("k must be at least 2");
    }
    var matrix = new int[k][k];
    for (int i = 0; i < rows.length; i++) {
      if (rows[i] < 0 || rows[i] >= k || columns[i] < 0 || columns[i] >= k) {
        throw new IllegalArgumentException("label out of range 0.." + (k - 1) + " at item " + i);
      }
      matrix[rows[i]][columns[i]]++;
    }
    return new ConfusionMatrix(matrix);
  }

  /** Formats {@code 0.83 (50/60)}: a rate and its sample size; {@code n/a (0/0)} for n = 0. */
  public static String rate(int successes, int n) {
    return number(n == 0 ? Double.NaN : (double) successes / n, 2)
        + " ("
        + successes
        + "/"
        + n
        + ")";
  }

  /** Formats a number with two decimals, or {@code n/a} for NaN. */
  public static String number(double value) {
    return number(value, 2);
  }

  /** Formats a number with {@code digits} decimals, or {@code n/a} for NaN. */
  public static String number(double value, int digits) {
    return Double.isNaN(value) ? "n/a" : String.format(Locale.ROOT, "%." + digits + "f", value);
  }
}
