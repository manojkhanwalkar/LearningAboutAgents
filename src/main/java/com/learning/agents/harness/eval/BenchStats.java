package com.learning.agents.harness.eval;

import com.learning.agents.eval.Stats;
import java.util.List;
import java.util.Locale;

/**
 * The statistics of the harness benchmark (chapter 88): the success rates over repeated trials and
 * the Wilson score interval that says how far a small sample can be trusted.
 */
public final class BenchStats {

  /** The z value of a two-sided 95% interval. */
  public static final double Z_95 = Stats.Z_95;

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
   * <p>The maths lives in {@link com.learning.agents.eval.Stats#wilson}, shared with the evaluation
   * chapters; this method delegates to it.
   *
   * @throws IllegalArgumentException if {@code successes} is not between 0 and {@code n}
   */
  public static Interval wilson(int successes, int n) {
    var interval = Stats.wilson(successes, n);
    return new Interval(interval.low(), interval.high());
  }

  /** Returns whether at least one trial of a task succeeded (pass@k). */
  public static boolean passAtK(List<Boolean> trials) {
    return trials.stream().anyMatch(Boolean::booleanValue);
  }

  /** Returns whether every trial of a task succeeded (pass^k); false when there are none. */
  public static boolean passPowK(List<Boolean> trials) {
    return !trials.isEmpty() && trials.stream().allMatch(Boolean::booleanValue);
  }

  /** Formats {@code s/n (p%)}; a zero denominator has no rate and gives {@code s/0 (n/a)}. */
  public static String share(int s, int n) {
    return n == 0
        ? s + "/0 (n/a)"
        : String.format(Locale.ROOT, "%d/%d (%.0f%%)", s, n, 100.0 * s / n);
  }
}
