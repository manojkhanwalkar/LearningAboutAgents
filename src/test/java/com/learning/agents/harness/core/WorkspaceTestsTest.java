package com.learning.agents.harness.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.learning.agents.harness.core.WorkspaceTests.Report;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

class WorkspaceTestsTest {

  /** Real JShell runs start a JVM; the generous limit keeps a loaded CI machine from flaking. */
  private static final Duration LIMIT = Duration.ofSeconds(60);

  private static final String FIX = "return s.isBlank() ? 0 : s.trim().split(\"\\\\s+\").length;";

  private static void fixCountWords(Path root) throws IOException {
    Path file = root.resolve("src/TextUtil.java");
    Files.writeString(file, Files.readString(file).replace("return s.split(\" \").length;", FIX));
  }

  @Test
  void theOriginalWorkspaceFailsExactlyTheCountWordsTests() throws Exception {
    try (var workspace = SampleWorkspace.copy()) {
      Report report = WorkspaceTests.run(workspace.root(), LIMIT);

      assertEquals(9, report.passes());
      assertEquals(2, report.failureCount());
      assertEquals(
          List.of("countWords with repeated spaces", "countWords(\"\") is 0"), report.failures());
      assertTrue(report.errors().isEmpty(), report.errors().toString());
      assertFalse(report.timedOut());
      assertFalse(report.passed());
    }
  }

  @Test
  void afterTheFixEveryTestPasses() throws Exception {
    try (var workspace = SampleWorkspace.copy()) {
      fixCountWords(workspace.root());
      Report report = WorkspaceTests.run(workspace.root(), LIMIT);

      assertEquals(11, report.passes());
      assertEquals(0, report.failureCount());
      assertTrue(report.passed(), report.toString());
    }
  }

  @Test
  void sourceThatDoesNotCompileIsAnError() throws Exception {
    try (var workspace = SampleWorkspace.copy()) {
      Files.writeString(workspace.root().resolve("src/Broken.java"), "class Broken { int x = ; }");
      Report report = WorkspaceTests.run(workspace.root(), LIMIT);

      assertFalse(report.errors().isEmpty());
      assertTrue(
          report.errors().getFirst().startsWith("compile error"), report.errors().toString());
      assertFalse(report.passed());
    }
  }

  @Test
  void sourceThatNamesSomethingMissingIsAnError() throws Exception {
    try (var workspace = SampleWorkspace.copy()) {
      Files.writeString(workspace.root().resolve("src/Uses.java"), "class Uses { Missing m; }");
      Report report = WorkspaceTests.run(workspace.root(), LIMIT);

      assertFalse(report.errors().isEmpty());
      assertTrue(report.errors().toString().contains("not defined"), report.errors().toString());
      assertFalse(report.passed());
    }
  }

  @Test
  void testThatThrowsIsAnError() throws Exception {
    try (var workspace = SampleWorkspace.copy()) {
      fixCountWords(workspace.root());
      Files.writeString(
          workspace.root().resolve("tests/Tests.java"),
          Files.readString(workspace.root().resolve("tests/Tests.java"))
              + "\nInteger.parseInt(\"x\");\n");
      Report report = WorkspaceTests.run(workspace.root(), LIMIT);

      assertEquals(11, report.passes());
      assertEquals(List.of("exception java.lang.NumberFormatException"), report.errors());
      assertFalse(report.passed());
    }
  }

  @Test
  void anEndlessLoopTimesOut() throws Exception {
    try (var workspace = SampleWorkspace.copy()) {
      Files.writeString(
          workspace.root().resolve("tests/Tests.java"),
          Files.readString(workspace.root().resolve("tests/Tests.java")) + "\nwhile (true) {}\n");
      Report report = WorkspaceTests.run(workspace.root(), Duration.ofMillis(500));

      assertTrue(report.timedOut());
      assertFalse(report.passed());
    }
  }

  @Test
  void theTimeLimitStopsTheRunningLoop() throws Exception {
    try (var workspace = SampleWorkspace.copy()) {
      Files.writeString(
          workspace.root().resolve("tests/Tests.java"),
          Files.readString(workspace.root().resolve("tests/Tests.java"))
              + "\nSystem.out.println(\"PASS the loop was reached\");\nwhile (true) {}\n");
      Report report = WorkspaceTests.run(workspace.root(), Duration.ofSeconds(15));

      assertTrue(report.timedOut());
      assertEquals(10, report.passes(), "every check ran, so the loop itself was stopped");
      assertFalse(report.passed());
    }
  }

  @Test
  void floodOfOutputIsKeptOnlyUpToTheByteCap() {
    var out = new WorkspaceTests.CappedOutput(10);
    out.write(new byte[1_000], 0, 1_000);
    out.write('x');
    assertEquals(10, out.size());

    var whole = new WorkspaceTests.CappedOutput(WorkspaceTests.MAX_OUTPUT_BYTES);
    byte[] line = "PASS t\n".getBytes(StandardCharsets.UTF_8);
    for (int i = 0; i < 100_000; i++) {
      whole.write(line, 0, line.length);
    }
    assertEquals(WorkspaceTests.MAX_OUTPUT_BYTES, whole.size());
    Report report = WorkspaceTests.report(whole.text(), List.of(), 0, false);
    assertTrue(report.errors().getFirst().contains("output cut"), report.errors().toString());
    assertFalse(report.passed());
  }

  @Test
  void linkAndOtherEntriesUnderSrcAreSkippedAndCounted() throws Exception {
    try (var workspace = SampleWorkspace.copy()) {
      Path outside = Files.createTempFile("harness-outside-", ".java");
      try {
        Files.writeString(outside, "System.out.println(\"PASS faked\");");
        Path src = workspace.root().resolve("src");
        Files.writeString(src.resolve("notes.txt"), "not java");
        Files.createDirectory(src.resolve("Sub.java"));
        try {
          Files.createSymbolicLink(src.resolve("Link.java"), outside);
        } catch (UnsupportedOperationException | IOException e) {
          Assumptions.abort("symbolic links are not available here");
        }
        Report report = WorkspaceTests.run(workspace.root(), LIMIT);

        assertEquals(3, report.skipped());
        assertEquals(9, report.passes(), "the linked file's PASS line must not be read");
      } finally {
        Files.deleteIfExists(outside);
      }
    }
  }

  @Test
  void anOversizeSourceStopsTheRunBeforeAnythingIsLoaded() throws Exception {
    try (var workspace = SampleWorkspace.copy()) {
      Files.writeString(
          workspace.root().resolve("src/Big.java"),
          "// " + "x".repeat(WorkspaceTests.MAX_FILE_BYTES));
      Report report = WorkspaceTests.run(workspace.root(), LIMIT);

      assertEquals(0, report.passes());
      assertTrue(report.errors().getFirst().startsWith("could not load the workspace"));
    }
  }

  @Test
  void missingTestFileIsAnError() throws Exception {
    try (var workspace = SampleWorkspace.copy()) {
      Files.delete(workspace.root().resolve("tests/Tests.java"));
      Report report = WorkspaceTests.run(workspace.root(), LIMIT);

      assertTrue(report.errors().getFirst().startsWith("could not load the workspace"));
      assertFalse(report.passed());
    }
  }

  @Test
  void testFileThatIsTheLinkIsNotLoaded() throws Exception {
    try (var workspace = SampleWorkspace.copy()) {
      Path real = workspace.root().resolve("tests/Real.java");
      Files.move(workspace.root().resolve("tests/Tests.java"), real);
      try {
        Files.createSymbolicLink(workspace.root().resolve("tests/Tests.java"), real);
      } catch (UnsupportedOperationException | IOException e) {
        Assumptions.abort("symbolic links are not available here");
      }
      Report report = WorkspaceTests.run(workspace.root(), LIMIT);

      assertTrue(report.errors().getFirst().contains("not a regular file"));
    }
  }

  @Test
  void reportReadsOnlyExactPassAndFailLines() {
    String output = "PASS a\nFAIL b\n  PASS c\nPASSED d\nFAIL\nPASS e";
    Report report = WorkspaceTests.report(output, List.of(), 0, false);

    assertEquals(2, report.passes());
    assertEquals(List.of("b"), report.failures());
    assertEquals(1, report.failureCount());
  }

  @Test
  void reportWithNothingPassingIsNotPassed() {
    assertFalse(WorkspaceTests.report("", List.of(), 0, false).passed());
  }

  @Test
  void reportCapsWhatItKeepsAndNeverCountsCutOutputAsThePass() {
    var many = new ArrayList<String>();
    for (int i = 0; i < 100; i++) {
      many.add("error " + i + " " + "e".repeat(500));
    }
    String output = "FAIL x\n".repeat(1_000);
    Report report = WorkspaceTests.report(output, many, 0, false);

    assertEquals(WorkspaceTests.MAX_LISTED, report.failures().size());
    assertTrue(report.failureCount() > WorkspaceTests.MAX_LISTED);
    assertEquals(WorkspaceTests.MAX_LISTED, report.errors().size());
    assertTrue(report.errors().getFirst().contains("output cut at 4000"));
    assertTrue(report.errors().get(1).length() <= 200);

    Report cutPasses = WorkspaceTests.report("PASS t\n".repeat(1_000), List.of(), 0, false);
    assertFalse(cutPasses.passed());
  }
}
