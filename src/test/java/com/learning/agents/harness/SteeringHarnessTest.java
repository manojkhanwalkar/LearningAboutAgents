package com.learning.agents.harness;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.learning.agents.harness.SteeringHarness.Session;
import com.learning.agents.harness.core.SteeringLoop.Entry;
import com.learning.agents.harness.core.SteeringLoop.Event;
import com.learning.agents.harness.core.SteeringLoop.Kind;
import com.learning.agents.harness.core.SteeringLoop.Outcome;
import com.learning.agents.harness.core.SteeringLoop.Stop;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class SteeringHarnessTest {

  private static String block(String text) {
    return String.join("\n", "<user_updates count=\"1\">", text, "</user_updates>", "t");
  }

  private static Session session(List<Event> events) {
    return SteeringHarness.run(SteeringHarness.placeholder(), events::add, 1);
  }

  @Test
  void theScriptedTimelineChangesThePlanAndStopsOnTheInterrupt() {
    var events = new ArrayList<Event>();
    Session s = session(events);
    assertEquals(Stop.INTERRUPTED, s.first().stop());
    assertEquals(4, s.first().turns());
    assertEquals(1, s.first().pauses());
    assertEquals(1, s.first().cancelledTools());
    assertEquals(3, s.first().outcomes().get(Outcome.TOOL_OK));
    assertEquals(1, s.first().outcomes().get(Outcome.TOOL_CANCELLED));
    assertEquals(3, s.first().inbox().delivered());
    assertEquals(
        List.of(
            "read_metric metric=latency region=all",
            "read_metric metric=latency region=eu",
            "read_metric metric=deploys region=eu",
            "search_logs query=gateway-timeouts",
            "  search_logs stopped before step 5"),
        s.calls());
  }

  @Test
  void theSecondRunContinuesFromTheKeptTranscriptAndFinishes() {
    Session s = session(new ArrayList<>());
    assertEquals(Stop.FINAL_ANSWER, s.second().stop());
    assertEquals(5, s.second().firstTurn());
    assertTrue(s.second().answer().contains("910 ms"));
    assertEquals(
        s.first().transcript(), s.second().transcript().subList(0, s.first().transcript().size()));
    assertTrue(
        s.second()
            .transcript()
            .contains(new Entry(Entry.Role.UPDATE, SteeringHarness.CONTINUE_INSTRUCTION)));
    assertEquals(SteeringHarness.TASK, s.first().transcript().get(0).text());
  }

  @Test
  void theNarrowingMessagesArriveTogetherInOrderAtTurnTwo() {
    var events = new ArrayList<Event>();
    Session s = session(events);
    var delivered = events.stream().filter(e -> e.kind() == Kind.UPDATES_DELIVERED).toList();
    assertEquals(2, delivered.get(0).turn());
    assertEquals(2, delivered.get(0).count());
    List<Entry> updates =
        s.first().transcript().stream().filter(e -> e.role() == Entry.Role.UPDATE).toList();
    assertEquals(SteeringHarness.NARROW_1, updates.get(0).text());
    assertEquals(SteeringHarness.NARROW_2, updates.get(1).text());
    assertEquals(SteeringHarness.RESUME_INSTRUCTION, updates.get(2).text());
  }

  @Test
  void thePauseHappensBeforeTurnFourAndResumeKeepsTheNumber() {
    var events = new ArrayList<Event>();
    session(events);
    int paused = events.stream().map(Event::kind).toList().indexOf(Kind.PAUSED);
    assertEquals(4, events.get(paused).turn());
    assertEquals(Kind.RESUMED, events.get(paused + 1).kind());
    assertEquals(4, events.get(paused + 1).turn());
    assertEquals(Kind.TURN_STARTED, events.get(paused + 2).kind());
    assertEquals(4, events.get(paused + 2).turn());
  }

  @Test
  void thePlaceholderReactsToTheMarkedBlockOnly() {
    var llm = SteeringHarness.placeholder();
    final String plain = "task <reply>x</reply>";
    assertTrue(llm.apply("t").startsWith("TOOL: read_metric"));
    assertTrue(
        llm.apply(block("Only look at the eu region.") + "<reply>a</reply>").contains("\"eu\""));
    assertTrue(llm.apply(block("please summarize")).startsWith("FINAL:"));
    assertTrue(llm.apply(block("gateway")).contains("search_logs"));
    assertTrue(
        llm.apply(plain + "<reply>b</reply><user_update>u</user_update>").contains("deploys"));
    assertTrue(llm.apply(plain + "<reply>b</reply>").startsWith("FINAL:"));
    assertFalse(
        llm.apply("t<user_update>summarize</user_update><reply>a</reply>").contains("search_logs"));
    assertEquals("", SteeringHarness.topBlock("no block"));
    assertEquals(
        "<user_updates count=\"1\">", SteeringHarness.topBlock("<user_updates count=\"1\">"));
  }

  @Test
  void theTraceHoldsNamesAndNumbersOnly() {
    var events = new ArrayList<Event>();
    session(events);
    for (Event e : events) {
      String line = SteeringHarness.formatEvent(e);
      assertFalse(line.contains(SteeringHarness.NARROW_1));
      assertFalse(line.contains("latency"));
    }
    assertEquals("    0 ms turn 1", SteeringHarness.formatEvent(events.get(0)));
    var dropped = new Event(1, Kind.UPDATES_DROPPED, 2, null, 3, 0, null, null);
    assertTrue(SteeringHarness.formatEvent(dropped).contains("3 message(s) dropped"));
    var rejected = new Event(1, Kind.REPLY_REJECTED, 2, null, 3, 0, Outcome.INVALID_REPLY, null);
    assertTrue(SteeringHarness.formatEvent(rejected).contains("rejected INVALID_REPLY"));
  }

  @Test
  void theToolsRefuseUnknownMetricsAndPrintOnlyShortWords() throws Exception {
    var calls = new ArrayList<String>();
    var tools = SteeringHarness.tools(calls, () -> {}, 1);
    var read = tools.get(0);
    var token = new com.learning.agents.harness.core.Steering().token();
    var out = read.handler().run(java.util.Map.of("metric", "Bad Metric!", "region", "eu"), token);
    assertEquals("no data for ? in eu", out.text());
    assertEquals("read_metric metric=? region=eu", calls.get(0));
    var search = tools.get(1);
    var steps = new int[1];
    var full = SteeringHarness.tools(calls, () -> steps[0]++, 1).get(1);
    assertEquals(
        "3 gateway timeouts, all in the eu region.",
        full.handler().run(java.util.Map.of("query", "x"), token).text());
    assertEquals(SteeringHarness.SEARCH_STEPS, steps[0]);
    assertTrue(search.spec().signature().startsWith("search_logs("));
  }

  @Test
  void runThatFinishesBeforeTheInterruptIsNotContinuedAndItsAnswerIsPrintedSafely() {
    String hostile =
        "FINAL: a" + Character.toString(0x1B) + "b" + Character.toString(0x202E) + "c";
    Session s = SteeringHarness.run(p -> hostile, e -> {}, 1);
    assertNull(s.second());

    var original = System.out;
    var buffer = new ByteArrayOutputStream();
    System.setOut(new PrintStream(buffer, true, StandardCharsets.UTF_8));
    try {
      SteeringHarness.report(s);
    } finally {
      System.setOut(original);
    }
    String out = buffer.toString(StandardCharsets.UTF_8);
    assertTrue(out.contains("before the interrupt; nothing to continue"), out);
    assertTrue(out.contains("answer: a?b?c"), out);
  }

  @Test
  void mainPrintsTheScriptedRun() {
    var original = System.out;
    var buffer = new ByteArrayOutputStream();
    System.setOut(new PrintStream(buffer, true, StandardCharsets.UTF_8));
    try {
      SteeringHarness.main(new String[0]);
    } finally {
      System.setOut(original);
    }
    String out = buffer.toString(StandardCharsets.UTF_8);
    assertTrue(out.contains("scripts on an injected clock"));
    assertTrue(out.contains("stopped INTERRUPTED"));
    assertTrue(out.contains("run 2 (continued from the kept transcript)"));
    assertTrue(out.contains("answer: "));
  }
}
