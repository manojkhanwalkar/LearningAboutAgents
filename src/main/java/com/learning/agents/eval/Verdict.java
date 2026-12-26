package com.learning.agents.eval;

/**
 * What a {@link Judge} says about one output. A verdict is either valid, with a score from 0 to 2,
 * or invalid, with the score {@code -1}: an unreadable reply is never turned into a score, so it
 * can neither pass nor fail a case, and callers count it.
 *
 * @param score the score 0 to 2, or {@code -1} when the verdict is invalid
 * @param reason a short reason (for an invalid verdict, a fixed description of what was wrong,
 *     never the reply text)
 * @param confidence how sure the judge said it was; {@link Confidence#UNKNOWN} when it did not say
 * @param valid whether the judge gave a usable score
 */
public record Verdict(int score, String reason, Confidence confidence, boolean valid) {

  /** The score of an invalid verdict. */
  public static final int INVALID_SCORE = -1;

  /** The judge's stated confidence. */
  public enum Confidence {
    /** The judge said low. */
    LOW,
    /** The judge said medium. */
    MEDIUM,
    /** The judge said high. */
    HIGH,
    /** The judge did not say, or said something else. */
    UNKNOWN
  }

  /** Checks that the score and the valid flag agree. */
  public Verdict {
    if (valid && (score < 0 || score > LabDataset.MAX_SCORE)) {
      throw new IllegalArgumentException("a valid verdict needs a score of 0 to 2, got " + score);
    }
    if (!valid && score != INVALID_SCORE) {
      throw new IllegalArgumentException("an invalid verdict has the score -1");
    }
    reason = reason == null ? "" : reason;
  }

  /** Returns a valid verdict. */
  public static Verdict of(int score, String reason, Confidence confidence) {
    return new Verdict(score, reason, confidence, true);
  }

  /** Returns an invalid verdict with a fixed description of the problem. */
  public static Verdict invalid(String why) {
    return new Verdict(INVALID_SCORE, why, Confidence.UNKNOWN, false);
  }
}
