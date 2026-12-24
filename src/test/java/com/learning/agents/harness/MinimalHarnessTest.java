package com.learning.agents.harness;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.learning.agents.MainRunner;
import com.learning.agents.harness.core.AgentLoop;
import com.learning.agents.harness.core.Outcome;
import com.learning.agents.harness.core.StopReason;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class MinimalHarnessTest {

  private static Object call(String tool, Map<String, Object> args) throws Exception {
    return MinimalHarness.calculator().find(tool).orElseThrow().handler().run(args);
  }

  @Test
  void theCalculatorToolsReturnChapterTwosNumbers() throws Exception {
    assertEquals("100.0", call("multiply", Map.of("a", 12.5, "b", 8.0)));
    assertEquals("10.0", call("sqrt", Map.of("x", 100.0)));
    assertEquals("14.0", call("add", Map.of("a", 10.0, "b", 4.0)));
  }

  @Test
  void sqrtOfTheNegativeNumberAndOverflowAreErrors() {
    assertThrows(IllegalArgumentException.class, () -> call("sqrt", Map.of("x", -1.0)));
    assertThrows(ArithmeticException.class, () -> call("multiply", Map.of("a", 1e308, "b", 10.0)));
  }

  @Test
  void thePlaceholderSolvesTheTaskInFourTurns() {
    var events = new ArrayList<com.learning.agents.harness.core.AgentEvent>();
    var result =
        new AgentLoop(MinimalHarness.placeholder(), MinimalHarness.calculator(), events::add)
            .run(MinimalHarness.TASK);

    assertEquals(StopReason.FINAL_ANSWER, result.reason());
    assertEquals("The answer is 14.", result.answer());
    assertEquals(4, result.turns());
    assertEquals(4, result.modelCalls());
    assertEquals(3, result.toolRuns());
    assertEquals(Map.of(Outcome.TOOL_OK, 3, Outcome.FINAL, 1), result.outcomes());
    assertEquals(result.events(), events);
  }

  @Test
  void theRepeatingScriptTripsTheNoProgressStopAfterTwoRuns() {
    var result =
        new AgentLoop(MinimalHarness.repeating(), MinimalHarness.calculator(), e -> {})
            .run("Add 1 and 2.");

    assertEquals(StopReason.NO_PROGRESS, result.reason());
    assertEquals(2, result.toolRuns());
    assertEquals(3, result.turns());
  }

  @Test
  void mainPrintsTheTraceTheSideBySideCountsAndBothStops() throws Exception {
    String out = MainRunner.run(MinimalHarness::main);

    assertTrue(out.contains("stopped: FINAL_ANSWER, turns 4, model calls 4, tool runs 3"), out);
    assertTrue(out.contains("stopped: NO_PROGRESS, turns 3, model calls 3, tool runs 2"), out);
    assertTrue(out.contains("turn outcomes {TOOL_OK=3, FINAL=1} add up to 4 = turns 4"), out);
    assertTrue(out.contains("chapter 2 (AiServices)                      3            4"), out);
    assertTrue(out.contains("this loop (AgentLoop)                       3            4"), out);
    assertTrue(out.contains("answer: The answer is 14."), out);
    assertTrue(
        out.contains("#8 turn 3 REPLY_REJECTED tool=add args=20 chars outcome=NO_PROGRESS"), out);
  }

  @Test
  void theLiveTraceShowsSizesAndNeverArgumentOrResultText() throws Exception {
    String out = MainRunner.run(MinimalHarness::main);

    List<String> traceLines = out.lines().filter(l -> l.startsWith("  #")).toList();
    assertFalse(traceLines.isEmpty());
    for (String line : traceLines) {
      assertTrue(
          line.matches(
              "  #\\d+ turn \\d+ [A-Z_]+( tool=[a-z]+)?( args=\\d+ chars)?( result=\\d+ chars)?("
                  + " outcome=[A-Z_]+)?( reason=[A-Z_]+)? \\(\\d+ ms\\)"),
          line);
      assertFalse(line.contains("12.5") || line.contains("100.0"), line);
    }
  }

  @Test
  void taskFromTheCommandLineIsPrintedWithControlCharactersMasked() throws Exception {
    String esc = Character.toString(0x1B);
    String out = MainRunner.run(MinimalHarness::main, "hello" + esc + "[31m world");

    assertTrue(out.contains("Task: hello?[31m world"), out);
    assertFalse(out.contains(esc));
  }
}
