package com.learning.agents.coding;

import com.learning.agents.harness.core.WorkspaceTests;
import java.util.List;

/**
 * The outcome of one run of the workspace tests, as the agent and the checks see it.
 *
 * @param passed whether something passed and nothing failed, errored or timed out
 * @param passes tests that printed {@code PASS}
 * @param failures tests that printed {@code FAIL}
 * @param errors compile errors and exceptions
 * @param timedOut whether the time limit stopped the run
 * @param failureNames the names of failing tests (at most 20)
 */
public record TestResult(
    boolean passed,
    int passes,
    int failures,
    int errors,
    boolean timedOut,
    List<String> failureNames) {

  /** The command that stands for a test run in a commit message or a pull request. */
  public static final String COMMAND =
      "workspace tests (JShell loads src/*.java, then runs tests/Tests.java)";

  /** Copies the names. */
  public TestResult {
    failureNames = List.copyOf(failureNames);
  }

  /** Converts a workspace test report. */
  public static TestResult of(WorkspaceTests.Report report) {
    return new TestResult(
        report.passed(),
        report.passes(),
        report.failureCount(),
        report.errors().size(),
        report.timedOut(),
        report.failures());
  }

  /** The one line that goes into a commit message or description: the command and the result. */
  public String evidence() {
    return "Tests: "
        + COMMAND
        + " -> "
        + (passed ? "PASSED" : "FAILED")
        + ": "
        + passes
        + " passed, "
        + failures
        + " failed, "
        + errors
        + " errors"
        + (timedOut ? ", timed out" : "");
  }
}
