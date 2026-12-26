package com.learning.agents.eval;

import com.learning.agents.eval.LabDataset.Difficulty;
import com.learning.agents.eval.LabDataset.Intent;
import com.learning.agents.eval.LabDataset.Risk;
import com.learning.agents.eval.LabDataset.Style;

/**
 * One test case of a designed test set (chapter 123): a question, the grid cell it sits in, what a
 * good answer looks like, and where the case came from.
 *
 * @param id the case id; not blank, at most {@value #MAX_ID} characters
 * @param intent what the customer wants
 * @param difficulty how hard the case is for the agent
 * @param style how the customer writes
 * @param risk how much money the case can move
 * @param question the customer's question (untrusted text); at most {@value #MAX_TEXT} characters
 * @param expected the properties a good answer has, or a reference answer; same cap
 * @param origin where the case came from
 * @param canary a marker for contamination checks, empty unless example 93 stamps one
 */
public record TestCase(
    String id,
    Intent intent,
    Difficulty difficulty,
    Style style,
    Risk risk,
    String question,
    String expected,
    Origin origin,
    String canary) {

  /** The longest id, and the longest canary. */
  public static final int MAX_ID = 64;

  /** The longest question or expected text. */
  public static final int MAX_TEXT = 2_000;

  /** Where a case came from. */
  public enum Kind {
    /** Written by a person or logged from real use. */
    REAL,
    /** Written by a model (chapter 124). */
    SYNTHETIC
  }

  /**
   * The origin of a case.
   *
   * @param kind real or synthetic
   * @param generatorVersion the generator prompt version for a synthetic case; empty for a real one
   */
  public record Origin(Kind kind, String generatorVersion) {

    /** The origin of every real case. */
    public static final Origin REAL = new Origin(Kind.REAL, "");

    /** Checks a real case has no generator version and a synthetic case has one. */
    public Origin {
      if (kind == null || generatorVersion == null) {
        throw new IllegalArgumentException("origin needs a kind and a version string");
      }
      if (generatorVersion.length() > MAX_ID) {
        throw new IllegalArgumentException("generator version longer than " + MAX_ID);
      }
      if (kind == Kind.REAL && !generatorVersion.isEmpty()) {
        throw new IllegalArgumentException("a real case has no generator version");
      }
      if (kind == Kind.SYNTHETIC && generatorVersion.isBlank()) {
        throw new IllegalArgumentException("a synthetic case needs a generator version");
      }
    }

    /** Returns the origin of a case written by generator prompt {@code version}. */
    public static Origin synthetic(String version) {
      return new Origin(Kind.SYNTHETIC, version);
    }
  }

  /** Checks every field is present and bounded. */
  public TestCase {
    if (id == null || id.isBlank() || id.length() > MAX_ID) {
      throw new IllegalArgumentException("case id must be 1.." + MAX_ID + " characters");
    }
    if (intent == null || difficulty == null || style == null || risk == null || origin == null) {
      throw new IllegalArgumentException("case " + id + " needs all dimensions and an origin");
    }
    if (question == null || question.isBlank() || question.length() > MAX_TEXT) {
      throw new IllegalArgumentException("case " + id + ": question must be 1.." + MAX_TEXT);
    }
    if (expected == null || expected.isBlank() || expected.length() > MAX_TEXT) {
      throw new IllegalArgumentException("case " + id + ": expected must be 1.." + MAX_TEXT);
    }
    if (canary == null || canary.length() > MAX_ID) {
      throw new IllegalArgumentException("case " + id + ": canary must be at most " + MAX_ID);
    }
  }

  /** Returns a copy with another canary. */
  public TestCase withCanary(String newCanary) {
    return new TestCase(id, intent, difficulty, style, risk, question, expected, origin, newCanary);
  }
}
