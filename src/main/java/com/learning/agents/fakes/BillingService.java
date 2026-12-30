package com.learning.agents.fakes;

import java.math.BigDecimal;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * The fake billing system: orders and refunds, customers' billing profiles, invoices in pages, and
 * card charges. Its fault switches ({@link #faults()}) and {@link #useV2(boolean)} make it behave
 * like a real API on a bad day.
 *
 * <ul>
 *   <li>{@code GET /orders/{id}} ({@code orders:read})
 *   <li>{@code POST /refunds} ({@code refunds:write}, idempotent): {@code {"order_id",
 *       "amount_cents", "reason"}}; refusing more than the order's remaining amount
 *   <li>{@code GET /customers/{id}} ({@code invoices:read}): with an {@code ETag}; {@code
 *       If-None-Match} with the current tag gives 304
 *   <li>{@code GET /customers/{id}/invoices?status=&limit=&cursor=} ({@code invoices:read}): cursor
 *       pages of at most 5; in v2 the field {@code amount_due} is renamed {@code total_due}
 *   <li>{@code POST /charges} ({@code charges:write}, idempotent): {@code {"customer_id",
 *       "amount_cents"}}
 *   <li>{@code POST /charges/{id}/refund} ({@code charges:write}, idempotent)
 * </ul>
 */
public final class BillingService extends FakeService {

  /** The largest page of invoices. */
  public static final int MAX_PAGE = 5;

  /** The most refunds or charges kept. */
  public static final int MAX_ROWS = 1_000;

  private final Company company;
  private final AtomicBoolean v2 = new AtomicBoolean();
  private final Map<Long, Long> refunded = new HashMap<>();
  private final List<Map<String, Object>> refunds = new ArrayList<>();
  private final Map<String, Map<String, Object>> charges = new LinkedHashMap<>();

  /** Starts the service over {@code company}'s data. */
  public BillingService(TokenAuthority authority, Clock clock, Company company) {
    super(authority, clock);
    this.company = company;
    route("GET", "/orders/{id}", "orders:read", false, this::order);
    route("POST", "/refunds", "refunds:write", true, this::refund);
    route("GET", "/customers/{id}", "invoices:read", false, this::customer);
    route("GET", "/customers/{id}/invoices", "invoices:read", false, this::invoices);
    route("POST", "/charges", "charges:write", true, this::charge);
    route("POST", "/charges/{id}/refund", "charges:write", true, this::refundCharge);
  }

  /** Switches the response format: v2 renames {@code amount_due} to {@code total_due}. */
  public void useV2(boolean on) {
    v2.set(on);
  }

  /** Refunds made so far, oldest first. */
  public synchronized List<Map<String, Object>> refunds() {
    return List.copyOf(refunds);
  }

  /** Charges by id, with their status ({@code succeeded} or {@code refunded}). */
  public synchronized Map<String, Map<String, Object>> charges() {
    return Map.copyOf(charges);
  }

  private Response order(Request request) {
    long id = request.longParam("id");
    var order =
        company.order(id).orElseThrow(() -> new ApiError(404, "not_found", "no such order"));
    var body = new LinkedHashMap<String, Object>();
    body.put("id", order.id());
    body.put("customer_id", order.customerId());
    body.put("amount_cents", order.amountCents());
    body.put("currency", order.currency());
    synchronized (this) {
      body.put("refunded_cents", refunded.getOrDefault(id, 0L));
    }
    return Response.json(200, body);
  }

  private Response refund(Request request) {
    Map<String, Object> json = request.json();
    long orderId = whole(json, "order_id");
    long amount = whole(json, "amount_cents");
    var order =
        company.order(orderId).orElseThrow(() -> new ApiError(404, "not_found", "no such order"));
    synchronized (this) {
      if (refunds.size() >= MAX_ROWS) {
        throw new ApiError(409, "full", "too many refunds");
      }
      long done = refunded.getOrDefault(orderId, 0L);
      // Compared as "more than what is left", so a huge amount cannot overflow past the check.
      if (amount <= 0 || amount > order.amountCents() - done) {
        throw new ApiError(422, "amount_too_large", "the refund is more than the amount left");
      }
      refunded.put(orderId, done + amount);
      var body = new LinkedHashMap<String, Object>();
      body.put("id", "re_" + (refunds.size() + 1));
      body.put("order_id", orderId);
      body.put("amount_cents", amount);
      body.put("status", "succeeded");
      refunds.add(body);
      return Response.json(201, body);
    }
  }

  private Response customer(Request request) {
    var customer =
        company
            .customer(request.longParam("id"))
            .orElseThrow(() -> new ApiError(404, "not_found", "no such customer"));
    var body = new LinkedHashMap<String, Object>();
    body.put("id", customer.id());
    body.put("name", customer.name());
    body.put("plan", customer.plan());
    body.put("currency", "USD");
    String text = Json.write(body);
    String etag = "\"" + sha256(text).substring(0, 16) + "\"";
    if (etag.equals(request.header("If-None-Match"))) {
      return new Response(304, Map.of("ETag", etag), "");
    }
    return new Response(200, Map.of("ETag", etag), text);
  }

  private Response invoices(Request request) {
    long customer = request.longParam("id");
    if (company.customer(customer).isEmpty()) {
      throw new ApiError(404, "not_found", "no such customer");
    }
    String status = request.query().get("status");
    String amountField = v2.get() ? "total_due" : "amount_due";
    var rows = new ArrayList<Map<String, Object>>();
    for (var invoice : company.invoices()) {
      if (invoice.customerId() == customer && (status == null || status.equals(invoice.status()))) {
        var row = new LinkedHashMap<String, Object>();
        row.put("id", invoice.id());
        row.put(amountField, invoice.amountDueCents());
        row.put("status", invoice.status());
        row.put("due_date", invoice.dueDate().toString());
        rows.add(row);
      }
    }
    return Response.json(200, page(rows, request, MAX_PAGE));
  }

  private Response charge(Request request) {
    Map<String, Object> json = request.json();
    long customer = whole(json, "customer_id");
    long amount = whole(json, "amount_cents");
    if (amount <= 0) {
      throw new ApiError(422, "invalid_amount", "the amount must be positive");
    }
    synchronized (this) {
      if (charges.size() >= MAX_ROWS) {
        throw new ApiError(409, "full", "too many charges");
      }
      String id = "ch_" + (charges.size() + 1);
      var body = new LinkedHashMap<String, Object>();
      body.put("id", id);
      body.put("customer_id", customer);
      body.put("amount_cents", amount);
      body.put("status", "succeeded");
      charges.put(id, body);
      return Response.json(201, body);
    }
  }

  private synchronized Response refundCharge(Request request) {
    Map<String, Object> charge = charges.get(request.param("id"));
    if (charge == null) {
      throw new ApiError(404, "not_found", "no such charge");
    }
    // Refunding an already refunded charge is a no-op, so a compensation can run twice safely.
    charge.put("status", "refunded");
    return Response.json(200, charge);
  }

  /** A whole-number field of a JSON body. */
  static long whole(Map<String, Object> json, String field) {
    if (json.get(field) instanceof Number n) {
      try {
        // Exact: longValue would wrap a huge number into a small, valid one.
        return new BigDecimal(n.toString()).longValueExact();
      } catch (ArithmeticException | NumberFormatException e) {
        // Fractional, out of range or not finite: refused below.
      }
    }
    throw new ApiError(400, "invalid_request", field + " must be a whole number");
  }
}
