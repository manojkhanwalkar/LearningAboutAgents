package com.learning.agents.eval;

import com.learning.agents.eval.LabDataset.LabCase;
import java.util.function.Predicate;

/**
 * A judge that is a plain code check: a predicate over the output text. It gives 2 when the check
 * passes and 0 when it fails (a check cannot say "partly"), with high confidence, because the
 * result is deterministic. A check that throws gives an invalid verdict.
 */
public final class CodeCheckJudge implements Judge {

  private final String name;
  private final Predicate<String> check;

  /**
   * Creates a code-check judge.
   *
   * @param name the check's name for reports
   * @param check returns true when the output is acceptable
   */
  public CodeCheckJudge(String name, Predicate<String> check) {
    this.name = name;
    this.check = check;
  }

  @Override
  public String name() {
    return "code check " + name;
  }

  @Override
  public Verdict judge(LabCase c, String output) {
    try {
      return check.test(output)
          ? Verdict.of(LabDataset.MAX_SCORE, "check passed", Verdict.Confidence.HIGH)
          : Verdict.of(0, "check failed", Verdict.Confidence.HIGH);
    } catch (RuntimeException e) {
      return Verdict.invalid("the check threw an exception");
    }
  }
}
