package com.learning.agents.fakes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.learning.agents.integrations.HttpJson;
import java.net.URI;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class FakeServicesTest {

  private final ManualClock clock = new ManualClock();
  private final HttpJson http = new HttpJson(Duration.ofSeconds(5));
  private FakeServices fakes;
  private String token;

  @BeforeEach
  void start() {
    fakes = FakeServices.start(clock);
    token =
        fakes
            .tokenFor(
                "u1",
                Set.of(
                    "orders:read",
                    "refunds:write",
                    "invoices:read",
                    "charges:write",
                    "tickets:read",
                    "tickets:write",
                    "customers:read",
                    "messages:write",
                    "calendar:write",
                    "tasks:write",
                    "stock:write",
                    "shipping:write",
                    "equipment:write"))
            .accessToken();
  }

  @AfterEach
  void stop() {
    fakes.close();
  }

  private HttpJson.Reply call(FakeService service, String method, String path, String body)
      throws Exception {
    return call(service, method, path, body, Map.of());
  }

  private HttpJson.Reply call(
      FakeService service, String method, String path, String body, Map<String, String> extra)
      throws Exception {
    var headers = new HashMap<>(extra);
    headers.put("Authorization", "Bearer " + token);
    return http.send(method, service.baseUri().resolve(path), headers, body, "application/json");
  }

  @Test
  void companyIsTheSameForTheSameSeed() {
    assertEquals(Company.seeded(7), Company.seeded(7));
    var company = Company.seeded();
    assertEquals(7, company.order(1042).orElseThrow().customerId());
    assertEquals(
        17,
        company.invoices().stream()
            .filter(i -> i.customerId() == 7 && i.status().equals("unpaid"))
            .count());
    assertTrue(company.ticket("T-101").isPresent());
    assertEquals(3, Company.teamDocs().size());
  }

  @Test
  void missingTokenIsUnauthorizedAndMissingScopeIsForbidden() throws Exception {
    var none =
        http.send("GET", fakes.billing().baseUri().resolve("/orders/1042"), Map.of(), null, "");
    assertEquals(401, none.status());
    assertTrue(none.header("www-authenticate").contains("invalid_token"));
    token = fakes.tokenFor("u2", Set.of("orders:read")).accessToken();
    var forbidden =
        call(fakes.billing(), "POST", "/refunds", "{\"order_id\":1042,\"amount_cents\":1}");
    assertEquals(403, forbidden.status());
    assertTrue(forbidden.body().contains("needs scope refunds:write"));
    assertTrue(forbidden.header("www-authenticate").contains("scope=\"refunds:write\""));
  }

  @Test
  void expiredTokenIsUnauthorized() throws Exception {
    clock.advance(FakeServices.ACCESS_TTL);
    assertEquals(401, call(fakes.billing(), "GET", "/orders/1042", null).status());
  }

  @Test
  void idempotencyKeyReplaysTheFirstResponse() throws Exception {
    String body = "{\"order_id\":1042,\"amount_cents\":100}";
    var key = Map.of("Idempotency-Key", "k-1");
    var first = call(fakes.billing(), "POST", "/refunds", body, key);
    var second = call(fakes.billing(), "POST", "/refunds", body, key);
    assertEquals(201, first.status());
    assertEquals(first.body(), second.body());
    assertEquals("true", second.header("idempotent-replayed"));
    assertEquals(1, fakes.billing().refunds().size());
    var reused =
        call(fakes.billing(), "POST", "/refunds", "{\"order_id\":1042,\"amount_cents\":5}", key);
    assertEquals(422, reused.status());
    assertEquals(
        400,
        call(fakes.billing(), "POST", "/refunds", body, Map.of("Idempotency-Key", "bad key"))
            .status());
    // Without a key the write happens again.
    call(fakes.billing(), "POST", "/refunds", body);
    assertEquals(2, fakes.billing().refunds().size());
    // Keys belong to one subject: another user's same key is a new request, not a replay.
    String other = fakes.tokenFor("u2", Set.of("refunds:write")).accessToken();
    var theirs =
        http.send(
            "POST",
            fakes.billing().baseUri().resolve("/refunds"),
            Map.of("Authorization", "Bearer " + other, "Idempotency-Key", "k-1"),
            body,
            "application/json");
    assertEquals(201, theirs.status());
    assertEquals(null, theirs.header("idempotent-replayed"));
    assertEquals(3, fakes.billing().refunds().size());
  }

  @Test
  void refundOverTheOrderAmountIsRefused() throws Exception {
    long amount = fakes.company().order(1042).orElseThrow().amountCents();
    assertEquals(
        422,
        call(
                fakes.billing(),
                "POST",
                "/refunds",
                "{\"order_id\":1042,\"amount_cents\":" + (amount + 1) + "}")
            .status());
    assertEquals(
        201,
        call(fakes.billing(), "POST", "/refunds", "{\"order_id\":1042,\"amount_cents\":100}")
            .status());
    // 100 already refunded plus this amount overflows a long; it must still be refused.
    long overflowing = Long.MAX_VALUE - 50;
    assertEquals(
        422,
        call(
                fakes.billing(),
                "POST",
                "/refunds",
                "{\"order_id\":1042,\"amount_cents\":" + overflowing + "}")
            .status());
    assertEquals(1, fakes.billing().refunds().size());
    assertEquals(404, call(fakes.billing(), "GET", "/orders/99", null).status());
    assertEquals(404, call(fakes.billing(), "GET", "/orders/abc", null).status());
    assertEquals(400, call(fakes.billing(), "POST", "/refunds", "not json").status());
    assertEquals(400, call(fakes.billing(), "POST", "/refunds", "{\"order_id\":1.5}").status());
  }

  @Test
  void hugeAmountAndBadPercentEncodingAreBadRequests() throws Exception {
    String huge = "{\"customer_id\":7,\"amount_cents\":18446744073709551621}";
    assertEquals(400, call(fakes.billing(), "POST", "/charges", huge).status());
    assertTrue(fakes.billing().charges().isEmpty());
    var reply =
        http.send(
            "POST",
            fakes.oauth().baseUri().resolve("/oauth/token"),
            Map.of(),
            "client_id=%zz",
            "application/x-www-form-urlencoded");
    assertEquals(400, reply.status(), reply.body());
  }

  @Test
  void rateLimitAnswers429WithRetryAfter() throws Exception {
    fakes.billing().rateLimit(2, 0.5);
    assertEquals(200, call(fakes.billing(), "GET", "/orders/1042", null).status());
    assertEquals(200, call(fakes.billing(), "GET", "/orders/1042", null).status());
    var limited = call(fakes.billing(), "GET", "/orders/1042", null);
    assertEquals(429, limited.status());
    assertEquals("2", limited.header("retry-after"));
    clock.advance(Duration.ofSeconds(2));
    assertEquals(200, call(fakes.billing(), "GET", "/orders/1042", null).status());
  }

  @Test
  void injectedFaultsAreConsumedInOrderByPath() throws Exception {
    var faults = fakes.billing().faults();
    faults.rateLimit("/orders", 1, 3);
    faults.unavailable("/orders", 1);
    faults.unavailable("/nothing", 1);
    var first = call(fakes.billing(), "GET", "/orders/1042", null);
    assertEquals(429, first.status());
    assertEquals("3", first.header("retry-after"));
    assertEquals(503, call(fakes.billing(), "GET", "/orders/1042", null).status());
    assertEquals(200, call(fakes.billing(), "GET", "/orders/1042", null).status());
    assertEquals(1, faults.pending());
    faults.clear();
    assertEquals(0, faults.pending());
  }

  @Test
  void invoicesComeInCursorPagesAndV2RenamesTheAmount() throws Exception {
    String cursor = null;
    int pages = 0;
    int rows = 0;
    do {
      String path =
          "/customers/7/invoices?status=unpaid" + (cursor == null ? "" : "&cursor=" + cursor);
      var page = Json.readObject(call(fakes.billing(), "GET", path, null).body());
      rows += ((List<?>) page.get("data")).size();
      cursor = (String) page.get("next_cursor");
      pages++;
    } while (cursor != null);
    assertEquals(4, pages);
    assertEquals(17, rows);
    assertEquals(
        400, call(fakes.billing(), "GET", "/customers/7/invoices?cursor=zz", null).status());
    assertEquals(400, call(fakes.billing(), "GET", "/customers/7/invoices?limit=x", null).status());
    fakes.billing().useV2(true);
    String v2 = call(fakes.billing(), "GET", "/customers/7/invoices?limit=1", null).body();
    assertTrue(v2.contains("total_due"));
    assertFalse(v2.contains("amount_due"));
  }

  @Test
  void customerProfileHonoursIfNoneMatch() throws Exception {
    var first = call(fakes.billing(), "GET", "/customers/7", null);
    String etag = first.header("etag");
    var again = call(fakes.billing(), "GET", "/customers/7", null, Map.of("If-None-Match", etag));
    assertEquals(304, again.status());
    assertEquals("", again.body());
  }

  @Test
  void chargesAndChargeRefundsAreRecorded() throws Exception {
    var charge =
        Json.readObject(
            call(fakes.billing(), "POST", "/charges", "{\"customer_id\":7,\"amount_cents\":900}")
                .body());
    String id = (String) charge.get("id");
    assertEquals(200, call(fakes.billing(), "POST", "/charges/" + id + "/refund", "").status());
    assertEquals(200, call(fakes.billing(), "POST", "/charges/" + id + "/refund", "").status());
    assertEquals("refunded", fakes.billing().charges().get(id).get("status"));
    assertEquals(404, call(fakes.billing(), "POST", "/charges/ch_9/refund", "").status());
    assertEquals(
        422,
        call(fakes.billing(), "POST", "/charges", "{\"customer_id\":7,\"amount_cents\":0}")
            .status());
  }

  @Test
  void ticketsTakeTagsAndNotesAndLogEventsWithCursor() throws Exception {
    var ticketing = fakes.ticketing();
    ticketing.created("T-100");
    ticketing.update("T-100", "VAT number fixed?");
    assertEquals(
        200, call(ticketing, "POST", "/tickets/T-100/tags", "{\"tags\":[\"billing\"]}").status());
    assertEquals(
        400, call(ticketing, "POST", "/tickets/T-100/tags", "{\"tags\":[\"Bad Tag\"]}").status());
    assertEquals(
        201,
        call(ticketing, "POST", "/tickets/T-100/notes", "{\"text\":\"Tagged billing.\"}").status());
    assertEquals(400, call(ticketing, "POST", "/tickets/T-100/notes", "{\"text\":\"\"}").status());
    assertEquals(List.of("billing"), ticketing.tags("T-100"));
    assertEquals(List.of("Tagged billing."), ticketing.notes("T-100"));
    var ticket = Json.readObject(call(ticketing, "GET", "/tickets/T-100", null).body());
    assertEquals(2, ticket.get("version"));
    assertEquals(404, call(ticketing, "GET", "/tickets/T-999", null).status());
    var page = Json.readObject(call(ticketing, "GET", "/events", null).body());
    assertEquals(2, ((List<?>) page.get("data")).size());
    var after =
        Json.readObject(
            call(ticketing, "GET", "/events?cursor=" + page.get("next_cursor"), null).body());
    assertEquals(0, ((List<?>) after.get("data")).size());
    assertEquals(page.get("next_cursor"), after.get("next_cursor"));
  }

  @Test
  void eventLogPagesAtTen() throws Exception {
    for (int i = 0; i < 12; i++) {
      fakes.ticketing().update("T-102", "edit " + i);
    }
    var page = Json.readObject(call(fakes.ticketing(), "GET", "/events", null).body());
    assertEquals(10, ((List<?>) page.get("data")).size());
    assertEquals(true, page.get("has_more"));
  }

  @Test
  void signatureIsHmacOfTimestampAndBody() {
    String sig =
        TicketingService.sign(
            "secret".getBytes(java.nio.charset.StandardCharsets.UTF_8), 100, "{}");
    assertTrue(sig.startsWith("t=100,v1="));
    assertEquals(64, sig.length() - "t=100,v1=".length());
    assertFalse(
        sig.equals(
            TicketingService.sign(
                "other".getBytes(java.nio.charset.StandardCharsets.UTF_8), 100, "{}")));
  }

  @Test
  void crmKeepsMessages() throws Exception {
    assertEquals(200, call(fakes.crm(), "GET", "/customers/3", null).status());
    assertEquals(404, call(fakes.crm(), "GET", "/customers/33", null).status());
    assertEquals(
        201,
        call(
                fakes.crm(),
                "POST",
                "/customers/3/messages",
                "{\"subject\":\"Hi\",\"text\":\"Done.\"}")
            .status());
    assertEquals(
        400, call(fakes.crm(), "POST", "/customers/3/messages", "{\"subject\":\"Hi\"}").status());
    assertEquals(1, fakes.crm().messages().size());
  }

  @Test
  void directoryKeepsUsersAndItems() throws Exception {
    var calendar = fakes.calendar();
    var user =
        Json.readObject(
            call(calendar, "POST", "/users", "{\"name\":\"Ada\",\"email\":\"ada@example.com\"}")
                .body());
    var again =
        call(calendar, "POST", "/users", "{\"name\":\"Ada\",\"email\":\"ada@example.com\"}");
    assertEquals(409, again.status());
    assertEquals(user.get("id"), Json.readObject(again.body()).get("id"));
    assertEquals(
        201,
        call(calendar, "POST", "/events", "{\"user_id\":\"u1\",\"title\":\"Welcome\"}").status());
    assertEquals(
        404,
        call(calendar, "POST", "/events", "{\"user_id\":\"u9\",\"title\":\"Welcome\"}").status());
    assertEquals(400, call(calendar, "POST", "/events", "{\"user_id\":\"u1\"}").status());
    assertTrue(call(calendar, "GET", "/events?user_id=u1", null).body().contains("Welcome"));
    assertEquals(1, calendar.items().size());
    assertEquals(1, calendar.users().size());
    assertEquals(0, fakes.taskTracker().items().size());
  }

  @Test
  void warehouseReservesReleasesBooksAndShips() throws Exception {
    var warehouse = fakes.warehouse();
    assertEquals(
        404, call(warehouse, "POST", "/reservations", "{\"sku\":\"NOPE\",\"qty\":1}").status());
    var rsv =
        Json.readObject(
            call(warehouse, "POST", "/reservations", "{\"sku\":\"FS-AUDIT\",\"qty\":2}").body());
    assertEquals(0, warehouse.stock("FS-AUDIT"));
    assertEquals(
        409, call(warehouse, "POST", "/reservations", "{\"sku\":\"FS-AUDIT\",\"qty\":1}").status());
    call(warehouse, "DELETE", "/reservations/" + rsv.get("id"), null);
    call(warehouse, "DELETE", "/reservations/" + rsv.get("id"), null);
    assertEquals(2, warehouse.stock("FS-AUDIT"));
    assertEquals(404, call(warehouse, "DELETE", "/reservations/rsv_9", null).status());
    warehouse.carrierDown("carrier-a", true);
    assertEquals(
        503,
        call(warehouse, "POST", "/shipments", "{\"order_id\":1,\"carrier\":\"carrier-a\"}")
            .status());
    assertEquals(
        400,
        call(warehouse, "POST", "/shipments", "{\"order_id\":1,\"carrier\":\"zeppelin\"}")
            .status());
    warehouse.carrierDown("carrier-a", false);
    var shp =
        Json.readObject(
            call(warehouse, "POST", "/shipments", "{\"order_id\":1,\"carrier\":\"carrier-a\"}")
                .body());
    call(warehouse, "DELETE", "/shipments/" + shp.get("id"), null);
    assertEquals("cancelled", warehouse.shipmentStatus().get((String) shp.get("id")));
    assertEquals(404, call(warehouse, "DELETE", "/shipments/shp_9", null).status());
    var eq =
        Json.readObject(
            call(warehouse, "POST", "/equipment-orders", "{\"item\":\"laptop\",\"for\":\"Ada\"}")
                .body());
    assertTrue(warehouse.ship((String) eq.get("id")));
    assertFalse(warehouse.ship("eq_9"));
    assertTrue(
        call(warehouse, "GET", "/equipment-orders/" + eq.get("id"), null)
            .body()
            .contains("shipped"));
    assertEquals(404, call(warehouse, "GET", "/equipment-orders/eq_9", null).status());
  }

  @Test
  void unknownEndpointAndOversizedBody() throws Exception {
    assertEquals(404, call(fakes.billing(), "GET", "/nope", null).status());
    assertEquals(
        413,
        call(fakes.billing(), "POST", "/refunds", "x".repeat(FakeService.MAX_BODY_BYTES + 1))
            .status());
    assertTrue(fakes.billing().requests() >= 2);
  }

  @Test
  void slowFaultDelaysTheAnswer() throws Exception {
    fakes.billing().faults().slow("/orders", 1, Duration.ofMillis(300));
    var quick = new HttpJson(Duration.ofMillis(50));
    assertThrows(
        java.net.http.HttpTimeoutException.class,
        () ->
            quick.send(
                "GET",
                fakes.billing().baseUri().resolve("/orders/1042"),
                Map.of("Authorization", "Bearer " + token),
                null,
                ""));
  }

  @Test
  void tokenAuthorityRotatesAndRevokes() {
    var authority = new TokenAuthority(clock);
    var issued = authority.issue("u", "c", Set.of("a"), Duration.ofMinutes(1));
    assertTrue(issued.accessToken().startsWith(TokenAuthority.ACCESS_PREFIX));
    assertTrue(authority.validate(issued.accessToken()).orElseThrow().has("a"));
    var next = authority.refresh(issued.refreshToken(), Duration.ofMinutes(1)).orElseThrow();
    assertTrue(authority.validate(issued.accessToken()).isEmpty());
    assertTrue(authority.refresh(issued.refreshToken(), Duration.ofMinutes(1)).isEmpty());
    assertTrue(authority.revoke(next.refreshToken()));
    assertTrue(authority.validate(next.accessToken()).isEmpty());
    assertFalse(authority.revoke("nothing"));
    var other = authority.issue("v", "c", Set.of("a"), Duration.ofMinutes(1));
    clock.advance(TokenAuthority.REFRESH_TTL);
    assertTrue(authority.refresh(other.refreshToken(), Duration.ofMinutes(1)).isEmpty());
  }

  @Test
  void tokenAuthorityCapsLiveGrants() {
    var authority = new TokenAuthority(clock);
    for (int i = 0; i < TokenAuthority.MAX_GRANTS; i++) {
      authority.issue("u", "c", Set.of("a"), Duration.ofMinutes(1));
    }
    assertThrows(
        IllegalStateException.class,
        () -> authority.issue("u", "c", Set.of("a"), Duration.ofMinutes(1)));
    clock.advance(TokenAuthority.REFRESH_TTL);
    authority.issue("u", "c", Set.of("a"), Duration.ofMinutes(1));
    assertEquals(1, authority.revokeSubject("u"));
  }

  @Test
  void manualClockOnlyMovesForward() {
    assertThrows(IllegalArgumentException.class, () -> clock.advance(Duration.ofSeconds(-1)));
    assertThrows(
        UnsupportedOperationException.class, () -> clock.withZone(java.time.ZoneOffset.UTC));
    assertEquals(java.time.ZoneOffset.UTC, clock.getZone());
  }

  @Test
  void jsonRejectsDuplicatesAndTrailingText() {
    assertThrows(IllegalArgumentException.class, () -> Json.readObject("{\"a\":1,\"a\":2}"));
    assertThrows(IllegalArgumentException.class, () -> Json.readObject("{} x"));
    assertThrows(IllegalArgumentException.class, () -> Json.readObject("null"));
    assertTrue(Json.readObject("  ").isEmpty());
    assertThrows(IllegalArgumentException.class, () -> Json.write(new Object()));
  }

  @Test
  void baseUriIsLoopback() {
    URI uri = fakes.crm().baseUri();
    assertTrue(uri.toString().startsWith("http://127.0.0.1:"));
  }
}
