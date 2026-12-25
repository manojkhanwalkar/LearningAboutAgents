package com.learning.agents.capstone;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.learning.agents.workflow.SagaWorkflow.StepException;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;

class PayablesLedgerTest {

  private static final LocalDate DUE = LocalDate.parse("2026-03-10");
  private final PayablesLedger ledger = new PayablesLedger();

  @Test
  void theRepeatedKeyReplaysTheFirstOutcome() throws StepException {
    String id = ledger.recordLiability("k1", "V", "V|A", 100);
    assertEquals(id, ledger.recordLiability("k1", "V", "V|A", 100));
    assertEquals(1, ledger.liabilities().size());
    assertEquals(id, ledger.resourceFor("k1"));
    assertNull(ledger.resourceFor("none"));
    String payment = ledger.schedulePayment("k2", id, DUE);
    assertEquals(payment, ledger.schedulePayment("k2", id, DUE));
    String notice = ledger.notifyVendor("k3", "V", "hi");
    assertEquals(notice, ledger.notifyVendor("k3", "V", "hi"));
    assertEquals(1, ledger.activePayments().size());
    assertEquals(1, ledger.notices().size());
  }

  @Test
  void anInvoiceCannotBeOwedTwiceUnderTwoKeysUntilTheFirstIsVoided() throws StepException {
    String id = ledger.recordLiability("k1", "V", "V|A", 100);
    assertThrows(StepException.class, () -> ledger.recordLiability("k2", "V", "V|A", 100));
    ledger.voidLiability(id);
    ledger.voidLiability(id);
    assertEquals(0, ledger.openLiabilityCents());
    ledger.recordLiability("k3", "V", "V|A", 100);
    assertEquals(100, ledger.openLiabilityCents());
  }

  @Test
  void amountsMustBePositiveAndBounded() {
    assertThrows(StepException.class, () -> ledger.recordLiability("a", "V", "V|A", 0));
    assertThrows(StepException.class, () -> ledger.recordLiability("b", "V", "V|B", -5));
    assertThrows(
        StepException.class,
        () -> ledger.recordLiability("c", "V", "V|C", PayablesLedger.MAX_AMOUNT_CENTS + 1));
  }

  @Test
  void thePaymentNeedsAnOpenLiabilityAndCanBeCancelled() throws StepException {
    assertThrows(StepException.class, () -> ledger.schedulePayment("p", "L-9", DUE));
    String id = ledger.recordLiability("k1", "V", "V|A", 100);
    ledger.voidLiability(id);
    assertThrows(StepException.class, () -> ledger.schedulePayment("p", id, DUE));
    assertThrows(StepException.class, () -> ledger.voidLiability("L-9"));
    assertThrows(StepException.class, () -> ledger.cancelPayment("P-9"));
    String open = ledger.recordLiability("k2", "V", "V|A", 100);
    String payment = ledger.schedulePayment("p2", open, DUE);
    ledger.cancelPayment(payment);
    ledger.cancelPayment(payment);
    assertTrue(ledger.activePayments().isEmpty());
  }

  @Test
  void schedulingCanBeMadeToFailForOneInvoice() throws StepException {
    ledger.failSchedulingFor("V|A");
    String id = ledger.recordLiability("k1", "V", "V|A", 100);
    assertThrows(StepException.class, () -> ledger.schedulePayment("p", id, DUE));
    String other = ledger.recordLiability("k2", "V", "V|B", 100);
    ledger.schedulePayment("p2", other, DUE);
  }

  @Test
  void everyCollectionIsCapped() throws StepException {
    for (int i = 0; i < PayablesLedger.MAX_ROWS; i++) {
      ledger.recordLiability("k" + i, "V", "V|" + i, 1);
      ledger.schedulePayment("p" + i, "L-" + (i + 1), DUE);
      ledger.notifyVendor("n" + i, "V", "x");
    }
    assertThrows(StepException.class, () -> ledger.recordLiability("x", "V", "V|x", 1));
    assertThrows(StepException.class, () -> ledger.schedulePayment("px", "L-1", DUE));
    assertThrows(StepException.class, () -> ledger.notifyVendor("nx", "V", "x"));
  }
}
