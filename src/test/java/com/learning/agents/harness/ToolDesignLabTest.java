package com.learning.agents.harness;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.learning.agents.MainRunner;
import com.learning.agents.harness.core.AgentEvent;
import com.learning.agents.harness.core.Outcome;
import com.learning.agents.harness.core.SampleWorkspace;
import com.learning.agents.harness.core.StopReason;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ToolDesignLabTest {

  private static final Path SOURCES = Path.of("src/main/java/com/learning/agents/harness");

  private static ToolDesignLab.Report run(
      boolean good, Function<String, String> llm, List<AgentEvent> events) {
    return ToolDesignLab.runSet(good ? "B" : "A", good, llm, events::add);
  }

  @Test
  void theScriptedRunWithTheBadSetMisreadsTheErrorThenSucceeds() {
    var events = new ArrayList<AgentEvent>();

    var report = run(false, ToolDesignLab.placeholder(), events);

    assertTrue(report.verdict().success(), report.verdict().problems().toString());
    assertEquals(StopReason.FINAL_ANSWER, report.reason());
    assertEquals(7, report.turns());
    assertEquals(2, report.toolErrors());
    assertEquals(0, report.badReplies());
    assertEquals(6, report.toolRuns());
  }

  @Test
  void theScriptedRunWithTheGoodSetSucceedsDirectly() {
    var events = new ArrayList<AgentEvent>();

    var report = run(true, ToolDesignLab.placeholder(), events);

    assertTrue(report.verdict().success(), report.verdict().problems().toString());
    assertEquals(StopReason.FINAL_ANSWER, report.reason());
    assertEquals(5, report.turns());
    assertEquals(0, report.toolErrors());
    assertEquals(4, report.toolRuns());
  }

  @Test
  void theReportedCountsAddUpWithTheLoopsEvents() {
    for (boolean good : List.of(false, true)) {
      var events = new ArrayList<AgentEvent>();

      var report = run(good, ToolDesignLab.placeholder(), events);

      long turnsStarted =
          events.stream().filter(e -> e.kind() == AgentEvent.Kind.TURN_STARTED).count();
      long called = events.stream().filter(e -> e.kind() == AgentEvent.Kind.TOOL_CALLED).count();
      long errors =
          events.stream()
              .filter(e ->
                  e.outcome() == Outcome.TOOL_ERROR
                      || e.outcome() == Outcome.UNKNOWN_TOOL
                      || e.outcome() == Outcome.INVALID_ARGS)
              .count();
      assertEquals(report.turns(), turnsStarted);
      assertEquals(report.toolRuns(), called);
      assertEquals(report.toolErrors(), errors);
      long ok = events.stream().filter(e -> e.outcome() == Outcome.TOOL_OK).count();
      // every turn ends once: OK tool calls + tool errors + bad replies + the final answer
      assertEquals(report.turns(), ok + errors + report.badReplies() + 1);
      assertEquals(
          AgentEvent.Kind.STOPPED, events.get(events.size() - 1).kind(), "stopped is last");
    }
  }

  @Test
  void toolErrorsCountThrownUnknownAndInvalidCallsButNotOkOrFinal() {
    var outcomes =
        Map.of(
            Outcome.TOOL_ERROR, 1,
            Outcome.UNKNOWN_TOOL, 2,
            Outcome.INVALID_ARGS, 4,
            Outcome.TOOL_OK, 8,
            Outcome.INVALID_REPLY, 16,
            Outcome.FINAL, 32);

    assertEquals(7, ToolDesignLab.toolErrors(outcomes));
    assertEquals(0, ToolDesignLab.toolErrors(Map.of()));
  }

  @Test
  void modelThatNeverFinishesFailsEvenIfItSaysItDid() {
    var report = run(true, p -> "FINAL: done, all three files changed", new ArrayList<>());

    assertFalse(report.verdict().success());
    assertEquals(3, report.verdict().problems().size());
    assertEquals(StopReason.FINAL_ANSWER, report.reason());
  }

  @Test
  void anEditOfTheWrongFileFailsTheJudgeEvenWhenTheThreeAreRight() {
    int[] n = {0};
    Function<String, String> llm =
        p -> {
          String call = ToolDesignLab.placeholder().apply(p);
          if (call.startsWith("FINAL") && n[0]++ == 0) {
            return "TOOL: run {\"cmd\": \"sed \\\"Tasks\\\" \\\"Jobs\\\" tasks.md\"}";
          }
          return call;
        };

    var report = run(false, llm, new ArrayList<>());

    assertFalse(report.verdict().success());
    assertEquals(
        List.of("changed by mistake: tasks.md"),
        report.verdict().problems(),
        "only the stray edit is a problem");
  }

  @Test
  void theJudgeFindsMissingExtraChangedAndUnchangedFiles(@TempDir Path dir) {
    Map<String, String> before = new HashMap<>(Map.of("keep", "k", "gone", "g"));
    for (var e : ToolDesignLab.CONFIG_FILES.entrySet()) {
      before.put(e.getKey(), e.getValue());
    }
    Map<String, String> good = new HashMap<>(before);
    ToolDesignLab.CONFIG_FILES.forEach(
        (k, v) -> good.put(k, v.replace(ToolDesignLab.OLD_VALUE, ToolDesignLab.NEW_VALUE)));
    assertTrue(ToolDesignLab.judge(before, good).success());

    var bad = new HashMap<>(good);
    bad.remove("gone");
    bad.put("keep", "changed");
    bad.put("new" + Character.toString(0x2028) + "file", "x");
    bad.put("src/Config.java", before.get("src/Config.java"));
    var verdict = ToolDesignLab.judge(before, bad);

    assertFalse(verdict.success());
    assertEquals(4, verdict.problems().size());
    assertTrue(verdict.problems().contains("missing: gone"));
    assertTrue(verdict.problems().contains("changed by mistake: keep"));
    assertTrue(verdict.problems().contains("not changed as expected: src/Config.java"));
    assertTrue(verdict.problems().stream().anyMatch(s -> s.startsWith("extra: new file")));
  }

  @Test
  void changedValueThatIsNotExactlyTheExpectedTextFails() {
    Map<String, String> before = new HashMap<>();
    ToolDesignLab.CONFIG_FILES.forEach(before::put);
    var after = new HashMap<>(before);
    ToolDesignLab.CONFIG_FILES.forEach(
        (k, v) -> after.put(k, v.replace(ToolDesignLab.OLD_VALUE, "timeout = 600")));

    assertFalse(ToolDesignLab.judge(before, after).success());
  }

  @Test
  void snapshotMarksLinksAndSeesNewFiles(@TempDir Path dir) throws IOException {
    Files.writeString(dir.resolve("a.txt"), "x");
    Files.createSymbolicLink(dir.resolve("l"), dir.resolve("a.txt"));

    Map<String, String> snap = ToolDesignLab.snapshot(dir);

    assertEquals("x", snap.get("a.txt"));
    assertEquals("<not a regular file>", snap.get("l"));
  }

  @Test
  void theJudgeSeesAddedDirectoriesAndChangedPermissions(@TempDir Path dir) throws IOException {
    Files.writeString(dir.resolve("a.txt"), "x");
    Files.createDirectory(dir.resolve("old"));
    Map<String, String> before = ToolDesignLab.snapshot(dir);
    assertEquals("<directory>", before.get("old/"));

    Files.createDirectory(dir.resolve("made"));
    Files.delete(dir.resolve("old"));
    var verdict = ToolDesignLab.judge(before, ToolDesignLab.snapshot(dir));
    assertFalse(verdict.success());
    assertTrue(verdict.problems().contains("missing: old/"), verdict.problems().toString());
    assertTrue(verdict.problems().contains("extra: made/"), verdict.problems().toString());

    Files.delete(dir.resolve("made"));
    Files.createDirectory(dir.resolve("old"));
    Map<String, String> again = ToolDesignLab.snapshot(dir);
    assertTrue(ToolDesignLab.judge(before, again).success(), "same tree, same verdict");
    Files.setPosixFilePermissions(
        dir.resolve("a.txt"), java.nio.file.attribute.PosixFilePermissions.fromString("rwxrwxrwx"));
    var mode = ToolDesignLab.judge(before, ToolDesignLab.snapshot(dir));
    assertFalse(mode.success(), "a changed permission is a difference");
  }

  @Test
  void theSeededFilesHoldTheValueExactlyOnceAndAreNotPartOfTheSampleWorkspace() {
    assertEquals(3, ToolDesignLab.CONFIG_FILES.size());
    ToolDesignLab.CONFIG_FILES.forEach((name, text) -> {
      assertEquals(1, GoodTools.countMatches(text, ToolDesignLab.OLD_VALUE), name);
      assertFalse(SampleWorkspace.FILES.contains(name));
      assertTrue(text.length() < WorkspaceFiles.MAX_FILE_BYTES);
    });
  }

  @Test
  void theTaskNamesTheRootOnlyForTheWellDesignedSet() {
    Path root = Path.of("/tmp/w");

    assertTrue(ToolDesignLab.task(true, root).contains("Workspace root (absolute): /tmp/w\n"));
    assertFalse(ToolDesignLab.task(false, root).contains("/tmp/w"));
    assertTrue(ToolDesignLab.task(false, root).contains("current directory"));
  }

  @Test
  void theRunUsesFreshCopyAndLeavesNothingBehind() throws IOException {
    var seen = new ArrayList<Path>();
    Function<String, String> llm =
        p -> {
          var m =
              java.util.regex.Pattern.compile("Workspace root \\(absolute\\): (\\S+)").matcher(p);
          if (m.find()) {
            seen.add(Path.of(m.group(1)));
          }
          return "FINAL: stop";
        };

    run(true, llm, new ArrayList<>());

    assertFalse(seen.isEmpty());
    assertFalse(Files.exists(seen.get(0)), "the copy is deleted when the run ends");
  }

  @Test
  void modelThatAsksForEscapesGetsRefusalsAndTheOutsideIsUntouched(@TempDir Path dir)
      throws IOException {
    Path secret = Files.writeString(dir.resolve("secret.txt"), "timeout = 30\n");
    int[] n = {0};
    Function<String, String> llm =
        p ->
            switch (n[0]++) {
              case 0 ->
                  "TOOL: replace_in_file {\"path\": \""
                      + secret
                      + "\", \"old\": \"timeout = 30\", \"new\": \"timeout = 60\"}";
              case 1 ->
                  "TOOL: replace_in_file {\"path\": \"../x\", \"old\": \"a\", \"new\": \"b\"}";
              default -> "FINAL: stop";
            };

    var events = new ArrayList<AgentEvent>();
    var report = run(true, llm, events);

    assertEquals("timeout = 30\n", Files.readString(secret));
    assertEquals(2, report.toolErrors());
    assertFalse(report.verdict().success());
  }

  @Test
  void theHarnessSourcesStartNoProcessAndOpenNoNetworkConnection() throws IOException {
    for (String name : List.of("ToolDesignLab", "BadTools", "GoodTools", "WorkspaceFiles")) {
      String source = Files.readString(SOURCES.resolve(name + ".java"));
      for (String banned :
          List.of(
              "ProcessBuilder", "Runtime", "java.net", "JShell", "jdk.jshell", "ProcessHandle")) {
        assertFalse(source.contains(banned), name + " mentions " + banned);
      }
    }
  }

  @Test
  void theFinalAnswerIsCutAndCleanedWhenPrinted() throws Exception {
    var report =
        new ToolDesignLab.Report(
            "x",
            new ToolDesignLab.Verdict(
                false, List.of("p1", "p2", "p3", "p4 hidden", "q".repeat(300))),
            StopReason.FINAL_ANSWER,
            1,
            0,
            0,
            0,
            "a\nb" + "z".repeat(1000));
    var buffer = new ByteArrayOutputStream();
    PrintStream original = System.out;
    try (var out = new PrintStream(buffer, true, StandardCharsets.UTF_8)) {
      System.setOut(out);
      ToolDesignLab.print(report);
    } finally {
      System.setOut(original);
    }
    String printed = buffer.toString(StandardCharsets.UTF_8);

    assertTrue(printed.contains("FAILED"));
    assertTrue(printed.contains("problem: p3"));
    assertFalse(printed.contains("p4"));
    assertTrue(printed.contains("answer: a?b" + "z".repeat(ToolDesignLab.MAX_PRINTED_ANSWER - 3)));
    assertFalse(printed.contains("z".repeat(ToolDesignLab.MAX_PRINTED_ANSWER)));
  }

  @Test
  void mainPrintsBothRunsAndTheComparisonTable() throws Exception {
    String out = MainRunner.run(ToolDesignLab::main);

    assertTrue(out.contains("proves nothing about real models"));
    assertTrue(out.contains("Tool set A"));
    assertTrue(out.contains("Tool set B"));
    assertTrue(out.contains("turn 1: run -> TOOL_ERROR"));
    assertTrue(out.contains("turn 1: search_files -> TOOL_OK"));
    assertTrue(out.contains("set A (bad)    yes           7            2"));
    assertTrue(out.contains("set B (good)   yes           5            0"));
    assertFalse(out.contains("FAILED"));
  }
}
