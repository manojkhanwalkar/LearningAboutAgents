package com.learning.agents.fakes;

import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The fake CRM: customers and the messages sent to them.
 *
 * <ul>
 *   <li>{@code GET /customers/{id}} ({@code customers:read})
 *   <li>{@code POST /customers/{id}/messages} ({@code messages:write}, idempotent): {@code
 *       {"subject", "text"}}
 * </ul>
 */
public final class CrmService extends FakeService {

  /** The most messages kept. */
  public static final int MAX_MESSAGES = 500;

  /** The longest message text. */
  public static final int MAX_TEXT_CHARS = 2_000;

  /** A message sent to a customer. */
  public record Message(long customerId, String subject, String text) {}

  private final Company company;
  private final List<Message> messages = new ArrayList<>();

  /** Starts the service over {@code company}'s customers. */
  public CrmService(TokenAuthority authority, Clock clock, Company company) {
    super(authority, clock);
    this.company = company;
    route("GET", "/customers/{id}", "customers:read", false, this::customer);
    route("POST", "/customers/{id}/messages", "messages:write", true, this::message);
  }

  /** Messages sent so far, oldest first. */
  public synchronized List<Message> messages() {
    return List.copyOf(messages);
  }

  private Company.Customer find(Request request) {
    return company
        .customer(request.longParam("id"))
        .orElseThrow(() -> new ApiError(404, "not_found", "no such customer"));
  }

  private Response customer(Request request) {
    var c = find(request);
    var body = new LinkedHashMap<String, Object>();
    body.put("id", c.id());
    body.put("name", c.name());
    body.put("email", c.email());
    body.put("plan", c.plan());
    return Response.json(200, body);
  }

  private Response message(Request request) {
    var c = find(request);
    Map<String, Object> json = request.json();
    if (!(json.get("subject") instanceof String subject)
        || !(json.get("text") instanceof String text)
        || subject.isBlank()
        || text.isBlank()
        || subject.length() > 200
        || text.length() > MAX_TEXT_CHARS) {
      throw new ApiError(400, "invalid_request", "subject and text are required and bounded");
    }
    synchronized (this) {
      if (messages.size() >= MAX_MESSAGES) {
        throw new ApiError(409, "outbox_full", "too many messages");
      }
      messages.add(new Message(c.id(), subject, text));
      return Response.json(201, Map.of("id", "msg_" + messages.size()));
    }
  }
}
