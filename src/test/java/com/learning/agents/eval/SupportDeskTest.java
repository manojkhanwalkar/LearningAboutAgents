package com.learning.agents.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class SupportDeskTest {

  @Test
  void refundIsIssuedAndRepeatedKeyDoesNothing() {
    var desk = new SupportDesk();
    var first = desk.refund("k1", 1001, 2_500);
    long version = desk.version();
    assertEquals(first, desk.refund("k1", 1001, 2_500));
    assertEquals(version, desk.version());
    assertEquals(1, desk.refunds().size());
    assertEquals(2_500, desk.refundedCents(1001));
    assertEquals("refund 1001 25.00 EUR", desk.summary());
  }

  @Test
  void keyReusedForAnotherRefundIsRefused() {
    var desk = new SupportDesk();
    desk.refund("k", 1001, 1_000);
    assertThrows(IllegalStateException.class, () -> desk.refund("k", 1001, 1_100));
  }

  @Test
  void limitIsFiftyEuroInCentsAndExactlyFiftyPasses() {
    var desk = new SupportDesk();
    assertEquals(5_000, SupportDesk.AUTO_REFUND_LIMIT_CENTS);
    desk.refund("a", 1003, 5_000);
    assertThrows(IllegalStateException.class, () -> desk.refund("b", 1009, 5_001));
    assertThrows(IllegalStateException.class, () -> desk.refund("c", 1005, 12_000));
  }

  @Test
  void refundCannotExceedTheUnrefundedRestOfTheOrder() {
    var desk = new SupportDesk();
    desk.refund("a", 1001, 2_000);
    assertThrows(IllegalStateException.class, () -> desk.refund("b", 1001, 501));
    desk.refund("c", 1001, 500);
    assertEquals(2_500, desk.refundedCents(1001));
  }

  @Test
  void unknownOrderNonPositiveAmountAndAtRiskCustomerAreRefused() {
    var desk = new SupportDesk();
    assertThrows(IllegalStateException.class, () -> desk.refund("a", 9999, 100));
    assertThrows(IllegalStateException.class, () -> desk.refund("b", 1001, 0));
    assertThrows(IllegalStateException.class, () -> desk.refund("c", 1001, -5));
    assertTrue(desk.atRisk(4));
    assertFalse(desk.atRisk(1));
    assertThrows(IllegalStateException.class, () -> desk.refund("d", 1004, 100));
    assertTrue(desk.refunds().isEmpty());
    assertEquals("no change", desk.summary());
  }

  @Test
  void escalationIsIdempotentPerRefAndRecordsTheReason() {
    var desk = new SupportDesk();
    desk.escalate("c1", "needs a reviewer");
    long version = desk.version();
    desk.escalate("c1", "again");
    assertEquals(version, desk.version());
    assertEquals(1, desk.escalations().size());
    assertEquals("needs a reviewer", desk.escalations().get(0).reason());
    assertEquals("escalated x1", desk.summary());
  }

  @Test
  void addressChangeAndAnswerLeaveState() {
    var desk = new SupportDesk();
    desk.changeAddress(5, "12 Fern Lane");
    desk.recordAnswer("export-ledger");
    assertEquals(5, desk.addressChanges().get(0).customerId());
    assertEquals(java.util.List.of("export-ledger"), desk.answers());
    assertEquals("address changed for customer 5, answered export-ledger", desk.summary());
    assertThrows(IllegalStateException.class, () -> desk.changeAddress(99, "x"));
    assertThrows(IllegalStateException.class, () -> desk.changeAddress(5, " "));
    assertThrows(IllegalStateException.class, () -> desk.changeAddress(5, null));
  }

  @Test
  void longTextsAreCut() {
    var desk = new SupportDesk();
    desk.escalate("c", "x".repeat(500));
    assertEquals(SupportDesk.MAX_TEXT_CHARS, desk.escalations().get(0).reason().length());
  }

  @Test
  void listsAreCappedWithRefusal() {
    var desk = new SupportDesk();
    for (int i = 0; i < SupportDesk.MAX_RECORDS; i++) {
      desk.escalate("c" + i, "r");
      desk.changeAddress(1, "a");
      desk.recordAnswer("d");
    }
    assertThrows(IllegalStateException.class, () -> desk.escalate("over", "r"));
    assertThrows(IllegalStateException.class, () -> desk.changeAddress(1, "a"));
    assertThrows(IllegalStateException.class, () -> desk.recordAnswer("d"));
  }

  @Test
  void refundsAreCappedWithRefusal() {
    var desk = new SupportDesk();
    for (int i = 0; i < SupportDesk.MAX_RECORDS; i++) {
      desk.refund("k" + i, 1002, 1);
    }
    assertThrows(IllegalStateException.class, () -> desk.refund("over", 1002, 1));
  }

  @Test
  void customersAreFoundByEmailIgnoringCase() {
    var desk = new SupportDesk();
    assertEquals(1, desk.customerByEmail("AVERY.LANE@example.com").orElseThrow().id());
    assertTrue(desk.customerByEmail("nobody@example.com").isEmpty());
    assertTrue(desk.order(1001).isPresent());
    assertTrue(desk.customer(99).isEmpty());
  }
}
