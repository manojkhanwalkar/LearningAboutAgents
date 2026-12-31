package com.learning.agents.harness;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.learning.agents.harness.ShapedTools.Mode;
import com.learning.agents.harness.core.AgentLoop;
import com.learning.agents.harness.core.StopReason;
import com.learning.agents.ops.ObservedLlm;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

class ToolResultShapingTest {

  private static ToolResultShaping.Report run(Mode mode, Function<String, String> llm) {
    return ToolResultShaping.runOnce(mode.name(), mode, llm, e -> {});
  }

  @Test
  void rawResultsLeadTheScriptToTheDecoy() {
    var r = run(Mode.RAW, ToolResultShaping.placeholder());

    assertFalse(r.success());
    assertEquals(StopReason.FINAL_ANSWER, r.reason());
    assertEquals("A-100", r.answer());
    assertEquals(2, r.turns());
    assertEquals(1, r.cutByLoop());
    assertTrue(r.largestResultChars() > AgentLoop.MAX_RESULT_CHARS);
  }

  @Test
  void shapedResultsLetTheScriptFollowTheHintToTheAnswer() {
    var r = run(Mode.SHAPED, ToolResultShaping.placeholder());

    assertTrue(r.success());
    assertEquals("B-742", r.answer());
    assertEquals(4, r.turns());
    assertEquals(0, r.cutByLoop());
    assertTrue(r.largestResultChars() <= ResultShaper.DEFAULT.maxChars());
  }

  @Test
  void contextTokensPerTurnAddUpToTheRunTotal() {
    for (Mode mode : Mode.values()) {
      var r = run(mode, ToolResultShaping.placeholder());

      assertEquals(r.turns(), r.contextTokens().size());
      assertEquals(r.turns(), r.resultChars().size());
      int sum = 0;
      for (int t : r.contextTokens()) {
        sum += t;
      }
      assertEquals(sum, r.totalTokens());
      assertEquals(r.contextTokens().stream().max(Integer::compare).orElseThrow(), r.peakTokens());
      assertTrue(r.contextTokens().get(1) > r.contextTokens().get(0));
    }
  }

  @Test
  void contextTokensOfEachTurnAreTheEstimateOfThatTurnsPrompt() {
    for (Mode mode : Mode.values()) {
      var prompts = new ArrayList<String>();
      var script = ToolResultShaping.placeholder();
      var r =
          run(
              mode,
              p -> {
                prompts.add(p);
                return script.apply(p);
              });

      assertEquals(
          prompts.stream().map(ObservedLlm::estimateTokens).toList(),
          r.contextTokens(),
          mode.name());
    }
  }

  @Test
  void successIsJudgedFromTheAnswerNotFromTheClaim() {
    assertTrue(ToolResultShaping.judge(StopReason.FINAL_ANSWER, "B-742"));
    assertTrue(ToolResultShaping.judge(StopReason.FINAL_ANSWER, "The order is B-742."));
    assertFalse(ToolResultShaping.judge(StopReason.FINAL_ANSWER, "SUCCESS, the task is done"));
    assertFalse(ToolResultShaping.judge(StopReason.FINAL_ANSWER, "A-100"));
    assertFalse(ToolResultShaping.judge(StopReason.FINAL_ANSWER, "A-100 or B-742"));
    assertFalse(ToolResultShaping.judge(StopReason.FINAL_ANSWER, "B-7421"));
    assertFalse(ToolResultShaping.judge(StopReason.MAX_TURNS, "B-742"));
    assertFalse(
        ToolResultShaping.judge(StopReason.FINAL_ANSWER, "B-742" + " ".repeat(1_200) + "A-100"));
    assertFalse(ToolResultShaping.judge(StopReason.FINAL_ANSWER, null));
  }

  @Test
  void modelThatClaimsSuccessWithoutReadingFails() {
    var r = run(Mode.SHAPED, p -> "FINAL: I have solved it, all done.");

    assertFalse(r.success());
    assertEquals(1, r.turns());
  }

  @Test
  void ratiosHandleZero() {
    assertEquals("n/a", ToolResultShaping.ratio(5, 0));
    assertEquals("0/10 (0%)", ToolResultShaping.ratio(0, 10));
    assertEquals("1/3 (33%)", ToolResultShaping.ratio(1, 3));
    assertEquals("2/3 (67%)", ToolResultShaping.ratio(2, 3));
    assertEquals("5/5 (100%)", ToolResultShaping.ratio(5, 5));
  }

  @Test
  void theSampleDataHasTheDecoyTheFailureAndTheRepeats() {
    List<String> lines = ResultShaper.splitLines(ToolResultShaping.sampleLog());

    assertEquals(ToolResultShaping.LOG_LINES, lines.size());
    assertTrue(lines.get(2).contains("order=A-100"));
    assertTrue(lines.get(23).contains("declined order=B-742"));
    assertEquals(30, lines.stream().filter(l -> l.endsWith("heartbeat ok")).count());
    assertEquals(1, lines.stream().filter(l -> l.contains("declined")).count());
    assertEquals(
        List.of("app.log", "crash.dump", "empty.log"),
        List.copyOf(ToolResultShaping.sampleData().logs().keySet()));
  }

  @Test
  void mainPrintsBothRunsAndTheRulesWithoutPromptText() {
    var buffer = new ByteArrayOutputStream();
    PrintStream saved = System.out;
    System.setOut(new PrintStream(buffer, true, StandardCharsets.UTF_8));
    try {
      ToolResultShaping.main(new String[] {"ignored"});
    } finally {
      System.setOut(saved);
    }
    String out = buffer.toString(StandardCharsets.UTF_8);

    assertTrue(out.contains("proves nothing about real models"));
    assertTrue(out.contains("FAILED: judged from the final answer by code"));
    assertTrue(out.contains("success: judged from the final answer by code"));
    assertTrue(out.contains("shaped/raw: total tokens"));
    assertTrue(out.contains("page_token=pg-1001"));
    assertFalse(out.contains("<task>"));
    assertFalse(out.contains("<result>"));
  }

  @Test
  void anAnswerWithSecondIdPastTheReplyCapIsNotSuccess() {
    var report =
        run(
            Mode.values()[0],
            p ->
                p.contains("is over 4000 chars")
                    ? "FINAL: unknown"
                    : "FINAL: B-742" + " ".repeat(4_100) + "A-100");

    assertFalse(report.success());
  }
}
