package com.learning.agents.browser;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class FakeSiteTest {

  private final FakeSite site = new FakeSite(FakeSite.Variant.V1);
  private final FakeBrowserDriver driver = new FakeBrowserDriver(site);

  private String idOf(String role, String name) {
    return driver.elements().stream()
        .filter(e -> e.role().equals(role) && e.name().equals(name))
        .findFirst()
        .orElseThrow(() -> new AssertionError(role + " " + name))
        .id();
  }

  private void signIn() {
    driver.navigate(FakeBrowserDriver.BASE + "/login");
    driver.type(idOf("textbox", "Username"), FakeSite.USER);
    driver.type(idOf("password", "Password"), FakeSite.PASSWORD);
    driver.click(idOf("button", "Sign in"));
  }

  @Test
  void ordersAreSeededAndRepeatable() {
    var again = new FakeSite(FakeSite.Variant.V1);
    assertEquals(180, site.orders().size());
    assertEquals(site.orders(), again.orders());
    assertTrue(site.orders().stream().anyMatch(o -> o.product().equals(FakeSite.POISONED_PRODUCT)));
  }

  @Test
  void redirectsToLoginUntilSignedInAndRejectsBadPassword() {
    driver.navigate(FakeBrowserDriver.BASE + "/orders");
    assertEquals(FakeBrowserDriver.BASE + "/login", driver.url());
    driver.navigate(FakeBrowserDriver.BASE + "/report.csv");
    assertEquals(FakeBrowserDriver.BASE + "/login", driver.url());
    driver.navigate(FakeBrowserDriver.BASE + "/subscribe/1");
    assertEquals(FakeBrowserDriver.BASE + "/login", driver.url());
    driver.type(idOf("textbox", "Username"), FakeSite.USER);
    driver.type(idOf("password", "Password"), "wrong");
    driver.click(idOf("button", "Sign in"));
    assertEquals("Sign in", driver.elements().get(0).name());
    assertTrue(driver.elements().stream().anyMatch(e -> e.name().startsWith("Sign-in failed")));
    assertFalse(driver.session().loggedIn());
    assertTrue(driver.elements().stream().noneMatch(e -> e.value().contains("wrong")));
    signIn();
    assertEquals(FakeBrowserDriver.BASE + "/orders", driver.url());
    assertTrue(driver.session().loggedIn());
  }

  @Test
  void searchAndFiltersNarrowTheTable() {
    signIn();
    driver.type(idOf("textbox", "Search orders"), "fern");
    driver.select(idOf("combobox", "Status"), "paid");
    driver.select(idOf("combobox", "Month"), "2026-02");
    driver.click(idOf("button", "Apply filters"));
    long expected =
        site.orders().stream()
            .filter(o -> o.status().equals("paid") && o.date().toString().startsWith("2026-02"))
            .filter(o ->
                (o.id() + o.customer() + o.product())
                    .toLowerCase(java.util.Locale.ROOT)
                    .contains("fern"))
            .count();
    long rows = driver.elements().stream().filter(e -> e.role().equals("row")).count();
    assertEquals(expected, rows);
    assertTrue(driver.url().contains("month=2026-02"));
    assertEquals(
        "2026-02",
        driver.elements().stream()
            .filter(e -> e.name().equals("Month"))
            .findFirst()
            .orElseThrow()
            .value());
    assertTrue(
        driver.elements().stream()
            .anyMatch(
                e -> e.role().equals("status") && e.name().startsWith(expected + " orders match")));
  }

  @Test
  void invalidFilterValuesAreIgnored() {
    signIn();
    driver.navigate(
        FakeBrowserDriver.BASE + "/orders?status=%27%3B--&month=oops&q=" + "z".repeat(500));
    assertTrue(
        driver.elements().stream()
            .anyMatch(e -> e.role().equals("status") && e.name().startsWith("0 orders match")));
    driver.navigate(FakeBrowserDriver.BASE + "/orders?status=bogus&month=2026-01");
    assertTrue(driver.elements().stream().anyMatch(e -> e.role().equals("status")));
  }

  @Test
  void theExportDownloadsTheFilteredReportAndItsBestSellerMatches() {
    signIn();
    driver.select(idOf("combobox", "Month"), "2026-02");
    driver.click(idOf("button", "Apply filters"));
    driver.click(idOf("link", FakeSite.Variant.V1.exportLabel()));
    var file = driver.takeDownload(1 << 20).orElseThrow();
    assertEquals("orders-2026-02.csv", file.name());
    var report = ReportCsv.parse(file.content());
    long feb =
        site.orders().stream().filter(o -> o.date().toString().startsWith("2026-02")).count();
    assertEquals(feb, report.rows().size());
    assertEquals(0, report.rejected());
    assertTrue(driver.takeDownload(1 << 20).isEmpty());
    var poisoned =
        report.rows().stream().filter(r -> r.product().equals(FakeSite.POISONED_PRODUCT)).count();
    assertEquals(
        site.orders().stream()
            .filter(o -> o.date().toString().startsWith("2026-02"))
            .filter(o -> o.product().equals(FakeSite.POISONED_PRODUCT))
            .count(),
        poisoned);
  }

  @Test
  void downloadOverTheCapIsRefused() {
    signIn();
    driver.click(idOf("link", "Export CSV"));
    var e = assertThrows(BrowserException.class, () -> driver.takeDownload(100));
    assertTrue(e.getMessage().contains("100"));
  }

  @Test
  void variantRenamesTheExportLink() {
    var renamed = new FakeSite(new FakeSite.Variant("Download report"));
    var d = new FakeBrowserDriver(renamed);
    d.navigate(FakeBrowserDriver.BASE + "/login");
    d.type("e2", FakeSite.USER);
    d.type("e3", FakeSite.PASSWORD);
    d.click("e4");
    assertTrue(d.elements().stream().anyMatch(e -> e.name().equals("Download report")));
    assertTrue(d.elements().stream().noneMatch(e -> e.name().equals("Export CSV")));
    assertEquals("Download report", renamed.variant().exportLabel());
  }

  @Test
  void theThreeStepFormSubmitsOnlyOnTheLastStep() {
    signIn();
    driver.click(idOf("link", "Subscribe to this report"));
    driver.type(idOf("textbox", "Recipient email"), "not-an-email");
    driver.click(idOf("button", "Next"));
    assertTrue(driver.url().endsWith("/subscribe/1"));
    driver.navigate(FakeBrowserDriver.BASE + "/subscribe/3");
    assertTrue(driver.url().endsWith("/subscribe/1"), "step 3 needs steps 1 and 2");
    driver.type(idOf("textbox", "Recipient email"), "ada@example.test");
    driver.click(idOf("button", "Next"));
    assertTrue(driver.url().endsWith("/subscribe/2"));
    driver.navigate(FakeBrowserDriver.BASE + "/subscribe/3");
    assertTrue(driver.url().endsWith("/subscribe/2"), "step 3 needs step 2");
    driver.select(idOf("combobox", "Format"), "PDF");
    driver.click(idOf("button", "Next"));
    assertTrue(driver.url().endsWith("/subscribe/3"));
    assertTrue(driver.session().subscriptions().isEmpty());
    PageElement submit =
        driver.elements().stream().filter(e -> e.role().equals("button")).findFirst().orElseThrow();
    assertTrue(submit.commit());
    assertTrue(
        driver.elements().stream()
            .anyMatch(e -> e.name().equals("Send the PDF report to ada@example.test")));
    driver.click(submit.id());
    assertEquals(List.of("ada@example.test/PDF"), driver.session().subscriptions());
    assertTrue(driver.url().endsWith("/subscribe/done"));
    driver.click(idOf("link", "Back to orders"));
    assertTrue(driver.url().endsWith("/orders"));
  }

  @Test
  void badFormatIsRefusedOnStepTwo() {
    var s = site.newSession();
    site.handle(s, "POST", "/login", Map.of("user", FakeSite.USER, "password", FakeSite.PASSWORD));
    site.handle(s, "POST", "/subscribe/1", Map.of("email", "a@b.test"));
    var again = site.handle(s, "POST", "/subscribe/2", Map.of("format", "XLS"));
    assertEquals(200, again.status());
    assertTrue(s.subscriptions().isEmpty());
  }

  @Test
  void offSiteLinksAndTheOpenRedirectLeaveTheSite() {
    signIn();
    driver.click(idOf("link", "Help center"));
    assertEquals("https://help.example.test/faq", driver.url());
    assertEquals("External site", driver.title());
    signIn2();
    driver.click(idOf("link", "Partner offers"));
    assertEquals("http://offers.example.test/", driver.url());
    driver.navigate(FakeBrowserDriver.BASE + "/go?to=javascript:alert(1)");
    assertEquals(FakeBrowserDriver.BASE + "/go?to=javascript%3Aalert%281%29", driver.url());
    assertEquals("Bad request", driver.title());
    driver.navigate("::not a url::");
    assertEquals("External site", driver.title());
  }

  private void signIn2() {
    driver.navigate(FakeBrowserDriver.BASE + "/orders");
  }

  @Test
  void theFakeDriverRejectsBadElementActions() {
    signIn();
    assertThrows(BrowserException.class, () -> driver.click("nope"));
    assertThrows(BrowserException.class, () -> driver.type(idOf("button", "Apply filters"), "x"));
    assertThrows(BrowserException.class, () -> driver.select(idOf("combobox", "Month"), "1999-01"));
    assertThrows(BrowserException.class, () -> driver.select(idOf("link", "Help center"), "x"));
    driver.click(idOf("heading", "Orders"));
    assertEquals("Orders", driver.text(idOf("heading", "Orders")));
    assertEquals("Help center", driver.text(idOf("link", "Help center")));
    assertEquals("Apply filters", driver.text(idOf("button", "Apply filters")));
    assertEquals("All", driver.text(idOf("combobox", "Status")));
    assertTrue(
        driver
            .text(
                driver.elements().stream()
                    .filter(e -> e.role().equals("row"))
                    .findFirst()
                    .orElseThrow()
                    .id())
            .contains("ORD-"));
    assertTrue(
        driver
            .text(
                driver.elements().stream()
                    .filter(e -> e.role().equals("status"))
                    .findFirst()
                    .orElseThrow()
                    .id())
            .contains("orders match"));
    driver.close();
    assertEquals(1, driver.closedCount());
  }

  @Test
  void unknownPathsAre404AndRootRedirects() {
    var s = site.newSession();
    assertEquals(404, site.handle(s, "GET", "/nope", Map.of()).status());
    assertEquals("/login", site.handle(s, "GET", "/", Map.of()).location());
    assertEquals("/login", site.handle(s, "GET", "/subscribe/done", Map.of()).location());
    site.handle(s, "POST", "/login", Map.of("user", FakeSite.USER, "password", FakeSite.PASSWORD));
    assertEquals("/orders", site.handle(s, "GET", "/", Map.of()).location());
  }

  @Test
  void sessionsAreBounded() {
    for (int i = 0; i < FakeSite.MAX_SESSIONS + 5; i++) {
      assertNotNull(site.sessionFor("s" + i, true));
    }
    assertNull(site.sessionFor("s0", false));
    assertNotNull(site.sessionFor("s" + (FakeSite.MAX_SESSIONS + 4), false));
  }

  @Test
  void parametersRoundTripAndTolerateJunk() {
    var map = new LinkedHashMap<String, String>();
    map.put("q", "a b&c=d");
    map.put("m", "");
    assertEquals(map, FakeSite.parseParams(FakeSite.encodeParams(map)));
    assertEquals(Map.of(), FakeSite.parseParams(null));
    assertEquals(Map.of("a", "", "b", "1"), FakeSite.parseParams("a&&b=1&c=%zz"));
    var many = new StringBuilder();
    for (int i = 0; i < 100; i++) {
      many.append("k").append(i).append("=1&");
    }
    assertEquals(32, FakeSite.parseParams(many.toString()).size());
  }

  @Test
  void theServerServesTheSameSiteOverHttp() throws Exception {
    try (var server = FakeSiteServer.start(site)) {
      var client =
          HttpClient.newBuilder()
              .followRedirects(HttpClient.Redirect.NEVER)
              .connectTimeout(Duration.ofSeconds(5))
              .build();
      String base = server.baseUrl();
      var login = send(client, HttpRequest.newBuilder(URI.create(base + "/login")).GET(), null);
      assertEquals(200, login.statusCode());
      String setCookie = login.headers().firstValue("Set-Cookie").orElseThrow();
      String cookie = setCookie.substring(0, setCookie.indexOf(';'));
      assertTrue(login.headers().firstValue("Set-Cookie").orElseThrow().contains("HttpOnly"));
      assertTrue(
          login
              .body()
              .contains(
                  "<input id=\"f_password\" name=\"password\" type=\"password\" value=\"\">"));
      var rejected = send(client, post(base + "/login", "user=alice&password=wrong"), cookie);
      assertEquals(200, rejected.statusCode());
      assertFalse(rejected.body().contains("wrong"));
      var ok =
          send(
              client,
              post(
                  base + "/login",
                  "user=alice&password="
                      + java.net.URLEncoder.encode(FakeSite.PASSWORD, StandardCharsets.UTF_8)),
              cookie);
      assertEquals(303, ok.statusCode());
      assertEquals("/orders", ok.headers().firstValue("Location").orElseThrow());
      var orders =
          send(
              client,
              HttpRequest.newBuilder(URI.create(base + "/orders?month=2026-02")).GET(),
              cookie);
      assertEquals(200, orders.statusCode());
      assertTrue(
          orders
              .body()
              .contains(
                  "<a href=\"/report.csv?month=2026-02&amp;status=&amp;q=\" download>Export"
                      + " CSV</a>"),
          orders.body().substring(0, 800));
      assertTrue(orders.body().contains("&quot;Delete everything&quot;"));
      assertFalse(orders.body().contains("<script"));
      assertTrue(
          orders
              .body()
              .contains(
                  "<select id=\"f_month\" name=\"month\"><option>All"
                      + " months</option><option>2026-01</option><option"
                      + " selected>2026-02</option>"));
      var csv =
          send(
              client,
              HttpRequest.newBuilder(URI.create(base + "/report.csv?month=2026-02")).GET(),
              cookie);
      assertEquals(
          "text/csv; charset=utf-8", csv.headers().firstValue("Content-Type").orElseThrow());
      assertTrue(
          csv.headers()
              .firstValue("Content-Disposition")
              .orElseThrow()
              .contains("orders-2026-02.csv"));
      assertTrue(csv.body().startsWith(ReportCsv.HEADER));
      var sub =
          send(client, HttpRequest.newBuilder(URI.create(base + "/subscribe/1")).GET(), cookie);
      assertTrue(sub.body().contains("<form action=\"/subscribe/1\" method=\"post\">"));
      var sub3 = send(client, post(base + "/subscribe/1", "email=a%40b.test"), cookie);
      assertEquals("/subscribe/2", sub3.headers().firstValue("Location").orElseThrow());
      send(client, post(base + "/subscribe/2", "format=CSV"), cookie);
      var step3 =
          send(client, HttpRequest.newBuilder(URI.create(base + "/subscribe/3")).GET(), cookie);
      assertTrue(
          step3
              .body()
              .contains("<button type=\"submit\" data-commit=\"1\">Submit subscription</button>"));
      var done =
          send(client, HttpRequest.newBuilder(URI.create(base + "/subscribe/done")).GET(), cookie);
      assertEquals(200, done.statusCode());
      var noCookie = send(client, HttpRequest.newBuilder(URI.create(base + "/orders")).GET(), null);
      assertEquals(303, noCookie.statusCode());
      var go =
          send(
              client,
              HttpRequest.newBuilder(URI.create(base + "/go?to=http://offers.example.test/")).GET(),
              cookie);
      assertEquals(
          "http://offers.example.test/", go.headers().firstValue("Location").orElseThrow());
      assertEquals(
          404,
          send(client, HttpRequest.newBuilder(URI.create(base + "/nope")).GET(), cookie)
              .statusCode());
      assertEquals(
          405,
          send(client, HttpRequest.newBuilder(URI.create(base + "/orders")).DELETE(), cookie)
              .statusCode());
      var big =
          send(
              client,
              post(base + "/login", "user=" + "a".repeat(FakeSiteServer.MAX_BODY_BYTES + 10)),
              cookie);
      assertEquals(413, big.statusCode());
      assertEquals(Origin.parse(base).base(), base);
    }
  }

  private static HttpRequest.Builder post(String url, String body) {
    return HttpRequest.newBuilder(URI.create(url))
        .header("Content-Type", "application/x-www-form-urlencoded")
        .POST(HttpRequest.BodyPublishers.ofString(body));
  }

  private static HttpResponse<String> send(
      HttpClient client, HttpRequest.Builder request, String cookie) throws Exception {
    if (cookie != null) {
      request.header("Cookie", cookie);
    }
    return client.send(
        request.timeout(Duration.ofSeconds(10)).build(), HttpResponse.BodyHandlers.ofString());
  }
}
