package com.learning.agents.harness.eval;

import java.util.List;
import java.util.Locale;

/**
 * The statistics of the harness benchmark (chapter 88): the success rates over repeated trials and
 * the Wilson score interval that says how far a small sample can be trusted.
 */
public final class BenchStats {

  /** The z value of a two-sided 95% interval. */
  public static final double Z_95 = 1.96;

  private BenchStats() {}

  /**
   * A confidence interval for a rate.
   *
   * @param low the lower end, from 0 to 1
   * @param high the upper end, from low to 1
   */
  public record Interval(double low, double high) {

    /** Returns whether the two intervals share at least one point. */
    public boolean overlaps(Interval other) {
      return low <= other.high && other.low <= high;
    }

    /** Returns the interval as {@code [0.490, 0.943]}. */
    public String format() {
      return String.format(Locale.ROOT, "[%.3f, %.3f]", low, high);
    }
  }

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

  /** Returns whether at least one trial of a task succeeded (pass@k). */
  public static boolean passAtK(List<Boolean> trials) {
    return trials.stream().anyMatch(Boolean::booleanValue);
  }

  /** Returns whether every trial of a task succeeded (pass^k); false when there are none. */
  public static boolean passPowK(List<Boolean> trials) {
    return !trials.isEmpty() && trials.stream().allMatch(Boolean::booleanValue);
  }

  /** Formats {@code s/n (p%)}, with 0% for n = 0. */
  public static String share(int s, int n) {
    return String.format(Locale.ROOT, "%d/%d (%.0f%%)", s, n, n == 0 ? 0.0 : 100.0 * s / n);
  }
}
