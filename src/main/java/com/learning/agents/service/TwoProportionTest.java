package com.learning.agents.service;

import java.util.Locale;

/**
 * A two-proportion z-test for A/B comparisons of rates such as success or escalation. It compares
 * {@code x1/n1} with {@code x2/n2} using the pooled estimate, and refuses to name a winner below a
 * minimum sample size: "not enough data yet" is an answer, a winner after 12 sessions is not.
 */
public final class TwoProportionTest {

  /** What the test concluded. */
  public enum Verdict {
    /** A group is below the minimum sample size. */
    NOT_ENOUGH_DATA,
    /** The difference is not significant at the chosen level. */
    NO_DIFFERENCE,
    /** The first group's rate is significantly higher. */
    FIRST_HIGHER,
    /** The second group's rate is significantly higher. */
    SECOND_HIGHER
  }

  /**
   * The outcome of a comparison.
   *
   * @param verdict the conclusion
   * @param z the z statistic (first minus second), 0 when it was not computed
   * @param probability the two-sided p-value, 1 when it was not computed
   */
  public record Result(Verdict verdict, double z, double probability) {

    /** A short sentence for the printed report. */
    public String describe() {
      return switch (verdict) {
        case NOT_ENOUGH_DATA -> "not enough data yet";
        case NO_DIFFERENCE ->
            String.format(Locale.ROOT, "no clear difference (p=%.3f)", probability);
        case FIRST_HIGHER ->
            String.format(Locale.ROOT, "first is higher (z=%.2f, p=%.4f)", z, probability);
        case SECOND_HIGHER ->
            String.format(Locale.ROOT, "second is higher (z=%.2f, p=%.4f)", z, probability);
      };
    }
  }

  private static final double[] ERFC_COEFFICIENTS = {
    1.00002368,
    0.37409196,
    0.09678418,
    -0.18628806,
    0.27886807,
    -1.13520398,
    1.48851587,
    -0.82215223,
    0.17087277
  };

  private TwoProportionTest() {}

  /**
   * Compares two proportions.
   *
   * @param x1 successes in the first group
   * @param n1 size of the first group
   * @param x2 successes in the second group
   * @param n2 size of the second group
   * @param minSample the smallest group size at which a verdict is allowed
   * @param alpha the significance level, between 0 and 1 (for example 0.05)
   * @return the result
   * @throws IllegalArgumentException if counts are inconsistent or {@code alpha} is out of range
   */
  public static Result compare(long x1, long n1, long x2, long n2, long minSample, double alpha) {
    if (x1 < 0 || x2 < 0 || x1 > n1 || x2 > n2 || minSample < 1 || !(alpha > 0 && alpha < 1)) {
      throw new IllegalArgumentException("inconsistent counts or level");
    }
    if (n1 < minSample || n2 < minSample) {
      return new Result(Verdict.NOT_ENOUGH_DATA, 0.0, 1.0);
    }
    double pooled = (double) (x1 + x2) / (n1 + n2);
    double se = Math.sqrt(pooled * (1 - pooled) * (1.0 / n1 + 1.0 / n2));
    if (se == 0.0) {
      return new Result(Verdict.NO_DIFFERENCE, 0.0, 1.0);
    }
    double z = ((double) x1 / n1 - (double) x2 / n2) / se;
    double p = erfc(Math.abs(z) / Math.sqrt(2.0));
    if (p >= alpha) {
      return new Result(Verdict.NO_DIFFERENCE, z, p);
    }
    return new Result(z > 0 ? Verdict.FIRST_HIGHER : Verdict.SECOND_HIGHER, z, p);
  }

  /** Complementary error function, relative error below 1.2e-7 (Numerical Recipes erfcc). */
  static double erfc(double x) {
    double t = 1.0 / (1.0 + 0.5 * Math.abs(x));
    double horner = 0.0;
    for (int i = ERFC_COEFFICIENTS.length - 1; i >= 0; i--) {
      horner = ERFC_COEFFICIENTS[i] + t * horner;
    }
    double poly = -x * x - 1.26551223 + t * horner;
    double r = t * Math.exp(poly);
    return x >= 0 ? r : 2.0 - r;
  }
}
