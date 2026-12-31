package com.learning.agents.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.learning.agents.fakes.Json;
import com.learning.agents.fakes.ManualClock;
import com.learning.agents.integrations.SecretStore;
import com.learning.agents.service.AgentHttpService.Limits;
import com.learning.agents.service.AgentHttpService.RunEnd;
import com.learning.agents.service.AgentHttpService.Status;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AgentHttpServiceTest {

  private static final String KEY_A = "alpha-secret-value";
  private static final String KEY_B = "bravo-secret-value";
  private static final Map<String, String> ENV = Map.of("KEY_A", KEY_A, "KEY_B", KEY_B);

  private final HttpClient client = HttpClient.newHttpClient();
  private final BlockingQueue<RunEnd> ends = new LinkedBlockingQueue<>();
  private final List<AgentHttpService> services = new ArrayList<>();
  private final ManualClock clock = new ManualClock();

  @AfterEach
  void stop() {
    services.forEach(AgentHttpService::close);
  }

  /** A model that waits for a release, and says whether it saw an interrupt. */
  private static final class Gate implements Function<String, String> {
    final Semaphore entered = new Semaphore(0);
    final CountDownLatch release = new CountDownLatch(1);
    final boolean ignoreInterrupt;

    Gate(boolean ignoreInterrupt) {
      this.ignoreInterrupt = ignoreInterrupt;
    }

    @Override
    public String apply(String prompt) {
      entered.release();
      boolean interrupted = false;
      while (true) {
        try {
          release.await();
          break;
        } catch (InterruptedException e) {
          interrupted = true;
          if (!ignoreInterrupt) {
            break;
          }
        }
      }
      if (interrupted) {
        Thread.currentThread().interrupt();
      }
      return "FINAL: finished";
    }
  }

  private AgentHttpService start(Function<String, String> llm, Limits limits, SessionStore store)
      throws IOException {
    var service =
        new AgentHttpService(
            llm,
            AgentHttpService.demoTools(),
            SecretStore.environment(ENV),
            List.of("KEY_A", "KEY_B"),
            store,
            limits,
            clock,
            0,
            ends::add);
    services.add(service);
    return service;
  }

  private AgentHttpService start(Function<String, String> llm) throws IOException {
    return start(llm, fast(Limits.defaults()), new SessionStore.InMemory(50));
  }

  private static Limits fast(Limits limits) {
    return limits.withHeartbeat(Duration.ofMillis(20), Duration.ofMillis(300));
  }

  private String url(AgentHttpService service, String path) {
    return "http://127.0.0.1:" + service.port() + path;
  }

  private HttpResponse<String> post(AgentHttpService service, String path, String key, String body)
      throws Exception {
    var builder =
        HttpRequest.newBuilder(URI.create(url(service, path)))
            .timeout(Duration.ofSeconds(8))
            .header("Content-Type", "application/json")
            .POST(BodyPublishers.ofString(body));
    if (key != null) {
      builder.header("X-Api-Key", key);
    }
    return client.send(builder.build(), BodyHandlers.ofString());
  }

  private CompletableFuture<HttpResponse<String>> postAsync(
      AgentHttpService service, String path, String key, String body) {
    var request =
        HttpRequest.newBuilder(URI.create(url(service, path)))
            .header("Content-Type", "application/json")
            .header("X-Api-Key", key)
            .POST(BodyPublishers.ofString(body))
            .build();
    return client.sendAsync(request, BodyHandlers.ofString());
  }

  private HttpResponse<String> get(AgentHttpService service, String path, String key)
      throws Exception {
    var builder = HttpRequest.newBuilder(URI.create(url(service, path)));
    if (key != null) {
      builder.header("X-Api-Key", key);
    }
    return client.send(builder.build(), BodyHandlers.ofString());
  }

  private String newSession(AgentHttpService service, String key) throws Exception {
    var res = post(service, "/sessions", key, "");
    assertEquals(201, res.statusCode());
    return (String) Json.readObject(res.body()).get("id");
  }

  private static String message(String text) {
    return Json.write(Map.of("text", text));
  }

  private static List<String> eventNames(String body) {
    return body.lines().filter(l -> l.startsWith("event: ")).map(l -> l.substring(7)).toList();
  }

  private RunEnd nextEnd() throws InterruptedException {
    RunEnd end = ends.poll(10, TimeUnit.SECONDS);
    assertNotNull(end, "no run ended in time");
    return end;
  }

  // ---- the stream ----

  @Test
  void streamsEventsInOrderAsOneLineOfJsonEach() throws Exception {
    var service = start(AgentHttpService.placeholder());
    String id = newSession(service, KEY_A);
    var res = post(service, "/sessions/" + id + "/messages", KEY_A, message("12 plus 30?"));
    assertEquals(200, res.statusCode());
    assertTrue(res.headers().firstValue("Content-Type").orElse("").startsWith("text/event-stream"));
    var names = eventNames(res.body());
    assertEquals(
        List.of("turn", "tool_call", "tool_result", "turn", "stopped"), names.subList(0, 5));
    assertEquals("done", names.get(names.size() - 1));
    assertTrue(names.subList(5, names.size() - 1).stream().allMatch("text"::equals));
    var answer = new StringBuilder();
    for (String line : res.body().lines().toList()) {
      if (line.startsWith("data: ")) {
        var data = Json.readObject(line.substring(6));
        if (data.containsKey("chunk")) {
          String chunk = (String) data.get("chunk");
          assertTrue(chunk.length() <= 24);
          answer.append(chunk);
        }
      }
    }
    assertEquals("The sum of 12 and 30 is 42, worked out by the add tool.", answer.toString());
    assertTrue(res.body().contains("\"resultChars\":2"));
    assertFalse(res.body().contains("\"42\""), "a tool result is sent as a size only");
    assertEquals(new RunEnd(id, Status.COMPLETED), nextEnd());
  }

  @Test
  void newlineInDataCannotStartAnotherField() {
    String frame = AgentHttpService.sse("text", Map.of("chunk", "a\nevent: evil\r\n\r\ndata: x"));
    assertTrue(frame.endsWith("\n\n"));
    assertEquals(2, frame.strip().lines().count(), frame);
    assertEquals("event: text", frame.lines().findFirst().orElseThrow());
  }

  @Test
  void historyHoldsTheTurnsAndTheCapIsVisible() throws Exception {
    var service = start(AgentHttpService.placeholder());
    String id = newSession(service, KEY_A);
    post(service, "/sessions/" + id + "/messages", KEY_A, message("first"));
    var map = Json.readObject(get(service, "/sessions/" + id, KEY_A).body());
    assertEquals(0, map.get("droppedTurns"));
    var turns = (List<?>) map.get("history");
    assertEquals(2, turns.size());
    assertEquals("user", ((Map<?, ?>) turns.get(0)).get("role"));
    var session = new SessionStore.Session(id, "KEY_A", List.of(), 0);
    for (int i = 0; i < 15; i++) {
      session =
          session.with(
              new SessionStore.Turn("user", "m" + i), new SessionStore.Turn("assistant", "r"));
    }
    assertEquals(SessionStore.Session.MAX_TURNS, session.history().size());
    assertEquals(10, session.dropped());
    var cut = session.with(new SessionStore.Turn("user", "x".repeat(5_000)));
    assertEquals(
        SessionStore.Session.MAX_TURN_CHARS,
        cut.history().get(cut.history().size() - 1).text().length());
  }

  @Test
  void failingModelGivesShortFixedErrorAndNoInternalText() throws Exception {
    var service =
        start(prompt -> {
          throw new IllegalStateException("secret internal text with a stack");
        });
    String id = newSession(service, KEY_A);
    var res = post(service, "/sessions/" + id + "/messages", KEY_A, message("hi"));
    assertTrue(res.body().contains("the run failed"));
    assertFalse(res.body().contains("secret internal text"));
    assertEquals(Status.FAILED, nextEnd().status());
    var history = get(service, "/sessions/" + id, KEY_A).body();
    assertTrue(history.contains("(no answer: failed)"));
    assertEquals(1L, service.stats().ended().get(Status.FAILED));
  }

  // ---- keys and ownership ----

  @Test
  void missingWrongOrHugeKeyGets401WithoutEchoingIt() throws Exception {
    var service = start(AgentHttpService.placeholder());
    for (String key : new String[] {null, "", "wrong-key", "x".repeat(300)}) {
      var res = post(service, "/sessions", key, "");
      assertEquals(401, res.statusCode());
      assertEquals("{\"error\":\"missing or invalid API key\"}", res.body());
    }
    assertEquals(401, get(service, "/sessions/" + "0".repeat(32), "wrong-key").statusCode());
    assertEquals(5, service.stats().unauthorized());
  }

  @Test
  void sessionBelongsToItsKeyAndOtherKeysGet404() throws Exception {
    var service = start(AgentHttpService.placeholder());
    String id = newSession(service, KEY_A);
    assertEquals(200, get(service, "/sessions/" + id, KEY_A).statusCode());
    assertEquals(404, get(service, "/sessions/" + id, KEY_B).statusCode());
    assertEquals(
        404, post(service, "/sessions/" + id + "/messages", KEY_B, message("hi")).statusCode());
    assertEquals(404, post(service, "/sessions/" + id + "/cancel", KEY_B, "").statusCode());
    assertEquals(404, get(service, "/sessions/" + "0".repeat(32), KEY_A).statusCode());
    assertEquals(404, get(service, "/sessions/not-an-id", KEY_A).statusCode());
  }

  @Test
  void theHealthCheckAndThePageNeedNoKeyAndCarrySecurityHeaders() throws Exception {
    var service = start(AgentHttpService.placeholder());
    assertEquals(200, get(service, "/health", null).statusCode());
    for (String path : new String[] {"/", "/app.js", "/app.css"}) {
      var res = get(service, path, null);
      assertEquals(200, res.statusCode(), path);
      var headers = res.headers();
      assertEquals("nosniff", headers.firstValue("X-Content-Type-Options").orElse(""));
      assertEquals("no-store", headers.firstValue("Cache-Control").orElse(""));
      assertTrue(
          headers.firstValue("Content-Security-Policy").orElse("").contains("script-src 'self'"));
      assertTrue(headers.firstValue("Access-Control-Allow-Origin").isEmpty());
    }
    String js = get(service, "/app.js", null).body();
    assertFalse(js.contains("innerHTML"));
    assertTrue(js.contains("textContent"));
    assertFalse(js.contains("EventSource("));
    String page = get(service, "/", null).body();
    assertTrue(page.contains("<label for=\"key\">"));
    assertTrue(page.contains("aria-live=\"polite\""));
    assertFalse(page.contains("<script>"), "no inline script");
  }

  @Test
  void foreignHostHeaderIsRefused() throws Exception {
    var service = start(AgentHttpService.placeholder());
    String reply =
        raw(service, "GET /health HTTP/1.1\r\nHost: evil.example\r\nConnection: close\r\n\r\n");
    assertTrue(reply.startsWith("HTTP/1.1 403"), reply);
  }

  @Test
  void routesAnswerWithTheRightMethodAndContentChecks() throws Exception {
    var service = start(AgentHttpService.placeholder());
    var wrong = get(service, "/sessions", KEY_A);
    assertEquals(405, wrong.statusCode());
    assertEquals("POST", wrong.headers().firstValue("Allow").orElse(""));
    assertEquals(404, get(service, "/nothing", KEY_A).statusCode());
    assertEquals(404, get(service, "/" + "a".repeat(120), KEY_A).statusCode());
    String id = newSession(service, KEY_A);
    var text =
        client.send(
            HttpRequest.newBuilder(URI.create(url(service, "/sessions/" + id + "/messages")))
                .header("X-Api-Key", KEY_A)
                .header("Content-Type", "text/plain")
                .POST(BodyPublishers.ofString("hi"))
                .build(),
            BodyHandlers.ofString());
    assertEquals(415, text.statusCode());
    for (String body :
        new String[] {
          "not json", "{}", "{\"text\": \"  \"}", "{\"text\": 5}", message("x".repeat(1_001))
        }) {
      assertEquals(
          400, post(service, "/sessions/" + id + "/messages", KEY_A, body).statusCode(), body);
    }
    assertEquals(0, service.stats().started());
  }

  // ---- limits ----

  @Test
  void secondMessageWhileOneRunsGets409AndOnlyOneStarts() throws Exception {
    var gate = new Gate(false);
    var service = start(gate);
    String id = newSession(service, KEY_A);
    int callers = 6;
    var pool = Executors.newFixedThreadPool(callers);
    try {
      var results = new ArrayList<CompletableFuture<HttpResponse<String>>>();
      for (int i = 0; i < callers; i++) {
        results.add(
            CompletableFuture.supplyAsync(
                () -> {
                  try {
                    return post(service, "/sessions/" + id + "/messages", KEY_A, message("hi"));
                  } catch (Exception e) {
                    throw new IllegalStateException(e);
                  }
                },
                pool));
      }
      assertTrue(gate.entered.tryAcquire(10, TimeUnit.SECONDS));
      long refused = 0;
      long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
      while (refused < callers - 1 && System.nanoTime() < deadline) {
        refused = results.stream().filter(CompletableFuture::isDone).count();
        Thread.onSpinWait();
      }
      assertEquals(callers - 1, refused);
      for (var f : results) {
        if (f.isDone()) {
          assertEquals(409, f.get().statusCode());
        }
      }
      gate.release.countDown();
      int ok = 0;
      for (var f : results) {
        if (f.get(10, TimeUnit.SECONDS).statusCode() == 200) {
          ok++;
        }
      }
      assertEquals(1, ok);
    } finally {
      pool.shutdownNow();
    }
  }

  @Test
  void runLimitGives429WithWholeSecondRetryAfter() throws Exception {
    var gate = new Gate(false);
    var service =
        start(gate, fast(Limits.defaults()).withMaxRuns(1), new SessionStore.InMemory(10));
    String one = newSession(service, KEY_A);
    String two = newSession(service, KEY_A);
    var first = postAsync(service, "/sessions/" + one + "/messages", KEY_A, message("hi"));
    assertTrue(gate.entered.tryAcquire(10, TimeUnit.SECONDS));
    assertFalse(first.isDone());
    var refused = post(service, "/sessions/" + two + "/messages", KEY_A, message("hi"));
    assertEquals(429, refused.statusCode());
    assertEquals("1", refused.headers().firstValue("Retry-After").orElse(""));
    assertEquals(1, service.stats().busy());
    assertEquals(
        409, post(service, "/sessions/" + one + "/messages", KEY_A, message("hi")).statusCode());
    gate.release.countDown();
    assertEquals(200, first.get(10, TimeUnit.SECONDS).statusCode());
    assertEquals(Status.COMPLETED, nextEnd().status());
    assertEquals(
        200, post(service, "/sessions/" + two + "/messages", KEY_A, message("hi")).statusCode());
  }

  @Test
  void eachKeyHasItsOwnRateLimitWithRetryAfter() throws Exception {
    var service =
        start(
            AgentHttpService.placeholder(),
            fast(Limits.defaults()).withRate(2, Duration.ofSeconds(10)),
            new SessionStore.InMemory(10));
    assertEquals(404, get(service, "/sessions/" + "0".repeat(32), KEY_A).statusCode());
    assertEquals(404, get(service, "/sessions/" + "0".repeat(32), KEY_A).statusCode());
    var limited = get(service, "/sessions/" + "0".repeat(32), KEY_A);
    assertEquals(429, limited.statusCode());
    assertEquals("10", limited.headers().firstValue("Retry-After").orElse(""));
    assertEquals(404, get(service, "/sessions/" + "0".repeat(32), KEY_B).statusCode());
    clock.advance(Duration.ofSeconds(10));
    assertEquals(404, get(service, "/sessions/" + "0".repeat(32), KEY_A).statusCode());
    assertEquals(1, service.stats().rateLimited());
  }

  @Test
  void retryAfterRoundsPartSecondsUp() throws Exception {
    var service =
        start(
            AgentHttpService.placeholder(),
            fast(Limits.defaults()).withRate(1, Duration.ofMillis(1_500)),
            new SessionStore.InMemory(10));
    assertEquals(404, get(service, "/sessions/" + "0".repeat(32), KEY_A).statusCode());
    var limited = get(service, "/sessions/" + "0".repeat(32), KEY_A);
    assertEquals(429, limited.statusCode());
    assertEquals("2", limited.headers().firstValue("Retry-After").orElse(""));
  }

  @Test
  void anOversizeBodyGets413WhetherSizedOrChunked() throws Exception {
    var service =
        start(
            AgentHttpService.placeholder(),
            fast(Limits.defaults()).withMaxBodyBytes(64),
            new SessionStore.InMemory(10));
    String id = newSession(service, KEY_A);
    String path = "/sessions/" + id + "/messages";
    assertEquals(413, post(service, path, KEY_A, message("x".repeat(100))).statusCode());
    var chunked =
        client.send(
            HttpRequest.newBuilder(URI.create(url(service, path)))
                .header("X-Api-Key", KEY_A)
                .header("Content-Type", "application/json")
                .POST(
                    BodyPublishers.ofInputStream(() ->
                        new java.io.ByteArrayInputStream(
                            "{\"text\":\""
                                .concat("y".repeat(200))
                                .getBytes(StandardCharsets.UTF_8))))
                .build(),
            BodyHandlers.ofString());
    assertEquals(413, chunked.statusCode());
    assertEquals(200, post(service, path, KEY_A, message("ok")).statusCode());
    String reply =
        raw(
            service,
            "POST "
                + path
                + " HTTP/1.1\r\nHost: 127.0.0.1:"
                + service.port()
                + "\r\nX-Api-Key: "
                + KEY_A
                + "\r\n"
                + "Content-Type: application/json\r\n"
                + "Content-Length: abc\r\n"
                + "Connection: close\r\n\r\n");
    assertTrue(reply.startsWith("HTTP/1.1 400"), reply);
  }

  @Test
  void tooManyOrTooLargeHeadersGet431() throws Exception {
    var service =
        start(
            AgentHttpService.placeholder(),
            fast(Limits.defaults()).withHeaders(6, 400),
            new SessionStore.InMemory(10));
    String host = "Host: 127.0.0.1:" + service.port() + "\r\n";
    var many = new StringBuilder("GET /health HTTP/1.1\r\n" + host);
    for (int i = 0; i < 8; i++) {
      many.append("X-Extra-").append(i).append(": 1\r\n");
    }
    assertTrue(raw(service, many + "Connection: close\r\n\r\n").startsWith("HTTP/1.1 431"));
    String big =
        "GET /health HTTP/1.1\r\n"
            + host
            + "X-Big: "
            + "z".repeat(500)
            + "\r\nConnection: close\r\n\r\n";
    assertTrue(raw(service, big).startsWith("HTTP/1.1 431"));
    assertEquals(200, get(service, "/health", null).statusCode());
  }

  @Test
  void stalledBodyIsCutOffAtReadDeadline() throws Exception {
    var service =
        start(
            AgentHttpService.placeholder(),
            fast(Limits.defaults()).withBodyTimeout(Duration.ofMillis(200)),
            new SessionStore.InMemory(10));
    String id = newSession(service, KEY_A);
    try (var socket = new Socket(java.net.InetAddress.getLoopbackAddress(), service.port())) {
      socket.setSoTimeout(8_000);
      socket
          .getOutputStream()
          .write(
              ("POST /sessions/"
                      + id
                      + "/messages HTTP/1.1\r\nHost: 127.0.0.1:"
                      + service.port()
                      + "\r\nX-Api-Key: "
                      + KEY_A
                      + "\r\nContent-Type: application/json\r\nContent-Length: 40\r\n\r\n{\"te")
                  .getBytes(StandardCharsets.UTF_8));
      socket.getOutputStream().flush();
      long start = System.nanoTime();
      try {
        while (socket.getInputStream().read() != -1) {
          // drain until the server closes
        }
      } catch (IOException e) {
        // a reset is also a close
      }
      assertTrue(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(7));
    }
    assertEquals(0, service.stats().started());
  }

  @Test
  void theSessionLimitRefusesAndNeverEvicts() throws Exception {
    var service =
        start(
            AgentHttpService.placeholder(), fast(Limits.defaults()), new SessionStore.InMemory(1));
    String id = newSession(service, KEY_A);
    assertEquals(200, get(service, "/sessions/" + id, KEY_A).statusCode());
    var refused = post(service, "/sessions", KEY_A, "");
    assertEquals(429, refused.statusCode());
    assertEquals("60", refused.headers().firstValue("Retry-After").orElse(""));
    assertEquals(1, service.stats().sessionsRefused());
    assertEquals(200, get(service, "/sessions/" + id, KEY_A).statusCode());
  }

  // ---- cancel, disconnect, timeout ----

  @Test
  void cancelStopsTheRunAndSecondCancelFinds409() throws Exception {
    var gate = new Gate(false);
    var service = start(gate);
    String id = newSession(service, KEY_A);
    assertEquals(409, post(service, "/sessions/" + id + "/cancel", KEY_A, "").statusCode());
    var run = postAsync(service, "/sessions/" + id + "/messages", KEY_A, message("hi"));
    assertTrue(gate.entered.tryAcquire(10, TimeUnit.SECONDS));
    assertEquals(202, post(service, "/sessions/" + id + "/cancel", KEY_A, "").statusCode());
    var res = run.get(10, TimeUnit.SECONDS);
    assertTrue(res.body().contains("the run was cancelled"));
    assertTrue(res.body().contains("\"status\":\"cancelled\""));
    assertEquals(new RunEnd(id, Status.CANCELLED), nextEnd());
    assertEquals(409, post(service, "/sessions/" + id + "/cancel", KEY_A, "").statusCode());
    gate.release.countDown();
    assertEquals(
        200, post(service, "/sessions/" + id + "/messages", KEY_A, message("again")).statusCode());
  }

  @Test
  void disconnectCancelsTheRun() throws Exception {
    var gate = new Gate(false);
    var service = start(gate);
    String id = newSession(service, KEY_A);
    String body = message("hi");
    try (var socket = new Socket(java.net.InetAddress.getLoopbackAddress(), service.port())) {
      socket
          .getOutputStream()
          .write(
              ("POST /sessions/"
                      + id
                      + "/messages HTTP/1.1\r\nHost: 127.0.0.1:"
                      + service.port()
                      + "\r\nX-Api-Key: "
                      + KEY_A
                      + "\r\nContent-Type: application/json\r\nContent-Length: "
                      + body.length()
                      + "\r\n\r\n"
                      + body)
                  .getBytes(StandardCharsets.UTF_8));
      socket.getOutputStream().flush();
      assertTrue(gate.entered.tryAcquire(10, TimeUnit.SECONDS));
    }
    assertEquals(new RunEnd(id, Status.DISCONNECTED), nextEnd());
  }

  @Test
  void runPastItsTimeoutIsCancelledAndSaysSo() throws Exception {
    var gate = new Gate(false);
    var service =
        start(
            gate,
            fast(Limits.defaults()).withRunTimeout(Duration.ofMillis(100)),
            new SessionStore.InMemory(10));
    String id = newSession(service, KEY_A);
    var res = post(service, "/sessions/" + id + "/messages", KEY_A, message("hi"));
    assertTrue(res.body().contains("the run timed out"));
    assertEquals(Status.TIMED_OUT, nextEnd().status());
  }

  @Test
  void runThatIgnoresInterruptIsAnsweredForAndKeepsItsSlot() throws Exception {
    var gate = new Gate(true);
    var service =
        start(
            gate,
            fast(Limits.defaults()).withRunTimeout(Duration.ofMillis(50)).withMaxRuns(1),
            new SessionStore.InMemory(10));
    String id = newSession(service, KEY_A);
    var res = post(service, "/sessions/" + id + "/messages", KEY_A, message("hi"));
    assertTrue(res.body().contains("\"status\":\"timed_out\""));
    assertNull(ends.poll(), "the run has not ended yet");
    String other = newSession(service, KEY_A);
    assertEquals(
        429, post(service, "/sessions/" + other + "/messages", KEY_A, message("hi")).statusCode());
    gate.release.countDown();
    assertEquals(Status.TIMED_OUT, nextEnd().status());
  }

  @Test
  void loopThatNeverAnswersEndsStoppedWithRejectedEvents() throws Exception {
    var service = start(prompt -> "no protocol line here");
    String id = newSession(service, KEY_A);
    var res = post(service, "/sessions/" + id + "/messages", KEY_A, message("hi"));
    assertTrue(eventNames(res.body()).contains("rejected"));
    assertTrue(res.body().contains("the agent stopped without an answer"));
    assertEquals(new RunEnd(id, Status.STOPPED), nextEnd());
  }

  @Test
  void anUnsafelyStoredKeyIsSkippedAndTheOtherKeyStillWorks() throws Exception {
    SecretStore flaky =
        name -> {
          if (name.equals("KEY_A")) {
            throw new SecurityException("world readable");
          }
          return java.util.Optional.of(KEY_B);
        };
    var service =
        new AgentHttpService(
            AgentHttpService.placeholder(),
            AgentHttpService.demoTools(),
            flaky,
            List.of("KEY_A", "KEY_B"),
            new SessionStore.InMemory(5),
            fast(Limits.defaults()),
            clock,
            0,
            ends::add);
    services.add(service);
    assertEquals(401, post(service, "/sessions", KEY_A, "").statusCode());
    assertEquals(201, post(service, "/sessions", KEY_B, "").statusCode());
  }

  @Test
  void serveWithoutKeysSaysSoAndReturns() throws Exception {
    var err = new ByteArrayOutputStream();
    var saved = System.err;
    System.setErr(new PrintStream(err, true, StandardCharsets.UTF_8));
    try {
      AgentHttpService.serve(AgentHttpService.placeholder(), 0, Map.of());
    } finally {
      System.setErr(saved);
    }
    assertTrue(err.toString(StandardCharsets.UTF_8).contains("AGENT_API_KEYS"));
  }

  @Test
  void startFromEnvironmentReadsKeysAndKeepsSessionsAsFiles(@TempDir Path dir) throws Exception {
    assertNull(AgentHttpService.startFromEnvironment(AgentHttpService.placeholder(), 0, Map.of()));
    var env =
        Map.of(
            "AGENT_API_KEYS", "KEY_A, KEY_B", "KEY_A", KEY_A, "AGENT_SESSIONS_DIR", dir.toString());
    var service = AgentHttpService.startFromEnvironment(AgentHttpService.placeholder(), 0, env);
    services.add(service);
    String id = newSession(service, KEY_A);
    assertTrue(Files.exists(dir.resolve(id + ".json")));
  }

  // ---- startup and demo ----

  @Test
  void theConstructorChecksTheKeyNames() {
    var store = new SessionStore.InMemory(1);
    var secrets = SecretStore.environment(ENV);
    var tools = AgentHttpService.demoTools();
    var llm = AgentHttpService.placeholder();
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new AgentHttpService(
                llm, tools, secrets, List.of(), store, Limits.defaults(), clock, 0, e -> {}));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new AgentHttpService(
                llm,
                tools,
                secrets,
                List.of("bad name"),
                store,
                Limits.defaults(),
                clock,
                0,
                e -> {}));
  }

  @Test
  void theNextMessageIsAcceptedAsSoonAsTheDoneEventArrives() throws Exception {
    var inner = new SessionStore.InMemory(5);
    SessionStore slow =
        new SessionStore() {
          @Override
          public java.util.Optional<Session> find(String id) {
            return inner.find(id);
          }

          @Override
          public java.util.Optional<Session> create(String owner) {
            return inner.create(owner);
          }

          @Override
          public void save(Session session) {
            try {
              Thread.sleep(500);
            } catch (InterruptedException e) {
              Thread.currentThread().interrupt();
            }
            inner.save(session);
          }

          @Override
          public boolean delete(String id) {
            return inner.delete(id);
          }

          @Override
          public int count() {
            return inner.count();
          }

          @Override
          public int corruptSkipped() {
            return 0;
          }
        };
    var service = start(AgentHttpService.placeholder(), fast(Limits.defaults()), slow);
    String id = newSession(service, KEY_A);
    String path = "/sessions/" + id + "/messages";
    var request =
        HttpRequest.newBuilder(URI.create(url(service, path)))
            .timeout(Duration.ofSeconds(8))
            .header("Content-Type", "application/json")
            .header("X-Api-Key", KEY_A)
            .POST(BodyPublishers.ofString(message("hi")))
            .build();
    var response = client.send(request, BodyHandlers.ofLines());
    try (var lines = response.body()) {
      assertTrue(lines.anyMatch("event: done"::equals), "no done event");
      assertEquals(200, post(service, path, KEY_A, message("again")).statusCode());
    }
  }

  @Test
  void unsavedSessionIsCounted() throws Exception {
    var inner = new SessionStore.InMemory(5);
    SessionStore failing =
        new SessionStore() {
          @Override
          public java.util.Optional<Session> find(String id) {
            return inner.find(id);
          }

          @Override
          public java.util.Optional<Session> create(String owner) {
            return inner.create(owner);
          }

          @Override
          public void save(Session session) throws IOException {
            throw new IOException("disk full");
          }

          @Override
          public boolean delete(String id) {
            return inner.delete(id);
          }

          @Override
          public int count() {
            return inner.count();
          }

          @Override
          public int corruptSkipped() {
            return 0;
          }
        };
    var service = start(AgentHttpService.placeholder(), fast(Limits.defaults()), failing);
    String id = newSession(service, KEY_A);
    assertEquals(
        200, post(service, "/sessions/" + id + "/messages", KEY_A, message("hi")).statusCode());
    assertEquals(Status.COMPLETED, nextEnd().status());
    assertEquals(1, service.stats().persistFailures());
  }

  @Test
  void theDemoRunsAndExits() throws Exception {
    var out = new ByteArrayOutputStream();
    var saved = System.out;
    System.setOut(new PrintStream(out, true, StandardCharsets.UTF_8));
    try {
      AgentHttpService.main(new String[0]);
    } finally {
      System.setOut(saved);
    }
    String text = out.toString(StandardCharsets.UTF_8);
    assertTrue(text.contains("with a wrong key -> 401"), text);
    assertTrue(text.contains("event: done"), text);
    assertTrue(text.contains("stats: "), text);
  }

  @Test
  void cancelledRunIsStillSavedInFileStore(@TempDir Path dir) throws Exception {
    var gate = new Gate(false);
    var service = start(gate, fast(Limits.defaults()), new SessionStore.FileStore(dir, 10));
    String id = newSession(service, KEY_A);
    var run = postAsync(service, "/sessions/" + id + "/messages", KEY_A, message("hi"));
    assertTrue(gate.entered.tryAcquire(10, TimeUnit.SECONDS));
    assertEquals(202, post(service, "/sessions/" + id + "/cancel", KEY_A, "").statusCode());
    run.get(10, TimeUnit.SECONDS);
    assertEquals(Status.CANCELLED, nextEnd().status());
    assertEquals(0, service.stats().persistFailures(), "the interrupt broke the file write");
    String history = get(service, "/sessions/" + id, KEY_A).body();
    assertTrue(history.contains("(no answer: cancelled)"), history);
  }

  @Test
  void deletingSessionFreesStoreAndOnlyItsOwnerMayDoIt() throws Exception {
    var gate = new Gate(false);
    var service = start(gate, fast(Limits.defaults()), new SessionStore.InMemory(1));
    String id = newSession(service, KEY_A);
    assertEquals(429, post(service, "/sessions", KEY_A, "").statusCode());
    assertEquals(404, delete(service, "/sessions/" + id, KEY_B).statusCode());
    final var run = postAsync(service, "/sessions/" + id + "/messages", KEY_A, message("hi"));
    assertTrue(gate.entered.tryAcquire(10, TimeUnit.SECONDS));
    assertEquals(409, delete(service, "/sessions/" + id, KEY_A).statusCode());
    gate.release.countDown();
    run.get(10, TimeUnit.SECONDS);
    nextEnd();
    var deleted = delete(service, "/sessions/" + id, KEY_A);
    assertEquals(204, deleted.statusCode());
    assertEquals("", deleted.body());
    assertEquals(404, get(service, "/sessions/" + id, KEY_A).statusCode());
    assertEquals(404, delete(service, "/sessions/" + id, KEY_A).statusCode());
    newSession(service, KEY_B);
  }

  private HttpResponse<String> delete(AgentHttpService service, String path, String key)
      throws Exception {
    var request =
        HttpRequest.newBuilder(URI.create(url(service, path)))
            .header("X-Api-Key", key)
            .DELETE()
            .build();
    return client.send(request, BodyHandlers.ofString());
  }

  private String raw(AgentHttpService service, String request) throws IOException {
    try (var socket = new Socket(java.net.InetAddress.getLoopbackAddress(), service.port())) {
      socket.setSoTimeout(8_000);
      socket.getOutputStream().write(request.getBytes(StandardCharsets.UTF_8));
      socket.getOutputStream().flush();
      InputStream in = socket.getInputStream();
      return new String(in.readNBytes(4_096), StandardCharsets.UTF_8);
    } catch (java.net.SocketException e) {
      return "closed";
    }
  }
}
