package com.learning.agents.workflow;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.learning.agents.fakes.FakeServices;
import com.learning.agents.fakes.ManualClock;
import com.learning.agents.integrations.HttpJson;
import com.learning.agents.workflow.OnboardingState.Kind;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import org.bsc.langgraph4j.CompiledGraph;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class HybridWorkflowTest {

  private final ManualClock clock = new ManualClock();
  private FakeServices fakes;
  @TempDir Path dir;

  @BeforeEach
  void start() {
    fakes = FakeServices.start(clock, Duration.ofDays(30));
  }

  @AfterEach
  void stop() {
    fakes.close();
  }

  private HybridWorkflow.Services services(Function<String, String> llm) {
    String token =
        fakes
            .tokenFor("engine", Set.of("calendar:write", "tasks:write", "equipment:write"))
            .accessToken();
    return new HybridWorkflow.Services(
        fakes.calendar().baseUri(),
        fakes.taskTracker().baseUri(),
        fakes.warehouse().baseUri(),
        new HttpJson(Duration.ofSeconds(5)),
        token,
        llm,
        clock,
        clock::advance);
  }

  private CompiledGraph<OnboardingState> graph(Function<String, String> llm) throws Exception {
    return HybridWorkflow.build(services(llm), HybridWorkflow.saver(dir));
  }

  private OnboardingState begin(CompiledGraph<OnboardingState> graph) throws Exception {
    return HybridWorkflow.start(graph, "Quinn Abbott", "quinn@example.com", "Backend engineer");
  }

  @Test
  void escalationFiresAtTheDeadlineAndNotBefore() throws Exception {
    var graph = graph(HybridWorkflow.placeholder());
    var state = begin(graph);
    assertEquals(OnboardingState.WAITING_LAPTOP, state.status());
    clock.advance(HybridWorkflow.LAPTOP_DEADLINE.minusMinutes(1));
    state = HybridWorkflow.resume(graph);
    assertFalse(state.escalated());
    assertEquals(0, fakes.taskTracker().items().size());
    clock.advance(Duration.ofMinutes(1));
    state = HybridWorkflow.resume(graph);
    assertTrue(state.escalated());
    assertEquals(1, fakes.taskTracker().items().size());
    assertTrue(fakes.taskTracker().items().get(0).title().contains("has not shipped"));
    clock.advance(Duration.ofDays(1));
    state = HybridWorkflow.resume(graph);
    assertEquals(1, fakes.taskTracker().items().size(), "IT is told once");
    assertEquals(1, state.steps().stream().filter(s -> s.step().equals("escalate_to_it")).count());
  }

  @Test
  void resumesAfterRestartWhileWaiting() throws Exception {
    var state = begin(graph(HybridWorkflow.placeholder()));
    String order = state.equipmentId();
    fakes.warehouse().ship(order);
    // A new program: new graph and saver objects, the same checkpoint directory.
    var restarted = graph(HybridWorkflow.placeholder());
    state = HybridWorkflow.resume(restarted);
    assertEquals(OnboardingState.WAITING_REVIEW, state.status());
    assertEquals("llm", state.planSource());
    state = HybridWorkflow.review(restarted, "approve");
    assertEquals(OnboardingState.DONE, state.status());
    assertEquals(3, state.answers().size());
    assertTrue(state.answers().get(0).contains("[platform-handbook]"));
    assertEquals(1, fakes.calendar().users().size(), "accounts were not created twice");
  }

  @Test
  void llmFailureFallsBackToTheTemplate() throws Exception {
    Function<String, String> broken =
        p -> {
          throw new IllegalStateException("model down");
        };
    var graph = graph(broken);
    var state = begin(graph);
    fakes.warehouse().ship(state.equipmentId());
    state = HybridWorkflow.resume(graph);
    assertEquals("template", state.planSource());
    assertEquals(HybridWorkflow.TEMPLATE_PLAN, state.plan());
    state = HybridWorkflow.review(graph, "approve");
    assertEquals(OnboardingState.DONE, state.status());
    assertTrue(state.answers().stream().allMatch(HybridWorkflow.FALLBACK_ANSWER::equals));
  }

  @Test
  void answerWithoutItsCitationFallsBack() throws Exception {
    Function<String, String> uncited =
        p -> p.contains("first-week plan") ? "PLAN:\n- a\n- b\n- c" : "Stand-up is at 09:30.";
    var graph = graph(uncited);
    var state = begin(graph);
    fakes.warehouse().ship(state.equipmentId());
    HybridWorkflow.resume(graph);
    state = HybridWorkflow.review(graph, "approve");
    assertEquals(
        List.of(
            HybridWorkflow.FALLBACK_ANSWER,
            HybridWorkflow.FALLBACK_ANSWER,
            HybridWorkflow.FALLBACK_ANSWER),
        state.answers());
    assertTrue(state.steps().getLast().outcome().startsWith("0 answered"));
  }

  @Test
  void unusableRepliesAreRefused() {
    assertThrows(IllegalStateException.class, () -> HybridWorkflow.usablePlan(null));
    assertThrows(IllegalStateException.class, () -> HybridWorkflow.usablePlan("Sure! Here it is"));
    assertThrows(
        IllegalStateException.class, () -> HybridWorkflow.usablePlan("PLAN:\n- one\n- two"));
    assertThrows(
        IllegalStateException.class,
        () -> HybridWorkflow.usablePlan("PLAN:\n" + "- day\n".repeat(8)));
    assertThrows(
        IllegalStateException.class,
        () -> HybridWorkflow.usablePlan("PLAN:\n- a\n- b\n- " + "x".repeat(2_000)));
    assertEquals("PLAN:\n- a\n- b\n- c", HybridWorkflow.usablePlan(" PLAN:\n- a\n- b\n- c "));
  }

  @Test
  void escalationFallsBackToTemplateMessage() throws Exception {
    Function<String, String> silent = p -> p.contains("message to IT") ? "  " : "x";
    var graph = graph(silent);
    begin(graph);
    clock.advance(HybridWorkflow.LAPTOP_DEADLINE);
    var state = HybridWorkflow.resume(graph);
    assertTrue(state.escalated());
    assertTrue(fakes.taskTracker().items().get(0).title().contains("is late; please chase it"));
    assertTrue(state.steps().stream().anyMatch(s -> s.outcome().startsWith("drafted by template")));
  }

  @Test
  void codeFailureRetriesThenStopsWithItsReason() throws Exception {
    fakes.calendar().faults().unavailable("/users", HybridWorkflow.CODE_ATTEMPTS);
    var state = begin(graph(HybridWorkflow.placeholder()));
    assertTrue(state.status().startsWith("stopped: create_accounts failed"), state.status());
    assertTrue(state.status().contains("503 after 3 attempts"), state.status());
    var step = state.steps().getLast();
    assertEquals(Kind.CODE, step.kind());
    assertEquals(2, step.retries());
    assertEquals(0, fakes.warehouse().ship("eq_1") ? 1 : 0, "no laptop was ordered");
  }

  @Test
  void codeStepRecoversWithinItsAttempts() throws Exception {
    fakes.calendar().faults().unavailable("/users", HybridWorkflow.CODE_ATTEMPTS - 1);
    var state = begin(graph(HybridWorkflow.placeholder()));
    assertEquals(OnboardingState.WAITING_LAPTOP, state.status());
    assertEquals(2, state.steps().get(0).retries());
  }

  @Test
  void clientErrorStopsWithoutRetrying() throws Exception {
    var state =
        HybridWorkflow.start(graph(HybridWorkflow.placeholder()), "Quinn", "", "Backend engineer");
    assertTrue(state.status().contains("answered 400"), state.status());
    assertEquals(0, state.steps().getLast().retries());
  }

  @Test
  void managerCanEditThePlanAndAnUnreviewedPlanWaits() throws Exception {
    var graph = graph(HybridWorkflow.placeholder());
    var state = begin(graph);
    fakes.warehouse().ship(state.equipmentId());
    HybridWorkflow.resume(graph);
    state = HybridWorkflow.resume(graph);
    assertEquals(OnboardingState.WAITING_REVIEW, state.status(), "no decision yet");
    state = HybridWorkflow.review(graph, "edit: PLAN:\n- Monday: meet the team");
    assertEquals("manager", state.planSource());
    assertTrue(state.plan().startsWith("PLAN:"));
  }

  @Test
  void stepTableHasEveryKind() throws Exception {
    var graph = graph(HybridWorkflow.placeholder());
    var state = begin(graph);
    clock.advance(Duration.ofDays(4));
    HybridWorkflow.resume(graph);
    fakes.warehouse().ship(state.equipmentId());
    HybridWorkflow.resume(graph);
    state = HybridWorkflow.review(graph, "approve");
    List<String> steps = state.steps().stream().map(OnboardingState.Step::step).toList();
    assertEquals(
        List.of(
            "create_accounts",
            "order_laptop",
            "escalate_to_it",
            "await_laptop",
            "draft_plan",
            "manager_review",
            "answer_questions"),
        steps);
    assertEquals(
        Set.of(Kind.CODE, Kind.LLM, Kind.HUMAN, Kind.WAIT),
        Set.copyOf(state.steps().stream().map(OnboardingState.Step::kind).toList()));
    assertEquals(4 * 24 * 60, state.steps().get(3).minutes());
  }

  @Test
  void retrievalPicksTheDocumentWithTheMostSharedWords() {
    assertEquals("on-call", HybridWorkflow.retrieve("When do I join the on-call rota?").getKey());
    assertEquals("dev-setup", HybridWorkflow.retrieve("How do I get VPN access?").getKey());
    assertNull(HybridWorkflow.retrieve("zebra"));
  }

  @Test
  void mainRunsTheWholeProcess() throws Exception {
    var out = new ByteArrayOutputStream();
    PrintStream old = System.out;
    System.setOut(new PrintStream(out, true, StandardCharsets.UTF_8));
    try {
      HybridWorkflow.main(new String[0]);
    } finally {
      System.setOut(old);
    }
    String text = out.toString(StandardCharsets.UTF_8);
    assertTrue(text.contains("Day 2: the program restarts"), text);
    assertTrue(text.contains("Day 3: waiting for the laptop (IT was told)"), text);
    assertTrue(text.contains("Day 4: waiting for the manager"), text);
    assertTrue(text.contains("Status: done"), text);
    assertTrue(text.contains("create_accounts    CODE"), text);
    assertTrue(text.contains("4.0 d"), text);
  }
}
