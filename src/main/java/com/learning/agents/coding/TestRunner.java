package com.learning.agents.coding;

import com.learning.agents.harness.core.WorkspaceTests;
import java.nio.file.Path;
import java.time.Duration;

/** Runs the tests of a working folder; a seam so most tests need no JShell. */
@FunctionalInterface
public interface TestRunner {

  /**
   * Runs the tests of the workspace at {@code root}.
   *
   * @throws InterruptedException if the calling thread is interrupted
   */
  TestResult run(Path root) throws InterruptedException;

  /** The real runner: {@link WorkspaceTests} with a time limit. */
  static TestRunner workspace(Duration timeout) {
    return root -> TestResult.of(WorkspaceTests.run(root, timeout));
  }
}
