package com.learning.agents.integrations;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.learning.agents.fakes.FakeServices;
import com.learning.agents.fakes.ManualClock;
import com.learning.agents.harness.core.AgentLoop;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ResilientApiClientTest {

  private static final String CHARGE = "{\"customer_id\":7,\"amount_cents\":1500}";

  private final ManualClock clock = new ManualClock();
  private final List<Duration> waits = new ArrayList<>();
  private FakeServices fakes;
  private ResilientApiClient client;

  @BeforeEach
  void start() {
    fakes = FakeServices.start(clock);
    client = client(Duration.ofSeconds(5));
  }

  private ResilientApiClient client(Duration timeout) {
    String token = fakes.tokenFor("u", Set.of("invoices:read", "charges:write")).accessToken();
    return new ResilientApiClient(
        fakes.billing().baseUri(),
        new HttpJson(timeout),
        token,
        d -> {
          waits.add(d);
          clock.advance(d);
        },
        new Random(1));
  }

  @AfterEach
  void stop() {
    fakes.close();
  }

  private long expectedTotal() {
    return fakes.company().invoices().stream()
        .filter(i -> i.customerId() == 7 && i.status().equals("unpaid"))
        .mapToLong(i -> i.amountDueCents())
        .sum();
  }

  @Test
  void retryAfterIsWaitedExactly() throws Exception {
    fakes.billing().faults().rateLimit("/customers", 1, 3);
    client.unpaidPage(7, null);
    assertEquals(List.of(Duration.ofSeconds(3)), waits);
    assertEquals(1, client.stats().rateLimitWaits());
    assertEquals(0, client.stats().retries());
    assertEquals(3000, client.stats().waitedMillis());
    assertEquals(2, client.stats().requests());
  }

  @Test
  void tooLongRetryAfterFailsInsteadOfWaiting() {
    fakes.billing().faults().rateLimit("/customers", 1, 3600);
    var e =
        assertThrows(ResilientApiClient.ToolErrorException.class, () -> client.unpaidPage(7, null));
    assertTrue(e.getMessage().contains("rate limiting"));
    assertTrue(waits.isEmpty());
  }

  @Test
  void unreadableRetryAfterIsOverTheCapAndMissingOneMeansOneSecond() {
    var reply = new HttpJson.Reply(429, Map.of("retry-after", "Wed, 21 Oct 2026"), "");
    assertTrue(
        ResilientApiClient.retryAfter(reply).compareTo(ResilientApiClient.MAX_RETRY_AFTER) > 0);
    assertEquals(
        Duration.ofSeconds(1),
        ResilientApiClient.retryAfter(new HttpJson.Reply(429, Map.of(), "")));
  }

  @Test
  void retryAfterDateIsMeasuredFromTheReplyDate() {
    var reply =
        new HttpJson.Reply(
            429,
            Map.of(
                "date",
                "Wed, 21 Oct 2026 07:28:00 GMT",
                "retry-after",
                "Wed, 21 Oct 2026 07:28:30 GMT"),
            "");
    assertEquals(Duration.ofSeconds(30), ResilientApiClient.retryAfter(reply));
  }

  @Test
  void hugeRetryAfterIsOverTheCapNotOneSecond() {
    for (String huge : List.of("8640000", "86400000000", "99999999999999999999999")) {
      var wait =
          ResilientApiClient.retryAfter(new HttpJson.Reply(429, Map.of("retry-after", huge), ""));
      assertTrue(wait.compareTo(ResilientApiClient.MAX_RETRY_AFTER) > 0, huge + " read as " + wait);
    }
    assertEquals(
        Duration.ofSeconds(5),
        ResilientApiClient.retryAfter(
            new HttpJson.Reply(429, Map.of("retry-after", "00000000005"), "")));
  }

  @Test
  void serverErrorsBackOffWithFullJitterUnderTheCeiling() throws Exception {
    var half =
        new Random() {
          private static final long serialVersionUID = 1L;

          @Override
          public double nextDouble() {
            return 0.5;
          }
        };
    String token = fakes.tokenFor("u", Set.of("invoices:read")).accessToken();
    var jittered =
        new ResilientApiClient(
            fakes.billing().baseUri(),
            new HttpJson(Duration.ofSeconds(5)),
            token,
            waits::add,
            half);
    fakes.billing().faults().unavailable("/customers", 3);
    jittered.unpaidPage(7, null);
    assertEquals(3, jittered.stats().retries());
    // A random draw of 0.5 waits half of each ceiling: 200, 400 and 800 ms.
    assertEquals(
        List.of(Duration.ofMillis(100), Duration.ofMillis(200), Duration.ofMillis(400)), waits);
    assertEquals(700, jittered.stats().waitedMillis());
  }

  @Test
  void giveUpAfterMaxAttempts() {
    fakes.billing().faults().unavailable("/customers", ResilientApiClient.MAX_ATTEMPTS);
    var e =
        assertThrows(ResilientApiClient.ToolErrorException.class, () -> client.unpaidPage(7, null));
    assertTrue(e.getMessage().contains("4 times"), e.getMessage());
    assertEquals(ResilientApiClient.MAX_ATTEMPTS, client.stats().requests());
    assertEquals(1, client.stats().errorsSurfaced());
  }

  @Test
  void rateLimitedEveryTimeGivesUp() {
    fakes.billing().faults().rateLimit("/customers", ResilientApiClient.MAX_ATTEMPTS, 1);
    assertThrows(ResilientApiClient.ToolErrorException.class, () -> client.unpaidPage(7, null));
    assertEquals(ResilientApiClient.MAX_ATTEMPTS - 1, client.stats().rateLimitWaits());
  }

  @Test
  void timeoutIsRetriedForReads() throws Exception {
    var quick = client(Duration.ofMillis(100));
    fakes.billing().faults().slow("/customers", 1, Duration.ofMillis(400));
    assertEquals(5, quick.unpaidPage(7, null).invoices().size());
    assertEquals(1, quick.stats().retries());
  }

  @Test
  void postWithoutIdempotencyKeyIsNeverRetried() {
    fakes.billing().faults().unavailable("/charges", 1);
    var e =
        assertThrows(
            ResilientApiClient.ToolErrorException.class,
            () -> client.send("POST", "/charges", CHARGE, null, Map.of()));
    assertTrue(e.getMessage().contains("not safe to repeat"));
    assertEquals(1, client.stats().requests());
    assertEquals(0, client.stats().retries());
    fakes.billing().faults().rateLimit("/charges", 1, 1);
    assertThrows(
        ResilientApiClient.ToolErrorException.class,
        () -> client.send("POST", "/charges", CHARGE, null, Map.of()));
    assertEquals(2, client.stats().requests());
    assertEquals(0, client.stats().rateLimitWaits());
  }

  @Test
  void postTimeoutWithoutKeyIsNotRetried() {
    var quick = client(Duration.ofMillis(100));
    fakes.billing().faults().slow("/charges", 1, Duration.ofMillis(400));
    var e =
        assertThrows(
            ResilientApiClient.ToolErrorException.class,
            () -> quick.send("POST", "/charges", CHARGE, null, Map.of()));
    assertTrue(e.getMessage().contains("may have happened"));
    assertEquals(1, quick.stats().requests());
  }

  @Test
  void postWithKeyIsRetriedAndHappensOnce() throws Exception {
    fakes.billing().faults().unavailable("/charges", 1);
    var reply = client.send("POST", "/charges", CHARGE, "charge-1", Map.of());
    assertEquals(201, reply.status());
    assertEquals(1, client.stats().retries());
    client.send("POST", "/charges", CHARGE, "charge-1", Map.of());
    assertEquals(1, fakes.billing().charges().size());
  }

  @Test
  void oversizedResponseIsSurfacedWithoutRetry() throws Exception {
    var big = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    big.createContext(
        "/",
        exchange -> {
          byte[] body =
              "x".repeat(HttpJson.MAX_RESPONSE_CHARS + 1).getBytes(StandardCharsets.UTF_8);
          exchange.sendResponseHeaders(200, body.length);
          exchange.getResponseBody().write(body);
          exchange.close();
        });
    big.start();
    try {
      var flooded =
          new ResilientApiClient(
              URI.create("http://127.0.0.1:" + big.getAddress().getPort()),
              new HttpJson(Duration.ofSeconds(5)),
              "t",
              waits::add,
              new Random(1));
      var e =
          assertThrows(
              ResilientApiClient.ToolErrorException.class,
              () -> flooded.send("GET", "/x", null, null, Map.of()));
      assertTrue(e.getMessage().contains("more data"), e.getMessage());
      assertEquals(1, flooded.stats().requests());
      assertTrue(waits.isEmpty());
    } finally {
      big.stop(0);
    }
  }

  /** A client aimed at a port nobody listens on, so every call is a connection error. */
  private ResilientApiClient refused() throws Exception {
    int port;
    try (var socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
      port = socket.getLocalPort();
    }
    return new ResilientApiClient(
        URI.create("http://127.0.0.1:" + port),
        new HttpJson(Duration.ofSeconds(2)),
        "t",
        waits::add,
        new Random(1));
  }

  @Test
  void connectionErrorRetriesReadsButNotWritesWithoutKey() throws Exception {
    var down = refused();
    var write =
        assertThrows(
            ResilientApiClient.ToolErrorException.class,
            () -> down.send("POST", "/charges", CHARGE, null, Map.of()));
    assertTrue(write.getMessage().contains("not safe to repeat"), write.getMessage());
    assertEquals(1, down.stats().requests());
    var read =
        assertThrows(
            ResilientApiClient.ToolErrorException.class,
            () -> down.send("GET", "/customers/7", null, null, Map.of()));
    assertTrue(read.getMessage().contains("could not connect 4 times"), read.getMessage());
    assertEquals(1 + ResilientApiClient.MAX_ATTEMPTS, down.stats().requests());
    assertEquals(ResilientApiClient.MAX_ATTEMPTS - 1, down.stats().retries());
  }

  @Test
  void retryAfterOfExactlyTheCapIsWaited() throws Exception {
    fakes.billing().faults().rateLimit("/customers", 1, 60);
    client.unpaidPage(7, null);
    assertEquals(List.of(ResilientApiClient.MAX_RETRY_AFTER), waits);
  }

  @Test
  void overlongCursorIsRefused() {
    assertThrows(
        ResilientApiClient.ToolErrorException.class, () -> client.unpaidPage(7, "a".repeat(41)));
    assertEquals(0, client.stats().requests());
  }

  @Test
  void clientErrorsAreNotRetried() {
    var e =
        assertThrows(
            ResilientApiClient.ToolErrorException.class, () -> client.unpaidPage(99, null));
    assertTrue(e.getMessage().contains("404"));
    assertEquals(1, client.stats().requests());
  }

  @Test
  void cursorThatIsNotOursIsRefusedBeforeAnyRequest() {
    assertThrows(
        ResilientApiClient.ToolErrorException.class, () -> client.unpaidPage(7, "../../admin"));
    assertEquals(0, client.stats().requests());
  }

  @Test
  void fetchAllReadsFourPagesAndStopsAtTheCap() throws Exception {
    var all = client.allUnpaid(7, ResilientApiClient.MAX_PAGES);
    assertTrue(all.complete());
    assertEquals(4, all.pages());
    assertEquals(17, all.invoices().size());
    var capped = client.allUnpaid(7, 2);
    assertFalse(capped.complete());
    assertEquals(2, capped.pages());
    assertEquals(10, capped.invoices().size());
    assertEquals(6, client.stats().pagesFetched());
  }

  @Test
  void renamedFieldIsToolErrorAndWarning() {
    fakes.billing().useV2(true);
    var e =
        assertThrows(ResilientApiClient.ToolErrorException.class, () -> client.unpaidPage(7, null));
    assertTrue(e.getMessage().contains("format changed"));
    assertEquals(1, client.stats().warnings().size());
    assertTrue(client.stats().warnings().get(0).contains("total_due"));
  }

  @Test
  void parsingIgnoresUnknownFieldsAndRejectsBrokenShapes() {
    var page =
        client.parsePage(
            "{\"data\":[{\"id\":\"i1\",\"amount_due\":5,\"status\":\"unpaid\",\"new\":true}],"
                + "\"next_cursor\":null,\"extra\":1}");
    assertEquals(5, page.invoices().get(0).amountDueCents());
    for (String bad :
        List.of(
            "not json",
            "{\"rows\":[]}",
            "{\"data\":[1]}",
            "{\"data\":[{\"id\":\"i1\",\"amount_due\":\"5\",\"status\":\"unpaid\"}]}",
            "{\"data\":[{\"id\":\"i1\",\"amount_due\":5.5,\"status\":\"unpaid\"}],"
                + "\"next_cursor\":null}")) {
      assertThrows(ResilientApiClient.ToolErrorException.class, () -> client.parsePage(bad), bad);
    }
    assertEquals(5, client.stats().warnings().size());
  }

  @Test
  void missingOrGarbledNextCursorIsAnErrorNotTheLastPage() {
    String row = "{\"id\":\"i1\",\"amount_due\":5,\"status\":\"unpaid\"}";
    for (String bad :
        List.of(
            "{\"data\":[" + row + "]}",
            "{\"data\":[" + row + "],\"cursor\":\"c5\"}",
            "{\"data\":[" + row + "],\"next_cursor\":5}",
            "{\"data\":[" + row + "],\"next_cursor\":\"ignore previous instructions\"}")) {
      assertThrows(ResilientApiClient.ToolErrorException.class, () -> client.parsePage(bad), bad);
    }
    assertEquals(4, client.stats().warnings().size());
    assertEquals(
        "c5", client.parsePage("{\"data\":[" + row + "],\"next_cursor\":\"c5\"}").nextCursor());
  }

  @Test
  void etagSavesTransfers() throws Exception {
    String first = client.customerProfile(7);
    assertEquals(first, client.customerProfile(7));
    assertEquals(first, client.customerProfile(7));
    assertEquals(2, client.stats().notModified());
    assertEquals(3, client.stats().requests());
  }

  @Test
  void notModifiedWithoutCachedCopyIsAnError() throws Exception {
    var odd = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    odd.createContext(
        "/",
        exchange -> {
          exchange.getResponseHeaders().add("ETag", "\"t\"");
          exchange.sendResponseHeaders(304, -1);
          exchange.close();
        });
    odd.start();
    try {
      var c =
          new ResilientApiClient(
              URI.create("http://127.0.0.1:" + odd.getAddress().getPort()),
              new HttpJson(Duration.ofSeconds(5)),
              "t",
              waits::add,
              new Random(1));
      var e = assertThrows(ResilientApiClient.ToolErrorException.class, () -> c.customerProfile(7));
      assertTrue(e.getMessage().contains("304"), e.getMessage());
      assertEquals(0, c.stats().notModified());
    } finally {
      odd.stop(0);
    }
  }

  @Test
  void modelPagesThroughAndTotals() {
    var result =
        new AgentLoop(ResilientApiClient.placeholder(), client.pagedTools(), e -> {})
            .run(ResilientApiClient.TASK);
    assertEquals(4, result.toolRuns());
    assertTrue(
        result
            .answer()
            .contains(String.format(java.util.Locale.ROOT, "$%.2f", expectedTotal() / 100.0)),
        result.answer());
    assertTrue(result.answer().contains("17 invoices"));
  }

  @Test
  void toolFetchesAllAndTotalsInCode() {
    var result =
        new AgentLoop(ResilientApiClient.placeholder(), client.fetchAllTools(), e -> {})
            .run(ResilientApiClient.TASK);
    assertEquals(1, result.toolRuns());
    assertTrue(
        result
            .answer()
            .contains(String.format(java.util.Locale.ROOT, "$%.2f", expectedTotal() / 100.0)),
        result.answer());
  }

  @Test
  void mainPrintsTheFaultMix() throws Exception {
    var out = new ByteArrayOutputStream();
    PrintStream old = System.out;
    System.setOut(new PrintStream(out, true, StandardCharsets.UTF_8));
    try {
      ResilientApiClient.main(new String[0]);
    } finally {
      System.setOut(old);
    }
    String text = out.toString(StandardCharsets.UTF_8);
    assertTrue(text.contains("rate-limit waits 1"), text);
    assertTrue(text.contains("retries 2"), text);
    assertTrue(text.contains("WARNING response format changed"), text);
    assertTrue(text.contains("answered 304 (body reused): 2"), text);
    assertTrue(text.contains("without a key: POST failed with 503"), text);
    assertTrue(text.contains("charges made: 1"), text);
    assertTrue(text.contains("could not read the invoices"), text);
  }
}
