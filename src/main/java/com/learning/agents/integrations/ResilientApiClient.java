package com.learning.agents.integrations;

import com.learning.agents.fakes.FakeServices;
import com.learning.agents.fakes.Json;
import com.learning.agents.fakes.ManualClock;
import com.learning.agents.harness.core.AgentLoop;
import com.learning.agents.harness.core.Tool;
import com.learning.agents.harness.core.Tool.Param;
import com.learning.agents.harness.core.ToolRegistry;
import com.learning.agents.llm.LlmProvider;
import com.learning.agents.llm.PromptText;
import com.learning.agents.llm.ScriptedLlm;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Real API behaviour (chapter 97). Real services limit your rate, split results into pages, fail
 * part-way, time out and change their response format. This client is the tool layer that absorbs
 * that, so the model neither sees nor causes the mess.
 *
 * <ul>
 *   <li><b>Retries</b>: {@code 429} waits exactly the {@code Retry-After} it was given; {@code 5xx}
 *       and timeouts back off with full jitter (chapter 30's rules); 4xx errors are never retried.
 *       A call that changes something is retried only when it carries an idempotency key, because
 *       without one a timeout leaves you not knowing whether it happened.
 *   <li><b>Pagination two ways</b>: a tool that returns one page and its cursor (the model asks for
 *       more), and a tool that fetches every page itself up to {@link #MAX_PAGES} and says when it
 *       stopped.
 *   <li><b>Tolerant parsing</b>: unknown fields are ignored; a missing required field (the v2
 *       rename) is a clear tool error plus a warning, never a crash or a silent null.
 *   <li><b>Conditional requests</b>: data that rarely changes is fetched with {@code
 *       If-None-Match}; a {@code 304} reuses the cached copy and counts a saved transfer.
 * </ul>
 *
 * <p>Waiting goes through an injected sleeper (a clock advance in tests and in {@code main}), so no
 * test sleeps.
 */
public final class ResilientApiClient {

  /** The task of the sample. */
  public static final String TASK = "List all of customer 7's unpaid invoices and total them.";

  /** Attempts per call, the first included. */
  public static final int MAX_ATTEMPTS = 4;

  /** The first backoff ceiling; it doubles per retry up to {@link #MAX_BACKOFF}. */
  public static final Duration BASE_BACKOFF = Duration.ofMillis(200);

  /** The largest backoff ceiling. */
  public static final Duration MAX_BACKOFF = Duration.ofSeconds(5);

  /** A {@code Retry-After} longer than this is not waited out: the call fails instead. */
  public static final Duration MAX_RETRY_AFTER = Duration.ofSeconds(60);

  /** The most pages the fetch-all tool reads. */
  public static final int MAX_PAGES = 10;

  /** The most cached conditional responses. */
  public static final int MAX_CACHED = 100;

  private static final Pattern CURSOR = Pattern.compile("[A-Za-z0-9_-]{1,40}");

  /** Raised with a short message the model may see; the details stay in the stats. */
  public static final class ToolErrorException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    /** Creates the error. */
    public ToolErrorException(String message) {
      super(message);
    }
  }

  /** Counters for the run summary. */
  public static final class Stats {
    int requests;
    int retries;
    int rateLimitWaits;
    long waitedMillis;
    int pagesFetched;
    int errorsSurfaced;
    int notModified;
    final List<String> warnings = new ArrayList<>();

    /** HTTP requests sent, retries included. */
    public synchronized int requests() {
      return requests;
    }

    /** Retries after a 5xx or a timeout. */
    public synchronized int retries() {
      return retries;
    }

    /** Waits for a {@code Retry-After}. */
    public synchronized int rateLimitWaits() {
      return rateLimitWaits;
    }

    /** Total time waited (backoff and {@code Retry-After}). */
    public synchronized long waitedMillis() {
      return waitedMillis;
    }

    /** Invoice pages read. */
    public synchronized int pagesFetched() {
      return pagesFetched;
    }

    /** Errors handed to the model as tool errors. */
    public synchronized int errorsSurfaced() {
      return errorsSurfaced;
    }

    /** Responses answered {@code 304 Not Modified}: transfers saved. */
    public synchronized int notModified() {
      return notModified;
    }

    /** Warnings about the response format. */
    public synchronized List<String> warnings() {
      return List.copyOf(warnings);
    }

    /** One line for the summary. */
    @Override
    public synchronized String toString() {
      return String.format(
          Locale.ROOT,
          "requests %d, retries %d, rate-limit waits %d, waited %.1f s, pages %d, errors to the"
              + " model %d, 304s %d, warnings %d",
          requests,
          retries,
          rateLimitWaits,
          waitedMillis / 1000.0,
          pagesFetched,
          errorsSurfaced,
          notModified,
          warnings.size());
    }
  }

  /** One invoice, parsed. */
  public record Invoice(String id, long amountDueCents, String status) {}

  /** A page of invoices and the cursor of the next one ({@code null} on the last page). */
  public record Page(List<Invoice> invoices, String nextCursor) {}

  /**
   * Every page up to a cap.
   *
   * @param invoices the invoices read
   * @param pages pages read
   * @param complete false when the cap stopped the fetch before the last page
   */
  public record AllPages(List<Invoice> invoices, int pages, boolean complete) {}

  private record Cached(String etag, String body) {}

  private final URI base;
  private final HttpJson http;
  private final String token;
  private final Consumer<Duration> sleeper;
  private final Random random;
  private final Stats stats = new Stats();
  private final Map<String, Cached> cache =
      Collections.synchronizedMap(
          new LinkedHashMap<>(16, 0.75f, true) {
            private static final long serialVersionUID = 1L;

            @Override
            protected boolean removeEldestEntry(Map.Entry<String, Cached> eldest) {
              return size() > MAX_CACHED;
            }
          });

  /**
   * Creates a client.
   *
   * @param base the billing service's address
   * @param http the HTTP client; its request timeout is the per-attempt timeout
   * @param token the bearer token (kept here, never shown to the model)
   * @param sleeper waits out backoffs and {@code Retry-After}
   * @param random the jitter source
   */
  public ResilientApiClient(
      URI base, HttpJson http, String token, Consumer<Duration> sleeper, Random random) {
    this.base = base;
    this.http = http;
    this.token = token;
    this.sleeper = sleeper;
    this.random = random;
  }

  /** The counters. */
  public Stats stats() {
    return stats;
  }

  /**
   * Sends one call with the retry rules.
   *
   * @param method the HTTP method
   * @param path the path and query
   * @param body a JSON body or {@code null}
   * @param idempotencyKey makes a write safe to retry; {@code null} for none
   * @param extra more request headers
   * @return the final response (2xx or 304)
   * @throws ToolErrorException when the call failed; the message is safe for the model
   * @throws InterruptedException if interrupted while sending
   */
  public HttpJson.Reply send(
      String method, String path, String body, String idempotencyKey, Map<String, String> extra)
      throws InterruptedException {
    boolean safeToRepeat = method.equals("GET") || idempotencyKey != null;
    var headers = new HashMap<>(extra);
    headers.put("Authorization", "Bearer " + token);
    if (idempotencyKey != null) {
      headers.put("Idempotency-Key", idempotencyKey);
    }
    for (int attempt = 1; ; attempt++) {
      HttpJson.Reply reply;
      synchronized (stats) {
        stats.requests++;
      }
      try {
        reply = http.send(method, base.resolve(path), headers, body, "application/json");
      } catch (HttpJson.ResponseTooLargeException e) {
        // The service answered, so the call ran; asking again would only read the same flood.
        throw surface("the service answered with more data than the client reads");
      } catch (HttpTimeoutException e) {
        if (!safeToRepeat) {
          throw surface(method + " timed out and is not safe to repeat: it may have happened");
        }
        backoffOrFail(attempt, "timed out");
        continue;
      } catch (IOException e) {
        if (!safeToRepeat) {
          throw surface(method + " failed and is not safe to repeat: it may have happened");
        }
        backoffOrFail(attempt, "could not connect");
        continue;
      }
      if (reply.ok() || reply.status() == 304) {
        return reply;
      }
      if (reply.status() == 429) {
        Duration wait = retryAfter(reply);
        if (wait.compareTo(MAX_RETRY_AFTER) > 0 || attempt >= MAX_ATTEMPTS) {
          throw surface("the service is rate limiting; try again later");
        }
        // A 429 means the request was refused before it ran, but a write without a key is still
        // not repeated: some services answer 429 after doing the work.
        if (!safeToRepeat) {
          throw surface("the service is rate limiting and the call is not safe to repeat");
        }
        synchronized (stats) {
          stats.rateLimitWaits++;
          stats.waitedMillis += wait.toMillis();
        }
        sleeper.accept(wait);
        continue;
      }
      if (reply.status() >= 500) {
        if (!safeToRepeat) {
          throw surface(
              method
                  + " failed with "
                  + reply.status()
                  + " and is not safe to repeat: it may"
                  + " have happened");
        }
        backoffOrFail(attempt, "answered " + reply.status());
        continue;
      }
      throw surface("the service refused the call (" + reply.status() + ")");
    }
  }

  private void backoffOrFail(int attempt, String what) {
    if (attempt >= MAX_ATTEMPTS) {
      throw surface("the service " + what + " " + attempt + " times; giving up");
    }
    long ceiling =
        Math.min(MAX_BACKOFF.toMillis(), BASE_BACKOFF.toMillis() << Math.min(attempt - 1, 20));
    // Full jitter: anywhere from zero to the ceiling, so clients that failed together spread out.
    long wait = (long) (random.nextDouble() * ceiling);
    synchronized (stats) {
      stats.retries++;
      stats.waitedMillis += wait;
    }
    sleeper.accept(Duration.ofMillis(wait));
  }

  /**
   * How long {@code Retry-After} asks to wait: seconds, or an HTTP date measured from the reply's
   * own {@code date} header. A missing value means one second. A value that cannot be read, or a
   * number too long to parse, reads as just over {@link #MAX_RETRY_AFTER}, so the call fails rather
   * than coming back sooner than the service asked.
   */
  public static Duration retryAfter(HttpJson.Reply reply) {
    String value = reply.header("retry-after");
    if (value == null) {
      return Duration.ofSeconds(1);
    }
    if (value.strip().matches("\\d+")) {
      String digits = value.strip().replaceFirst("^0+(?=\\d)", "");
      return digits.length() > 9
          ? MAX_RETRY_AFTER.plusSeconds(1)
          : Duration.ofSeconds(Long.parseLong(digits));
    }
    try {
      Duration wait = Duration.between(httpDate(reply.header("date")), httpDate(value));
      return wait.isNegative() ? Duration.ZERO : wait;
    } catch (DateTimeParseException e) {
      return MAX_RETRY_AFTER.plusSeconds(1);
    }
  }

  private static ZonedDateTime httpDate(String value) {
    String text = value == null ? "" : value.strip();
    return ZonedDateTime.parse(text, DateTimeFormatter.RFC_1123_DATE_TIME);
  }

  private ToolErrorException surface(String message) {
    synchronized (stats) {
      stats.errorsSurfaced++;
    }
    return new ToolErrorException(message);
  }

  /** One page of a customer's unpaid invoices. */
  public Page unpaidPage(long customerId, String cursor) throws InterruptedException {
    if (cursor != null && !CURSOR.matcher(cursor).matches()) {
      throw surface("that cursor is not one this tool returned");
    }
    String path =
        "/customers/"
            + customerId
            + "/invoices?status=unpaid&limit=5"
            + (cursor == null
                ? ""
                : "&cursor=" + URLEncoder.encode(cursor, StandardCharsets.UTF_8));
    HttpJson.Reply reply = send("GET", path, null, null, Map.of());
    synchronized (stats) {
      stats.pagesFetched++;
    }
    return parsePage(reply.body());
  }

  /** Every page of a customer's unpaid invoices, up to {@code maxPages}. */
  public AllPages allUnpaid(long customerId, int maxPages) throws InterruptedException {
    var all = new ArrayList<Invoice>();
    String cursor = null;
    for (int pages = 1; pages <= maxPages; pages++) {
      Page page = unpaidPage(customerId, cursor);
      all.addAll(page.invoices());
      cursor = page.nextCursor();
      if (cursor == null) {
        return new AllPages(all, pages, true);
      }
    }
    return new AllPages(all, maxPages, false);
  }

  /**
   * Reads an invoice page leniently: unknown fields are ignored, a missing required field (an
   * invoice's {@code id}, {@code amount_due} or {@code status}, or the page's {@code next_cursor},
   * null on the last page) is a tool error plus a warning naming what changed.
   */
  Page parsePage(String body) {
    Map<String, Object> page;
    try {
      page = Json.readObject(body);
    } catch (IllegalArgumentException e) {
      throw formatChanged("the invoice page is not JSON", Set.of());
    }
    if (!(page.get("data") instanceof List<?> rows)) {
      throw formatChanged("the invoice page has no data list", page.keySet());
    }
    var invoices = new ArrayList<Invoice>();
    for (Object row : rows) {
      if (!(row instanceof Map<?, ?> map)) {
        throw formatChanged("an invoice is not an object", Set.of());
      }
      Object id = map.get("id");
      Object amount = map.get("amount_due");
      Object status = map.get("status");
      if (!(id instanceof String i)
          || !(amount instanceof Number a)
          || a.doubleValue() != Math.rint(a.doubleValue())
          || !(status instanceof String s)) {
        var fields = new TreeSet<String>();
        map.keySet().forEach(k -> fields.add(String.valueOf(k)));
        throw formatChanged("an invoice is missing id, amount_due or status", fields);
      }
      invoices.add(new Invoice(i, a.longValue(), s));
    }
    // A missing or garbled cursor must not read as "last page": fetch-all would report a partial
    // total as complete. A server cursor also reaches the model, so it must have our shape.
    if (!page.containsKey("next_cursor")) {
      throw formatChanged("the invoice page has no next_cursor", page.keySet());
    }
    Object next = page.get("next_cursor");
    if (next == null) {
      return new Page(invoices, null);
    }
    if (!(next instanceof String c) || !CURSOR.matcher(c).matches()) {
      throw formatChanged("the invoice page's next_cursor is not a cursor", Set.of());
    }
    return new Page(invoices, c);
  }

  private ToolErrorException formatChanged(String what, Set<String> fields) {
    synchronized (stats) {
      stats.warnings.add(
          "response format changed: "
              + what
              + (fields.isEmpty() ? "" : " (fields seen: " + new TreeSet<>(fields) + ")"));
    }
    return surface("the billing response format changed; the invoices cannot be read safely");
  }

  /** A customer's billing profile, fetched conditionally with its {@code ETag}. */
  public String customerProfile(long customerId) throws InterruptedException {
    String path = "/customers/" + customerId;
    Cached cached = cache.get(path);
    HttpJson.Reply reply =
        send(
            "GET",
            path,
            null,
            null,
            cached == null ? Map.of() : Map.of("If-None-Match", cached.etag()));
    if (reply.status() == 304) {
      if (cached == null) {
        // We sent no tag, so there is nothing to reuse; an empty body would be a silent blank.
        throw surface("the service answered 304 to a call with no cached copy");
      }
      synchronized (stats) {
        stats.notModified++;
      }
      return cached.body();
    }
    if (reply.header("etag") != null) {
      cache.put(path, new Cached(reply.header("etag"), reply.body()));
    }
    return reply.body();
  }

  /** The tool that returns one page and a cursor: the model decides whether to ask for more. */
  public ToolRegistry pagedTools() {
    return ToolRegistry.of(
        List.of(
            new Tool(
                "list_unpaid_invoices",
                "Lists one page of a customer's unpaid invoices; pass next_cursor to get the next"
                    + " page",
                List.of(
                    new Param("customer_id", Tool.Type.INTEGER, true),
                    new Param("cursor", Tool.Type.STRING, false)),
                Tool.Tier.READ,
                args -> {
                  Page page =
                      unpaidPage((Long) args.get("customer_id"), (String) args.get("cursor"));
                  var out = new LinkedHashMap<String, Object>();
                  out.put("invoices", rows(page.invoices()));
                  out.put("next_cursor", page.nextCursor());
                  return Json.write(out);
                },
                true)));
  }

  /** The tool that fetches every page itself and totals in code. */
  public ToolRegistry fetchAllTools() {
    return ToolRegistry.of(
        List.of(
            new Tool(
                "unpaid_invoices_total",
                "Fetches all of a customer's unpaid invoices and totals them",
                List.of(new Param("customer_id", Tool.Type.INTEGER, true)),
                Tool.Tier.READ,
                args -> {
                  AllPages all = allUnpaid((Long) args.get("customer_id"), MAX_PAGES);
                  long total = all.invoices().stream().mapToLong(Invoice::amountDueCents).sum();
                  var out = new LinkedHashMap<String, Object>();
                  out.put("count", all.invoices().size());
                  out.put("total_cents", total);
                  out.put("pages", all.pages());
                  out.put(
                      "complete",
                      all.complete() ? "yes" : "no: stopped at the " + MAX_PAGES + "-page cap");
                  return Json.write(out);
                },
                true)));
  }

  private static List<Map<String, Object>> rows(List<Invoice> invoices) {
    var rows = new ArrayList<Map<String, Object>>();
    for (Invoice i : invoices) {
      var row = new LinkedHashMap<String, Object>();
      row.put("id", i.id());
      row.put("amount_due", i.amountDueCents());
      rows.add(row);
    }
    return rows;
  }

  private static final Pattern NEXT =
      Pattern.compile("\"next_cursor\":(null|\"([A-Za-z0-9_-]+)\")");
  private static final Pattern AMOUNT_DUE = Pattern.compile("\"amount_due\":(\\d+)");
  private static final Pattern TOTAL = Pattern.compile("\"total_cents\":(\\d+)");

  /**
   * Scripted replies. With the paged tool it asks for the next page while a cursor comes back, then
   * totals the amounts it saw; with the fetch-all tool it calls once and reads the total.
   */
  public static ScriptedLlm placeholder() {
    return ScriptedLlm.create()
        .when(
            p -> p.contains("- unpaid_invoices_total(") && !p.contains("<result>"),
            p -> "TOOL: unpaid_invoices_total {\"customer_id\": 7}")
        .when(
            p -> p.contains("- unpaid_invoices_total(") && p.contains("total_cents"),
            p -> "FINAL: Customer 7 owes " + dollars(sum(TOTAL, p)) + " in unpaid invoices.")
        .when(p -> !p.contains("<result>"), p -> "TOOL: list_unpaid_invoices {\"customer_id\": 7}")
        .when(
            p -> lastCursor(p) != null,
            p ->
                "TOOL: list_unpaid_invoices {\"customer_id\": 7, \"cursor\": \""
                    + lastCursor(p)
                    + "\"}")
        .when(
            p -> p.contains("\"next_cursor\":null"),
            p ->
                "FINAL: Customer 7 owes "
                    + dollars(sum(AMOUNT_DUE, p))
                    + " in unpaid invoices ("
                    + count(AMOUNT_DUE, p)
                    + " invoices).")
        .otherwise("FINAL: I could not read the invoices: the billing tool reported an error.");
  }

  private static String lastCursor(String prompt) {
    Matcher m = NEXT.matcher(prompt);
    String last = null;
    while (m.find()) {
      last = m.group(2);
    }
    return last;
  }

  private static long sum(Pattern p, String prompt) {
    Matcher m = p.matcher(prompt);
    long total = 0;
    while (m.find()) {
      total += Long.parseLong(m.group(1));
    }
    return total;
  }

  private static int count(Pattern p, String prompt) {
    Matcher m = p.matcher(prompt);
    int n = 0;
    while (m.find()) {
      n++;
    }
    return n;
  }

  private static String dollars(long cents) {
    return String.format(Locale.ROOT, "$%.2f", cents / 100.0);
  }

  /** Runs the task both ways against a billing service with faults switched on, then the v2 run. */
  public static void main(String[] args) throws Exception {
    Function<String, String> llm = LlmProvider.resolve(placeholder());
    var clock = new ManualClock();
    try (var fakes = FakeServices.start(clock)) {
      final String token =
          fakes.tokenFor("u-avery", Set.of("invoices:read", "charges:write")).accessToken();
      final var http = new HttpJson(Duration.ofMillis(250));
      var faults = fakes.billing().faults();

      System.out.println("Run 1: the model pages (one page per tool call), with faults");
      faults.rateLimit("/customers/7/invoices", 1, 2);
      faults.unavailable("/customers/7/invoices", 1);
      faults.slow("/customers/7/invoices", 1, Duration.ofMillis(600));
      var paged =
          new ResilientApiClient(
              fakes.billing().baseUri(), http, token, clock::advance, new Random(7));
      var run1 = new AgentLoop(llm, paged.pagedTools(), e -> {}).run(TASK);
      System.out.println("  answer: " + printable(run1.answer()));
      System.out.println("  tool calls " + run1.toolRuns() + "; " + paged.stats());

      System.out.println("Run 2: the tool fetches every page (cap " + MAX_PAGES + ") and totals");
      var fetchAll =
          new ResilientApiClient(
              fakes.billing().baseUri(), http, token, clock::advance, new Random(7));
      var run2 = new AgentLoop(llm, fetchAll.fetchAllTools(), e -> {}).run(TASK);
      System.out.println("  answer: " + printable(run2.answer()));
      System.out.println("  tool calls " + run2.toolRuns() + "; " + fetchAll.stats());

      System.out.println("Run 3: the service switches to v2 (amount_due renamed total_due)");
      fakes.billing().useV2(true);
      var v2 =
          new ResilientApiClient(
              fakes.billing().baseUri(), http, token, clock::advance, new Random(7));
      var run3 = new AgentLoop(llm, v2.pagedTools(), e -> {}).run(TASK);
      System.out.println("  answer: " + printable(run3.answer()));
      v2.stats().warnings().forEach(w -> System.out.println("  WARNING " + w));
      fakes.billing().useV2(false);

      System.out.println("Conditional requests: the billing profile three times");
      for (int i = 0; i < 3; i++) {
        v2.customerProfile(7);
      }
      System.out.println(
          "  requests sent 3, answered 304 (body reused): " + v2.stats().notModified());

      System.out.println("Writes: POST /charges meets one 503");
      String charge = "{\"customer_id\":7,\"amount_cents\":1500}";
      faults.unavailable("/charges", 1);
      try {
        v2.send("POST", "/charges", charge, null, Map.of());
      } catch (ToolErrorException e) {
        System.out.println("  without a key: " + e.getMessage());
      }
      faults.unavailable("/charges", 1);
      var keyed = v2.send("POST", "/charges", charge, "charge-7-1500", Map.of());
      System.out.println(
          "  with a key: retried, answered "
              + keyed.status()
              + "; charges made: "
              + fakes.billing().charges().size());
    }
  }

  private static String printable(String text) {
    return PromptText.printable(text, 200);
  }
}
