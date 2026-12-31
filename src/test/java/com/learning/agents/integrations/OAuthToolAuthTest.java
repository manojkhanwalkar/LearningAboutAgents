package com.learning.agents.integrations;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.learning.agents.fakes.FakeServices;
import com.learning.agents.fakes.ManualClock;
import com.learning.agents.fakes.OAuthServer;
import com.learning.agents.fakes.TokenAuthority;
import com.learning.agents.harness.core.AgentLoop;
import com.learning.agents.harness.core.StopReason;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

// OAuth is a proper name with internal capitals, which the style guide allows (its YouTubeImporter
// example); Checkstyle's abbreviation rule is stricter than the guide here.
@SuppressWarnings("checkstyle:AbbreviationAsWordInName")
class OAuthToolAuthTest {

  private final ManualClock clock = new ManualClock();
  private final Redactor redactor = new Redactor();
  private final List<String> trace = Collections.synchronizedList(new ArrayList<>());
  private final List<String> prompts = Collections.synchronizedList(new ArrayList<>());
  private final HttpJson http = new HttpJson(Duration.ofSeconds(5));
  private final AtomicInteger prompted = new AtomicInteger();
  private FakeServices fakes;
  private DeviceFlowClient flow;
  private TokenStore tokens;
  private boolean approve = true;

  @BeforeEach
  void start() {
    fakes = FakeServices.start(clock);
    SecretStore secrets =
        SecretStore.environment(Map.of(DeviceFlowClient.CLIENT_SECRET, fakes.clientSecret()))
            .redactedBy(redactor);
    flow =
        new DeviceFlowClient(
            fakes.oauth().baseUri(), http, secrets, clock, clock::advance, trace, redactor);
    tokens = new TokenStore(flow, clock);
  }

  @AfterEach
  void stop() {
    fakes.close();
  }

  private DeviceFlowClient.ConsentPrompt user() {
    return (uri, code, scopes) -> {
      prompted.incrementAndGet();
      assertTrue(uri.toString().endsWith("/device"));
      assertEquals(scopes, fakes.oauth().requestedScopes(code));
      if (approve) {
        fakes.oauth().approve(code, OAuthToolAuth.USER);
      } else {
        fakes.oauth().deny(code);
      }
    };
  }

  private OAuthToolAuth.ToolLayer layer() {
    return new OAuthToolAuth.ToolLayer(
        fakes.billing().baseUri(), http, flow, tokens, user(), trace, redactor);
  }

  private Function<String, String> recording(Function<String, String> llm) {
    return p -> {
      prompts.add(p);
      String reply = llm.apply(p);
      prompts.add(reply);
      return reply;
    };
  }

  @Test
  void deviceFlowPollsUntilTheUserApproves() {
    var codes = new ArrayList<String>();
    var sleeps = new AtomicInteger();
    var client =
        new DeviceFlowClient(
            fakes.oauth().baseUri(),
            http,
            SecretStore.environment(Map.of(DeviceFlowClient.CLIENT_SECRET, fakes.clientSecret())),
            clock,
            d -> {
              // The user approves while the program waits out the first interval.
              assertEquals(Duration.ofSeconds(5), d);
              sleeps.incrementAndGet();
              fakes.oauth().approve(codes.getLast(), "u-late");
            },
            trace,
            redactor);
    var t = client.authorize(Set.of("orders:read"), (uri, code, scopes) -> codes.add(code));
    assertEquals(1, sleeps.get());
    assertEquals(Set.of("orders:read"), t.scopes());
    assertEquals(clock.instant().plus(FakeServices.ACCESS_TTL), t.expiresAt());
    assertTrue(trace.stream().anyMatch(l -> l.contains("grant=device_code -> 400")));
    assertFalse(t.toString().contains(t.accessToken()));
    assertFalse(fakes.oauth().approve(codes.getLast(), "u-late"), "a used code is gone");
    assertFalse(fakes.oauth().deny("NOPE-NOPE"));
    assertTrue(fakes.oauth().requestedScopes("NOPE-NOPE").isEmpty());
  }

  @Test
  void slowDownRaisesTheIntervalForEveryLaterPoll() {
    var codes = new ArrayList<String>();
    var sleeps = new ArrayList<Duration>();
    var client =
        new DeviceFlowClient(
            fakes.oauth().baseUri(),
            http,
            SecretStore.environment(Map.of(DeviceFlowClient.CLIENT_SECRET, fakes.clientSecret())),
            clock,
            d -> {
              sleeps.add(d);
              // The first wait is cut short, so the second poll comes too soon.
              if (sleeps.size() > 1) {
                clock.advance(d);
              }
              if (sleeps.size() == 4) {
                fakes.oauth().approve(codes.getLast(), "u-slow");
              }
            },
            trace,
            redactor);
    client.authorize(Set.of("orders:read"), (uri, code, scopes) -> codes.add(code));
    assertEquals(
        List.of(
            Duration.ofSeconds(5),
            Duration.ofSeconds(10),
            Duration.ofSeconds(10),
            Duration.ofSeconds(10)),
        sleeps,
        "after slow_down every later poll waits the longer interval");
  }

  @Test
  void busyTokenEndpointKeepsTheTokensForTheNextTry() {
    var layer = layer();
    layer.consent(OAuthToolAuth.START_SCOPES);
    final String refreshToken = tokens.current().orElseThrow().refreshToken();
    clock.advance(FakeServices.ACCESS_TTL);
    fakes.oauth().faults().unavailable("/oauth/token", 1);
    var e = assertThrows(UncheckedIOException.class, tokens::accessToken);
    assertTrue(e.getMessage().contains("503"), e.getMessage());
    assertEquals(refreshToken, tokens.current().orElseThrow().refreshToken(), "kept for later");
    assertFalse(tokens.accessToken().isEmpty());
    assertEquals(1, tokens.refreshes());
    assertEquals(1, prompted.get(), "a busy server is not a reason to ask the user again");
  }

  @Test
  void anEndlessResponseBodyIsRefusedWithoutReadingItAll() throws Exception {
    var server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    byte[] chunk = new byte[8192];
    Arrays.fill(chunk, (byte) 'a');
    server.createContext(
        "/",
        ex -> {
          ex.sendResponseHeaders(200, 0);
          try (var out = ex.getResponseBody()) {
            while (true) {
              out.write(chunk);
            }
          } catch (IOException gone) {
            // The client hung up, as it should.
          }
        });
    server.start();
    try {
      var uri = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/");
      var e =
          assertTimeoutPreemptively(
              Duration.ofSeconds(10),
              () ->
                  assertThrows(IOException.class, () -> http.send("GET", uri, Map.of(), null, "")));
      assertTrue(e.getMessage().contains("over " + HttpJson.MAX_RESPONSE_CHARS), e.getMessage());
    } finally {
      server.stop(0);
    }
  }

  @Test
  void declinedConsentThrows() {
    approve = false;
    assertThrows(
        DeviceFlowClient.ConsentDeclinedException.class,
        () -> flow.authorize(Set.of("orders:read"), user()));
  }

  @Test
  void expiredDeviceCodeThrows() {
    var e =
        assertThrows(
            DeviceFlowClient.ConsentDeclinedException.class,
            () ->
                flow.authorize(
                    Set.of("orders:read"),
                    (uri, code, scopes) -> clock.advance(OAuthServer.DEVICE_CODE_TTL)));
    assertTrue(e.getMessage().contains("expired_token"));
  }

  @Test
  void pollingGivesUpAfterMaxPolls() {
    var e =
        assertThrows(
            DeviceFlowClient.ConsentDeclinedException.class,
            () ->
                new DeviceFlowClient(
                        fakes.oauth().baseUri(),
                        http,
                        SecretStore.environment(
                            Map.of(DeviceFlowClient.CLIENT_SECRET, fakes.clientSecret())),
                        clock,
                        d -> {},
                        trace,
                        redactor)
                    .authorize(Set.of("orders:read"), (uri, code, scopes) -> {}));
    assertTrue(e.getMessage().contains("in time"));
  }

  @Test
  void wrongClientSecretIsRefused() {
    var bad =
        new DeviceFlowClient(
            fakes.oauth().baseUri(),
            http,
            SecretStore.environment(Map.of(DeviceFlowClient.CLIENT_SECRET, "not-the-secret")),
            clock,
            clock::advance,
            trace,
            redactor);
    var e =
        assertThrows(
            DeviceFlowClient.ConsentDeclinedException.class,
            () -> bad.authorize(Set.of("orders:read"), user()));
    assertTrue(e.getMessage().contains("invalid_client"));
    var none =
        new DeviceFlowClient(
            fakes.oauth().baseUri(),
            http,
            SecretStore.environment(Map.of()),
            clock,
            clock::advance,
            trace,
            redactor);
    assertThrows(IllegalStateException.class, () -> none.refresh("x"));
  }

  @Test
  void unknownScopeIsRefusedByTheServer() {
    assertThrows(
        DeviceFlowClient.ConsentDeclinedException.class,
        () -> flow.authorize(Set.of("admin:everything"), user()));
  }

  @Test
  void theWholeTaskStepsUpForTheWriteScope() {
    var layer = layer();
    layer.consent(OAuthToolAuth.START_SCOPES);
    var result =
        new AgentLoop(recording(OAuthToolAuth.placeholder()), OAuthToolAuth.tools(layer), e -> {})
            .run(OAuthToolAuth.TASK);
    assertEquals(StopReason.FINAL_ANSWER, result.reason());
    assertEquals(
        List.of(Set.of("orders:read"), Set.of("orders:read", "refunds:write")), layer.consents());
    assertEquals(1, fakes.billing().refunds().size());
    assertEquals(
        fakes.company().order(1042).orElseThrow().amountCents(),
        fakes.billing().refunds().get(0).get("amount_cents"));
    assertTrue(trace.stream().anyMatch(l -> l.contains("needs scope refunds:write")));
  }

  @Test
  void missingScopeTriggersConsentInsteadOfRetry() {
    approve = true;
    var layer = layer();
    layer.consent(OAuthToolAuth.START_SCOPES);
    approve = false;
    int before = fakes.billing().requests();
    var e =
        assertThrows(
            IllegalStateException.class,
            () ->
                layer.call(
                    "refunds:write",
                    "POST",
                    "/refunds",
                    "{\"order_id\":1042,\"amount_cents\":1}",
                    "k"));
    assertTrue(e.getMessage().contains("did not grant"));
    assertTrue(e.getMessage().contains("refunds:write"));
    assertEquals(1, fakes.billing().requests() - before, "one 403, then no second request");
    assertEquals(2, prompted.get());
    assertEquals(0, fakes.billing().refunds().size());
  }

  @Test
  void tokenIsRefreshedShortlyBeforeExpiry() throws Exception {
    var layer = layer();
    layer.consent(OAuthToolAuth.START_SCOPES);
    final String first = tokens.current().orElseThrow().accessToken();
    clock.advance(FakeServices.ACCESS_TTL.minus(TokenStore.REFRESH_SKEW).minusSeconds(1));
    layer.call("orders:read", "GET", "/orders/1042", null, null);
    assertEquals(0, tokens.refreshes());
    clock.advance(Duration.ofSeconds(1));
    layer.call("orders:read", "GET", "/orders/1042", null, null);
    assertEquals(1, tokens.refreshes());
    assertFalse(first.equals(tokens.current().orElseThrow().accessToken()));
    assertEquals(1, prompted.get(), "a refresh needs no new consent");
  }

  @Test
  void revokedTokenFailsCleanlyAndAsksForConsentAgain() throws Exception {
    var layer = layer();
    layer.consent(OAuthToolAuth.START_SCOPES);
    fakes.oauth().revokeAll(OAuthToolAuth.USER);
    approve = false;
    var e =
        assertThrows(
            IllegalStateException.class,
            () -> layer.call("orders:read", "GET", "/orders/1042", null, null));
    assertTrue(e.getMessage().contains("did not grant [orders:read]"));
    assertTrue(tokens.current().isEmpty());
    assertTrue(trace.stream().anyMatch(l -> l.contains("consent is needed again")));
    approve = true;
    assertTrue(layer.call("orders:read", "GET", "/orders/1042", null, null).contains("1042"));
  }

  @Test
  void stepUpRevokesThePairItReplaces() {
    var layer = layer();
    layer.consent(OAuthToolAuth.START_SCOPES);
    String old = tokens.current().orElseThrow().refreshToken();
    layer.consent(Set.of("orders:read", "refunds:write"));
    assertThrows(DeviceFlowClient.ConsentDeclinedException.class, () -> flow.refresh(old));
  }

  @Test
  void revocationThatFailsOnceIsTriedAgain() {
    var layer = layer();
    layer.consent(OAuthToolAuth.START_SCOPES);
    final String old = tokens.current().orElseThrow().refreshToken();
    fakes.oauth().faults().unavailable("/oauth/revoke", 1);
    layer.consent(Set.of("orders:read", "refunds:write"));
    clock.advance(FakeServices.ACCESS_TTL);
    tokens.accessToken();
    assertThrows(DeviceFlowClient.ConsentDeclinedException.class, () -> flow.refresh(old));
  }

  @Test
  void failedRevocationWaitsBeforeItIsTriedAgain() {
    var layer = layer();
    layer.consent(OAuthToolAuth.START_SCOPES);
    final String old = tokens.current().orElseThrow().refreshToken();
    fakes.oauth().faults().unavailable("/oauth/revoke", 1);
    layer.consent(Set.of("orders:read", "refunds:write"));
    trace.clear();
    for (int i = 0; i < 20; i++) {
      tokens.accessToken();
    }
    assertEquals(0, trace.stream().filter(l -> l.contains("/oauth/revoke")).count());

    clock.advance(FakeServices.ACCESS_TTL);
    tokens.accessToken();
    assertThrows(DeviceFlowClient.ConsentDeclinedException.class, () -> flow.refresh(old));
  }

  @Test
  void repeatedRevocationFailuresBackOff() {
    var layer = layer();
    layer.consent(OAuthToolAuth.START_SCOPES);
    fakes.oauth().faults().unavailable("/oauth/revoke", 2);
    layer.consent(Set.of("orders:read", "refunds:write"));
    var pair = tokens.current().orElseThrow();
    trace.clear();

    tokens.store(pair);
    assertEquals(0, revocations());
    clock.advance(Duration.ofSeconds(30));
    tokens.store(pair);
    assertEquals(1, revocations());
    clock.advance(Duration.ofSeconds(59));
    tokens.store(pair);
    assertEquals(1, revocations());
    clock.advance(Duration.ofSeconds(1));
    tokens.store(pair);
    assertEquals(2, revocations());
  }

  private long revocations() {
    return trace.stream().filter(l -> l.contains("/oauth/revoke")).count();
  }

  @Test
  void interruptedRefreshKeepsTheTokens() {
    var layer = layer();
    layer.consent(OAuthToolAuth.START_SCOPES);
    final String refreshToken = tokens.current().orElseThrow().refreshToken();
    clock.advance(FakeServices.ACCESS_TTL);
    Thread.currentThread().interrupt();
    try {
      assertThrows(UncheckedIOException.class, tokens::accessToken);
      assertTrue(Thread.currentThread().isInterrupted());
    } finally {
      Thread.interrupted();
    }
    assertEquals(refreshToken, tokens.current().orElseThrow().refreshToken());
  }

  @Test
  void repliesWithoutOptionalFieldsUseTheDefaults() throws Exception {
    var server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    var replies =
        new java.util.ArrayDeque<>(
            List.of(
                "{\"device_code\":\"d\",\"user_code\":\"u\",\"verification_uri\":\"http://x/device\"}",
                "{\"access_token\":\"access-token-one\",\"refresh_token\":\"refresh-token-one\"}",
                "{\"access_token\":\"access-token-two\"}",
                "{\"token_type\":\"Bearer\"}"));
    server.createContext(
        "/",
        ex -> {
          try (ex) {
            byte[] body = replies.poll().getBytes(java.nio.charset.StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, body.length);
            ex.getResponseBody().write(body);
          }
        });
    server.start();
    try {
      var client =
          new DeviceFlowClient(
              URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/"),
              http,
              SecretStore.environment(Map.of(DeviceFlowClient.CLIENT_SECRET, "s")),
              clock,
              clock::advance,
              trace,
              redactor);
      var first = client.authorize(Set.of("orders:read"), (uri, code, scopes) -> {});
      assertEquals(Set.of("orders:read"), first.scopes());
      var second = client.refresh(first.refreshToken(), first.scopes());
      assertEquals("refresh-token-one", second.refreshToken());
      assertEquals(Set.of("orders:read"), second.scopes());
      assertThrows(UncheckedIOException.class, () -> client.refresh("refresh-token-one"));
    } finally {
      server.stop(0);
    }
  }

  @Test
  void revokedRefreshTokenNeedsConsent() {
    var layer = layer();
    layer.consent(OAuthToolAuth.START_SCOPES);
    fakes.oauth().revokeAll(OAuthToolAuth.USER);
    clock.advance(FakeServices.ACCESS_TTL);
    assertThrows(TokenStore.ConsentNeededException.class, tokens::accessToken);
    assertThrows(TokenStore.ConsentNeededException.class, tokens::accessToken);
  }

  @Test
  void otherErrorsAreReportedNotRetried() throws Exception {
    var layer = layer();
    layer.consent(OAuthToolAuth.START_SCOPES);
    fakes.billing().faults().unavailable("/orders", 1);
    var e =
        assertThrows(
            IllegalStateException.class,
            () -> layer.call("orders:read", "GET", "/orders/1042", null, null));
    assertTrue(e.getMessage().contains("503"));
    assertEquals(0, fakes.billing().faults().pending());
  }

  @Test
  void stillForbiddenAfterConsentStops() {
    var layer =
        new OAuthToolAuth.ToolLayer(
            fakes.billing().baseUri(),
            http,
            flow,
            tokens,
            (uri, code, scopes) -> fakes.oauth().approve(code, OAuthToolAuth.USER),
            trace,
            redactor);
    // A tool that declares the wrong scope gets consent for that scope, still meets a 403, and
    // stops instead of looping.
    var e =
        assertThrows(
            IllegalStateException.class,
            () ->
                layer.call(
                    "orders:read",
                    "POST",
                    "/refunds",
                    "{\"order_id\":1042,\"amount_cents\":1}",
                    null));
    assertTrue(e.getMessage().contains("still not allowed"));
    assertEquals(1, layer.consents().size(), "one consent, then it stops");
  }

  @Test
  void noTokenOrSecretTextInPromptsRepliesOrTrace() {
    var layer = layer();
    layer.consent(OAuthToolAuth.START_SCOPES);
    new AgentLoop(recording(OAuthToolAuth.placeholder()), OAuthToolAuth.tools(layer), e -> {})
        .run(OAuthToolAuth.TASK);
    fakes.oauth().revokeAll(OAuthToolAuth.USER);
    new AgentLoop(recording(OAuthToolAuth.placeholder()), OAuthToolAuth.tools(layer), e -> {})
        .run(OAuthToolAuth.CHECK_TASK);
    var all = new ArrayList<>(prompts);
    all.addAll(trace);
    assertTrue(trace.stream().anyMatch(l -> l.contains("Authorization: Bearer [redacted]")));
    for (String text : all) {
      assertFalse(text.contains(TokenAuthority.ACCESS_PREFIX), text);
      assertFalse(text.contains(TokenAuthority.REFRESH_PREFIX), text);
      assertFalse(text.contains(fakes.clientSecret()), text);
    }
  }

  @Test
  void redactorMasksRegisteredValuesHeadersAndTokenShapes() {
    var r = new Redactor();
    r.register("short");
    r.register("s3cret-value-123");
    r.register("s3cret-value-123");
    r.register(null);
    assertEquals("short", r.redact("short"));
    assertEquals("x [redacted] y", r.redact("x s3cret-value-123 y"));
    assertEquals("Authorization: Basic [redacted]", r.redact("Authorization: Basic abc"));
    assertEquals("[redacted] ok", r.redact("fh_at_abcDEF ok"));
    assertEquals("client_secret=[redacted]&a=b", r.redact("client_secret=zzz&a=b"));
    for (int i = 0; i < Redactor.MAX_SECRETS; i++) {
      r.register("value-number-" + i);
    }
    assertEquals("s3cret-value-123", r.redact("s3cret-value-123"), "the oldest is dropped");
  }

  @Test
  void environmentStoreAndFallback() {
    var env = SecretStore.environment(Map.of("A", "one", "B", " "));
    assertEquals("one", env.get("A").orElseThrow());
    assertTrue(env.get("B").isEmpty());
    assertThrows(IllegalArgumentException.class, () -> env.get("../etc"));
    var chained = env.orElse(SecretStore.environment(Map.of("C", "three")));
    assertEquals("three", chained.get("C").orElseThrow());
    assertEquals("one", chained.get("A").orElseThrow());
  }

  @Test
  void fileStoreRefusesFilesOthersCanRead(@TempDir Path dir) throws Exception {
    assumeTrue(FileSystems.getDefault().supportedFileAttributeViews().contains("posix"));
    var store = new SecretStore.FileStore(dir);
    assertTrue(store.get("MISSING").isEmpty());
    OAuthToolAuth.writeSecretFile(dir, "top-secret-value\n", "rw-r--r--");
    var e = assertThrows(SecurityException.class, () -> store.get(DeviceFlowClient.CLIENT_SECRET));
    assertTrue(e.getMessage().contains("chmod 600"));
    OAuthToolAuth.writeSecretFile(dir, "top-secret-value\n", "rw--w----");
    assertThrows(SecurityException.class, () -> store.get(DeviceFlowClient.CLIENT_SECRET));
    OAuthToolAuth.writeSecretFile(dir, "top-secret-value\n", "rw-------");
    assertEquals("top-secret-value", store.get(DeviceFlowClient.CLIENT_SECRET).orElseThrow());
    Files.createSymbolicLink(dir.resolve("LINK"), dir.resolve(DeviceFlowClient.CLIENT_SECRET));
    var link = assertThrows(SecurityException.class, () -> store.get("LINK"));
    assertTrue(link.getMessage().contains("not a regular file"), link.getMessage());
    Files.createDirectory(dir.resolve("DIR"));
    assertThrows(SecurityException.class, () -> store.get("DIR"));
    Path big = dir.resolve("BIG");
    Files.writeString(big, "x".repeat(SecretStore.FileStore.MAX_BYTES + 1));
    Files.setPosixFilePermissions(
        big, java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
    assertThrows(SecurityException.class, () -> store.get("BIG"));
  }

  @Test
  void mainPrintsTheWholeFlowWithoutSecrets() throws Exception {
    var out = new ByteArrayOutputStream();
    PrintStream old = System.out;
    System.setOut(new PrintStream(out, true, StandardCharsets.UTF_8));
    try {
      OAuthToolAuth.main(new String[0]);
    } finally {
      System.setOut(old);
    }
    String text = out.toString(StandardCharsets.UTF_8);
    assertTrue(text.contains("Refunded order 1042 in full"), text);
    assertTrue(text.contains("token refreshes so far: 1"), text);
    assertTrue(text.contains("needs scope refunds:write"), text);
    assertTrue(text.contains("consent is needed again"), text);
    assertTrue(text.contains("refunded."), text);
    assertFalse(text.contains(TokenAuthority.ACCESS_PREFIX), text);
    assertFalse(text.contains(TokenAuthority.REFRESH_PREFIX), text);
  }

  @Test
  void placeholderReadsThenRefundsThenAnswers() {
    var llm = OAuthToolAuth.placeholder();
    assertTrue(llm.apply("<task>" + OAuthToolAuth.TASK + "</task>").startsWith("TOOL: get_order"));
    assertEquals(
        "TOOL: refund_order {\"order_id\": 1042, \"amount_cents\": 2400}",
        llm.apply("<task>x</task><result>{\"amount_cents\":2400}</result>"));
    assertTrue(
        llm.apply(
                "<task>How much has been refunded</task><result>{\"refunded_cents\":2400}</result>")
            .contains("$24.00"));
  }
}
