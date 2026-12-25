package com.learning.agents.capstone;

import com.learning.agents.fakes.FakeServices;
import com.learning.agents.fakes.Json;
import com.learning.agents.integrations.HttpJson;
import com.learning.agents.integrations.ResilientApiClient;
import com.learning.agents.integrations.ResilientApiClient.ToolErrorException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * The only door from the support resolver to the outside services (chapter 93): seven calls, each
 * with a fixed method and path, each sent through a client that holds a token with just the scopes
 * that call needs. A model cannot add a call, because no path comes from model text; ids are
 * numbers or validated tickets ids. Retries, backoff and {@code Retry-After} live in the {@link
 * ResilientApiClient} (the one retry layer); the refund carries an idempotency key.
 */
public final class SupportGateway {

  /** The calls the resolver may make, and nothing else. */
  public enum Route {
    /** Reads a ticket. */
    TICKET("GET", "/tickets/{id}"),
    /** Reads a customer from the CRM. */
    CUSTOMER("GET", "/customers/{id}"),
    /** Reads an order from billing. */
    ORDER("GET", "/orders/{id}"),
    /** Refunds part of an order. */
    REFUND("POST", "/refunds"),
    /** Sends the customer a message. */
    MESSAGE("POST", "/customers/{id}/messages"),
    /** Adds a note to a ticket. */
    NOTE("POST", "/tickets/{id}/notes"),
    /** Tags a ticket. */
    TAGS("POST", "/tickets/{id}/tags");

    private final String method;
    private final String template;

    Route(String method, String template) {
      this.method = method;
      this.template = template;
    }

    /** The route as {@code METHOD /path/{id}}, the form {@link #calls()} records. */
    public String key() {
      return method + " " + template;
    }
  }

  /**
   * A ticket as the ticketing system holds it.
   *
   * @param customerId the customer who wrote it (the system's value, not the text's)
   * @param subject the ticket text, untrusted
   */
  public record Ticket(long customerId, String subject) {}

  /**
   * An order as billing holds it.
   *
   * @param id the order id
   * @param customerId the customer who paid
   * @param amountCents what was charged
   * @param currency the charge's currency
   * @param refundedCents what was refunded so far
   */
  public record Order(
      long id, long customerId, long amountCents, String currency, long refundedCents) {}

  private static final Pattern TICKET_ID = Pattern.compile("[A-Za-z0-9_-]{1,40}");

  /** The most calls kept in the call list. */
  public static final int MAX_CALLS = 10_000;

  private final ResilientApiClient ticketing;
  private final ResilientApiClient crm;
  private final ResilientApiClient billingRead;
  private final ResilientApiClient billingWrite;
  private final List<String> calls = new ArrayList<>();

  /**
   * Creates the gateway over four clients, each with its own token.
   *
   * @param ticketing a client with {@code tickets:read} and {@code tickets:write}
   * @param crm a client with {@code customers:read} and {@code messages:write}
   * @param billingRead a client with {@code orders:read}
   * @param billingWrite a client with {@code refunds:write}
   */
  public SupportGateway(
      ResilientApiClient ticketing,
      ResilientApiClient crm,
      ResilientApiClient billingRead,
      ResilientApiClient billingWrite) {
    this.ticketing = ticketing;
    this.crm = crm;
    this.billingRead = billingRead;
    this.billingWrite = billingWrite;
  }

  /**
   * A gateway over the fake services, with a least-privilege token per client.
   *
   * @param sleeper waits out backoffs; a test passes the manual clock's advance
   */
  public static SupportGateway forFakes(FakeServices fakes, Consumer<Duration> sleeper) {
    var http = new HttpJson(Duration.ofSeconds(5));
    var random = new Random(7);
    return new SupportGateway(
        client(
            fakes,
            http,
            fakes.ticketing().baseUri(),
            sleeper,
            random,
            Set.of("tickets:read", "tickets:write")),
        client(
            fakes,
            http,
            fakes.crm().baseUri(),
            sleeper,
            random,
            Set.of("customers:read", "messages:write")),
        client(fakes, http, fakes.billing().baseUri(), sleeper, random, Set.of("orders:read")),
        client(fakes, http, fakes.billing().baseUri(), sleeper, random, Set.of("refunds:write")));
  }

  private static ResilientApiClient client(
      FakeServices fakes,
      HttpJson http,
      java.net.URI base,
      Consumer<Duration> sleeper,
      Random random,
      Set<String> scopes) {
    String token = fakes.tokenFor("support-agent", scopes).accessToken();
    return new ResilientApiClient(base, http, token, sleeper, random);
  }

  /** The routes called so far, as {@link Route#key()} values, oldest first. */
  public synchronized List<String> calls() {
    return List.copyOf(calls);
  }

  /** Reads a ticket. */
  public Ticket ticket(String ticketId) throws InterruptedException {
    Map<String, Object> json = get(ticketing, Route.TICKET, "/tickets/" + checked(ticketId));
    return new Ticket(number(json, "customer_id"), String.valueOf(json.get("subject")));
  }

  /** The customer's plan, or an error if the customer does not exist. */
  public String customerPlan(long customerId) throws InterruptedException {
    Map<String, Object> json = get(crm, Route.CUSTOMER, "/customers/" + customerId);
    return String.valueOf(json.get("plan"));
  }

  /**
   * Reads an order.
   *
   * @return empty when billing has no such order
   */
  public Optional<Order> order(long orderId) throws InterruptedException {
    try {
      Map<String, Object> json = get(billingRead, Route.ORDER, "/orders/" + orderId);
      return Optional.of(
          new Order(
              number(json, "id"),
              number(json, "customer_id"),
              number(json, "amount_cents"),
              String.valueOf(json.get("currency")),
              number(json, "refunded_cents")));
    } catch (ToolErrorException e) {
      if (e.getMessage().contains("(404)")) {
        return Optional.empty();
      }
      throw e;
    }
  }

  /**
   * Refunds {@code cents} of an order. The idempotency key comes from the ticket id, so the same
   * ticket asking twice (a retry after a timeout, a replayed event) refunds once.
   *
   * @return billing's refund id
   */
  public String refund(String ticketId, long orderId, long cents) throws InterruptedException {
    String body = Json.write(Map.of("order_id", orderId, "amount_cents", cents));
    record(Route.REFUND);
    HttpJson.Reply reply =
        billingWrite.send("POST", "/refunds", body, "refund-" + checked(ticketId), Map.of());
    return String.valueOf(Json.readObject(reply.body()).get("id"));
  }

  /** Sends the customer a message; the key makes a repeat send nothing new. */
  public void message(long customerId, String ticketId, String subject, String text)
      throws InterruptedException {
    var body = new LinkedHashMap<String, Object>();
    body.put("subject", subject);
    body.put("text", text);
    record(Route.MESSAGE);
    crm.send(
        "POST",
        "/customers/" + customerId + "/messages",
        Json.write(body),
        "reply-" + checked(ticketId),
        Map.of());
  }

  /** Adds a note (names and numbers only) and a tag to a ticket. */
  public void annotate(String ticketId, String note, String tag) throws InterruptedException {
    String id = checked(ticketId);
    record(Route.NOTE);
    ticketing.send(
        "POST",
        "/tickets/" + id + "/notes",
        Json.write(Map.of("text", note)),
        "note-" + id,
        Map.of());
    record(Route.TAGS);
    ticketing.send(
        "POST",
        "/tickets/" + id + "/tags",
        Json.write(Map.of("tags", List.of(tag))),
        null,
        Map.of());
  }

  private Map<String, Object> get(ResilientApiClient client, Route route, String path)
      throws InterruptedException {
    record(route);
    return Json.readObject(client.send("GET", path, null, null, Map.of()).body());
  }

  private synchronized void record(Route route) {
    if (calls.size() < MAX_CALLS) {
      calls.add(route.key());
    }
  }

  private static String checked(String ticketId) {
    if (!TICKET_ID.matcher(ticketId).matches()) {
      throw new IllegalArgumentException("not a ticket id");
    }
    return ticketId;
  }

  private static long number(Map<String, Object> json, String field) {
    if (json.get(field) instanceof Number n) {
      return n.longValue();
    }
    throw new ToolErrorException("the service answered without " + field);
  }
}
