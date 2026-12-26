package com.learning.agents.coding;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CiPipelineTest {

  @TempDir Path tmp;

  private static final TestRunner GREEN = root -> new TestResult(true, 12, 0, 0, false, List.of());

  private Path tree(String amounts) throws Exception {
    Files.createDirectories(tmp.resolve("src"));
    Files.writeString(tmp.resolve("src/Amounts.java"), amounts);
    return tmp;
  }

  @Test
  void lintReportsLinesOverTheLimitWithTheirNumbers() throws Exception {
    Path root = tree("short\n" + "x".repeat(CiPipeline.LINE_LIMIT) + "\n" + "y".repeat(101) + "\n");
    assertEquals(
        List.of("src/Amounts.java:3: line is 101 characters (limit 100)"), CiPipeline.lint(root));
    assertEquals(List.of(), CiPipeline.lint(Files.createTempDirectory(tmp, "empty")));
  }

  @Test
  void greenRunWritesLongLogEndingInItsSummary() throws Exception {
    var result = new CiPipeline(GREEN, false).run(tree("ok\n"), "a".repeat(40), 1);
    assertTrue(result.success());
    List<String> lines = result.log().lines().toList();
    assertTrue(lines.size() > 200, "a few hundred lines");
    assertEquals("status: success", lines.get(lines.size() - 1));
    assertTrue(lines.get(0).contains("attempt 1"));
  }

  @Test
  void lintViolationFailsTheRunEvenWhenTestsPass() throws Exception {
    var result = new CiPipeline(GREEN, false).run(tree("z".repeat(120) + "\n"), "b".repeat(40), 1);
    assertFalse(result.success());
    assertTrue(result.log().contains("LINT: src/Amounts.java:1: line is 120 characters"));
    assertTrue(result.log().contains("lint: 1 violation(s)"));
  }

  @Test
  void theFlakeFailsOnlyTheFirstRunOfThePipeline() throws Exception {
    var pipeline = new CiPipeline(GREEN, true);
    Path root = tree("ok\n");
    var first = pipeline.run(root, "c".repeat(40), 1);
    var second = pipeline.run(root, "c".repeat(40), 2);
    final var third = pipeline.run(root, "d".repeat(40), 1);
    assertFalse(first.success());
    assertTrue(first.log().contains("FAILED: " + CiPipeline.FLAKY_TEST));
    assertTrue(second.success());
    assertTrue(third.success());
  }

  @Test
  void failingTestsAreNamedInTheLogAndTheSummary() throws Exception {
    TestRunner red = r -> new TestResult(false, 3, 1, 0, false, List.of("a check"));
    var result = new CiPipeline(red, false).run(tree("ok\n"), "e".repeat(40), 1);
    assertFalse(result.success());
    assertTrue(result.log().contains("[tests] FAIL a check"));
    assertTrue(result.log().contains("FAILED: a check"));
  }

  @Test
  void anInterruptedRunIsFailureAndKeepsTheFlag() throws Exception {
    TestRunner interrupted =
        r -> {
          throw new InterruptedException();
        };
    var result = new CiPipeline(interrupted, false).run(tree("ok\n"), "f".repeat(40), 1);
    try {
      assertFalse(result.success());
      assertTrue(Thread.currentThread().isInterrupted());
    } finally {
      Thread.interrupted();
    }
  }
}
