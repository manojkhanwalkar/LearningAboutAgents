package com.learning.agents.fakes;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

/**
 * The token registry behind the fake OAuth server and every fake service: it issues access and
 * refresh tokens for a subject with a set of scopes, checks them, rotates them on refresh and
 * revokes them. Tokens are random and opaque (a service learns a token's rights only by asking
 * here), and an expired or revoked token is simply unknown. Thread-safe.
 */
public final class TokenAuthority {

  /** Access tokens start with this, so tests and redaction can search for them. */
  public static final String ACCESS_PREFIX = "fh_at_";

  /** Refresh tokens start with this. */
  public static final String REFRESH_PREFIX = "fh_rt_";

  /** The most live grants kept; issuing past it first drops expired ones, then refuses. */
  public static final int MAX_GRANTS = 1_000;

  /** How long a refresh token lives. */
  public static final Duration REFRESH_TTL = Duration.ofDays(30);

  /**
   * What a token allows.
   *
   * @param subject who the token acts for (a user id)
   * @param clientId the program the token was issued to
   * @param scopes the granted scopes, sorted
   * @param expiresAt when the access token stops working
   */
  public record Grant(String subject, String clientId, Set<String> scopes, Instant expiresAt) {

    /** Copies the scopes into a sorted, unmodifiable set. */
    public Grant {
      scopes = Set.copyOf(new TreeSet<>(scopes));
    }

    /** True when the grant includes {@code scope}. */
    public boolean has(String scope) {
      return scopes.contains(scope);
    }
  }

  /**
   * A freshly issued token pair.
   *
   * @param accessToken the bearer token for API calls
   * @param refreshToken the token that buys a new pair
   * @param grant what the pair allows
   */
  public record Issued(String accessToken, String refreshToken, Grant grant) {}

  private record Family(String accessToken, String refreshToken, Grant grant, Instant refreshEnd) {}

  private final Clock clock;
  private final SecureRandom random = new SecureRandom();
  private final Map<String, Family> byAccess = new HashMap<>();
  private final Map<String, Family> byRefresh = new HashMap<>();

  /** Creates an empty authority on {@code clock}. */
  public TokenAuthority(Clock clock) {
    this.clock = clock;
  }

  /**
   * Issues a new token pair.
   *
   * @throws IllegalStateException if {@link #MAX_GRANTS} live grants already exist
   */
  public synchronized Issued issue(
      String subject, String clientId, Set<String> scopes, Duration accessTtl) {
    if (byAccess.size() >= MAX_GRANTS) {
      Instant now = clock.instant();
      byRefresh.values().removeIf(f -> !now.isBefore(f.refreshEnd()));
      byAccess.values().removeIf(f -> !byRefresh.containsKey(f.refreshToken()));
      if (byAccess.size() >= MAX_GRANTS) {
        throw new IllegalStateException("too many live grants");
      }
    }
    var grant = new Grant(subject, clientId, scopes, clock.instant().plus(accessTtl));
    var family =
        new Family(
            ACCESS_PREFIX + randomToken(),
            REFRESH_PREFIX + randomToken(),
            grant,
            clock.instant().plus(REFRESH_TTL));
    byAccess.put(family.accessToken(), family);
    byRefresh.put(family.refreshToken(), family);
    return new Issued(family.accessToken(), family.refreshToken(), grant);
  }

  /** The grant of a live access token; empty if it is unknown, expired or revoked. */
  public synchronized Optional<Grant> validate(String accessToken) {
    Family family = byAccess.get(accessToken);
    if (family == null || !clock.instant().isBefore(family.grant().expiresAt())) {
      return Optional.empty();
    }
    return Optional.of(family.grant());
  }

  /**
   * Trades a refresh token for a new pair with the same subject and scopes. The old pair stops
   * working at once (rotation), so a stolen refresh token used after the owner refreshed is dead.
   *
   * @return the new pair; empty if the refresh token is unknown, expired, used or revoked
   */
  public synchronized Optional<Issued> refresh(String refreshToken, Duration accessTtl) {
    Family old = byRefresh.remove(refreshToken);
    if (old == null) {
      return Optional.empty();
    }
    byAccess.remove(old.accessToken());
    if (!clock.instant().isBefore(old.refreshEnd())) {
      return Optional.empty();
    }
    return Optional.of(
        issue(old.grant().subject(), old.grant().clientId(), old.grant().scopes(), accessTtl));
  }

  /**
   * Revokes the pair that {@code token} (access or refresh) belongs to.
   *
   * @return true if a live pair was revoked
   */
  public synchronized boolean revoke(String token) {
    Family family = byAccess.get(token);
    if (family == null) {
      family = byRefresh.get(token);
    }
    if (family == null) {
      return false;
    }
    byAccess.remove(family.accessToken());
    byRefresh.remove(family.refreshToken());
    return true;
  }

  /**
   * Revokes every pair issued for {@code subject}, the way a user removes an app's access.
   *
   * @return how many pairs were revoked
   */
  public synchronized int revokeSubject(String subject) {
    int before = byAccess.size();
    byAccess.values().removeIf(f -> f.grant().subject().equals(subject));
    byRefresh.values().removeIf(f -> f.grant().subject().equals(subject));
    return before - byAccess.size();
  }

  private String randomToken() {
    byte[] bytes = new byte[24];
    random.nextBytes(bytes);
    return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
  }
}
