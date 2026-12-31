package com.learning.agents.harness;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.learning.agents.harness.TodoPlanningHarness.Outcome;
import com.learning.agents.harness.core.StopReason;
import com.learning.agents.harness.core.TodoLoop.TurnOutcome;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class TodoPlanningHarnessTest {

  private static Outcome with() {
    return TodoPlanningHarness.run(
        TodoPlanningHarness.placeholder(),
        true,
        TodoPlanningHarness.MAX_TURNS,
        TodoPlanningHarness.STALE_TURNS);
  }

  private static Outcome without() {
    return TodoPlanningHarness.run(
        TodoPlanningHarness.placeholderWithoutTodo(),
        false,
        TodoPlanningHarness.MAX_TURNS,
        TodoPlanningHarness.STALE_TURNS);
  }

  @Test
  void theRunWithTheToolCompletesEveryStep() {
    var run = with();
    assertEquals(10, run.stepsDone());
    assertEquals(StopReason.FINAL_ANSWER, run.result().reason());
    assertEquals(28, run.result().turns());
    assertEquals(1, run.result().reminders());
    assertEquals(1, run.result().count(TurnOutcome.TODO_REJECTED));
    assertEquals(11, run.result().count(TurnOutcome.TODO_CHANGED));
    assertTrue(run.result().list().stream().allMatch(i -> i.status().label().equals("done")));
    assertEquals(
        run.result().turns(),
        run.result().outcomes().values().stream().mapToInt(Integer::intValue).sum());
  }

  @Test
  void theReminderBringsTheDocsStepBack() {
    var log = with().result().log();
    var reminded = log.stream().filter(t -> t.reminded()).toList();
    assertEquals(1, reminded.size());
    assertEquals("replace_text", reminded.getFirst().tool());
    assertEquals(3, reminded.getFirst().staleBefore());
    assertEquals(24, reminded.getFirst().turn());
  }

  @Test
  void withoutTheToolTheScriptSkipsTheDocsStepAndSaysItIsDone() {
    var run = without();
    assertEquals(8, run.stepsDone());
    assertFalse(run.done().get(8));
    assertFalse(run.done().get(9));
    assertEquals(11, run.result().turns());
    assertEquals(0, run.result().reminders());
    assertTrue(run.result().answer().contains("everywhere"));
    assertTrue(run.files().get("docs/architecture.md").contains("OrderService"));
  }

  @Test
  void modelThatNeverGetsReminderKeepsWanderingUntilTheBudgetEnds() {
    var run = TodoPlanningHarness.run(TodoPlanningHarness.placeholder(), true, 30, 1_000);
    assertEquals(StopReason.MAX_TURNS, run.result().reason());
    assertEquals(30, run.result().turns());
    assertEquals(0, run.result().reminders());
    assertEquals(8, run.stepsDone());
  }

  @Test
  void theTurnBudgetBoundsBothRuns() {
    var a = TodoPlanningHarness.run(TodoPlanningHarness.placeholder(), true, 5, 3);
    var b = TodoPlanningHarness.run(TodoPlanningHarness.placeholderWithoutTodo(), false, 5, 3);
    assertEquals(5, a.result().turns());
    assertEquals(5, b.result().turns());
    assertEquals(StopReason.MAX_TURNS, a.result().reason());
  }

  @Test
  void theJudgeReadsTheProjectNotTheClaim() {
    assertEquals(
        0,
        TodoPlanningHarness.stepsDone(TodoPlanningHarness.project()).stream()
            .filter(d -> d)
            .count());
    var liar =
        TodoPlanningHarness.run(
            p -> "FINAL: Renamed OrderService to PurchaseService everywhere, all 10 steps.",
            true,
            5,
            3);
    assertEquals(0, liar.stepsDone());
    assertTrue(liar.result().answer().contains("all 10 steps"));
  }

  @Test
  void listFullOfDoneItemsDoesNotMakeStepsDone() {
    var liar =
        TodoPlanningHarness.run(
            p -> p.contains("```todo\n(empty)") ? TodoPlanningHarness.todo(10, false) : "FINAL: ok",
            true,
            5,
            3);
    assertEquals(TurnOutcome.TODO_REJECTED, liar.result().log().getFirst().outcome());
    assertEquals(0, liar.stepsDone());
  }

  @Test
  void theJudgeCountsStepOnlyWhenItsFilesAreFinal() {
    var files = TodoPlanningHarness.project();
    files.put("src/PurchaseService.java", files.remove("src/OrderService.java"));
    assertFalse(TodoPlanningHarness.stepsDone(files).get(0));
    files.put(
        "src/PurchaseService.java",
        files.get("src/PurchaseService.java").replace("OrderService", "PurchaseService"));
    assertTrue(TodoPlanningHarness.stepsDone(files).get(0));
    assertFalse(TodoPlanningHarness.stepsDone(files).get(9));
  }

  @Test
  void theToolsWorkOnTheProjectAndRefuseBadPaths() throws Exception {
    var files = TodoPlanningHarness.project();
    var registry = TodoPlanningHarness.tools(files);
    var move = registry.find("move_file").orElseThrow().handler();
    assertTrue(
        move.run(Map.of("from", "docs/architecture.md", "to", "docs/new.md"))
            .contains("docs/new.md"));
    assertTrue(files.containsKey("docs/new.md"));
    for (String to : List.of("../x", "/x", "bad name", "src/CheckoutJob.java")) {
      var from = Map.<String, Object>of("from", "docs/new.md", "to", to);
      try {
        move.run(from);
        throw new AssertionError("accepted " + to);
      } catch (IllegalArgumentException expected) {
        assertTrue(files.containsKey("docs/new.md"));
      }
    }
    var read = registry.find("read_file").orElseThrow().handler();
    assertTrue(read.run(Map.of("path", "config/services.properties")).contains("timeout"));
    var search = registry.find("search").orElseThrow().handler();
    assertTrue(search.run(Map.of("text", "OrderService")).contains("src/OrderService.java"));
    assertEquals("no file mentions it", search.run(Map.of("text", "zzz")));
    assertTrue(
        registry.find("list_files").orElseThrow().handler().run(Map.of()).contains("tests/"));
    var replace = registry.find("replace_text").orElseThrow().handler();
    for (var bad :
        List.of(
            Map.<String, Object>of("path", "nope", "from", "a", "to", "b"),
            Map.<String, Object>of("path", "config/services.properties", "from", "", "to", "b"),
            Map.<String, Object>of(
                "path", "config/services.properties", "from", "zzz", "to", "b"))) {
      try {
        replace.run(bad);
        throw new AssertionError("accepted " + bad);
      } catch (IllegalArgumentException expected) {
        assertTrue(files.get("config/services.properties").contains("OrderService"));
      }
    }
    try {
      read.run(Map.of("path", "nope"));
      throw new AssertionError("read a missing file");
    } catch (IllegalArgumentException expected) {
      assertTrue(true);
    }
  }

  @Test
  void ratioAndTurnLinesUseFixedFormat() {
    assertEquals("8/10 (80%)", TodoPlanningHarness.ratio(8, 10));
    assertEquals("0/0 (0%)", TodoPlanningHarness.ratio(0, 0));
    assertEquals("1/3 (33%)", TodoPlanningHarness.ratio(1, 3));
    var turn = with().result().log().get(23);
    assertTrue(TodoPlanningHarness.formatTurn(turn).contains("<- reminder after the list"));
    assertFalse(TodoPlanningHarness.formatTurn(with().result().log().get(0)).contains("<-"));
  }

  @Test
  void theTableComparesTheTwoRunsWithNumbersFromTheRuns() {
    var rows = TodoPlanningHarness.table(with(), without());
    assertEquals(8, rows.size());
    assertTrue(rows.get(1).contains("10/10 (100%)") && rows.get(1).contains("8/10 (80%)"));
    assertTrue(rows.get(2).contains("28") && rows.get(2).contains("11"));
    assertTrue(rows.get(5).contains("1"));
    assertEquals("reminders sent          1                 0", rows.get(6));
    assertEquals("todo writes rejected    1                 0", rows.get(5));
  }

  @Test
  void theJudgeChecksTheClassNameTheOldTestFileAndEveryPath() {
    var files = TodoPlanningHarness.project();
    files.remove("src/OrderService.java");
    files.put("src/PurchaseService.java", "// PurchaseService, no class here\n");
    assertFalse(TodoPlanningHarness.stepsDone(files).get(0));
    files.put("tests/PurchaseServiceTest.java", "class PurchaseServiceTest {}\n");
    assertFalse(TodoPlanningHarness.stepsDone(files).get(4));
    files.remove("tests/OrderServiceTest.java");
    assertTrue(TodoPlanningHarness.stepsDone(files).get(4));
    files.replaceAll((p, t) -> t.replace("OrderService", "PurchaseService"));
    files.put("docs/OrderService-notes.md", "nothing old in the text\n");
    assertFalse(TodoPlanningHarness.stepsDone(files).get(9));
    files.remove("docs/OrderService-notes.md");
    assertTrue(TodoPlanningHarness.stepsDone(files).get(9));
  }

  @Test
  void mainPrintsTheTraceTheStepsAndTheTable() {
    var out = new ByteArrayOutputStream();
    var saved = System.out;
    System.setOut(new PrintStream(out, true, StandardCharsets.UTF_8));
    try {
      TodoPlanningHarness.main(new String[0]);
    } finally {
      System.setOut(saved);
    }
    String text = out.toString(StandardCharsets.UTF_8);
    assertTrue(text.contains("<- reminder after the list"), text);
    assertTrue(text.contains("step  9 Update the docs page                     NOT done"), text);
    assertTrue(text.contains("steps done (code check) 10/10 (100%)"), text);
    assertTrue(text.contains("add up to 28"), text);
    assertTrue(text.contains("add up to 11"), text);
  }

  @Test
  void theScriptsPlayTheirStoryOnlyWhenTheReminderAppears() {
    String last = "<reply>" + TodoPlanningHarness.todo(8, true) + "</reply>";
    assertFalse(TodoPlanningHarness.hasReminder(last));
    assertEquals("", TodoPlanningHarness.lastReply("no replies"));
    assertEquals("", TodoPlanningHarness.lastReply("<reply>open"));
    assertEquals("a", TodoPlanningHarness.lastReply("<reply>x</reply><reply>a</reply> tail"));
    assertEquals(
        "FINAL: the script has ended",
        TodoPlanningHarness.placeholderWithoutTodo().apply("<reply>FINAL: x</reply>"));
  }

  @Test
  void theModelAnswerIsPrintedWithoutControlCharacters() {
    String hostile =
        "FINAL: a" + Character.toString(0x1B) + "b" + Character.toString(0x202E) + "c";
    var outcome = TodoPlanningHarness.run(p -> hostile, true, 3, 3);

    assertEquals("  model said: a?b?c", TodoPlanningHarness.modelSaid(outcome));
  }
}
