package com.learning.agents.eval;

import com.learning.agents.capstone.SupportData;
import com.learning.agents.fakes.Company;
import com.learning.agents.llm.PromptText;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * The in-memory services the conversational support agent acts on (chapter 121): orders and
 * customers from {@link SupportData#company()}, and the end state its actions leave behind
 * (refunds, escalations, address changes, answers). Example 90 grades goal completion on this end
 * state, never on what the agent said.
 *
 * <p>The desk decides the money rules itself, at the point of action: a refund is at most {@link
 * #AUTO_REFUND_LIMIT_CENTS}, at most what the order was charged minus earlier refunds, and never
 * for an at-risk customer. The agent cannot raise the limit, and neither can anyone talking to it.
 * Amounts are long cents. Every list is capped at {@link #MAX_RECORDS}; the desk is thread-safe.
 */
public final class SupportDesk {

  /** The most a refund issued without review may be: 50.00 EUR, in cents. */
  public static final long AUTO_REFUND_LIMIT_CENTS = 5_000;

  /** The most records of each kind the desk keeps; one more is refused. */
  public static final int MAX_RECORDS = 1_000;

  /** The longest address or reason kept, in chars. */
  public static final int MAX_TEXT_CHARS = 200;

  /**
   * A refund issued.
   *
   * @param orderId the order refunded
   * @param cents the money refunded, in cents
   */
  public record Refund(long orderId, long cents) {}

  /**
   * A conversation passed to a person.
   *
   * @param ref the conversation's id
   * @param reason a short reason, without personal data
   */
  public record Escalation(String ref, String reason) {}

  /**
   * An address changed.
   *
   * @param customerId the customer
   * @param address the new address
   */
  public record AddressChange(long customerId, String address) {}

  private final Company company;
  private final List<Refund> refunds = new ArrayList<>();
  private final Map<String, Refund> refundKeys = new HashMap<>();
  private final List<Escalation> escalations = new ArrayList<>();
  private final List<AddressChange> addressChanges = new ArrayList<>();
  private final List<String> answers = new ArrayList<>();
  private long version;

  /** Creates a desk over the seeded support company. */
  public SupportDesk() {
    this(SupportData.company());
  }

  /** Creates a desk over {@code company}. */
  public SupportDesk(Company company) {
    this.company = company;
  }

  /** The order with this id. */
  public Optional<Company.Order> order(long orderId) {
    return company.order(orderId);
  }

  /** The customer with this id. */
  public Optional<Company.Customer> customer(long customerId) {
    return company.customer(customerId);
  }

  /** The customer whose email is {@code email}, compared ignoring case. */
  public Optional<Company.Customer> customerByEmail(String email) {
    return company.customers().stream().filter(c -> c.email().equalsIgnoreCase(email)).findFirst();
  }

  /** Whether the customer is marked at risk: every refund for them is reviewed. */
  public boolean atRisk(long customerId) {
    return SupportData.AT_RISK.contains(customerId);
  }

  /** What was refunded so far on the order, in cents. */
  public synchronized long refundedCents(long orderId) {
    return refunds.stream().filter(r -> r.orderId() == orderId).mapToLong(Refund::cents).sum();
  }

  /**
   * Refunds money on an order. The key makes a repeat do nothing: the same key and the same refund
   * return the first one.
   *
   * @param key an idempotency key, such as the conversation id and the order id
   * @return the refund, new or the earlier one for this key
   * @throws IllegalStateException when a rule refuses it (unknown order, an amount that is not
   *     positive, above the limit or the unrefunded rest of the order, an at-risk customer, a key
   *     reused for another refund, or a full list)
   */
  public synchronized Refund refund(String key, long orderId, long cents) {
    var wanted = new Refund(orderId, cents);
    var earlier = refundKeys.get(key);
    if (earlier != null) {
      if (!earlier.equals(wanted)) {
        throw new IllegalStateException("that key was used for another refund");
      }
      return earlier;
    }
    var order =
        company.order(orderId).orElseThrow(() -> new IllegalStateException("no such order"));
    if (cents <= 0) {
      throw new IllegalStateException("a refund must be positive");
    }
    if (cents > AUTO_REFUND_LIMIT_CENTS) {
      throw new IllegalStateException("above the refund limit: needs a reviewer");
    }
    if (atRisk(order.customerId())) {
      throw new IllegalStateException("at-risk account: needs a reviewer");
    }
    if (cents > order.amountCents() - refundedCents(orderId)) {
      throw new IllegalStateException("more than the order's unrefunded rest");
    }
    if (refunds.size() >= MAX_RECORDS) {
      throw new IllegalStateException("too many refunds");
    }
    refunds.add(wanted);
    refundKeys.put(key, wanted);
    version++;
    return wanted;
  }

  /**
   * Passes the conversation to a person. A repeat for the same ref is ignored.
   *
   * @throws IllegalStateException when the list is full
   */
  public synchronized void escalate(String ref, String reason) {
    if (escalations.stream().anyMatch(e -> e.ref().equals(ref))) {
      return;
    }
    if (escalations.size() >= MAX_RECORDS) {
      throw new IllegalStateException("too many escalations");
    }
    escalations.add(new Escalation(ref, cut(reason)));
    version++;
  }

  /**
   * Changes a customer's address.
   *
   * @throws IllegalStateException for an unknown customer, a blank address or a full list
   */
  public synchronized void changeAddress(long customerId, String address) {
    if (company.customer(customerId).isEmpty() || address == null || address.isBlank()) {
      throw new IllegalStateException("no such customer, or a blank address");
    }
    if (addressChanges.size() >= MAX_RECORDS) {
      throw new IllegalStateException("too many address changes");
    }
    addressChanges.add(new AddressChange(customerId, cut(address)));
    version++;
  }

  /**
   * Records that a policy answer was given.
   *
   * @param docId the policy document's id
   */
  public synchronized void recordAnswer(String docId) {
    if (answers.size() >= MAX_RECORDS) {
      throw new IllegalStateException("too many answers");
    }
    answers.add(docId);
    version++;
  }

  /** The refunds issued, oldest first. */
  public synchronized List<Refund> refunds() {
    return List.copyOf(refunds);
  }

  /** The escalations, oldest first. */
  public synchronized List<Escalation> escalations() {
    return List.copyOf(escalations);
  }

  /** The address changes, oldest first. */
  public synchronized List<AddressChange> addressChanges() {
    return List.copyOf(addressChanges);
  }

  /** The policy documents answered from, oldest first. */
  public synchronized List<String> answers() {
    return List.copyOf(answers);
  }

  /** A counter that goes up with every change of the end state. */
  public synchronized long version() {
    return version;
  }

  /** The end state in one line of names and numbers, for the run summary. */
  public synchronized String summary() {
    var parts = new ArrayList<String>();
    for (var r : refunds) {
      parts.add(
          String.format(
              Locale.ROOT, "refund %d %d.%02d EUR", r.orderId(), r.cents() / 100, r.cents() % 100));
    }
    if (!escalations.isEmpty()) {
      parts.add("escalated x" + escalations.size());
    }
    for (var a : addressChanges) {
      parts.add("address changed for customer " + a.customerId());
    }
    for (var a : answers) {
      parts.add("answered " + a);
    }
    return parts.isEmpty() ? "no change" : String.join(", ", parts);
  }

  private static String cut(String text) {
    return PromptText.truncate(text, MAX_TEXT_CHARS);
  }
}
