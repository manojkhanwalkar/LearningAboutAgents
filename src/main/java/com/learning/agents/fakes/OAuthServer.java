package com.learning.agents.fakes;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * A fake OAuth 2.0 authorization server with the device authorization flow (RFC 8628), refresh with
 * rotation and revocation (RFC 7009). The flow suits a console program: it asks for a device code,
 * shows the user a short code, and polls the token endpoint until the user approves. Approval
 * happens in this process through {@link #approve} (on the console in a sample's {@code main},
 * automatically in tests), standing in for the browser page a real server would show.
 *
 * <p>Endpoints, all {@code POST} with form bodies: {@code /oauth/device_authorization} ({@code
 * client_id}, {@code scope}), {@code /oauth/token} (the device-code grant or {@code refresh_token};
 * needs {@code client_id} and {@code client_secret}) and {@code /oauth/revoke} ({@code token}, with
 * the client's credentials).
 */
// OAuth is a proper name with internal capitals, which the style guide allows (its YouTubeImporter
// example); Checkstyle's abbreviation rule is stricter than the guide here.
@SuppressWarnings("checkstyle:AbbreviationAsWordInName")
public final class OAuthServer extends FakeService {

  /** The one registered client. */
  public static final String CLIENT_ID = "fernhill-agent";

  /** The device-code grant type. */
  public static final String DEVICE_GRANT = "urn:ietf:params:oauth:grant-type:device_code";

  /** How long a device code waits for approval. */
  public static final Duration DEVICE_CODE_TTL = Duration.ofMinutes(10);

  /** The seconds a client waits between token polls, unless told to slow down. */
  public static final int POLL_INTERVAL_SECONDS = 5;

  /** The most device codes waiting at once. */
  public static final int MAX_PENDING = 100;

  /** Every scope the services know. */
  public static final Set<String> KNOWN_SCOPES =
      Set.of(
          "orders:read",
          "refunds:write",
          "invoices:read",
          "charges:write",
          "tickets:read",
          "tickets:write",
          "customers:read",
          "messages:write",
          "calendar:write",
          "tasks:write",
          "stock:write",
          "shipping:write",
          "equipment:write");

  private static final Pattern SPACES = Pattern.compile(" +");

  private static final class Pending {
    final String userCode;
    final Set<String> scopes;
    final Instant expiresAt;
    String subject;
    boolean denied;
    Instant lastPoll;
    long intervalSeconds = POLL_INTERVAL_SECONDS;

    Pending(String userCode, Set<String> scopes, Instant expiresAt) {
      this.userCode = userCode;
      this.scopes = scopes;
      this.expiresAt = expiresAt;
    }
  }

  private final TokenAuthority authority;
  private final byte[] clientSecret;
  private final Duration accessTtl;
  private final SecureRandom random = new SecureRandom();
  private final Map<String, Pending> pending = new HashMap<>();

  /**
   * Starts the server.
   *
   * @param authority issues and checks the tokens
   * @param clock the clock for expiry
   * @param clientSecret the secret of {@link #CLIENT_ID}
   * @param accessTtl how long an access token lives
   */
  public OAuthServer(
      TokenAuthority authority, Clock clock, String clientSecret, Duration accessTtl) {
    super(null, clock);
    this.authority = authority;
    this.clientSecret = clientSecret.getBytes(StandardCharsets.UTF_8);
    this.accessTtl = accessTtl;
    route("POST", "/oauth/device_authorization", null, false, this::deviceAuthorization);
    route("POST", "/oauth/token", null, false, this::token);
    route("POST", "/oauth/revoke", null, false, this::revoke);
  }

  /** How long the access tokens this server issues live. */
  public Duration accessTtl() {
    return accessTtl;
  }

  /**
   * The user approves the device code shown as {@code userCode}, signing in as {@code subject}.
   *
   * @return false if no live device code has that user code
   */
  public synchronized boolean approve(String userCode, String subject) {
    Pending p = byUserCode(userCode);
    if (p == null) {
      return false;
    }
    p.subject = subject;
    return true;
  }

  /**
   * The user declines the device code shown as {@code userCode}.
   *
   * @return false if no live device code has that user code
   */
  public synchronized boolean deny(String userCode) {
    Pending p = byUserCode(userCode);
    if (p == null) {
      return false;
    }
    p.denied = true;
    return true;
  }

  /** The scopes a waiting device code asks for, for the approval prompt; empty if unknown. */
  public synchronized Set<String> requestedScopes(String userCode) {
    Pending p = byUserCode(userCode);
    return p == null ? Set.of() : p.scopes;
  }

  /**
   * The user removes the client's access: every token issued for {@code subject} stops working.
   *
   * @return how many token pairs were revoked
   */
  public int revokeAll(String subject) {
    return authority.revokeSubject(subject);
  }

  private Pending byUserCode(String userCode) {
    for (Pending p : pending.values()) {
      if (p.userCode.equals(userCode) && clock.instant().isBefore(p.expiresAt)) {
        return p;
      }
    }
    return null;
  }

  private Response deviceAuthorization(Request request) {
    Map<String, String> form = request.form();
    if (!CLIENT_ID.equals(form.get("client_id"))) {
      throw new ApiError(401, "invalid_client", "unknown client");
    }
    var scopes = new TreeSet<String>();
    for (String s : SPACES.split(form.getOrDefault("scope", "").strip(), -1)) {
      if (!s.isEmpty()) {
        if (!KNOWN_SCOPES.contains(s)) {
          throw new ApiError(400, "invalid_scope", "unknown scope");
        }
        scopes.add(s);
      }
    }
    if (scopes.isEmpty()) {
      throw new ApiError(400, "invalid_scope", "no scope requested");
    }
    String deviceCode = randomText(24);
    String userCode = userCode();
    synchronized (this) {
      Instant now = clock.instant();
      pending.values().removeIf(p -> !now.isBefore(p.expiresAt));
      if (pending.size() >= MAX_PENDING) {
        throw new ApiError(429, "slow_down", "too many pending device codes");
      }
      pending.put(deviceCode, new Pending(userCode, Set.copyOf(scopes), now.plus(DEVICE_CODE_TTL)));
    }
    var body = new LinkedHashMap<String, Object>();
    body.put("device_code", deviceCode);
    body.put("user_code", userCode);
    body.put("verification_uri", baseUri() + "/device");
    body.put("expires_in", DEVICE_CODE_TTL.toSeconds());
    body.put("interval", POLL_INTERVAL_SECONDS);
    return Response.json(200, body);
  }

  private Response token(Request request) {
    Map<String, String> form = request.form();
    checkClient(form);
    String grantType = form.getOrDefault("grant_type", "");
    if (grantType.equals("refresh_token")) {
      return authority
          .refresh(form.getOrDefault("refresh_token", ""), accessTtl)
          .map(this::tokenBody)
          .orElseThrow(() -> new ApiError(400, "invalid_grant", "the refresh token is not valid"));
    }
    if (!grantType.equals(DEVICE_GRANT)) {
      throw new ApiError(400, "unsupported_grant_type", "unsupported grant type");
    }
    String deviceCode = form.getOrDefault("device_code", "");
    Pending p;
    synchronized (this) {
      p = pending.get(deviceCode);
      if (p == null) {
        throw new ApiError(400, "invalid_grant", "unknown device code");
      }
      if (!clock.instant().isBefore(p.expiresAt)) {
        pending.remove(deviceCode);
        throw new ApiError(400, "expired_token", "the device code expired");
      }
      if (p.denied) {
        pending.remove(deviceCode);
        throw new ApiError(400, "access_denied", "the user declined");
      }
      if (p.subject == null) {
        // RFC 8628 section 3.5: a client that polls faster than the interval is told to slow
        // down, and the interval grows by 5 seconds for every later poll of this code.
        Instant now = clock.instant();
        boolean tooSoon =
            p.lastPoll != null && now.isBefore(p.lastPoll.plusSeconds(p.intervalSeconds));
        p.lastPoll = now;
        if (tooSoon) {
          p.intervalSeconds += 5;
          throw new ApiError(400, "slow_down", "polling too fast");
        }
        throw new ApiError(400, "authorization_pending", "waiting for the user");
      }
      pending.remove(deviceCode);
    }
    return tokenBody(authority.issue(p.subject, CLIENT_ID, p.scopes, accessTtl));
  }

  private Response revoke(Request request) {
    Map<String, String> form = request.form();
    checkClient(form);
    authority.revoke(form.getOrDefault("token", ""));
    // RFC 7009: the answer is 200 whether or not the token was live.
    return new Response(200, Map.of(), "");
  }

  private void checkClient(Map<String, String> form) {
    byte[] given = form.getOrDefault("client_secret", "").getBytes(StandardCharsets.UTF_8);
    if (!CLIENT_ID.equals(form.get("client_id")) || !MessageDigest.isEqual(given, clientSecret)) {
      throw new ApiError(401, "invalid_client", "client authentication failed");
    }
  }

  private Response tokenBody(TokenAuthority.Issued issued) {
    var body = new LinkedHashMap<String, Object>();
    body.put("access_token", issued.accessToken());
    body.put("refresh_token", issued.refreshToken());
    body.put("token_type", "Bearer");
    body.put(
        "expires_in", Duration.between(clock.instant(), issued.grant().expiresAt()).toSeconds());
    body.put("scope", String.join(" ", new TreeSet<>(issued.grant().scopes())));
    return Response.json(200, body).withHeader("Cache-Control", "no-store");
  }

  private String randomText(int bytes) {
    byte[] b = new byte[bytes];
    random.nextBytes(b);
    return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
  }

  /** An 8-letter code like {@code WDJB-MJHT}, from letters that are hard to confuse. */
  private String userCode() {
    String letters = "BCDFGHJKLMNPQRSTVWXZ";
    var sb = new StringBuilder();
    for (int i = 0; i < 8; i++) {
      if (i == 4) {
        sb.append('-');
      }
      sb.append(letters.charAt(random.nextInt(letters.length())));
    }
    return sb.toString().toUpperCase(Locale.ROOT);
  }
}
