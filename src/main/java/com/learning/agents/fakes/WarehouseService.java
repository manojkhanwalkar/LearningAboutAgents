package com.learning.agents.fakes;

import java.time.Clock;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The fake warehouse: stock reservations, shipping bookings with carriers, and equipment orders for
 * staff (a laptop for a new hire). Deleting a reservation or booking is safe to repeat.
 *
 * <ul>
 *   <li>{@code POST /reservations} ({@code stock:write}, idempotent): {@code {"sku", "qty"}}; 409
 *       when stock is short
 *   <li>{@code DELETE /reservations/{id}} ({@code stock:write}): releases the stock once
 *   <li>{@code POST /shipments} ({@code shipping:write}, idempotent): {@code {"order_id",
 *       "carrier"}}; 503 when the carrier is down
 *   <li>{@code DELETE /shipments/{id}} ({@code shipping:write})
 *   <li>{@code POST /equipment-orders} ({@code equipment:write}, idempotent): {@code {"item",
 *       "for"}}
 *   <li>{@code GET /equipment-orders/{id}} ({@code equipment:write}): {@code status} is {@code
 *       ordered} until {@link #ship} runs, then {@code shipped}
 * </ul>
 */
public final class WarehouseService extends FakeService {

  /** The carriers the warehouse can book. */
  public static final List<String> CARRIERS = List.of("carrier-a", "carrier-b", "carrier-c");

  /** The most reservations, bookings or equipment orders kept. */
  public static final int MAX_ROWS = 1_000;

  private final Map<String, Integer> stock = new HashMap<>();
  private final Map<String, Map<String, Object>> reservations = new LinkedHashMap<>();
  private final Map<String, Map<String, Object>> shipments = new LinkedHashMap<>();
  private final Map<String, Map<String, Object>> equipment = new LinkedHashMap<>();
  private final Set<String> downCarriers = new HashSet<>();

  /** Starts the warehouse with {@code company}'s stock. */
  public WarehouseService(TokenAuthority authority, Clock clock, Company company) {
    super(authority, clock);
    company.products().forEach(p -> stock.put(p.sku(), p.stock()));
    route("POST", "/reservations", "stock:write", true, this::reserve);
    route("DELETE", "/reservations/{id}", "stock:write", false, this::release);
    route("POST", "/shipments", "shipping:write", true, this::book);
    route("DELETE", "/shipments/{id}", "shipping:write", false, this::cancel);
    route("POST", "/equipment-orders", "equipment:write", true, this::orderEquipment);
    route("GET", "/equipment-orders/{id}", "equipment:write", false, this::equipmentStatus);
  }

  /** Makes {@code carrier} refuse bookings (or accept them again). */
  public synchronized void carrierDown(String carrier, boolean down) {
    if (down) {
      downCarriers.add(carrier);
    } else {
      downCarriers.remove(carrier);
    }
  }

  /** Stock on hand for {@code sku}. */
  public synchronized int stock(String sku) {
    return stock.getOrDefault(sku, 0);
  }

  /** Bookings by id with their status. */
  public synchronized Map<String, String> shipmentStatus() {
    var out = new LinkedHashMap<String, String>();
    shipments.forEach((id, s) -> out.put(id, (String) s.get("status")));
    return out;
  }

  /** Marks an equipment order shipped, as the supplier would. */
  public synchronized boolean ship(String orderId) {
    Map<String, Object> order = equipment.get(orderId);
    if (order == null) {
      return false;
    }
    order.put("status", "shipped");
    return true;
  }

  private static String text(Map<String, Object> json, String field) {
    if (json.get(field) instanceof String s && !s.isBlank() && s.length() <= 100) {
      return s;
    }
    throw new ApiError(400, "invalid_request", field + " is required (at most 100 chars)");
  }

  private static void checkRoom(Map<String, ?> rows) {
    if (rows.size() >= MAX_ROWS) {
      throw new ApiError(409, "full", "too many rows");
    }
  }

  private synchronized Response reserve(Request request) {
    checkRoom(reservations);
    Map<String, Object> json = request.json();
    String sku = text(json, "sku");
    long qty = BillingService.whole(json, "qty");
    if (!stock.containsKey(sku)) {
      throw new ApiError(404, "not_found", "no such sku");
    }
    if (qty <= 0 || qty > stock.get(sku)) {
      throw new ApiError(409, "out_of_stock", "not enough stock");
    }
    stock.merge(sku, (int) -qty, Integer::sum);
    String id = "rsv_" + (reservations.size() + 1);
    var row = new LinkedHashMap<String, Object>();
    row.put("id", id);
    row.put("sku", sku);
    row.put("qty", qty);
    row.put("status", "held");
    reservations.put(id, row);
    return Response.json(201, row);
  }

  private synchronized Response release(Request request) {
    Map<String, Object> row = reservations.get(request.param("id"));
    if (row == null) {
      throw new ApiError(404, "not_found", "no such reservation");
    }
    if ("held".equals(row.get("status"))) {
      stock.merge((String) row.get("sku"), ((Number) row.get("qty")).intValue(), Integer::sum);
      row.put("status", "released");
    }
    return Response.json(200, row);
  }

  private synchronized Response book(Request request) {
    checkRoom(shipments);
    Map<String, Object> json = request.json();
    String carrier = text(json, "carrier");
    final long orderId = BillingService.whole(json, "order_id");
    if (!CARRIERS.contains(carrier)) {
      throw new ApiError(400, "invalid_request", "unknown carrier");
    }
    if (downCarriers.contains(carrier)) {
      throw new ApiError(503, "carrier_unavailable", carrier + " is not taking bookings");
    }
    String id = "shp_" + (shipments.size() + 1);
    var row = new LinkedHashMap<String, Object>();
    row.put("id", id);
    row.put("order_id", orderId);
    row.put("carrier", carrier);
    row.put("status", "booked");
    shipments.put(id, row);
    return Response.json(201, row);
  }

  private synchronized Response cancel(Request request) {
    Map<String, Object> row = shipments.get(request.param("id"));
    if (row == null) {
      throw new ApiError(404, "not_found", "no such shipment");
    }
    row.put("status", "cancelled");
    return Response.json(200, row);
  }

  private synchronized Response orderEquipment(Request request) {
    checkRoom(equipment);
    Map<String, Object> json = request.json();
    var row = new LinkedHashMap<String, Object>();
    String id = "eq_" + (equipment.size() + 1);
    row.put("id", id);
    row.put("item", text(json, "item"));
    row.put("for", text(json, "for"));
    row.put("status", "ordered");
    equipment.put(id, row);
    return Response.json(201, row);
  }

  private synchronized Response equipmentStatus(Request request) {
    Map<String, Object> row = equipment.get(request.param("id"));
    if (row == null) {
      throw new ApiError(404, "not_found", "no such order");
    }
    return Response.json(200, row);
  }
}
