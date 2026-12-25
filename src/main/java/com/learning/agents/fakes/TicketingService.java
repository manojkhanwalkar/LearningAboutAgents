package com.learning.agents.fakes;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.regex.Pattern;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * The fake ticketing system. It keeps tickets with tags, notes and a version that grows with every
 * change, an event log that clients can poll with a cursor, and it sends signed webhooks.
 *
 * <ul>
 *   <li>{@code GET /tickets/{id}} ({@code tickets:read})
 *   <li>{@code POST /tickets/{id}/tags} ({@code tickets:write}): {@code {"tags": [...]}}
 *   <li>{@code POST /tickets/{id}/notes} ({@code tickets:write}, idempotent): {@code {"text"}}
 *   <li>{@code GET /events?cursor=&limit=} ({@code tickets:read}): the event log in pages of 10
 * </ul>
 *
 * <p>A webhook body is the event's JSON; its {@code X-Fernhill-Signature} header is {@code t=<unix
 * seconds>,v1=<hex HMAC-SHA256 of "t.body">} with the receiver's signing secret.
 */
public final class TicketingService extends FakeService {

  /** The signature header's name. */
  public static final String SIGNATURE_HEADER = "X-Fernhill-Signature";

  /** The most events kept in the log. */
  public static final int MAX_EVENTS = 1_000;

  /** The most notes on one ticket. */
  public static final int MAX_NOTES = 50;

  /** The longest note. */
  public static final int MAX_NOTE_CHARS = 500;

  private static final Pattern TAG = Pattern.compile("[a-z][a-z0-9-]{0,30}");

  /**
   * One change to a ticket.
   *
   * @param id the event's unique id
   * @param ticketId the ticket
   * @param version the ticket's version after the change
   * @param type {@code ticket.created} or {@code ticket.updated}
   * @param subject the ticket's subject after the change
   */
  public record Event(String id, String ticketId, int version, String type, String subject) {

    /** The event as the JSON a webhook or the event log carries. */
    public String toJson() {
      var body = new LinkedHashMap<String, Object>();
      body.put("id", id);
      body.put("ticket_id", ticketId);
      body.put("version", version);
      body.put("type", type);
      body.put("subject", subject);
      return Json.write(body);
    }
  }

  private static final class TicketState {
    final Company.Ticket ticket;
    final TreeSet<String> tags = new TreeSet<>();
    final List<String> notes = new ArrayList<>();
    String subject;
    int version = 1;

    TicketState(Company.Ticket ticket) {
      this.ticket = ticket;
      this.subject = ticket.subject();
    }
  }

  private final Map<String, TicketState> tickets = new LinkedHashMap<>();
  private final List<Event> events = new ArrayList<>();
  private final HttpClient http =
      HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
  private int nextEvent = 1;

  /** Starts the service over {@code company}'s tickets. */
  public TicketingService(TokenAuthority authority, Clock clock, Company company) {
    super(authority, clock);
    company.tickets().forEach(t -> tickets.put(t.id(), new TicketState(t)));
    route("GET", "/tickets/{id}", "tickets:read", false, this::get);
    route("POST", "/tickets/{id}/tags", "tickets:write", false, this::tag);
    route("POST", "/tickets/{id}/notes", "tickets:write", true, this::note);
    route("GET", "/events", "tickets:read", false, this::eventLog);
  }

  /** Records a new version of a ticket (a customer edit, say) and returns its event. */
  public synchronized Event update(String ticketId, String subject) {
    TicketState state = state(ticketId);
    state.version++;
    state.subject = subject;
    return log(ticketId, state.version, "ticket.updated", subject);
  }

  /** Records that a ticket was created (version 1) and returns its event. */
  public synchronized Event created(String ticketId) {
    TicketState state = state(ticketId);
    return log(ticketId, state.version, "ticket.created", state.subject);
  }

  /** The tags on a ticket. */
  public synchronized List<String> tags(String ticketId) {
    return List.copyOf(state(ticketId).tags);
  }

  /** The notes on a ticket, oldest first. */
  public synchronized List<String> notes(String ticketId) {
    return List.copyOf(state(ticketId).notes);
  }

  /** The {@code X-Fernhill-Signature} value for {@code body} sent at {@code epochSecond}. */
  public static String sign(byte[] secret, long epochSecond, String body) {
    try {
      var mac = Mac.getInstance("HmacSHA256");
      mac.init(new SecretKeySpec(secret, "HmacSHA256"));
      byte[] digest = mac.doFinal((epochSecond + "." + body).getBytes(StandardCharsets.UTF_8));
      return "t=" + epochSecond + ",v1=" + HexFormat.of().formatHex(digest);
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }

  /**
   * Posts a webhook to {@code endpoint} with the given signature header, as the service (or an
   * attacker imitating it) would.
   *
   * @return the receiver's status code
   * @throws IOException if the receiver cannot be reached
   * @throws InterruptedException if the calling thread is interrupted
   */
  public int deliver(URI endpoint, String body, String signature)
      throws IOException, InterruptedException {
    var request =
        HttpRequest.newBuilder(endpoint)
            .timeout(Duration.ofSeconds(5))
            .header("Content-Type", "application/json")
            .header(SIGNATURE_HEADER, signature)
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .build();
    return http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
  }

  private TicketState state(String ticketId) {
    TicketState state = tickets.get(ticketId);
    if (state == null) {
      throw new ApiError(404, "not_found", "no such ticket");
    }
    return state;
  }

  private Event log(String ticketId, int version, String type, String subject) {
    var event = new Event("evt_" + nextEvent++, ticketId, version, type, subject);
    if (events.size() >= MAX_EVENTS) {
      events.removeFirst();
    }
    events.add(event);
    return event;
  }

  private synchronized Response get(Request request) {
    TicketState s = state(request.param("id"));
    var body = new LinkedHashMap<String, Object>();
    body.put("id", s.ticket.id());
    body.put("customer_id", s.ticket.customerId());
    body.put("subject", s.subject);
    body.put("version", s.version);
    body.put("tags", List.copyOf(s.tags));
    return Response.json(200, body);
  }

  private synchronized Response tag(Request request) {
    TicketState s = state(request.param("id"));
    if (!(request.json().get("tags") instanceof List<?> tags) || tags.size() > 10) {
      throw new ApiError(400, "invalid_request", "tags must be a list of at most 10");
    }
    for (Object t : tags) {
      if (!(t instanceof String tag) || !TAG.matcher(tag).matches()) {
        throw new ApiError(400, "invalid_request", "a tag is lower-case letters, digits and -");
      }
      s.tags.add(tag);
    }
    return Response.json(200, Map.of("tags", List.copyOf(s.tags)));
  }

  private synchronized Response note(Request request) {
    TicketState s = state(request.param("id"));
    if (!(request.json().get("text") instanceof String text)
        || text.isBlank()
        || text.length() > MAX_NOTE_CHARS) {
      throw new ApiError(400, "invalid_request", "text must be 1 to " + MAX_NOTE_CHARS + " chars");
    }
    if (s.notes.size() >= MAX_NOTES) {
      throw new ApiError(409, "too_many_notes", "the ticket has " + MAX_NOTES + " notes");
    }
    s.notes.add(text);
    return Response.json(201, Map.of("ticket_id", s.ticket.id(), "notes", s.notes.size()));
  }

  /**
   * Events after the cursor (the last event number a client saw), at most 10. The cursor stays
   * valid when old events leave the log, and {@code next_cursor} is present on every page, so a
   * poller can save it even when nothing is new.
   */
  private synchronized Response eventLog(Request request) {
    int after = cursorOffset(request.query().get("cursor"), nextEvent);
    var rows = new ArrayList<Map<String, Object>>();
    int last = after;
    boolean more = false;
    for (Event e : events) {
      int number = Integer.parseInt(e.id().substring("evt_".length()));
      if (number > after) {
        if (rows.size() == 10) {
          more = true;
          break;
        }
        rows.add(Json.readObject(e.toJson()));
        last = number;
      }
    }
    var body = new LinkedHashMap<String, Object>();
    body.put("data", rows);
    body.put("next_cursor", cursorFor(last));
    body.put("has_more", more);
    return Response.json(200, body);
  }
}
