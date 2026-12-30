package com.learning.agents.fakes;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Deque;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

/**
 * The base of every fake software-as-a-service API: a JDK {@link HttpServer} on a free loopback
 * port that behaves like a real service. Routes declare the scope they need; a request without a
 * live bearer token gets 401, one whose token lacks the scope gets 403 naming the scope. Each token
 * has a rate limit (a token bucket on the injected clock) answered with 429 and {@code
 * Retry-After}. Routes that change things accept an {@code Idempotency-Key}: a repeat with the same
 * key and body replays the first response instead of acting twice. {@link Faults} injects 429s,
 * 503s and slow responses so clients can be tested against misbehaviour.
 *
 * <p>Bodies over {@link #MAX_BODY_BYTES} are refused with 413. The server never logs request or
 * response bodies.
 */
public abstract class FakeService implements AutoCloseable {

  /** The largest request body accepted. */
  public static final int MAX_BODY_BYTES = 64 * 1024;

  /** The most idempotency keys remembered; the oldest are forgotten first. */
  public static final int MAX_IDEMPOTENCY_KEYS = 1_000;

  /** The longest idempotency key accepted. */
  public static final int MAX_KEY_CHARS = 100;

  private static final Pattern SLASH = Pattern.compile("/");
  private static final Pattern AMP = Pattern.compile("&");
  private static final Pattern KEY = Pattern.compile("[A-Za-z0-9._:-]{1," + MAX_KEY_CHARS + "}");

  /** A parsed request, as a route's handler sees it. */
  public record Request(
      String method,
      String path,
      Map<String, String> pathParams,
      Map<String, String> query,
      Map<String, String> headers,
      String body,
      TokenAuthority.Grant grant) {

    /** A header by case-insensitive name, or {@code null}. */
    public String header(String name) {
      return headers.get(name.toLowerCase(Locale.ROOT));
    }

    /** A path parameter such as {@code id} in {@code /orders/{id}}. */
    public String param(String name) {
      return pathParams.get(name);
    }

    /**
     * A path parameter read as a whole number.
     *
     * @throws ApiError 404 if it is not a number
     */
    public long longParam(String name) {
      try {
        return Long.parseLong(param(name));
      } catch (NumberFormatException e) {
        throw new ApiError(404, "not_found", "no such " + name);
      }
    }

    /**
     * The body as a JSON object.
     *
     * @throws ApiError 400 if it is not one
     */
    public Map<String, Object> json() {
      try {
        return Json.readObject(body);
      } catch (IllegalArgumentException e) {
        throw new ApiError(400, "invalid_request", "the body is not one JSON object");
      }
    }

    /** The body as {@code application/x-www-form-urlencoded} fields. */
    public Map<String, String> form() {
      return parsePairs(body);
    }
  }

  /**
   * A response.
   *
   * @param status the HTTP status
   * @param headers extra headers
   * @param body JSON text, or empty for no body
   */
  public record Response(int status, Map<String, String> headers, String body) {

    /** Copies the headers. */
    public Response {
      headers = Map.copyOf(headers);
    }

    /** A JSON response. */
    public static Response json(int status, Object value) {
      return new Response(status, Map.of(), Json.write(value));
    }

    /** This response with one more header. */
    public Response withHeader(String name, String value) {
      var all = new HashMap<>(headers);
      all.put(name, value);
      return new Response(status, all, body);
    }
  }

  /** An error answered as {@code {"error": code, "error_description": message}}. */
  public static final class ApiError extends RuntimeException {
    private static final long serialVersionUID = 1L;

    /** The HTTP status. */
    public final int status;

    /** A short machine-readable code. */
    public final String code;

    /** Creates an error. */
    public ApiError(int status, String code, String message) {
      super(message);
      this.status = status;
      this.code = code;
    }

    Response toResponse() {
      var body = new LinkedHashMap<String, Object>();
      body.put("error", code);
      body.put("error_description", getMessage());
      return Response.json(status, body);
    }
  }

  /** Handles one request on a route. */
  @FunctionalInterface
  public interface Handler {
    /** Returns the response, or throws {@link ApiError}. */
    Response handle(Request request);
  }

  /**
   * Injected faults, consumed in the order they were added by the first request whose path starts
   * with the fault's prefix. Thread-safe.
   */
  public static final class Faults {

    /** What a fault does. */
    public enum Kind {
      /** Answer 429 with {@code Retry-After}. */
      RATE_LIMIT,
      /** Answer 503. */
      UNAVAILABLE,
      /** Wait before handling the request normally. */
      SLOW
    }

    /** One pending fault. */
    record Fault(String pathPrefix, Kind kind, int retryAfterSeconds, Duration delay) {}

    private final Deque<Fault> queue = new ArrayDeque<>();

    /**
     * The next {@code times} requests under {@code pathPrefix} get 429 with {@code Retry-After}.
     */
    public synchronized void rateLimit(String pathPrefix, int times, int retryAfterSeconds) {
      add(times, new Fault(pathPrefix, Kind.RATE_LIMIT, retryAfterSeconds, Duration.ZERO));
    }

    /** The next {@code times} requests under {@code pathPrefix} get 503. */
    public synchronized void unavailable(String pathPrefix, int times) {
      add(times, new Fault(pathPrefix, Kind.UNAVAILABLE, 0, Duration.ZERO));
    }

    /** The next {@code times} requests under {@code pathPrefix} wait {@code delay} first. */
    public synchronized void slow(String pathPrefix, int times, Duration delay) {
      add(times, new Fault(pathPrefix, Kind.SLOW, 0, delay));
    }

    /** Drops every pending fault. */
    public synchronized void clear() {
      queue.clear();
    }

    /** Pending faults. */
    public synchronized int pending() {
      return queue.size();
    }

    private void add(int times, Fault fault) {
      for (int i = 0; i < times; i++) {
        queue.add(fault);
      }
    }

    synchronized Optional<Fault> take(String path) {
      for (var it = queue.iterator(); it.hasNext(); ) {
        Fault f = it.next();
        if (path.startsWith(f.pathPrefix())) {
          it.remove();
          return Optional.of(f);
        }
      }
      return Optional.empty();
    }
  }

  private record Route(
      String method, List<String> segments, String scope, boolean idempotent, Handler handler) {}

  private record Stored(String bodyHash, Response response) {}

  private static final class Bucket {
    double tokens;
    Instant last;

    Bucket(double tokens, Instant last) {
      this.tokens = tokens;
      this.last = last;
    }
  }

  /** The clock the service reads (rate limits, expiry, timestamps). */
  protected final Clock clock;

  private final TokenAuthority authority;
  private final HttpServer server;
  private final ExecutorService executor;
  private final List<Route> routes = new CopyOnWriteArrayList<>();
  private final Faults faults = new Faults();
  private final AtomicInteger requests = new AtomicInteger();
  private final Map<String, Bucket> buckets = new HashMap<>();
  private final Object idempotencyLock = new Object();
  private final Map<String, Stored> idempotency =
      new LinkedHashMap<>(16, 0.75f, true) {
        private static final long serialVersionUID = 1L;

        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Stored> eldest) {
          return size() > MAX_IDEMPOTENCY_KEYS;
        }
      };
  private volatile int bucketCapacity = 100;
  private volatile double refillPerSecond = 100;

  /**
   * Starts the server on a free loopback port.
   *
   * @param authority checks bearer tokens; {@code null} for a service whose routes need none
   * @param clock the service's clock
   * @throws UncheckedIOException if no port can be bound
   */
  protected FakeService(TokenAuthority authority, Clock clock) {
    this.authority = authority;
    this.clock = clock;
    try {
      server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    executor = Executors.newVirtualThreadPerTaskExecutor();
    server.setExecutor(executor);
    server.createContext("/", this::exchange);
    server.start();
  }

  /** The service's base address, such as {@code http://127.0.0.1:49152}. */
  public URI baseUri() {
    var address = server.getAddress();
    return URI.create("http://" + address.getHostString() + ":" + address.getPort());
  }

  /** The fault switches. */
  public Faults faults() {
    return faults;
  }

  /** Requests received, including refused ones. */
  public int requests() {
    return requests.get();
  }

  /**
   * Sets the rate limit for each token: a bucket of {@code capacity} requests refilled at {@code
   * perSecond}.
   */
  public void rateLimit(int capacity, double perSecond) {
    synchronized (buckets) {
      buckets.clear();
      bucketCapacity = capacity;
      refillPerSecond = perSecond;
    }
  }

  /** Stops the server at once. */
  @Override
  public void close() {
    server.stop(0);
    executor.shutdownNow();
  }

  /**
   * Adds a route.
   *
   * @param method {@code GET}, {@code POST}, {@code DELETE} ...
   * @param pattern a path such as {@code /orders/{id}}
   * @param scope the scope a token needs, or {@code null} for a public route
   * @param idempotent whether an {@code Idempotency-Key} header makes repeats safe
   * @param handler the handler
   */
  protected final void route(
      String method, String pattern, String scope, boolean idempotent, Handler handler) {
    routes.add(new Route(method, List.of(SLASH.split(pattern, -1)), scope, idempotent, handler));
  }

  private void exchange(HttpExchange ex) {
    try (ex) {
      requests.incrementAndGet();
      Response response;
      try {
        response = dispatch(ex);
      } catch (ApiError e) {
        response = e.toResponse();
        if (e.status == 401) {
          response = response.withHeader("WWW-Authenticate", "Bearer error=\"invalid_token\"");
        }
      } catch (RuntimeException e) {
        response = new ApiError(500, "server_error", "internal error").toResponse();
      }
      write(ex, response);
    } catch (IOException e) {
      // The client went away; nothing to answer.
    }
  }

  private Response dispatch(HttpExchange ex) throws IOException {
    String path = ex.getRequestURI().getRawPath();
    Optional<Faults.Fault> fault = faults.take(path);
    if (fault.isPresent()) {
      Faults.Fault f = fault.get();
      if (f.kind() == Faults.Kind.RATE_LIMIT) {
        return new ApiError(429, "rate_limited", "slow down")
            .toResponse()
            .withHeader("Retry-After", Integer.toString(f.retryAfterSeconds()));
      }
      if (f.kind() == Faults.Kind.UNAVAILABLE) {
        return new ApiError(503, "unavailable", "try again later").toResponse();
      }
      try {
        Thread.sleep(f.delay());
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        return new ApiError(503, "unavailable", "shutting down").toResponse();
      }
    }
    String body = readBody(ex.getRequestBody());
    String[] segments = SLASH.split(path, -1);
    for (Route route : routes) {
      Map<String, String> params = match(route, ex.getRequestMethod(), segments);
      if (params != null) {
        return run(route, ex, path, params, body);
      }
    }
    throw new ApiError(404, "not_found", "no such endpoint");
  }

  private Response run(
      Route route, HttpExchange ex, String path, Map<String, String> params, String body) {
    var headers = new HashMap<String, String>();
    ex.getRequestHeaders()
        .forEach((k, v) -> headers.put(k.toLowerCase(Locale.ROOT), v.isEmpty() ? "" : v.get(0)));
    TokenAuthority.Grant grant = null;
    if (route.scope() != null) {
      grant = authenticate(headers.get("authorization"));
      if (!grant.has(route.scope())) {
        return new ApiError(403, "insufficient_scope", "needs scope " + route.scope())
            .toResponse()
            .withHeader(
                "WWW-Authenticate",
                "Bearer error=\"insufficient_scope\", scope=\"" + route.scope() + "\"");
      }
      Optional<Long> wait = takeToken(grant.subject() + "|" + grant.clientId());
      if (wait.isPresent()) {
        return new ApiError(429, "rate_limited", "rate limit reached")
            .toResponse()
            .withHeader("Retry-After", Long.toString(wait.get()));
      }
    }
    var request =
        new Request(
            ex.getRequestMethod(),
            path,
            params,
            parsePairs(ex.getRequestURI().getRawQuery()),
            headers,
            body,
            grant);
    String key = headers.get("idempotency-key");
    if (!route.idempotent() || key == null) {
      return route.handler().handle(request);
    }
    if (!KEY.matcher(key).matches()) {
      throw new ApiError(400, "invalid_request", "bad Idempotency-Key");
    }
    String scopeKey =
        (grant == null ? "-" : grant.subject()) + "|" + route.method() + " " + path + "|" + key;
    String hash = sha256(body);
    synchronized (idempotencyLock) {
      Stored stored = idempotency.get(scopeKey);
      if (stored != null) {
        if (!stored.bodyHash().equals(hash)) {
          throw new ApiError(
              422, "idempotency_key_reused", "this key was used with a different body");
        }
        return stored.response().withHeader("Idempotent-Replayed", "true");
      }
      Response response = route.handler().handle(request);
      if (response.status() < 500) {
        idempotency.put(scopeKey, new Stored(hash, response));
      }
      return response;
    }
  }

  private TokenAuthority.Grant authenticate(String authorization) {
    if (authorization == null || !authorization.startsWith("Bearer ")) {
      throw new ApiError(401, "invalid_token", "a bearer token is required");
    }
    return authority
        .validate(authorization.substring("Bearer ".length()).strip())
        .orElseThrow(() -> new ApiError(401, "invalid_token", "the token is expired or revoked"));
  }

  /** Takes one request from the caller's bucket; returns the seconds to wait when it is empty. */
  private Optional<Long> takeToken(String caller) {
    synchronized (buckets) {
      Instant now = clock.instant();
      Bucket bucket = buckets.computeIfAbsent(caller, c -> new Bucket(bucketCapacity, now));
      double elapsed = Math.max(0, Duration.between(bucket.last, now).toNanos() / 1e9);
      bucket.tokens = Math.min(bucketCapacity, bucket.tokens + elapsed * refillPerSecond);
      bucket.last = now;
      if (bucket.tokens >= 1) {
        bucket.tokens -= 1;
        return Optional.empty();
      }
      return Optional.of((long) Math.ceil((1 - bucket.tokens) / refillPerSecond));
    }
  }

  private static Map<String, String> match(Route route, String method, String[] segments) {
    if (!route.method().equals(method) || route.segments().size() != segments.length) {
      return null;
    }
    var params = new HashMap<String, String>();
    for (int i = 0; i < segments.length; i++) {
      String want = route.segments().get(i);
      if (want.startsWith("{") && want.endsWith("}")) {
        if (segments[i].isEmpty()) {
          return null;
        }
        params.put(
            want.substring(1, want.length() - 1),
            URLDecoder.decode(segments[i], StandardCharsets.UTF_8));
      } else if (!want.equals(segments[i])) {
        return null;
      }
    }
    return params;
  }

  private static String readBody(InputStream in) throws IOException {
    byte[] bytes = in.readNBytes(MAX_BODY_BYTES + 1);
    if (bytes.length > MAX_BODY_BYTES) {
      throw new ApiError(413, "too_large", "the body is over " + MAX_BODY_BYTES + " bytes");
    }
    return new String(bytes, StandardCharsets.UTF_8);
  }

  private static void write(HttpExchange ex, Response response) throws IOException {
    response.headers().forEach((k, v) -> ex.getResponseHeaders().set(k, v));
    if (response.body().isEmpty()) {
      ex.sendResponseHeaders(response.status(), -1);
      return;
    }
    byte[] bytes = response.body().getBytes(StandardCharsets.UTF_8);
    ex.getResponseHeaders().set("Content-Type", "application/json");
    ex.sendResponseHeaders(response.status(), bytes.length);
    ex.getResponseBody().write(bytes);
  }

  static Map<String, String> parsePairs(String text) {
    var out = new LinkedHashMap<String, String>();
    if (text == null || text.isEmpty()) {
      return out;
    }
    for (String pair : AMP.split(text, -1)) {
      int eq = pair.indexOf('=');
      String name = eq < 0 ? pair : pair.substring(0, eq);
      String value = eq < 0 ? "" : pair.substring(eq + 1);
      try {
        out.putIfAbsent(
            URLDecoder.decode(name, StandardCharsets.UTF_8),
            URLDecoder.decode(value, StandardCharsets.UTF_8));
      } catch (IllegalArgumentException e) {
        throw new ApiError(400, "invalid_request", "bad percent encoding");
      }
    }
    return out;
  }

  /** The hex SHA-256 of {@code text}. */
  static String sha256(String text) {
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  /** Parses a cursor this service issued; a forged or stale one is a 400. */
  protected static int cursorOffset(String cursor, int size) {
    if (cursor == null || cursor.isEmpty()) {
      return 0;
    }
    try {
      int offset =
          Integer.parseInt(
              new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8));
      if (offset < 0 || offset > size) {
        throw new ApiError(400, "invalid_cursor", "unknown cursor");
      }
      return offset;
    } catch (IllegalArgumentException e) {
      throw new ApiError(400, "invalid_cursor", "unknown cursor");
    }
  }

  /** The opaque cursor for {@code offset}. */
  protected static String cursorFor(int offset) {
    return Base64.getUrlEncoder()
        .withoutPadding()
        .encodeToString(Integer.toString(offset).getBytes(StandardCharsets.UTF_8));
  }

  /**
   * One page of {@code items}: {@code {"data": [...], "next_cursor": "..."}}, with {@code
   * next_cursor} null on the last page.
   */
  protected static Map<String, Object> page(List<?> items, Request request, int maxLimit) {
    int limit = maxLimit;
    String asked = request.query().get("limit");
    if (asked != null) {
      try {
        limit = Math.clamp(Integer.parseInt(asked), 1, maxLimit);
      } catch (NumberFormatException e) {
        throw new ApiError(400, "invalid_request", "limit must be a number");
      }
    }
    int from = cursorOffset(request.query().get("cursor"), items.size());
    int to = Math.min(items.size(), from + limit);
    var out = new LinkedHashMap<String, Object>();
    out.put("data", new ArrayList<>(items.subList(from, to)));
    out.put("next_cursor", to < items.size() ? cursorFor(to) : null);
    return out;
  }
}
