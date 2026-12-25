package com.learning.agents.integrations;

import java.io.IOException;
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

  /** The largest response body read; a longer one is cut and flagged as an error. */
  public static final int MAX_RESPONSE_CHARS = 100_000;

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
   * @throws IOException on a network error or a timeout ({@link
   *     java.net.http.HttpTimeoutException})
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
    HttpResponse<String> response =
        client.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    var flat = new HashMap<String, String>();
    response.headers().map().forEach((k, v) -> flat.put(k.toLowerCase(Locale.ROOT), v.get(0)));
    String text = response.body() == null ? "" : response.body();
    if (text.length() > MAX_RESPONSE_CHARS) {
      throw new IOException("response body over " + MAX_RESPONSE_CHARS + " chars");
    }
    return new Reply(response.statusCode(), Map.copyOf(flat), text);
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
