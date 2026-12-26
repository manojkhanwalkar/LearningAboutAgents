package com.learning.agents.eval;

import com.learning.agents.eval.LabDataset.LabCase;

/**
 * Something that scores one answer to a case on the 0 to 2 rubric: an LLM with a prompt ({@link
 * LlmJudge}), a code check ({@link CodeCheckJudge}) or a person's label from the dataset ({@link
 * HumanLabelJudge}). The evaluation samples take a {@code Judge}, so any of them can be swapped in.
 * An implementation must not throw for a bad reply or a bad case: it returns {@link
 * Verdict#invalid}.
 */
public interface Judge {

  /** Returns a short name for reports. */
  String name();

  /**
   * Scores {@code output} as an answer to {@code c}.
   *
   * @param c the case (its text is untrusted)
   * @param output the answer to score (untrusted)
   * @return the verdict; invalid when no usable score came out
   */
  Verdict judge(LabCase c, String output);
}
