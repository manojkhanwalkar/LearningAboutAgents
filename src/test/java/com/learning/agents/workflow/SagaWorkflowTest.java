package com.learning.agents.workflow;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.learning.agents.fakes.FakeServices;
import com.learning.agents.fakes.ManualClock;
import com.learning.agents.workflow.SagaWorkflow.Result;
import com.learning.agents.workflow.SagaWorkflow.SagaLog;
import com.learning.agents.workflow.SagaWorkflow.Status;
import com.learning.agents.workflow.SagaWorkflow.Step;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SagaWorkflowTest {

  private final ManualClock clock = new ManualClock();
  private final AtomicInteger proposals = new AtomicInteger();
  private FakeServices fakes;
  private String token;
  @TempDir Path dir;

  @BeforeEach
  void start() {
    fakes = FakeServices.start(clock);
    token =
        fakes
            .tokenFor(
                "f", Set.of("stock:write", "charges:write", "shipping:write", "messages:write"))
            .accessToken();
  }

  @AfterEach
  void stop() {
    fakes.close();
  }

  private List<Step> steps() {
    return SagaWorkflow.fulfilment(fakes, token, 1001, 7);
  }

  private SagaWorkflow saga(List<Step> steps, Function<String, String> llm, int crashAfter) {
    Function<String, String> counted =
        p -> {
          proposals.incrementAndGet();
          return llm.apply(p);
        };
    return new SagaWorkflow(
        "order-1001",
        steps,
        new SagaLog(dir.resolve("saga.log")),
        counted,
        clock::advance,
        crashAfter);
  }

  private List<Step> onlyCarrier(String carrier) {
    var s = steps();
    return List.of(
        s.get(0), s.get(1), SagaWorkflow.withOptions(s.get(2), List.of(carrier)), s.get(3));
  }

  private static List<String> compensated(Result result) {
    return result.events().stream()
        .filter(e -> e.contains(" COMPENSATED "))
        .map(e -> e.substring(0, e.indexOf(' ')))
        .toList();
  }

  @Test
  void successRunsEveryStepOnce() {
    var result = saga(steps(), SagaWorkflow.placeholder(), -1).run();
    assertEquals(Status.COMPLETED, result.status());
    assertEquals(99, fakes.warehouse().stock("FS-LEDGER"));
    assertEquals(1, fakes.billing().charges().size());
    assertEquals(1, fakes.crm().messages().size());
    assertEquals(0, proposals.get());
    var again = saga(steps(), SagaWorkflow.placeholder(), -1).run();
    assertEquals(Status.COMPLETED, again.status());
    assertEquals(1, fakes.billing().charges().size(), "a finished saga does not run again");
  }

  @Test
  void compensationRunsInReverse() {
    fakes.warehouse().carrierDown("carrier-a", true);
    var result = saga(onlyCarrier("carrier-a"), SagaWorkflow.placeholder(), -1).run();
    assertEquals(Status.COMPENSATED, result.status());
    assertEquals(List.of("charge_card", "reserve_stock"), compensated(result));
    assertEquals(100, fakes.warehouse().stock("FS-LEDGER"));
    assertEquals("refunded", fakes.billing().charges().get("ch_1").get("status"));
    assertEquals(0, proposals.get(), "no alternative to propose");
  }

  @Test
  void everyStepAndCompensationIsIdempotent() throws Exception {
    List<Step> s = steps();
    String rsv = s.get(0).run().apply("", "k-r");
    assertEquals(rsv, s.get(0).run().apply("", "k-r"));
    assertEquals(99, fakes.warehouse().stock("FS-LEDGER"));
    String charge = s.get(1).run().apply("", "k-c");
    assertEquals(charge, s.get(1).run().apply("", "k-c"));
    assertEquals(1, fakes.billing().charges().size());
    String shipment = s.get(2).run().apply("carrier-a", "k-s");
    assertEquals(shipment, s.get(2).run().apply("carrier-a", "k-s"));
    assertEquals(1, fakes.warehouse().shipmentStatus().size());
    s.get(3).run().apply("", "k-m");
    s.get(3).run().apply("", "k-m");
    assertEquals(1, fakes.crm().messages().size());
    for (int i = 0; i < 2; i++) {
      s.get(0).compensate().apply(rsv, "u-r");
      s.get(1).compensate().apply(charge, "u-c");
      s.get(2).compensate().apply(shipment, "u-s");
    }
    assertEquals(100, fakes.warehouse().stock("FS-LEDGER"), "released once");
    assertEquals("refunded", fakes.billing().charges().get(charge).get("status"));
    assertEquals("cancelled", fakes.warehouse().shipmentStatus().get(shipment));
  }

  @Test
  void crashDuringCompensationResumesWhereItStopped() {
    fakes.warehouse().carrierDown("carrier-a", true);
    var crashing = saga(onlyCarrier("carrier-a"), SagaWorkflow.placeholder(), 1);
    assertThrows(SagaWorkflow.SimulatedCrashException.class, crashing::run);
    assertEquals(99, fakes.warehouse().stock("FS-LEDGER"), "the reservation is not released yet");
    assertEquals("refunded", fakes.billing().charges().get("ch_1").get("status"));
    var resumed = saga(onlyCarrier("carrier-a"), SagaWorkflow.placeholder(), -1).run();
    assertEquals(Status.COMPENSATED, resumed.status());
    assertTrue(resumed.events().get(0).contains("resumed from the log: COMPENSATING"));
    assertEquals(List.of("reserve_stock"), compensated(resumed), "the refund is not repeated");
    assertEquals(100, fakes.warehouse().stock("FS-LEDGER"));
  }

  @Test
  void crashMidForwardResumesWithoutRedoingFinishedSteps() {
    var s = steps();
    var crashOnce = new AtomicInteger();
    Step shipping =
        new Step(
            "book_shipping",
            s.get(2).options(),
            (option, key) -> {
              if (crashOnce.getAndIncrement() == 0) {
                throw new IllegalStateException("process died");
              }
              return s.get(2).run().apply(option, key);
            },
            s.get(2).compensate());
    List<Step> withCrash = List.of(s.get(0), s.get(1), shipping, s.get(3));
    assertThrows(IllegalStateException.class, () -> saga(withCrash, p -> "", -1).run());
    var resumed = saga(withCrash, p -> "", -1).run();
    assertEquals(Status.COMPLETED, resumed.status());
    assertTrue(resumed.events().stream().noneMatch(e -> e.startsWith("reserve_stock")));
    assertTrue(resumed.events().stream().noneMatch(e -> e.startsWith("charge_card")));
    assertEquals(99, fakes.warehouse().stock("FS-LEDGER"));
  }

  @Test
  void recoveryIsLimited() {
    for (String c : List.of("carrier-a", "carrier-b", "carrier-c")) {
      fakes.warehouse().carrierDown(c, true);
    }
    Function<String, String> eager =
        p -> p.contains("[carrier-a, carrier-b]") ? "TRY: carrier-c" : "TRY: carrier-b";
    var result = saga(steps(), eager, -1).run();
    assertEquals(Status.COMPENSATED, result.status());
    assertEquals(SagaWorkflow.MAX_RECOVERIES, result.recoveries());
    assertEquals(SagaWorkflow.MAX_RECOVERIES, proposals.get());
    assertTrue(result.events().contains("the agent proposes carrier-c"));
    assertEquals(
        3, result.events().stream().filter(e -> e.startsWith("book_shipping FAILED")).count());
  }

  @Test
  void disallowedProposalIsRefused() {
    fakes.warehouse().carrierDown("carrier-a", true);
    fakes.warehouse().carrierDown("carrier-b", true);
    var result = saga(steps(), SagaWorkflow.placeholder(), -1).run();
    assertEquals(Status.COMPENSATED, result.status());
    assertTrue(
        result.events().stream().anyMatch(e -> e.startsWith("refused proposal drone-express")),
        result.events().toString());
    assertEquals(0, fakes.warehouse().shipmentStatus().size(), "no booking with a drone");
  }

  @Test
  void repeatedProposalIsRefusedAndGiveUpCompensates() {
    fakes.warehouse().carrierDown("carrier-a", true);
    var repeat = saga(steps(), p -> "TRY: carrier-a", -1).run();
    assertTrue(repeat.events().stream().anyMatch(e -> e.startsWith("refused proposal carrier-a")));
    assertEquals(Status.COMPENSATED, repeat.status());
  }

  @Test
  void giveUpOrBrokenModelCompensates(@TempDir Path other) {
    fakes.warehouse().carrierDown("carrier-a", true);
    var result = saga(steps(), p -> "GIVE UP", -1).run();
    assertTrue(result.events().contains("the agent gave up on book_shipping"));
    var broken =
        new SagaWorkflow(
            "order-2",
            steps(),
            new SagaLog(other.resolve("s.log")),
            p -> {
              throw new IllegalStateException("down");
            },
            clock::advance,
            -1);
    assertEquals(Status.COMPENSATED, broken.run().status());
  }

  @Test
  void failedRefundNeedsAttentionWithOpenItems() {
    fakes.warehouse().carrierDown("carrier-c", true);
    fakes.billing().faults().unavailable("/charges/", SagaWorkflow.COMPENSATION_ATTEMPTS);
    var result = saga(onlyCarrier("carrier-c"), SagaWorkflow.placeholder(), -1).run();
    assertEquals(Status.NEEDS_ATTENTION, result.status());
    assertEquals(
        List.of(
            "reserve_stock (rsv_1) is done: undo it by hand",
            "charge_card (ch_1) is compensation failed: undo it by hand"),
        result.openItems());
    assertTrue(result.events().stream().anyMatch(e -> e.contains("(attempt 3 of 3)")));
    var again = saga(onlyCarrier("carrier-c"), SagaWorkflow.placeholder(), -1).run();
    assertEquals(Status.NEEDS_ATTENTION, again.status());
    assertEquals(result.openItems(), again.openItems());
  }

  @Test
  void compensationRetriesThenSucceeds() {
    fakes.warehouse().carrierDown("carrier-c", true);
    fakes.billing().faults().unavailable("/charges/", SagaWorkflow.COMPENSATION_ATTEMPTS - 1);
    var result = saga(onlyCarrier("carrier-c"), SagaWorkflow.placeholder(), -1).run();
    assertEquals(Status.COMPENSATED, result.status());
  }

  @Test
  void badSagaIdAndLongLogAreRefused() throws Exception {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new SagaWorkflow("../x", steps(), new SagaLog(dir.resolve("x")), p -> "", d -> {}, -1));
    Path log = dir.resolve("long.log");
    Files.writeString(log, "{\"saga\":\"RUNNING\"}\n".repeat(SagaWorkflow.MAX_LOG_LINES + 1));
    assertThrows(IllegalStateException.class, () -> new SagaLog(log).read());
  }

  @Test
  void mainRunsTheFourSagas() throws Exception {
    var out = new ByteArrayOutputStream();
    PrintStream old = System.out;
    System.setOut(new PrintStream(out, true, StandardCharsets.UTF_8));
    try {
      SagaWorkflow.main(new String[0]);
    } finally {
      System.setOut(old);
    }
    String text = out.toString(StandardCharsets.UTF_8);
    assertTrue(text.contains("=> COMPLETED, recoveries 0"), text);
    assertTrue(text.contains("=> COMPLETED, recoveries 1"), text);
    assertTrue(text.contains("refused proposal drone-express"), text);
    assertTrue(text.contains("=> COMPENSATED, recoveries 2"), text);
    assertTrue(text.contains("=> NEEDS_ATTENTION"), text);
    assertTrue(text.contains("OPEN: charge_card"), text);
  }
}
