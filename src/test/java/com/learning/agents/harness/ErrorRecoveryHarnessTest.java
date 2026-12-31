package com.learning.agents.harness;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.learning.agents.MainRunner;
import com.learning.agents.harness.core.RecoveringLoop;
import com.learning.agents.harness.core.RecoveringLoop.Failure;
import com.learning.agents.harness.core.RecoveringLoop.Resolution;
import com.learning.agents.harness.core.RecoveringLoop.Step;
import com.learning.agents.harness.core.RecoveringLoop.Stop;
import java.util.List;
import org.junit.jupiter.api.Test;

class ErrorRecoveryHarnessTest {

  private static List<Failure> failures(RecoveringLoop.Result r) {
    return r.incidents().stream().map(RecoveringLoop.Incident::failure).toList();
  }

  @Test
  void thePlaceholderMakesTheThreeMistakesThenFinishes() {
    var r = ErrorRecoveryHarness.mistakes(ErrorRecoveryHarness.placeholder());

    assertEquals(Stop.FINAL_ANSWER, r.stop());
    assertEquals("A widget costs 12.50.", r.answer());
    assertEquals(
        List.of(Failure.UNPARSEABLE, Failure.UNKNOWN_TOOL, Failure.INVALID_ARGS), failures(r));
    assertEquals(5, r.turns());
    assertEquals(1, r.retries());
    assertEquals(1, r.toolRuns());
  }

  @Test
  void theFaultScenarioRecoversTheIdempotentTimeoutAndNeverRerunsTheOther() {
    var r = ErrorRecoveryHarness.faults(ErrorRecoveryHarness.faultScript());

    assertEquals(
        List.of(Failure.EMPTY_REPLY, Failure.TOOL_EXCEPTION, Failure.TIMEOUT, Failure.TIMEOUT),
        failures(r));
    assertEquals(Resolution.RECOVERED, r.incidents().get(2).resolution());
    assertEquals(Resolution.NOT_RETRIED_UNSAFE, r.incidents().get(3).resolution());
    assertEquals(4, r.toolRuns());
    assertEquals(2, r.retries());
  }

  @Test
  void theBreakerScenarioNudgesOpensAndRefuses() {
    var r = ErrorRecoveryHarness.breaker(ErrorRecoveryHarness.breakerScript());

    assertEquals(List.of("fetch_report"), r.openedTools());
    assertEquals(3, r.toolRuns());
    assertEquals(1, r.steps().get(Step.BREAKER_OPEN));
    assertTrue(failures(r).contains(Failure.REPEATED_CALL));
  }

  @Test
  void everyReadToolOfTheSampleIsIdempotent() {
    for (var tool :
        java.util.List.of(
            ErrorRecoveryHarness.getPrice(),
            ErrorRecoveryHarness.lookupStock(),
            ErrorRecoveryHarness.fetchReport())) {
      assertTrue(tool.idempotent(), tool.name());
    }
  }

  @Test
  void everyFailureHasHandlerName() {
    for (Failure f : Failure.values()) {
      assertFalse(ErrorRecoveryHarness.handler(f).isBlank());
    }
  }

  @Test
  void mainPrintsTheTablesAndTheTotals() throws Exception {
    String out = MainRunner.run(ErrorRecoveryHarness::main);

    assertTrue(
        out.contains(
            "stopped FINAL_ANSWER: turns 5/12 (one model call each), tool runs 1, retries 1/6"),
        out);
    assertTrue(out.contains("not re-run: outcome unknown"), out);
    assertTrue(out.contains("breakers opened: [fetch_report]"), out);
    assertTrue(out.contains("TIMEOUT"), out);
    assertTrue(out.contains("1/2 (50%)"), out);
    assertTrue(out.contains("incidents in total: 13"), out);
  }

  @Test
  void theOutputHoldsNoPromptOrErrorText() throws Exception {
    String out = MainRunner.run(ErrorRecoveryHarness::main);

    assertFalse(out.contains("injected failure"), out);
    assertFalse(out.contains("injected timeout"), out);
    assertFalse(out.contains("<result>"), out);
    assertFalse(out.contains("Exception:"), out);
  }

  @Test
  void ratesPrintNotApplicableForZero() {
    assertEquals("n/a", ErrorRecoveryHarness.ratio(0, 0));
  }
}
