package com.learning.agents.capstone;

import com.learning.agents.workflow.SagaWorkflow.StepException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * A small accounts-payable ledger that stands in for the billing system in {@link
 * InvoiceProcessing}: liabilities (what the company owes), scheduled payments and vendor notices.
 * Money is {@code long} cents. Every write takes an idempotency key and replays its first outcome,
 * so a saga step that runs twice changes nothing; at most one open liability exists per invoice
 * key, so an invoice can never be owed twice. Every collection is capped.
 */
public final class PayablesLedger {

  /** The most rows of each kind kept; a write beyond that is refused. */
  public static final int MAX_ROWS = 10_000;

  /** The largest amount one liability may hold, in cents. */
  public static final long MAX_AMOUNT_CENTS = 100_000_000_000L;

  /** Whether a liability still counts. */
  public enum Status {
    /** Owed. */
    OPEN,
    /** Reversed by a compensation. */
    VOIDED
  }

  /**
   * What the company owes a vendor.
   *
   * @param id the ledger id
   * @param vendorId the vendor
   * @param invoiceKey the normalised vendor and invoice number
   * @param amountCents the amount in cents
   * @param status open or voided
   */
  public record Liability(
      String id, String vendorId, String invoiceKey, long amountCents, Status status) {}

  /**
   * A scheduled payment.
   *
   * @param id the ledger id
   * @param liabilityId what it pays
   * @param dueDate when it is paid
   * @param cancelled true after a compensation
   */
  public record Payment(String id, String liabilityId, LocalDate dueDate, boolean cancelled) {}

  private final Map<String, String> replays = new HashMap<>();
  private final Map<String, Liability> liabilities = new LinkedHashMap<>();
  private final Map<String, Payment> payments = new LinkedHashMap<>();
  private final List<String> notices = new ArrayList<>();
  private final Set<String> failingInvoices = new HashSet<>();
  private final Set<String> failingVoids = new HashSet<>();

  /** Makes scheduling a payment for this invoice key fail, to show a saga undoing itself. */
  public synchronized void failSchedulingFor(String invoiceKey) {
    failingInvoices.add(invoiceKey);
  }

  /** Makes voiding a liability for this invoice key fail, to show a compensation that fails. */
  public synchronized void failVoidFor(String invoiceKey) {
    failingVoids.add(invoiceKey);
  }

  /**
   * Records a liability.
   *
   * @return the liability id (the same one when {@code key} was used before)
   * @throws StepException when the amount is not positive or too large, the ledger is full, or the
   *     invoice is already owed under another key
   */
  public synchronized String recordLiability(
      String key, String vendorId, String invoiceKey, long amountCents) throws StepException {
    String replay = replays.get(key);
    if (replay != null) {
      return replay;
    }
    if (amountCents <= 0 || amountCents > MAX_AMOUNT_CENTS) {
      throw new StepException("the amount is out of range");
    }
    if (liabilities.size() >= MAX_ROWS) {
      throw new StepException("the ledger is full");
    }
    boolean owed =
        liabilities.values().stream()
            .anyMatch(l -> l.status() == Status.OPEN && l.invoiceKey().equals(invoiceKey));
    if (owed) {
      throw new StepException("this invoice is already recorded as owed");
    }
    String id = "L-" + (liabilities.size() + 1);
    liabilities.put(id, new Liability(id, vendorId, invoiceKey, amountCents, Status.OPEN));
    replays.put(key, id);
    return id;
  }

  /** Reverses a liability; safe to repeat. */
  public synchronized void voidLiability(String id) throws StepException {
    Liability l = liabilities.get(id);
    if (l == null) {
      throw new StepException("no such liability");
    }
    if (failingVoids.contains(l.invoiceKey())) {
      throw new StepException("the ledger is closed for corrections");
    }
    liabilities.put(
        id, new Liability(l.id(), l.vendorId(), l.invoiceKey(), l.amountCents(), Status.VOIDED));
  }

  /**
   * Schedules the payment of an open liability.
   *
   * @throws StepException when the liability is not open, the ledger is full, or scheduling is set
   *     to fail for the invoice
   */
  public synchronized String schedulePayment(String key, String liabilityId, LocalDate dueDate)
      throws StepException {
    String replay = replays.get(key);
    if (replay != null) {
      return replay;
    }
    Liability l = liabilities.get(liabilityId);
    if (l == null || l.status() != Status.OPEN) {
      throw new StepException("the liability is not open");
    }
    if (failingInvoices.contains(l.invoiceKey())) {
      throw new StepException("the payment run is not accepting payments");
    }
    if (payments.size() >= MAX_ROWS) {
      throw new StepException("the ledger is full");
    }
    String id = "P-" + (payments.size() + 1);
    payments.put(id, new Payment(id, liabilityId, dueDate, false));
    replays.put(key, id);
    return id;
  }

  /** Cancels a scheduled payment; safe to repeat. */
  public synchronized void cancelPayment(String id) throws StepException {
    Payment p = payments.get(id);
    if (p == null) {
      throw new StepException("no such payment");
    }
    payments.put(id, new Payment(p.id(), p.liabilityId(), p.dueDate(), true));
  }

  /** Tells a vendor its invoice is scheduled; the first call with a key counts. */
  public synchronized String notifyVendor(String key, String vendorId, String text)
      throws StepException {
    String replay = replays.get(key);
    if (replay != null) {
      return replay;
    }
    if (notices.size() >= MAX_ROWS) {
      throw new StepException("the ledger is full");
    }
    notices.add(vendorId + ": " + text);
    String id = "N-" + notices.size();
    replays.put(key, id);
    return id;
  }

  /** The resource an earlier call with this key created, or null. */
  public synchronized String resourceFor(String key) {
    return replays.get(key);
  }

  /** Every liability, voided ones too. */
  public synchronized List<Liability> liabilities() {
    return List.copyOf(liabilities.values());
  }

  /** The total of the open liabilities, in cents. */
  public synchronized long openLiabilityCents() {
    return liabilities.values().stream()
        .filter(l -> l.status() == Status.OPEN)
        .mapToLong(Liability::amountCents)
        .sum();
  }

  /** The payments that are still scheduled. */
  public synchronized List<Payment> activePayments() {
    return payments.values().stream().filter(p -> !p.cancelled()).toList();
  }

  /** Every vendor notice sent. */
  public synchronized List<String> notices() {
    return List.copyOf(notices);
  }
}
