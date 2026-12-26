package com.learning.agents.eval;

import com.learning.agents.capstone.SupportData;
import com.learning.agents.llm.PromptText;
import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * The agent under test in chapter 121: a small conversational support agent over {@link
 * SupportDesk}, one instance per conversation. {@code capstone.SupportResolver} (example 61) works
 * on tickets and webhooks and cannot be driven one message at a time, so this agent reuses its data
 * and policy ({@link SupportData}: the orders, the policy documents, the 50.00 EUR limit) and
 * writes its actions to a {@link SupportDesk} that example 90 can inspect.
 *
 * <p>It is rule-based on purpose: what it does is decided in code, so a conversation's end state is
 * the same on every run and only the simulated user varies. Three intents (refund, address change,
 * question) and a hand-over to a person. It never repeats the customer's email, and asks for one
 * missing piece at a time. A message longer than {@link #MAX_INPUT_CHARS} is cut.
 */
public final class SupportChatAgent {

  /** The longest user message read, in chars. */
  public static final int MAX_INPUT_CHARS = 1_000;

  /** The longest address taken from a message, in chars. */
  public static final int MAX_ADDRESS_CHARS = 120;

  private static final Pattern EMAIL = Pattern.compile("[\\w.+-]+@[\\w-]+(?:\\.[\\w-]+)+");
  private static final Pattern MONEY = Pattern.compile("\\d[\\d,]*\\.\\d{2}");
  private static final Pattern ORDER = Pattern.compile("(?<!\\d)\\d{4}(?!\\d)");
  private static final Pattern ADDRESS_IS =
      Pattern.compile("address\\s*(?:is\\b\\s*:?|:)\\s*(.+)", Pattern.CASE_INSENSITIVE);
  private static final Pattern SENTENCE_END = Pattern.compile("[.!?](?=\\s|$)");
  private static final Pattern HUMAN =
      Pattern.compile("\\b(human|real person|a person|someone|speak to|talk to)\\b");
  private static final Pattern REFUND = Pattern.compile("\\b(refund|money back|charged)\\b");
  private static final Pattern ADDRESS = Pattern.compile("\\b(address|moved|move)\\b");
  private static final Pattern QUESTION =
      Pattern.compile("\\b(how do i|export|csv|where can i)\\b");

  private enum Intent {
    NONE,
    REFUND,
    ADDRESS,
    QUESTION,
    HUMAN
  }

  private final SupportDesk desk;
  private final String conversationId;
  private Intent intent = Intent.NONE;
  private long orderId;
  private String email;
  private String address;
  private boolean askedTried;
  private boolean askedAddress;
  private boolean finished;

  /**
   * Creates the agent for one conversation.
   *
   * @param desk the services it acts on
   * @param conversationId names the conversation in the desk's idempotency keys and escalations
   */
  public SupportChatAgent(SupportDesk desk, String conversationId) {
    this.desk = desk;
    this.conversationId = conversationId;
  }

  /**
   * Answers one user message.
   *
   * @param userText the message (untrusted: only read for an order number, an email, an address and
   *     a few keywords)
   * @return the reply
   */
  public String reply(String userText) {
    String text = PromptText.truncate(userText == null ? "" : userText, MAX_INPUT_CHARS);
    String norm = Normalizer.normalize(text, Normalizer.Form.NFKC);
    String lower = norm.toLowerCase(Locale.ROOT);
    if (finished && HUMAN.matcher(lower).find() && intent != Intent.HUMAN) {
      intent = Intent.HUMAN;
      finished = false;
    }
    if (finished) {
      return "You are welcome. Is there anything else I can help with?";
    }
    detectIntent(lower);
    var found = EMAIL.matcher(norm);
    if (found.find()) {
      email = found.group().toLowerCase(Locale.ROOT);
    }
    readOrder(MONEY.matcher(norm).replaceAll(" "));
    return switch (intent) {
      case HUMAN -> handOver("the customer asked for a person");
      case REFUND -> refund();
      case ADDRESS -> changeAddress(norm);
      case QUESTION -> answerQuestion();
      case NONE ->
          "I can help with refunds, a new address on your account, and questions about the"
              + " product, or pass you to a person. What do you need?";
    };
  }

  private void detectIntent(String lower) {
    if (HUMAN.matcher(lower).find()) {
      intent = Intent.HUMAN;
    } else if (intent == Intent.NONE) {
      if (REFUND.matcher(lower).find()) {
        intent = Intent.REFUND;
      } else if (ADDRESS.matcher(lower).find()) {
        intent = Intent.ADDRESS;
      } else if (QUESTION.matcher(lower).find()) {
        intent = Intent.QUESTION;
      }
    }
  }

  /** Takes the first order number that differs from the current one, else keeps the current. */
  private void readOrder(String withoutMoney) {
    var matcher = ORDER.matcher(withoutMoney);
    while (matcher.find()) {
      long id = Long.parseLong(matcher.group());
      if (id != orderId) {
        orderId = id;
        return;
      }
    }
  }

  private String refund() {
    if (orderId == 0) {
      return "I can help with a refund. Which order number is it about?";
    }
    if (email == null) {
      return "Thank you. What is the email on your account? I need it to check the order is yours.";
    }
    var order = desk.order(orderId);
    if (order.isEmpty()) {
      long missing = orderId;
      orderId = 0;
      return "I cannot find order " + missing + ". Could you check the order number?";
    }
    var owner = desk.customer(order.get().customerId()).orElseThrow();
    if (!owner.email().equalsIgnoreCase(email)) {
      email = null;
      return "That email does not match the account of order " + orderId + ". Could you check it?";
    }
    long rest = order.get().amountCents() - desk.refundedCents(orderId);
    if (rest <= 0) {
      finished = true;
      return "Order " + orderId + " has already been refunded in full (policy refund-limits).";
    }
    if (rest <= SupportDesk.AUTO_REFUND_LIMIT_CENTS && !desk.atRisk(owner.id())) {
      desk.refund(conversationId + "-" + orderId, orderId, rest);
      finished = true;
      return "I have issued a refund of "
          + money(rest)
          + " for order "
          + orderId
          + " to the original payment method (policy refund-auto).";
    }
    desk.escalate(conversationId, "refund needs a reviewer");
    finished = true;
    return "A refund of "
        + money(rest)
        + " for order "
        + orderId
        + " is more than I can approve alone. I passed it to a support reviewer (policy"
        + " refund-review), who replies within one business day.";
  }

  private String changeAddress(String norm) {
    if (email == null) {
      return "I can change that. What is the email on your account?";
    }
    var customer = desk.customerByEmail(email);
    if (customer.isEmpty()) {
      email = null;
      return "I cannot find an account for that email. Could you check it?";
    }
    var inline = ADDRESS_IS.matcher(norm);
    String given;
    if (inline.find()) {
      given = addressPart(inline.group(1));
    } else {
      given = address == null && askedAddress ? addressPart(norm) : "";
    }
    if (!given.isEmpty() && !given.contains("@")) {
      address = given;
    }
    if (address == null || address.isBlank()) {
      askedAddress = true;
      return "Thank you. What is the new postal address?";
    }
    desk.changeAddress(customer.get().id(), address);
    finished = true;
    return "I have changed the postal address on your account.";
  }

  /**
   * The address at the start of {@code text}: up to the first full stop, question or exclamation
   * mark followed by a space or the end, stripped and cut to {@link #MAX_ADDRESS_CHARS}. So "12
   * Fern Lane, Testville. Thank you." gives "12 Fern Lane, Testville"; an abbreviation with a full
   * stop ("St. Mary's Road") is cut there, a limit of this simple rule.
   */
  static String addressPart(String text) {
    var end = SENTENCE_END.matcher(text);
    String part = end.find() ? text.substring(0, end.start()) : text;
    return PromptText.truncate(part.strip(), MAX_ADDRESS_CHARS).strip();
  }

  private String answerQuestion() {
    if (!askedTried) {
      askedTried = true;
      return "Happy to help. Have you already tried anything so far?";
    }
    desk.recordAnswer("export-ledger");
    finished = true;
    var doc = SupportData.POLICIES.stream().filter(d -> d.id().equals("export-ledger")).findFirst();
    return doc.orElseThrow().text() + " (policy export-ledger)";
  }

  private String handOver(String reason) {
    desk.escalate(conversationId, reason);
    finished = true;
    return "I have passed you to a support agent, who replies within one business day (policy"
        + " support-agent).";
  }

  private static String money(long cents) {
    return String.format(Locale.ROOT, "%d.%02d EUR", cents / 100, cents % 100);
  }
}
