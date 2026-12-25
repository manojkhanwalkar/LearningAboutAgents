package com.learning.agents.harness;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.learning.agents.MainRunner;
import com.learning.agents.harness.HooksHarness.Workspace;
import com.learning.agents.harness.core.Hook;
import com.learning.agents.harness.core.HookedLoop.Kind;
import com.learning.agents.harness.core.HookedLoop.Step;
import com.learning.agents.harness.core.HookedLoop.Stop;
import com.learning.agents.harness.core.HookedLoop.TraceEntry;
import com.learning.agents.harness.core.HookedLoop.Verdict;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class HooksHarnessTest {

  private static HooksHarness.Session scripted(List<TraceEntry> sink) {
    return HooksHarness.run(HooksHarness.placeholder(), sink::add);
  }

  @Test
  void thePlaceholderIsDeniedBlockedAndThenFinishes() {
    var session = scripted(new ArrayList<>());
    var r = session.result();

    assertEquals(Stop.FINAL_ANSWER, r.stop());
    assertEquals("the rate is 0.10 and the tests pass.", r.answer());
    assertEquals(5, r.turns());
    assertEquals(
        Map.of(
            Step.DENIED, 1,
            Step.TOOL_OK, 2,
            Step.STOP_BLOCKED, 1,
            Step.FINAL, 1),
        r.steps());
    assertEquals(1, r.count(Verdict.DENY));
    assertEquals(1, r.count(Verdict.BLOCK));
    assertEquals(1, r.stopBlocks());
    assertEquals(0, r.count(Verdict.FAILED_OPEN) + r.count(Verdict.FAILED_CLOSED));
  }

  @Test
  void theFakeKeyIsNeverWrittenAndNeverEchoed() {
    var trace = new ArrayList<TraceEntry>();
    var session = scripted(trace);

    for (String content : session.workspace().snapshot().values()) {
      assertFalse(content.contains(HooksHarness.FAKE_KEY));
      assertFalse(content.contains("api_key"));
    }
    String everything = trace.toString() + session.audit() + session.result().answer();
    assertFalse(everything.contains("FAKE0123"), everything);
    assertTrue(
        trace.stream()
            .anyMatch(e ->
                e.verdict() == Verdict.DENY
                    && e.detail().contains("rule api-key-prefix")
                    && e.detail().contains("'content'")));
  }

  @Test
  void theWorkspaceEndsFormattedAndPassingTheTests() {
    var session = scripted(new ArrayList<>());

    assertEquals("rate=0.10\n", session.workspace().read(HooksHarness.CONFIG));
    assertEquals("tests: 1 run, 0 failed", HooksHarness.evaluate(session.workspace().snapshot()));
    assertTrue(session.workspace().testsAreFresh());
  }

  @Test
  void theAuditLogHoldsNamesAndSizesOnly() {
    var session = scripted(new ArrayList<>());

    assertEquals(
        List.of(
            "tool=write_file arg_chars=27 result_chars=14 error=false",
            "tool=run_tests arg_chars=0 result_chars=22 error=false"),
        session.audit());
    for (String line : session.audit()) {
      assertFalse(line.contains("rate=0.10"));
      assertFalse(line.contains(HooksHarness.CONFIG));
    }
  }

  @Test
  void theStopIsBlockedUntilTheTestsRanAfterTheLastChange() {
    var trace = new ArrayList<TraceEntry>();
    scripted(trace);

    var stopEntries =
        trace.stream().filter(e -> e.point() == Hook.Point.STOP).map(TraceEntry::verdict).toList();
    assertEquals(List.of(Verdict.BLOCK, Verdict.ALLOW), stopEntries);
  }

  @Test
  void testsThatRanBeforeAnEditDoNotCount() {
    var workspace = new Workspace();
    var gate = HooksHarness.testsGate(workspace);

    assertInstanceOf(Hook.Block.class, decide(gate));
    workspace.markTested();
    assertInstanceOf(Hook.Allow.class, decide(gate));
    workspace.write("x.txt", "edit");
    assertInstanceOf(Hook.Block.class, decide(gate));
    workspace.markTested();
    assertInstanceOf(Hook.Allow.class, decide(gate));
  }

  private static Hook.Decision decide(Hook hook) {
    try {
      return hook.handler().handle(new Hook.Stop("done"));
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  @Test
  void theFormatterTouchesOnlyTrailingBlanks() {
    assertEquals("a\nb c\n\td", HooksHarness.trimTrailingBlanks("a  \nb c \t\n\td  "));
    assertEquals("a\r\nb", HooksHarness.trimTrailingBlanks("a \r\nb "));
    assertEquals("  indented\tinside", HooksHarness.trimTrailingBlanks("  indented\tinside"));
    assertEquals("", HooksHarness.trimTrailingBlanks(" \t "));
    assertEquals("a  b\n\n", HooksHarness.trimTrailingBlanks("a  b  \n\n"));
    String other = "x;y=1, \"q\"" + Character.toString(0xA0) + "\n";
    assertEquals(other, HooksHarness.trimTrailingBlanks(other));
  }

  @Test
  void theFormatterIgnoresOtherToolsErrorsAndMissingFiles() throws Exception {
    var workspace = new Workspace();
    var formatter = HooksHarness.formatter(workspace);
    var args = Map.<String, Object>of("path", "nope.txt");

    assertInstanceOf(
        Hook.Allow.class,
        formatter.handler().handle(new Hook.AfterTool("run_tests", args, "r", false)));
    assertInstanceOf(
        Hook.Allow.class,
        formatter.handler().handle(new Hook.AfterTool("write_file", args, "r", true)));
    assertInstanceOf(
        Hook.Allow.class,
        formatter.handler().handle(new Hook.AfterTool("write_file", args, "r", false)));
    var clean = Map.<String, Object>of("path", HooksHarness.CONFIG);
    assertInstanceOf(
        Hook.Allow.class,
        formatter.handler().handle(new Hook.AfterTool("write_file", clean, "r", false)));
  }

  @Test
  void theScannerChecksEveryStringArgumentAndAllowsCleanOnes() throws Exception {
    var scanner = HooksHarness.secretScanner();
    String key = HooksHarness.FAKE_KEY;

    var asPath =
        (Hook.Deny)
            scanner.handler().handle(new Hook.BeforeTool("write_file", Map.of("path", key)));
    assertFalse(asPath.reason().contains(key));
    assertInstanceOf(
        Hook.Allow.class,
        scanner
            .handler()
            .handle(new Hook.BeforeTool("write_file", Map.of("path", "a.txt", "n", 5L))));
  }

  @Test
  void theToolsRefuseBadPathsAndRunTestsIsPure() {
    var workspace = new Workspace();
    var write = HooksHarness.writeFile(workspace);

    for (String path : List.of("../x", "/etc/passwd", "a..b", "A.txt", "")) {
      var validated = write.validate("{\"path\": \"" + path + "\", \"content\": \"x\"}");
      assertTrue(validated.ok());
      assertThrows(IllegalArgumentException.class, () -> write.handler().run(validated.args()));
    }
    assertEquals("rate=0.15\n", workspace.read(HooksHarness.CONFIG));
    assertEquals(
        HooksHarness.evaluate(workspace.snapshot()), HooksHarness.evaluate(workspace.snapshot()));
    assertTrue(HooksHarness.evaluate(workspace.snapshot()).contains("1 failed"));
  }

  @Test
  void formatEntryShowsEveryKind() {
    var entries = new ArrayList<TraceEntry>();
    scripted(entries);

    var kinds = entries.stream().map(TraceEntry::kind).distinct().toList();
    assertTrue(
        kinds.containsAll(List.of(Kind.TURN, Kind.HOOK, Kind.TOOL, Kind.REJECTED, Kind.STOPPED)));
    for (TraceEntry e : entries) {
      String line = HooksHarness.formatEntry(e);
      assertFalse(line.isBlank());
      assertFalse(line.contains("\n"));
    }
    assertEquals("turn 1", HooksHarness.formatEntry(entries.get(0)));
  }

  @Test
  void mainPrintsTheTraceAndTheCounters() throws Exception {
    String out = MainRunner.run(HooksHarness::main);

    assertTrue(out.contains("secret_scanner"), out);
    assertTrue(out.contains("DENY"), out);
    assertTrue(out.contains("tests_gate"), out);
    assertTrue(out.contains("BLOCK"), out);
    assertTrue(out.contains("stopped FINAL_ANSWER"), out);
    assertTrue(out.contains("turn steps"), out);
    assertTrue(out.contains("workspace holds a credential-looking string: false"), out);
    assertFalse(out.contains("FAKE0123"), out);
    assertFalse(out.contains("<result>"), out);
  }

  @Test
  void cancelledFormatterLeavesTheWorkspaceAlone() throws Exception {
    var workspace = new Workspace();
    workspace.write(HooksHarness.CONFIG, "rate=0.10   \n");
    var formatter = HooksHarness.formatter(workspace);
    var args = Map.<String, Object>of("path", HooksHarness.CONFIG);
    Thread.currentThread().interrupt();
    try {
      assertInstanceOf(
          Hook.Allow.class,
          formatter.handler().handle(new Hook.AfterTool("write_file", args, "r", false)));
    } finally {
      Thread.interrupted();
    }
    assertEquals("rate=0.10   \n", workspace.read(HooksHarness.CONFIG));
  }

  @Test
  void replaceWritesOnlyOverTheExpectedContent() {
    var workspace = new Workspace();
    workspace.markTested();

    assertFalse(workspace.replace(HooksHarness.CONFIG, "newer text", "stale"));
    assertEquals("rate=0.15\n", workspace.read(HooksHarness.CONFIG));
    assertTrue(workspace.testsAreFresh(), "a refused replace is not a change");
    assertFalse(workspace.replace("missing.txt", "x", "y"));
    assertTrue(workspace.replace(HooksHarness.CONFIG, "rate=0.15\n", "rate=0.10\n"));
    assertEquals("rate=0.10\n", workspace.read(HooksHarness.CONFIG));
    assertFalse(workspace.testsAreFresh());
  }
}
