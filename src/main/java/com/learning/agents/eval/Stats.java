package com.learning.agents.eval;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.SplittableRandom;
import java.util.function.ToDoubleFunction;

/**
 * The statistics of the evaluation chapters (119 onwards): the Wilson interval, a seeded percentile
 * bootstrap, Cohen's kappa, and the confusion matrix with its per-class measures; and, for chapter
 * 126, paired tests (permutation, McNemar), paired and case-level bootstraps, Holm-Bonferroni,
 * Krippendorff's alpha, the normal distribution and sample-size formulas. Plain Java, no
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

  // ---------------------------------------------------------------- chapter 126: statistics

  /** The most non-zero differences for which the permutation test enumerates every sign flip. */
  public static final int MAX_EXACT_UNITS = 16;

  /** The label that marks a missing rating in {@link #krippendorffAlpha(int[][], int)}. */
  public static final int MISSING = -1;

  private static final double NORMAL_RANGE = 8.0;
  private static final double PROBABILITY_MIN = 1e-15;
  private static final double SQRT_TWO_PI = Math.sqrt(2.0 * Math.PI);

  /**
   * The result of a paired permutation test.
   *
   * @param meanDifference the observed mean of the per-case differences
   * @param probability the two-sided p-value
   * @param exact true when every sign flip was enumerated (the p-value is then exact); false for a
   *     Monte Carlo estimate with the +1 correction
   * @param permutations how many sign patterns were counted: {@code 2^m} when exact ({@code m} the
   *     number of non-zero differences), otherwise the number of random draws {@code B}
   */
  public record PermutationTest(
      double meanDifference, double probability, boolean exact, long permutations) {}

  /**
   * McNemar's test on the discordant pairs of two versions run on the same cases.
   *
   * @param baselineOnly cases the baseline passed and the candidate failed
   * @param candidateOnly cases the candidate passed and the baseline failed
   * @param exactP the exact two-sided binomial p-value; 1 when there are no discordant pairs
   * @param chiSquare the chi-square statistic with continuity correction, {@code (max(0, |b - c| -
   *     1))^2 / (b + c)}; 0 when there are no discordant pairs
   * @param chiSquareP its p-value with one degree of freedom
   */
  public record McNemar(
      int baselineOnly, int candidateOnly, double exactP, double chiSquare, double chiSquareP) {}

  /**
   * The outcome of the Holm-Bonferroni step-down correction, both lists in the input order.
   *
   * @param adjusted the adjusted p-values: never below the raw one, at most 1, and non-decreasing
   *     along the sorted raw p-values
   * @param rejected whether each hypothesis is rejected at the chosen level
   */
  public record Holm(List<Double> adjusted, List<Boolean> rejected) {

    /** Copies both lists so the record stays immutable. */
    public Holm {
      adjusted = List.copyOf(adjusted);
      rejected = List.copyOf(rejected);
    }
  }

  /**
   * The standard normal CDF by Marsaglia's Taylor series, {@code 1/2 + phi(x) (x + x^3/3 + x^5/(3
   * 5) + ...)}, summed until a term no longer changes the sum. The absolute error is below 1e-14
   * for {@code |x| < 8}; beyond that it returns 0 or 1 (the true tail is under 1e-15).
   */
  public static double normalCdf(double x) {
    if (Double.isNaN(x)) {
      return Double.NaN;
    }
    if (x > NORMAL_RANGE) {
      return 1.0;
    }
    if (x < -NORMAL_RANGE) {
      return 0.0;
    }
    double sum = x;
    double term = x;
    for (int i = 3; i < 1_000; i += 2) {
      term *= x * x / i;
      double next = sum + term;
      if (next == sum) {
        break;
      }
      sum = next;
    }
    double density = Math.exp(-0.5 * x * x) / SQRT_TWO_PI;
    return Math.min(1.0, Math.max(0.0, 0.5 + sum * density));
  }

  /**
   * The inverse of {@link #normalCdf(double)} by bisection on [-8, 8] (200 halvings, so the result
   * is as accurate as the CDF, about 1e-14 in the middle range). Known values: 0.975 gives
   * 1.959964, 0.80 gives 0.841621.
   *
   * @throws IllegalArgumentException unless {@code 1e-15 <= p <= 1 - 1e-15}
   */
  public static double normalQuantile(double p) {
    if (!(p >= PROBABILITY_MIN && p <= 1.0 - PROBABILITY_MIN)) {
      throw new IllegalArgumentException("p must be between 1e-15 and 1 - 1e-15, got " + p);
    }
    double low = -NORMAL_RANGE;
    double high = NORMAL_RANGE;
    for (int i = 0; i < 200; i++) {
      double middle = 0.5 * (low + high);
      if (normalCdf(middle) < p) {
        low = middle;
      } else {
        high = middle;
      }
    }
    return 0.5 * (low + high);
  }

  /**
   * Per-case differences {@code candidate[i] - baseline[i]} for two versions run on the same cases,
   * the input of {@link #pairedPermutation} and {@link #pairedBootstrap}. Pass 0/1 outcomes for
   * pass-rate differences, or turns or any other per-case number.
   *
   * @throws IllegalArgumentException for unequal lengths
   */
  public static double[] differences(double[] candidate, double[] baseline) {
    if (candidate.length != baseline.length) {
      throw new IllegalArgumentException("the two runs cover a different number of cases");
    }
    double[] result = new double[candidate.length];
    for (int i = 0; i < result.length; i++) {
      result[i] = candidate[i] - baseline[i];
    }
    return result;
  }

  /** The 0/1 outcomes of {@code passed}, for {@link #differences(double[], double[])}. */
  public static double[] outcomes(boolean[] passed) {
    double[] result = new double[passed.length];
    for (int i = 0; i < result.length; i++) {
      result[i] = passed[i] ? 1.0 : 0.0;
    }
    return result;
  }

  /**
   * A seeded bootstrap interval for the mean of per-pair differences: resamples the pairs (cases)
   * with replacement and takes the mean of each resample. Use it for a difference in pass rate (0/1
   * differences), in turns, or any per-pair number; see {@link #bootstrap} for the percentile rule
   * and the parameter checks.
   *
   * @param differences one difference per case, at least one
   * @throws IllegalArgumentException for no pairs, a NaN difference or a bad parameter
   */
  public static Bootstrap pairedBootstrap(
      double[] differences, int resamples, double confidence, long seed) {
    requireFinite(differences);
    return bootstrap(
        differences.length,
        resamples,
        confidence,
        seed,
        drawn -> {
          double sum = 0.0;
          for (int index : drawn) {
            sum += differences[index];
          }
          return sum / drawn.length;
        });
  }

  /**
   * A paired permutation (sign-flip) test of "the mean difference is zero": under that hypothesis
   * each case's difference is as likely to have the opposite sign, so the p-value is the share of
   * sign patterns whose absolute sum is at least the observed one. Zero differences never change a
   * sum and are left out of the enumeration. With at most {@link #MAX_EXACT_UNITS} non-zero
   * differences every pattern is counted (exact p-value, {@code count / 2^m}); otherwise {@code
   * resamples} random patterns are drawn with the seed and p is {@code (count + 1) / (resamples +
   * 1)}, never zero.
   *
   * @throws IllegalArgumentException for no differences, a NaN, or {@code resamples < 1}
   */
  public static PermutationTest pairedPermutation(double[] differences, int resamples, long seed) {
    requireFinite(differences);
    if (differences.length == 0) {
      throw new IllegalArgumentException("a permutation test needs at least one pair");
    }
    if (resamples < 1 || resamples > MAX_RESAMPLES) {
      throw new IllegalArgumentException("resamples must be 1 to " + MAX_RESAMPLES);
    }
    double total = 0.0;
    double[] nonZero = new double[differences.length];
    int m = 0;
    double scale = 0.0;
    for (double d : differences) {
      total += d;
      if (d != 0.0) {
        nonZero[m++] = d;
        scale += Math.abs(d);
      }
    }
    double mean = total / differences.length;
    if (m == 0) {
      return new PermutationTest(mean, 1.0, true, 1L);
    }
    double observed = Math.abs(total) - 1e-9 * Math.max(1.0, scale);
    if (m <= MAX_EXACT_UNITS) {
      long patterns = 1L << m;
      long atLeast = 0;
      for (long mask = 0; mask < patterns; mask++) {
        double sum = 0.0;
        for (int i = 0; i < m; i++) {
          sum += ((mask >> i) & 1L) == 0 ? nonZero[i] : -nonZero[i];
        }
        if (Math.abs(sum) >= observed) {
          atLeast++;
        }
      }
      return new PermutationTest(mean, (double) atLeast / patterns, true, patterns);
    }
    var random = new SplittableRandom(seed);
    long atLeast = 0;
    for (int b = 0; b < resamples; b++) {
      double sum = 0.0;
      for (int i = 0; i < m; i++) {
        sum += random.nextBoolean() ? nonZero[i] : -nonZero[i];
      }
      if (Math.abs(sum) >= observed) {
        atLeast++;
      }
    }
    return new PermutationTest(mean, (atLeast + 1.0) / (resamples + 1.0), false, resamples);
  }

  /**
   * McNemar's test from the two discordant counts. The exact p-value is {@code min(1, 2 P(X <=
   * min(b, c)))} for {@code X ~ Binomial(b + c, 1/2)}, summed in log space so large counts do not
   * underflow; the chi-square form uses the continuity correction. {@code b + c = 0} gives p = 1.
   *
   * @throws IllegalArgumentException for a negative count
   */
  public static McNemar mcnemar(int baselineOnly, int candidateOnly) {
    if (baselineOnly < 0 || candidateOnly < 0) {
      throw new IllegalArgumentException("counts cannot be negative");
    }
    long n = (long) baselineOnly + candidateOnly;
    if (n == 0) {
      return new McNemar(0, 0, 1.0, 0.0, 1.0);
    }
    int smaller = Math.min(baselineOnly, candidateOnly);
    double logTerm = -n * Math.log(2.0);
    double tail = 0.0;
    for (int k = 0; k <= smaller; k++) {
      tail += Math.exp(logTerm);
      logTerm += Math.log((double) (n - k) / (k + 1));
    }
    double exact = Math.min(1.0, 2.0 * tail);
    double gap = Math.max(0.0, Math.abs((double) baselineOnly - candidateOnly) - 1.0);
    double chi = gap * gap / n;
    double chiP = Math.min(1.0, 2.0 * normalCdf(-Math.sqrt(chi)));
    return new McNemar(baselineOnly, candidateOnly, exact, chi, chiP);
  }

  /**
   * McNemar's test on two pass/fail runs over the same cases.
   *
   * @throws IllegalArgumentException for unequal lengths
   */
  public static McNemar mcnemar(boolean[] baseline, boolean[] candidate) {
    if (baseline.length != candidate.length) {
      throw new IllegalArgumentException("the two runs cover a different number of cases");
    }
    int baselineOnly = 0;
    int candidateOnly = 0;
    for (int i = 0; i < baseline.length; i++) {
      if (baseline[i] && !candidate[i]) {
        baselineOnly++;
      } else if (candidate[i] && !baseline[i]) {
        candidateOnly++;
      }
    }
    return mcnemar(baselineOnly, candidateOnly);
  }

  /**
   * The unpaired two-sided z-test for two pass rates (pooled standard error), the test that ignores
   * that both versions ran on the same cases. Returns 1 when either sample is empty or the pooled
   * rate is 0 or 1 (no variation to test).
   *
   * @throws IllegalArgumentException for impossible counts
   */
  public static double twoProportionP(int successes1, int n1, int successes2, int n2) {
    if (n1 < 0
        || n2 < 0
        || successes1 < 0
        || successes1 > n1
        || successes2 < 0
        || successes2 > n2) {
      throw new IllegalArgumentException("need 0 <= successes <= n for both groups");
    }
    if (n1 == 0 || n2 == 0) {
      return 1.0;
    }
    double pooled = (double) (successes1 + successes2) / (n1 + n2);
    double se = Math.sqrt(pooled * (1 - pooled) * (1.0 / n1 + 1.0 / n2));
    if (se == 0.0) {
      return 1.0;
    }
    double z = ((double) successes1 / n1 - (double) successes2 / n2) / se;
    return Math.min(1.0, 2.0 * normalCdf(-Math.abs(z)));
  }

  /**
   * A case-level (cluster) bootstrap of the overall mean when each case has several runs: it
   * resamples whole cases, with all their runs, so the interval reflects that runs of one case are
   * alike. The statistic is the mean over every run of the resampled cases. Cases may have
   * different run counts.
   *
   * @param runsPerCase one array of run outcomes per case, each with at least one run
   * @throws IllegalArgumentException for no cases, a case without runs, or a bad parameter
   */
  public static Bootstrap clusterBootstrap(
      double[][] runsPerCase, int resamples, double confidence, long seed) {
    if (runsPerCase.length == 0) {
      throw new IllegalArgumentException("a cluster bootstrap needs at least one case");
    }
    double[] sums = new double[runsPerCase.length];
    int[] counts = new int[runsPerCase.length];
    for (int i = 0; i < runsPerCase.length; i++) {
      if (runsPerCase[i].length == 0) {
        throw new IllegalArgumentException("case " + i + " has no runs");
      }
      requireFinite(runsPerCase[i]);
      for (double value : runsPerCase[i]) {
        sums[i] += value;
      }
      counts[i] = runsPerCase[i].length;
    }
    return bootstrap(
        runsPerCase.length,
        resamples,
        confidence,
        seed,
        drawn -> {
          double sum = 0.0;
          long runs = 0;
          for (int index : drawn) {
            sum += sums[index];
            runs += counts[index];
          }
          return sum / runs;
        });
  }

  /**
   * The naive bootstrap of the same overall mean: it pools every run of every case and resamples
   * runs as if they were independent cases. It is the wrong interval when runs of a case are alike
   * (too narrow); it is here to be compared with {@link #clusterBootstrap}.
   *
   * @throws IllegalArgumentException as {@link #clusterBootstrap}
   */
  public static Bootstrap runLevelBootstrap(
      double[][] runsPerCase, int resamples, double confidence, long seed) {
    if (runsPerCase.length == 0) {
      throw new IllegalArgumentException("a bootstrap needs at least one case");
    }
    int total = 0;
    for (double[] runs : runsPerCase) {
      if (runs.length == 0) {
        throw new IllegalArgumentException("a case has no runs");
      }
      requireFinite(runs);
      total += runs.length;
    }
    double[] pooled = new double[total];
    int next = 0;
    for (double[] runs : runsPerCase) {
      System.arraycopy(runs, 0, pooled, next, runs.length);
      next += runs.length;
    }
    return bootstrap(
        total,
        resamples,
        confidence,
        seed,
        drawn -> {
          double sum = 0.0;
          for (int index : drawn) {
            sum += pooled[index];
          }
          return sum / drawn.length;
        });
  }

  /**
   * The Holm-Bonferroni step-down correction for testing several hypotheses at once. Sort the raw
   * p-values ascending; the adjusted value at rank {@code i} (1-based, {@code m} tests) is {@code
   * max(adjusted at rank i - 1, min(1, (m - i + 1) p))}, which makes the adjusted values
   * non-decreasing. A hypothesis is rejected when its adjusted p-value is at most {@code alpha};
   * this controls the chance of any false rejection at {@code alpha}. Ties keep input order.
   *
   * @throws IllegalArgumentException for a p-value outside [0, 1] (NaN included) or a bad alpha
   */
  public static Holm holm(double[] probabilities, double alpha) {
    if (!(alpha > 0.0 && alpha < 1.0)) {
      throw new IllegalArgumentException("alpha must be between 0 and 1 exclusive");
    }
    int m = probabilities.length;
    for (double p : probabilities) {
      if (!(p >= 0.0 && p <= 1.0)) {
        throw new IllegalArgumentException("every p-value must be in [0, 1], got " + p);
      }
    }
    Integer[] order = new Integer[m];
    for (int i = 0; i < m; i++) {
      order[i] = i;
    }
    Arrays.sort(order, (x, y) -> Double.compare(probabilities[x], probabilities[y]));
    double[] adjusted = new double[m];
    double running = 0.0;
    for (int rank = 0; rank < m; rank++) {
      double scaled = Math.min(1.0, (m - rank) * probabilities[order[rank]]);
      running = Math.max(running, scaled);
      adjusted[order[rank]] = running;
    }
    List<Double> adjustedList = new ArrayList<>(m);
    List<Boolean> rejected = new ArrayList<>(m);
    for (int i = 0; i < m; i++) {
      adjustedList.add(adjusted[i]);
      rejected.add(adjusted[i] <= alpha);
    }
    return new Holm(adjustedList, rejected);
  }

  /**
   * Krippendorff's alpha for nominal labels, with missing ratings allowed. {@code
   * labels[coder][unit]} holds a label in {@code 0..k-1} or {@link #MISSING}. A unit rated by fewer
   * than two coders cannot be compared and is ignored. With the coincidence matrix {@code o} (each
   * ordered pair of ratings of a unit with {@code m} ratings adds {@code 1/(m-1)}), {@code n_v} its
   * row totals and {@code n} their sum, {@code alpha = 1 - (n - 1) sum_{v != w} o_vw / sum_{v != w}
   * n_v n_w}.
   *
   * @return alpha, or NaN when no unit has two ratings or every rating is the same label (expected
   *     disagreement is zero)
   * @throws IllegalArgumentException for {@code k < 2}, unequal rows, or a label out of range
   */
  public static double krippendorffAlpha(int[][] labels, int k) {
    if (k < 2) {
      throw new IllegalArgumentException("k must be at least 2");
    }
    int units = labels.length == 0 ? 0 : labels[0].length;
    for (int[] row : labels) {
      if (row.length != units) {
        throw new IllegalArgumentException("every coder must have one entry per unit");
      }
      for (int label : row) {
        if (label < MISSING || label >= k) {
          throw new IllegalArgumentException("label out of range " + MISSING + ".." + (k - 1));
        }
      }
    }
    double[][] coincidence = new double[k][k];
    for (int u = 0; u < units; u++) {
      int rated = 0;
      for (int[] row : labels) {
        if (row[u] != MISSING) {
          rated++;
        }
      }
      if (rated < 2) {
        continue;
      }
      for (int c1 = 0; c1 < labels.length; c1++) {
        for (int c2 = 0; c2 < labels.length; c2++) {
          if (c1 != c2 && labels[c1][u] != MISSING && labels[c2][u] != MISSING) {
            coincidence[labels[c1][u]][labels[c2][u]] += 1.0 / (rated - 1);
          }
        }
      }
    }
    double[] totals = new double[k];
    double n = 0.0;
    double disagreement = 0.0;
    for (int v = 0; v < k; v++) {
      for (int w = 0; w < k; w++) {
        totals[v] += coincidence[v][w];
        if (v != w) {
          disagreement += coincidence[v][w];
        }
      }
      n += totals[v];
    }
    double expected = 0.0;
    for (int v = 0; v < k; v++) {
      for (int w = 0; w < k; w++) {
        if (v != w) {
          expected += totals[v] * totals[w];
        }
      }
    }
    if (n == 0.0 || expected == 0.0) {
      return Double.NaN;
    }
    return 1.0 - (n - 1.0) * disagreement / expected;
  }

  /**
   * Cases needed in EACH of two independent groups to detect a difference between two pass rates
   * with a two-sided test: {@code (z_a sqrt(2 pbar qbar) + z_b sqrt(p1 q1 + p2 q2))^2 / (p1 -
   * p2)^2}, rounded up, the formula behind R's {@code power.prop.test}. {@code pbar} is the mean of
   * the two rates, {@code z_a = z(1 - alpha/2)} and {@code z_b = z(power)}.
   *
   * @throws IllegalArgumentException for equal or out-of-range rates, or alpha or power outside (0,
   *     1)
   */
  public static long sampleSizeTwoProportions(double p1, double p2, double alpha, double power) {
    requireRate(p1);
    requireRate(p2);
    requireLevels(alpha, power);
    if (p1 == p2) {
      throw new IllegalArgumentException("the two rates are equal: no difference to detect");
    }
    double alphaQuantile = normalQuantile(1.0 - alpha / 2.0);
    double powerQuantile = normalQuantile(power);
    double pooled = (p1 + p2) / 2.0;
    double root =
        alphaQuantile * Math.sqrt(2.0 * pooled * (1.0 - pooled))
            + powerQuantile * Math.sqrt(p1 * (1.0 - p1) + p2 * (1.0 - p2));
    return ceilCount(root * root / ((p1 - p2) * (p1 - p2)));
  }

  /**
   * Cases needed for a PAIRED design (McNemar) from the discordant rates: {@code (z_a sqrt(psi) +
   * z_b sqrt(psi - delta^2))^2 / delta^2}, rounded up, where {@code psi = p10 + p01} is the share
   * of cases on which the versions disagree and {@code delta = p01 - p10} the true difference in
   * pass rate (Connor 1987, normal approximation).
   *
   * @param baselineOnly share of cases only the baseline passes
   * @param candidateOnly share of cases only the candidate passes
   * @throws IllegalArgumentException for rates outside [0, 1], their sum above 1, equal rates, or
   *     alpha or power outside (0, 1)
   */
  public static long sampleSizePaired(
      double baselineOnly, double candidateOnly, double alpha, double power) {
    requireRate(baselineOnly);
    requireRate(candidateOnly);
    requireLevels(alpha, power);
    double psi = baselineOnly + candidateOnly;
    double delta = Math.abs(candidateOnly - baselineOnly);
    if (psi > 1.0) {
      throw new IllegalArgumentException("the discordant shares add up to more than 1");
    }
    if (delta == 0.0) {
      throw new IllegalArgumentException("the discordant shares are equal: no difference");
    }
    double alphaQuantile = normalQuantile(1.0 - alpha / 2.0);
    double powerQuantile = normalQuantile(power);
    double root =
        alphaQuantile * Math.sqrt(psi)
            + powerQuantile * Math.sqrt(Math.max(0.0, psi - delta * delta));
    return ceilCount(root * root / (delta * delta));
  }

  private static long ceilCount(double value) {
    return (long) Math.ceil(value - 1e-9);
  }

  private static void requireRate(double rate) {
    if (!(rate >= 0.0 && rate <= 1.0)) {
      throw new IllegalArgumentException("a rate must be in [0, 1], got " + rate);
    }
  }

  private static void requireLevels(double alpha, double power) {
    if (!(alpha > 0.0 && alpha < 1.0) || !(power > 0.0 && power < 1.0)) {
      throw new IllegalArgumentException("alpha and power must be between 0 and 1 exclusive");
    }
  }

  private static void requireFinite(double[] values) {
    for (double value : values) {
      if (Double.isNaN(value) || Double.isInfinite(value)) {
        throw new IllegalArgumentException("a NaN or infinite value in the input");
      }
    }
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
