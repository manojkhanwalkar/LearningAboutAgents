package com.learning.agents.integrations;

import com.learning.agents.fakes.Json;
import com.learning.agents.fakes.OAuthServer;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * The client side of the OAuth device authorization flow (RFC 8628) plus refresh and revocation. It
 * asks for a device code, shows the user where to approve it (through {@link ConsentPrompt}), and
 * polls the token endpoint at the server's interval until the user approves, declines or the code
 * expires. The client secret comes from a {@link SecretStore} on every call and is never kept in a
 * field, a prompt or a trace.
 */
public final class DeviceFlowClient {

  /** The name of the client secret in the secret store. */
  public static final String CLIENT_SECRET = "FERNHILL_CLIENT_SECRET";

  /** The life assumed for an access token whose reply gives none. */
  private static final Duration DEFAULT_LIFE = Duration.ofMinutes(5);

  /** The most token polls for one device code before giving up. */
  public static final int MAX_POLLS = 20;

  private static final Pattern SPACES = Pattern.compile(" +");

  /** Shows the user what to approve. In a console program it prints; in tests it approves. */
  @FunctionalInterface
  public interface ConsentPrompt {
    /**
     * Shows the approval request.
     *
     * @param verificationUri where the user goes to approve
     * @param userCode the code the user types there
     * @param scopes what the program asks for
     */
    void show(URI verificationUri, String userCode, Set<String> scopes);
  }

  /** The user declined, the code expired or the server refused: consent was not given. */
  public static final class ConsentDeclinedException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    /** Creates the exception with a reason safe to show the model. */
    public ConsentDeclinedException(String reason) {
      super(reason);
    }
  }

  /**
   * A token pair from the server.
   *
   * @param accessToken the bearer token
   * @param refreshToken the refresh token
   * @param scopes the scopes granted
   * @param expiresAt when the access token expires, by the client's clock
   */
  public record Tokens(
      String accessToken, String refreshToken, Set<String> scopes, Instant expiresAt) {

    /** Copies the scopes into a sorted set. */
    public Tokens {
      scopes = Set.copyOf(new TreeSet<>(scopes));
    }

    /** Hides the token values, so a record printed by mistake leaks nothing. */
    @Override
    public String toString() {
      return "Tokens[scopes=" + new TreeSet<>(scopes) + ", expiresAt=" + expiresAt + "]";
    }
  }

  private final URI server;
  private final HttpJson http;
  private final SecretStore secrets;
  private final Clock clock;
  private final Consumer<Duration> sleeper;
  private final List<String> trace;
  private final Redactor redactor;

  /**
   * Creates a client.
   *
   * @param server the authorization server's base address
   * @param http the HTTP client
   * @param secrets where the client secret is read from
   * @param clock the clock that dates token expiry
   * @param sleeper waits between polls ({@code Thread::sleep} in a real program, a clock advance in
   *     tests)
   * @param trace where one redacted line per request goes
   * @param redactor masks secrets in trace lines
   */
  public DeviceFlowClient(
      URI server,
      HttpJson http,
      SecretStore secrets,
      Clock clock,
      Consumer<Duration> sleeper,
      List<String> trace,
      Redactor redactor) {
    this.server = server;
    this.http = http;
    this.secrets = secrets;
    this.clock = clock;
    this.sleeper = sleeper;
    this.trace = trace;
    this.redactor = redactor;
  }

  /**
   * Runs the whole device flow for {@code scopes}.
   *
   * @return the tokens once the user approves
   * @throws ConsentDeclinedException if the user declines, the code expires or polling runs out
   * @throws UncheckedIOException if the server cannot be reached or answers 429 or 5xx, the token
   *     reply has no access token, or the thread is interrupted during a request
   */
  public Tokens authorize(Set<String> scopes, ConsentPrompt prompt) {
    var form = new LinkedHashMap<String, String>();
    form.put("client_id", OAuthServer.CLIENT_ID);
    form.put("scope", String.join(" ", new TreeSet<>(scopes)));
    Map<String, Object> code = post("/oauth/device_authorization", form, "device code");
    String deviceCode = (String) code.get("device_code");
    String userCode = (String) code.get("user_code");
    // RFC 8628 section 3.2: the interval is optional and defaults to 5 seconds.
    long interval = code.get("interval") instanceof Number n ? n.longValue() : 5;
    prompt.show(URI.create((String) code.get("verification_uri")), userCode, scopes);
    for (int poll = 0; poll < MAX_POLLS; poll++) {
      var tokenForm = credentials();
      tokenForm.put("grant_type", OAuthServer.DEVICE_GRANT);
      tokenForm.put("device_code", deviceCode);
      HttpJson.Reply reply = send("/oauth/token", tokenForm);
      trace("POST /oauth/token grant=device_code", reply.status());
      if (reply.ok()) {
        return tokens(Json.readObject(reply.body()), scopes, null);
      }
      failIfTransient(reply, "device code poll");
      String error = String.valueOf(Json.readObject(reply.body()).get("error"));
      if (error.equals("slow_down")) {
        // RFC 8628 section 3.5: the interval grows by 5 seconds for this and every later poll.
        interval += 5;
      } else if (!error.equals("authorization_pending")) {
        throw new ConsentDeclinedException("consent was not given (" + error + ")");
      }
      sleeper.accept(Duration.ofSeconds(interval));
    }
    throw new ConsentDeclinedException("consent was not given in time");
  }

  /**
   * Trades a refresh token for a new pair (the old pair stops working).
   *
   * @throws ConsentDeclinedException if the server refuses the refresh token (revoked or expired)
   * @throws UncheckedIOException if the server cannot be reached or answers 429 or 5xx; the refresh
   *     token is still good, so keep it
   */
  public Tokens refresh(String refreshToken) {
    return refresh(refreshToken, Set.of());
  }

  /** {@link #refresh(String)} for tokens holding {@code held}, kept if the reply names none. */
  Tokens refresh(String refreshToken, Set<String> held) {
    var form = credentials();
    form.put("grant_type", "refresh_token");
    form.put("refresh_token", refreshToken);
    // RFC 6749 section 6: without a new refresh token the old one stays.
    return tokens(post("/oauth/token", form, "refresh"), held, refreshToken);
  }

  /**
   * Revokes a token at the server; a dead token is not an error.
   *
   * @throws UncheckedIOException if the server cannot be reached or answers 429 or 5xx, so the
   *     token may still be live and the call should be tried again
   */
  public void revoke(String token) {
    var form = credentials();
    form.put("token", token);
    HttpJson.Reply reply = send("/oauth/revoke", form);
    trace("POST /oauth/revoke", reply.status());
    failIfTransient(reply, "revoke");
  }

  private Map<String, Object> post(String path, Map<String, String> form, String what) {
    HttpJson.Reply reply = send(path, form);
    trace("POST " + path + " (" + what + ")", reply.status());
    failIfTransient(reply, what);
    if (!reply.ok()) {
      throw new ConsentDeclinedException(
          what + " refused (" + Json.readObject(reply.body()).get("error") + ")");
    }
    return Json.readObject(reply.body());
  }

  /**
   * Throws for a 429 or 5xx: the server is busy or broken, which says nothing about consent, so a
   * caller keeps its tokens and may try again later instead of asking the user again.
   */
  private static void failIfTransient(HttpJson.Reply reply, String what) {
    if (reply.status() == 429 || reply.status() >= 500) {
      throw new UncheckedIOException(
          what + " failed: the authorization server answered " + reply.status(),
          new IOException("HTTP " + reply.status()));
    }
  }

  private HttpJson.Reply send(String path, Map<String, String> form) {
    try {
      return http.send(
          "POST",
          server.resolve(path),
          Map.of(),
          HttpJson.form(form),
          "application/x-www-form-urlencoded");
    } catch (IOException e) {
      throw new UncheckedIOException("the authorization server cannot be reached", e);
    } catch (InterruptedException e) {
      // Says nothing about consent, so the caller keeps its tokens.
      Thread.currentThread().interrupt();
      throw new UncheckedIOException("interrupted", new InterruptedIOException("interrupted"));
    }
  }

  private Map<String, String> credentials() {
    var form = new LinkedHashMap<String, String>();
    form.put("client_id", OAuthServer.CLIENT_ID);
    form.put(
        "client_secret",
        secrets
            .get(CLIENT_SECRET)
            .orElseThrow(() -> new IllegalStateException("no client secret configured")));
    return form;
  }

  private Tokens tokens(Map<String, Object> body, Set<String> asked, String oldRefresh) {
    if (!(body.get("access_token") instanceof String access && !access.isBlank())) {
      throw new UncheckedIOException(
          "the token reply had no access token", new IOException("no access_token"));
    }
    var scopes = new TreeSet<String>();
    // Without a scope the grant is what was asked for.
    if (body.get("scope") instanceof String granted) {
      for (String s : SPACES.split(granted, -1)) {
        if (!s.isBlank()) {
          scopes.add(s);
        }
      }
    } else {
      scopes.addAll(asked);
    }
    Duration life =
        body.get("expires_in") instanceof Number n
            ? Duration.ofSeconds(n.longValue())
            : DEFAULT_LIFE;
    var tokens =
        new Tokens(
            access,
            body.get("refresh_token") instanceof String fresh ? fresh : oldRefresh,
            scopes,
            clock.instant().plus(life));
    redactor.register(tokens.accessToken());
    redactor.register(tokens.refreshToken());
    return tokens;
  }

  private void trace(String line, int status) {
    synchronized (trace) {
      trace.add(redactor.redact(line + " -> " + status));
    }
  }
}
