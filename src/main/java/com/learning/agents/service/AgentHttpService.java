package com.learning.agents.service;

import com.learning.agents.fakes.Json;
import com.learning.agents.harness.core.AgentEvent;
import com.learning.agents.harness.core.AgentLoop;
import com.learning.agents.harness.core.StopReason;
import com.learning.agents.harness.core.Tool;
import com.learning.agents.harness.core.ToolRegistry;
import com.learning.agents.integrations.SecretStore;
import com.learning.agents.llm.LlmProvider;
import com.learning.agents.llm.ScriptedLlm;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Serving an agent over HTTP (chapter 110): sessions, a message endpoint that streams the run's
 * events as server-sent events, cancellation, and the limits that protect the server. The service
 * binds to the loopback address only and runs each request on a virtual thread.
 *
 * <p><b>Endpoints.</b> {@code POST /sessions} creates a session; {@code POST
 * /sessions/{id}/messages} (JSON {@code {"text": "..."}}) runs the agent and streams {@code turn},
 * {@code tool_call}, {@code tool_result} (sizes only), {@code rejected}, {@code stopped}, {@code
 * text} (the answer in small chunks), {@code error} and a last {@code done} event; {@code POST
 * /sessions/{id}/cancel} stops the current run; {@code GET /sessions/{id}} returns the history;
 * {@code DELETE /sessions/{id}} erases a session and frees its place (409 while it runs); {@code
 * GET /health} needs no key; {@code GET /}, {@code /app.js} and {@code /app.css} serve the browser
 * page. Every event's data is one line of JSON, so a newline inside model text can never start a
 * new field.
 *
 * <p><b>Who may do what.</b> Every {@code /sessions} call needs an {@code X-Api-Key} header that
 * matches one of the configured secrets in the {@link SecretStore} (compared as SHA-256 digests
 * with {@link MessageDigest#isEqual}, over every configured key, so the time does not reveal which
 * one matched). A session belongs to the key that created it; any other key gets 404, as if it did
 * not exist. A request whose {@code Host} header is not the loopback address and port is refused,
 * which stops a web page from reaching the service through a rebound DNS name.
 *
 * <p><b>Limits</b> (see {@link Limits}, each tested): runs in progress across the service (429 with
 * {@code Retry-After}), a {@link TokenBucket} per key (429 with {@code Retry-After}), the request
 * body (413; read through a bounded stream, with a read deadline), the number and size of request
 * headers (431), a run timeout, the number of sessions (refused with 429, never evicted quietly),
 * and the turns kept per session (the oldest dropped and counted in the history). One run per
 * session: a second message while one runs gets 409, decided atomically. A client that disconnects
 * (a failed write, found by the heartbeat comment lines) cancels its run. The cancellation is
 * cooperative: the loop reads the interrupt flag at the start of each turn, so a model call already
 * in flight finishes first, and a run that ignores the interrupt keeps its slot until it returns.
 *
 * <p><b>Errors and privacy.</b> Every error is one short fixed JSON message; no stack trace and no
 * text from inside reaches the client. Prompt text, replies and keys are never logged; the log
 * holds counts and exception class names. The agent sees only the new message of each call (the
 * loop takes one task); the history is kept for the client, not fed back to the model.
 */
public final class AgentHttpService implements AutoCloseable {

  private static final Logger LOG = LoggerFactory.getLogger(AgentHttpService.class);
  private static final Pattern SESSIONS = Pattern.compile("/sessions");
  private static final Pattern SESSION = Pattern.compile("/sessions/([0-9a-f]{32})");
  private static final Pattern MESSAGES = Pattern.compile("/sessions/([0-9a-f]{32})/messages");
  private static final Pattern CANCEL = Pattern.compile("/sessions/([0-9a-f]{32})/cancel");
  private static final int MAX_KEYS = 32;
  private static final int MAX_KEY_CHARS = 256;
  private static final int MAX_ASSET_BYTES = 64 * 1024;
  private static final int CHUNK_CHARS = 24;
  private static final int MAX_FRAMES = 1_024;
  private static final Frame END = new Frame(null);

  /** How a run ended. */
  public enum Status {
    /** The model gave a final answer. */
    COMPLETED,
    /** The loop stopped without an answer (turn limit, no progress, interrupt). */
    STOPPED,
    /** The client called the cancel endpoint. */
    CANCELLED,
    /** The run timeout passed. */
    TIMED_OUT,
    /** The client went away. */
    DISCONNECTED,
    /** The model or a tool failed in a way the loop does not handle. */
    FAILED
  }

  /** What the service reports when a run ends, for tests and logs: ids and a status, no text. */
  public record RunEnd(String sessionId, Status status) {}

  /**
   * Counters since the start.
   *
   * @param started runs started
   * @param ended runs ended, by status
   * @param busy requests refused because too many runs were in progress
   * @param rateLimited requests refused by a key's token bucket
   * @param unauthorized requests refused for a missing or wrong key
   * @param sessionsRefused session creations refused because the store was full
   * @param persistFailures runs whose history could not be saved
   */
  public record Stats(
      long started,
      Map<Status, Long> ended,
      long busy,
      long rateLimited,
      long unauthorized,
      long sessionsRefused,
      long persistFailures) {}

  /**
   * The limits of one service. Use {@link #defaults()} and the {@code with} methods.
   *
   * @param maxRuns runs in progress at once, across all sessions
   * @param rateBurst the burst size of each key's token bucket
   * @param rateRefill the time to add one token to a key's bucket
   * @param maxBodyBytes the largest request body
   * @param maxHeaders the most distinct request headers
   * @param maxHeaderBytes the most bytes of header names and values together
   * @param runTimeout how long one run may take
   * @param bodyTimeout how long reading one request body may take
   * @param heartbeat how often an idle stream gets a comment line (also the disconnect probe)
   * @param cancelGrace how long to wait for a cancelled run to end before answering anyway
   */
  public record Limits(
      int maxRuns,
      int rateBurst,
      Duration rateRefill,
      int maxBodyBytes,
      int maxHeaders,
      int maxHeaderBytes,
      Duration runTimeout,
      Duration bodyTimeout,
      Duration heartbeat,
      Duration cancelGrace) {

    /** The most chars of one message. */
    public static final int MAX_MESSAGE_CHARS = 1_000;

    /** The defaults: 8 runs, 30 requests burst then 10 a second per key, 8 KiB bodies. */
    public static Limits defaults() {
      return new Limits(
          8,
          30,
          Duration.ofMillis(100),
          8_192,
          40,
          8_192,
          Duration.ofSeconds(60),
          Duration.ofSeconds(5),
          Duration.ofSeconds(1),
          Duration.ofSeconds(2));
    }

    /** Returns a copy with another run limit. */
    public Limits withMaxRuns(int value) {
      return new Limits(
          value,
          rateBurst,
          rateRefill,
          maxBodyBytes,
          maxHeaders,
          maxHeaderBytes,
          runTimeout,
          bodyTimeout,
          heartbeat,
          cancelGrace);
    }

    /** Returns a copy with another per-key rate. */
    public Limits withRate(int burst, Duration refill) {
      return new Limits(
          maxRuns,
          burst,
          refill,
          maxBodyBytes,
          maxHeaders,
          maxHeaderBytes,
          runTimeout,
          bodyTimeout,
          heartbeat,
          cancelGrace);
    }

    /** Returns a copy with another body limit. */
    public Limits withMaxBodyBytes(int value) {
      return new Limits(
          maxRuns,
          rateBurst,
          rateRefill,
          value,
          maxHeaders,
          maxHeaderBytes,
          runTimeout,
          bodyTimeout,
          heartbeat,
          cancelGrace);
    }

    /** Returns a copy with other header limits. */
    public Limits withHeaders(int count, int bytes) {
      return new Limits(
          maxRuns,
          rateBurst,
          rateRefill,
          maxBodyBytes,
          count,
          bytes,
          runTimeout,
          bodyTimeout,
          heartbeat,
          cancelGrace);
    }

    /** Returns a copy with another run timeout. */
    public Limits withRunTimeout(Duration value) {
      return new Limits(
          maxRuns,
          rateBurst,
          rateRefill,
          maxBodyBytes,
          maxHeaders,
          maxHeaderBytes,
          value,
          bodyTimeout,
          heartbeat,
          cancelGrace);
    }

    /** Returns a copy with another body read deadline. */
    public Limits withBodyTimeout(Duration value) {
      return new Limits(
          maxRuns,
          rateBurst,
          rateRefill,
          maxBodyBytes,
          maxHeaders,
          maxHeaderBytes,
          runTimeout,
          value,
          heartbeat,
          cancelGrace);
    }

    /** Returns a copy with another heartbeat and cancel grace. */
    public Limits withHeartbeat(Duration beat, Duration grace) {
      return new Limits(
          maxRuns,
          rateBurst,
          rateRefill,
          maxBodyBytes,
          maxHeaders,
          maxHeaderBytes,
          runTimeout,
          bodyTimeout,
          beat,
          grace);
    }
  }

  private record Frame(String text) {}

  private static final class ActiveRun {
    private final AtomicReference<Status> cause = new AtomicReference<>();
    private volatile Thread runner;

    void cancel(Status why) {
      if (cause.compareAndSet(null, why)) {
        Thread t = runner;
        if (t != null) {
          t.interrupt();
        }
      }
    }
  }

  private final HttpServer server;
  private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
  private final ScheduledExecutorService timer =
      Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "service-timer");
        t.setDaemon(true);
        return t;
      });
  private final Function<String, String> llm;
  private final ToolRegistry tools;
  private final SecretStore secrets;
  private final List<String> keyNames;
  private final Map<String, TokenBucket> buckets = new ConcurrentHashMap<>();
  private final SessionStore sessions;
  private final Limits limits;
  private final Consumer<RunEnd> onRunEnd;
  private final Semaphore runSlots;
  private final Map<String, ActiveRun> active = new ConcurrentHashMap<>();
  private final String page;
  private final String script;
  private final String style;
  private final AtomicLong started = new AtomicLong();
  private final Map<Status, AtomicLong> ended = new EnumMap<>(Status.class);
  private final AtomicLong busy = new AtomicLong();
  private final AtomicLong rateLimited = new AtomicLong();
  private final AtomicLong unauthorized = new AtomicLong();
  private final AtomicLong sessionsRefused = new AtomicLong();
  private final AtomicLong persistFailures = new AtomicLong();

  /**
   * Starts the service on the loopback address.
   *
   * @param llm the model; it is called from a virtual thread per run, so it must be thread-safe
   * @param tools the agent's tools
   * @param secrets where the API keys live
   * @param keyNames the secret names whose values are valid API keys (at most 32)
   * @param sessions the session store
   * @param limits the limits
   * @param clock the time source of the rate limits
   * @param port the port, 0 for any free one
   * @param onRunEnd called when a run ends (may be called from any thread); never receives text
   * @throws IOException if the port cannot be bound
   */
  public AgentHttpService(
      Function<String, String> llm,
      ToolRegistry tools,
      SecretStore secrets,
      List<String> keyNames,
      SessionStore sessions,
      Limits limits,
      Clock clock,
      int port,
      Consumer<RunEnd> onRunEnd)
      throws IOException {
    if (keyNames.isEmpty() || keyNames.size() > MAX_KEYS) {
      throw new IllegalArgumentException("need 1 to " + MAX_KEYS + " key names");
    }
    this.keyNames = List.copyOf(keyNames);
    for (String name : this.keyNames) {
      SecretStore.checkName(name);
      buckets.put(name, new TokenBucket(limits.rateBurst(), limits.rateRefill(), clock));
    }
    this.llm = llm;
    this.tools = tools;
    this.secrets = secrets;
    this.sessions = sessions;
    this.limits = limits;
    this.onRunEnd = onRunEnd;
    this.runSlots = new Semaphore(limits.maxRuns());
    for (Status s : Status.values()) {
      ended.put(s, new AtomicLong());
    }
    this.page = loadAsset("index.html");
    this.script = loadAsset("app.js");
    this.style = loadAsset("app.css");
    server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), 0);
    server.setExecutor(executor);
    server.createContext("/", this::dispatch);
    server.start();
  }

  /** Returns the port the service listens on. */
  public int port() {
    return server.getAddress().getPort();
  }

  /** Returns a snapshot of the counters. */
  public Stats stats() {
    var map = new EnumMap<Status, Long>(Status.class);
    ended.forEach((k, v) -> map.put(k, v.get()));
    return new Stats(
        started.get(),
        map,
        busy.get(),
        rateLimited.get(),
        unauthorized.get(),
        sessionsRefused.get(),
        persistFailures.get());
  }

  /** Stops the server, cancels every run in progress and releases the threads. */
  @Override
  public void close() {
    server.stop(0);
    active.values().forEach(r -> r.cancel(Status.CANCELLED));
    timer.shutdownNow();
    executor.shutdownNow();
  }

  private static String loadAsset(String name) throws IOException {
    try (InputStream in = AgentHttpService.class.getResourceAsStream("/service/" + name)) {
      if (in == null) {
        throw new IOException("missing asset " + name);
      }
      byte[] bytes = in.readNBytes(MAX_ASSET_BYTES + 1);
      if (bytes.length > MAX_ASSET_BYTES) {
        throw new IOException("asset too large");
      }
      return new String(bytes, StandardCharsets.UTF_8);
    }
  }

  // ---- routing ----

  private void dispatch(HttpExchange ex) throws IOException {
    try {
      var headers = ex.getResponseHeaders();
      headers.set("X-Content-Type-Options", "nosniff");
      headers.set("Cache-Control", "no-store");
      headers.set(
          "Content-Security-Policy",
          "default-src 'none'; script-src 'self'; style-src 'self'; connect-src 'self';"
              + " base-uri 'none'; form-action 'none'; frame-ancestors 'none'");
      if (!hostAllowed(ex)) {
        error(ex, 403, "forbidden host");
      } else if (headersTooBig(ex)) {
        error(ex, 431, "request headers too large");
      } else {
        route(ex);
      }
    } catch (IOException | RuntimeException e) {
      LOG.warn("request failed: {}", e.getClass().getSimpleName());
      if (ex.getResponseCode() == -1) {
        error(ex, 500, "internal error");
      }
    } finally {
      ex.close();
    }
  }

  private boolean hostAllowed(HttpExchange ex) {
    String host = ex.getRequestHeaders().getFirst("Host");
    return ("127.0.0.1:" + port()).equals(host) || ("localhost:" + port()).equals(host);
  }

  private boolean headersTooBig(HttpExchange ex) {
    var headers = ex.getRequestHeaders();
    if (headers.size() > limits.maxHeaders()) {
      return true;
    }
    long bytes = 0;
    for (var e : headers.entrySet()) {
      bytes += e.getKey().length();
      for (String v : e.getValue()) {
        bytes += v.length();
      }
    }
    return bytes > limits.maxHeaderBytes();
  }

  private void route(HttpExchange ex) throws IOException {
    String path = ex.getRequestURI().getRawPath();
    if (path.length() > 100) {
      error(ex, 404, "not found");
    } else if (path.equals("/")) {
      asset(ex, "text/html; charset=utf-8", page);
    } else if (path.equals("/app.js")) {
      asset(ex, "text/javascript; charset=utf-8", script);
    } else if (path.equals("/app.css")) {
      asset(ex, "text/css; charset=utf-8", style);
    } else if (path.equals("/health")) {
      if (allow(ex, "GET")) {
        json(ex, 200, Map.of("status", "ok", "activeRuns", active.size()));
      }
    } else if (SESSIONS.matcher(path).matches()) {
      if (allow(ex, "POST")) {
        withKey(ex, key -> createSession(ex, key));
      }
    } else {
      sessionRoute(ex, path);
    }
  }

  private void sessionRoute(HttpExchange ex, String path) throws IOException {
    Matcher session = SESSION.matcher(path);
    Matcher messages = MESSAGES.matcher(path);
    Matcher cancel = CANCEL.matcher(path);
    if (session.matches()) {
      if (ex.getRequestMethod().equals("DELETE")) {
        withSession(ex, session.group(1), (key, s) -> delete(ex, s));
      } else if (allow(ex, "GET, DELETE")) {
        withSession(ex, session.group(1), (key, s) -> json(ex, 200, history(s)));
      }
    } else if (messages.matches()) {
      if (allow(ex, "POST")) {
        withSession(ex, messages.group(1), (key, s) -> message(ex, s));
      }
    } else if (cancel.matches()) {
      if (allow(ex, "POST")) {
        withSession(ex, cancel.group(1), (key, s) -> cancel(ex, s));
      }
    } else {
      error(ex, 404, "not found");
    }
  }

  private interface KeyAction {
    void run(String key) throws IOException;
  }

  private interface SessionAction {
    void run(String key, SessionStore.Session session) throws IOException;
  }

  private void withKey(HttpExchange ex, KeyAction action) throws IOException {
    Optional<String> key = authenticate(ex);
    if (key.isEmpty()) {
      unauthorized.incrementAndGet();
      error(ex, 401, "missing or invalid API key");
      return;
    }
    TokenBucket bucket = buckets.get(key.get());
    if (!bucket.tryTake()) {
      rateLimited.incrementAndGet();
      retryAfter(ex, bucket.waitFor(1));
      error(ex, 429, "too many requests");
      return;
    }
    action.run(key.get());
  }

  private void withSession(HttpExchange ex, String id, SessionAction action) throws IOException {
    withKey(
        ex,
        key -> {
          Optional<SessionStore.Session> s =
              sessions.find(id).filter(found -> found.owner().equals(key));
          if (s.isEmpty()) {
            error(ex, 404, "no such session");
          } else {
            action.run(key, s.get());
          }
        });
  }

  /** Returns the name of the key that matches the request's header, comparing every key. */
  private Optional<String> authenticate(HttpExchange ex) {
    String presented = ex.getRequestHeaders().getFirst("X-Api-Key");
    if (presented == null || presented.isEmpty() || presented.length() > MAX_KEY_CHARS) {
      return Optional.empty();
    }
    byte[] want = sha256(presented);
    String match = null;
    for (String name : keyNames) {
      try {
        Optional<String> secret = secrets.get(name);
        if (secret.isPresent() && MessageDigest.isEqual(want, sha256(secret.get()))) {
          match = name;
        }
      } catch (SecurityException e) {
        LOG.warn("key {} is stored unsafely", name);
      }
    }
    return Optional.ofNullable(match);
  }

  private static byte[] sha256(String text) {
    try {
      return MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 is always present", e);
    }
  }

  // ---- endpoints ----

  private void createSession(HttpExchange ex, String key) throws IOException {
    Optional<SessionStore.Session> created = sessions.create(key);
    if (created.isEmpty()) {
      sessionsRefused.incrementAndGet();
      retryAfter(ex, Duration.ofSeconds(60));
      error(ex, 429, "session limit reached");
    } else {
      json(ex, 201, Map.of("id", created.get().id()));
    }
  }

  private static Map<String, Object> history(SessionStore.Session s) {
    var turns = new ArrayList<Map<String, Object>>();
    for (var t : s.history()) {
      turns.add(Map.of("role", t.role(), "text", t.text()));
    }
    var map = new LinkedHashMap<String, Object>();
    map.put("id", s.id());
    map.put("droppedTurns", s.dropped());
    map.put("history", turns);
    return map;
  }

  private void cancel(HttpExchange ex, SessionStore.Session s) throws IOException {
    ActiveRun run = active.get(s.id());
    if (run == null) {
      error(ex, 409, "no run in progress");
    } else {
      run.cancel(Status.CANCELLED);
      json(ex, 202, Map.of("status", "cancelling"));
    }
  }

  /**
   * Deletes a session that has no run in progress. A marker in the active map for the duration
   * keeps a message from starting a run on a session that is being deleted.
   */
  private void delete(HttpExchange ex, SessionStore.Session s) throws IOException {
    var marker = new ActiveRun();
    if (active.putIfAbsent(s.id(), marker) != null) {
      error(ex, 409, "a run is in progress for this session");
      return;
    }
    try {
      if (sessions.delete(s.id())) {
        send(ex, 204, new byte[0]);
      } else {
        error(ex, 404, "no such session");
      }
    } finally {
      active.remove(s.id(), marker);
    }
  }

  private void message(HttpExchange ex, SessionStore.Session s) throws IOException {
    String type = ex.getRequestHeaders().getFirst("Content-Type");
    if (type == null || !type.toLowerCase(Locale.ROOT).startsWith("application/json")) {
      error(ex, 415, "send application/json");
      return;
    }
    byte[] body = readBody(ex);
    if (body == null) {
      return;
    }
    String text = messageText(body);
    if (text == null) {
      error(ex, 400, "send {\"text\": \"...\"} with 1 to " + Limits.MAX_MESSAGE_CHARS + " chars");
      return;
    }
    var run = new ActiveRun();
    if (active.putIfAbsent(s.id(), run) != null) {
      error(ex, 409, "a run is already in progress for this session");
      return;
    }
    if (!runSlots.tryAcquire()) {
      active.remove(s.id(), run);
      busy.incrementAndGet();
      retryAfter(ex, Duration.ofSeconds(1));
      error(ex, 429, "too many runs in progress");
      return;
    }
    stream(ex, s, text, run);
  }

  private static String messageText(byte[] body) {
    try {
      Object text = Json.readObject(new String(body, StandardCharsets.UTF_8)).get("text");
      if (text instanceof String t && !t.isBlank() && t.length() <= Limits.MAX_MESSAGE_CHARS) {
        return t;
      }
    } catch (IllegalArgumentException e) {
      return null;
    }
    return null;
  }

  /** Reads the body within the limits; answers and returns null if it is refused. */
  private byte[] readBody(HttpExchange ex) throws IOException {
    String length = ex.getRequestHeaders().getFirst("Content-Length");
    if (length != null && Long.parseLong(length.trim()) > limits.maxBodyBytes()) {
      error(ex, 413, "request body too large");
      return null;
    }
    ScheduledFuture<?> deadline =
        timer.schedule(ex::close, limits.bodyTimeout().toMillis(), TimeUnit.MILLISECONDS);
    byte[] body;
    try (InputStream in = ex.getRequestBody()) {
      body = in.readNBytes(limits.maxBodyBytes() + 1);
    } finally {
      deadline.cancel(false);
    }
    if (body.length > limits.maxBodyBytes()) {
      error(ex, 413, "request body too large");
      return null;
    }
    return body;
  }

  // ---- the run and its stream ----

  private void stream(HttpExchange ex, SessionStore.Session s, String text, ActiveRun run)
      throws IOException {
    ex.getResponseHeaders().set("Content-Type", "text/event-stream; charset=utf-8");
    try {
      ex.sendResponseHeaders(200, 0);
    } catch (IOException e) {
      // The run has not started, so nothing else would give back its slot and its session.
      active.remove(s.id(), run);
      runSlots.release();
      throw e;
    }
    started.incrementAndGet();
    OutputStream out = ex.getResponseBody();
    BlockingQueue<Frame> frames = new LinkedBlockingQueue<>(MAX_FRAMES);
    Thread.ofVirtual().name("agent-run").start(() -> execute(s, text, run, frames));
    long startNanos = System.nanoTime();
    long graceUntil = 0;
    boolean gone = false;
    while (true) {
      Frame frame = pollFrame(frames, limits.heartbeat());
      if (frame != null && frame.text() == null) {
        return;
      }
      long now = System.nanoTime();
      if (graceUntil == 0 && now - startNanos > limits.runTimeout().toNanos()) {
        run.cancel(Status.TIMED_OUT);
        graceUntil = now + limits.cancelGrace().toNanos();
      }
      if (graceUntil != 0 && now > graceUntil) {
        abandon(out, run.cause.get());
        return;
      }
      if (frame == null && Thread.currentThread().isInterrupted()) {
        run.cancel(Status.DISCONNECTED);
        return;
      }
      if (!gone) {
        gone = !write(out, frame == null ? ": ping\n\n" : frame.text());
        if (gone) {
          run.cancel(Status.DISCONNECTED);
          graceUntil = now + limits.cancelGrace().toNanos();
        }
      }
    }
  }

  private static Frame pollFrame(BlockingQueue<Frame> frames, Duration wait) {
    try {
      return frames.poll(wait.toMillis(), TimeUnit.MILLISECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return null;
    }
  }

  private static boolean write(OutputStream out, String text) {
    try {
      out.write(text.getBytes(StandardCharsets.UTF_8));
      out.flush();
      return true;
    } catch (IOException e) {
      return false;
    }
  }

  /** The run ignored its cancellation past the grace period: answer for it and let it finish. */
  private void abandon(OutputStream out, Status why) {
    Status status = why == null ? Status.FAILED : why;
    write(out, sse("error", Map.of("message", errorText(status))));
    write(out, sse("done", Map.of("status", name(status))));
  }

  private void execute(
      SessionStore.Session s, String text, ActiveRun run, BlockingQueue<Frame> frames) {
    Status status = Status.FAILED;
    String answer = "";
    try {
      run.runner = Thread.currentThread();
      if (run.cause.get() != null) {
        Thread.currentThread().interrupt();
      }
      var loop = new AgentLoop(llm, tools, e -> frames.add(new Frame(eventFrame(e))));
      var result = loop.run(text);
      answer = result.answer();
      status =
          cause(run)
              .orElse(
                  result.reason() == StopReason.FINAL_ANSWER ? Status.COMPLETED : Status.STOPPED);
      if (status == Status.COMPLETED) {
        for (int i = 0; i < answer.length(); ) {
          int end =
              answer.offsetByCodePoints(
                  i, Math.min(CHUNK_CHARS, answer.codePointCount(i, answer.length())));
          frames.add(new Frame(sse("text", Map.of("chunk", answer.substring(i, end)))));
          i = end;
        }
      }
    } catch (RuntimeException e) {
      LOG.warn("run failed: {}", e.getClass().getSimpleName());
      status = cause(run).orElse(Status.FAILED);
    } finally {
      finish(s, text, answer, status, run, frames);
    }
  }

  private static Optional<Status> cause(ActiveRun run) {
    return Optional.ofNullable(run.cause.get());
  }

  /**
   * Saves the turns, frees the session and the run slot, and only then sends the closing frames, so
   * a client that reacts to {@code done} can send its next message and read the history at once.
   */
  private void finish(
      SessionStore.Session s,
      String text,
      String answer,
      Status status,
      ActiveRun run,
      BlockingQueue<Frame> frames) {
    try {
      String reply = status == Status.COMPLETED ? answer : "(no answer: " + name(status) + ")";
      sessions
          .find(s.id())
          .ifPresent(current -> {
            try {
              sessions.save(
                  current.with(
                      new SessionStore.Turn("user", text),
                      new SessionStore.Turn("assistant", reply)));
            } catch (IOException e) {
              persistFailures.incrementAndGet();
            }
          });
    } finally {
      ended.get(status).incrementAndGet();
      active.remove(s.id(), run);
      runSlots.release();
      if (status != Status.COMPLETED) {
        frames.offer(new Frame(sse("error", Map.of("message", errorText(status)))));
      }
      frames.offer(new Frame(sse("done", Map.of("status", name(status)))));
      frames.offer(END);
      onRunEnd.accept(new RunEnd(s.id(), status));
    }
  }

  private static String name(Status status) {
    return status.name().toLowerCase(Locale.ROOT);
  }

  private static String errorText(Status status) {
    return switch (status) {
      case TIMED_OUT -> "the run timed out";
      case CANCELLED -> "the run was cancelled";
      case DISCONNECTED -> "the client disconnected";
      case STOPPED -> "the agent stopped without an answer";
      default -> "the run failed";
    };
  }

  private static String eventFrame(AgentEvent e) {
    var data = new LinkedHashMap<String, Object>();
    data.put("seq", e.seq());
    String name =
        switch (e.kind()) {
          case TURN_STARTED -> {
            data.put("turn", e.turn());
            yield "turn";
          }
          case TOOL_CALLED -> {
            data.put("tool", e.tool());
            data.put("argChars", e.argChars());
            yield "tool_call";
          }
          case TOOL_RETURNED -> {
            data.put("tool", e.tool());
            data.put("resultChars", e.resultChars());
            data.put("outcome", e.outcome() == null ? null : e.outcome().name());
            yield "tool_result";
          }
          case REPLY_REJECTED -> {
            data.put("outcome", e.outcome() == null ? null : e.outcome().name());
            yield "rejected";
          }
          case STOPPED -> {
            data.put("reason", e.reason() == null ? null : e.reason().name());
            yield "stopped";
          }
        };
    return sse(name, data);
  }

  /** One server-sent event. The data is one line of JSON: JSON escapes every line break. */
  static String sse(String event, Map<String, ?> data) {
    return "event: " + event + "\ndata: " + Json.write(data) + "\n\n";
  }

  // ---- responses ----

  /** Answers 405 unless the request uses the first of {@code methods} (a list for Allow). */
  private boolean allow(HttpExchange ex, String methods) throws IOException {
    if (ex.getRequestMethod().equals(methods.split(",", 2)[0])) {
      return true;
    }
    ex.getResponseHeaders().set("Allow", methods);
    error(ex, 405, "method not allowed");
    return false;
  }

  private void asset(HttpExchange ex, String type, String body) throws IOException {
    if (allow(ex, "GET")) {
      ex.getResponseHeaders().set("Content-Type", type);
      send(ex, 200, body.getBytes(StandardCharsets.UTF_8));
    }
  }

  private static void retryAfter(HttpExchange ex, Duration wait) {
    long seconds = Math.max(1, (wait.toMillis() + 999) / 1000);
    ex.getResponseHeaders().set("Retry-After", Long.toString(seconds));
  }

  private static void error(HttpExchange ex, int status, String message) throws IOException {
    json(ex, status, Map.of("error", message));
  }

  private static void json(HttpExchange ex, int status, Map<String, ?> body) throws IOException {
    ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
    send(ex, status, Json.write(body).getBytes(StandardCharsets.UTF_8));
  }

  private static void send(HttpExchange ex, int status, byte[] bytes) throws IOException {
    if (ex.getResponseCode() != -1) {
      return;
    }
    ex.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
    if (bytes.length > 0) {
      try (OutputStream out = ex.getResponseBody()) {
        out.write(bytes);
      }
    }
  }

  // ---- demonstration ----

  /** The tools of the demonstration agent: one {@code add}. */
  static ToolRegistry demoTools() {
    return ToolRegistry.of(
        List.of(
            new Tool(
                "add",
                "Adds two integers",
                List.of(
                    new Tool.Param("a", Tool.Type.INTEGER, true),
                    new Tool.Param("b", Tool.Type.INTEGER, true)),
                Tool.Tier.READ,
                args -> Long.toString((Long) args.get("a") + (Long) args.get("b")))));
  }

  /** The scripted model: one tool call, then the answer (a scripted run, not a measurement). */
  static ScriptedLlm placeholder() {
    return ScriptedLlm.create()
        .when(prompt -> !prompt.contains("<result>"), prompt -> "TOOL: add {\"a\": 12, \"b\": 30}")
        .otherwise("FINAL: The sum of 12 and 30 is 42, worked out by the add tool.");
  }

  /**
   * Runs a short scripted demonstration against itself and exits. With {@code --serve [port]} it
   * serves until it is stopped: it reads the names of the secrets that hold the API keys from
   * {@code AGENT_API_KEYS} (comma separated, each secret an environment variable) and keeps
   * sessions as files under {@code AGENT_SESSIONS_DIR} (default {@code target/sessions}).
   */
  public static void main(String[] args) throws Exception {
    var llm = LlmProvider.resolve(placeholder());
    if (args.length > 0 && args[0].equals("--serve")) {
      serve(llm, args.length > 1 ? Integer.parseInt(args[1]) : 8080, System.getenv());
      return;
    }
    byte[] raw = new byte[16];
    new SecureRandom().nextBytes(raw);
    String key = HexFormat.of().formatHex(raw);
    var secrets = SecretStore.environment(Map.of("DEMO_KEY", key));
    var store = new SessionStore.InMemory(100);
    try (var service =
        new AgentHttpService(
            llm,
            demoTools(),
            secrets,
            List.of("DEMO_KEY"),
            store,
            Limits.defaults(),
            Clock.systemUTC(),
            0,
            end -> {})) {
      demo(service.port(), key);
      System.out.println("stats: " + service.stats());
    }
  }

  static void serve(Function<String, String> llm, int port, Map<String, String> env)
      throws Exception {
    var service = startFromEnvironment(llm, port, env);
    if (service == null) {
      System.err.println("Set AGENT_API_KEYS to the names of the environment variables with keys.");
      return;
    }
    System.out.println("Serving on http://127.0.0.1:" + service.port() + "/ (Ctrl+C stops)");
    Thread.currentThread().join();
  }

  /**
   * Starts the service the way {@code --serve} does: keys named by {@code AGENT_API_KEYS}, sessions
   * as files under {@code AGENT_SESSIONS_DIR}.
   *
   * @return the running service, or null when {@code AGENT_API_KEYS} is not set
   */
  static AgentHttpService startFromEnvironment(
      Function<String, String> llm, int port, Map<String, String> env) throws IOException {
    String names = env.get("AGENT_API_KEYS");
    if (names == null || names.isBlank()) {
      return null;
    }
    String dir = env.getOrDefault("AGENT_SESSIONS_DIR", "target/sessions");
    return new AgentHttpService(
        llm,
        demoTools(),
        SecretStore.environment(env),
        Pattern.compile(",").splitAsStream(names).map(String::trim).toList(),
        new SessionStore.FileStore(Path.of(dir), 1_000),
        Limits.defaults(),
        Clock.systemUTC(),
        port,
        end -> {});
  }

  private static void demo(int port, String key) throws Exception {
    var client = HttpClient.newHttpClient();
    String base = "http://127.0.0.1:" + port;
    var bad = call(client, post(base + "/sessions", "wrong", ""));
    System.out.println("POST /sessions with a wrong key -> " + bad.statusCode());
    var created = call(client, post(base + "/sessions", key, ""));
    String id = (String) Json.readObject(created.body()).get("id");
    System.out.println(
        "POST /sessions -> " + created.statusCode() + " (id " + id.length() + " hex)");
    var reply =
        call(
            client,
            post(
                base + "/sessions/" + id + "/messages",
                key,
                "{\"text\": \"What is 12 plus 30?\"}"));
    System.out.println("POST .../messages -> " + reply.statusCode() + ", the event stream:");
    reply.body().lines().filter(l -> !l.isEmpty()).forEach(l -> System.out.println("  " + l));
    var hist =
        call(
            client,
            HttpRequest.newBuilder(URI.create(base + "/sessions/" + id))
                .header("X-Api-Key", key)
                .build());
    System.out.println("GET /sessions/{id} -> " + hist.statusCode() + " " + hist.body());
  }

  private static HttpRequest post(String url, String key, String body) {
    return HttpRequest.newBuilder(URI.create(url))
        .header("X-Api-Key", key)
        .header("Content-Type", "application/json")
        .POST(HttpRequest.BodyPublishers.ofString(body))
        .build();
  }

  private static HttpResponse<String> call(HttpClient client, HttpRequest request)
      throws IOException, InterruptedException {
    return client.send(request, HttpResponse.BodyHandlers.ofString());
  }
}
