package com.learning.agents.integrations;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.StringJoiner;

/**
 * A small HTTP client for JSON APIs, shared by the integration examples: one call, a timeout on
 * every request, a capped response body, and no retries (the callers own their retry policy, one
 * layer per call).
 */
public final class HttpJson {

  /**
   * The largest response body read. The body is streamed and reading stops one char past this, so a
   * huge or endless body never sits in memory; such a response is a {@link
   * ResponseTooLargeException}.
   */
  public static final int MAX_RESPONSE_CHARS = 100_000;

  /**
   * A response body over {@link #MAX_RESPONSE_CHARS}: not a network fault, so not worth a retry.
   */
  public static final class ResponseTooLargeException extends IOException {
    private static final long serialVersionUID = 1L;

    ResponseTooLargeException() {
      super("response body over " + MAX_RESPONSE_CHARS + " chars");
    }
  }

  /**
   * A response.
   *
   * @param status the HTTP status
   * @param headers the response headers (first value of each, names in lower case)
   * @param body the body text, possibly empty
   */
  public record Reply(int status, Map<String, String> headers, String body) {

    /** A header by lower-case name, or {@code null}. */
    public String header(String name) {
      return headers.get(name);
    }

    /** True for a 2xx status. */
    public boolean ok() {
      return status >= 200 && status < 300;
    }
  }

  private final HttpClient client;
  private final Duration timeout;

  /** A client with a 2-second connect timeout and {@code timeout} per request. */
  public HttpJson(Duration timeout) {
    this.client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
    this.timeout = timeout;
  }

  /**
   * Sends one request.
   *
   * @param method {@code GET}, {@code POST}, {@code DELETE}
   * @param uri the full address
   * @param headers request headers (an {@code Authorization} value is never logged here)
   * @param body the body, or {@code null} for none
   * @param contentType the body's type, ignored without a body
   * @return the response
   * @throws IOException on a network error, a timeout ({@link java.net.http.HttpTimeoutException})
   *     or a body over the cap ({@link ResponseTooLargeException})
   * @throws InterruptedException if the calling thread is interrupted
   */
  public Reply send(
      String method, URI uri, Map<String, String> headers, String body, String contentType)
      throws IOException, InterruptedException {
    var builder = HttpRequest.newBuilder(uri).timeout(timeout);
    headers.forEach(builder::header);
    if (body == null) {
      builder.method(method, HttpRequest.BodyPublishers.noBody());
    } else {
      builder.header("Content-Type", contentType);
      builder.method(method, HttpRequest.BodyPublishers.ofString(body));
    }
    HttpResponse<InputStream> response =
        client.send(builder.build(), HttpResponse.BodyHandlers.ofInputStream());
    var flat = new HashMap<String, String>();
    response.headers().map().forEach((k, v) -> flat.put(k.toLowerCase(Locale.ROOT), v.get(0)));
    String text;
    // Closing the stream early (over the cap) abandons the rest of the body unread.
    try (var reader = new InputStreamReader(response.body(), StandardCharsets.UTF_8)) {
      text = readCapped(reader);
    }
    return new Reply(response.statusCode(), Map.copyOf(flat), text);
  }

  /** Reads at most {@link #MAX_RESPONSE_CHARS} chars, failing as soon as there is one more. */
  static String readCapped(Reader reader) throws IOException {
    var text = new StringBuilder();
    var buffer = new char[8192];
    for (int n; (n = reader.read(buffer)) != -1; ) {
      if (text.length() + n > MAX_RESPONSE_CHARS) {
        throw new ResponseTooLargeException();
      }
      text.append(buffer, 0, n);
    }
    return text.toString();
  }

  /** Encodes {@code fields} as an {@code application/x-www-form-urlencoded} body. */
  public static String form(Map<String, String> fields) {
    var joiner = new StringJoiner("&");
    fields.forEach((k, v) ->
        joiner.add(
            URLEncoder.encode(k, StandardCharsets.UTF_8)
                + "="
                + URLEncoder.encode(v, StandardCharsets.UTF_8)));
    return joiner.toString();
  }
}
