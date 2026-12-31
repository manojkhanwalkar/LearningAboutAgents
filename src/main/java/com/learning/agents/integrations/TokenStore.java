package com.learning.agents.integrations;

import java.io.UncheckedIOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Optional;
import java.util.Set;

/**
 * Holds the current token pair for one user and keeps it fresh: an access token that expires within
 * {@link #REFRESH_SKEW} is refreshed before it is used, so a call never goes out with a token about
 * to die. A refused refresh (the user revoked access) or a cleared store means consent is needed
 * again. Thread-safe.
 */
public final class TokenStore {

  /** Refresh a token this long before it expires. */
  public static final Duration REFRESH_SKEW = Duration.ofMinutes(2);

  /** No usable tokens: the caller must ask the user for consent. */
  public static final class ConsentNeededException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    /** Creates the exception. */
    public ConsentNeededException(String reason) {
      super(reason);
    }
  }

  /** The most replaced refresh tokens kept for another try at revoking them. */
  private static final int MAX_UNREVOKED = 3;

  /** The wait after a failed revocation; it doubles with each failure, up to {@link #MAX_WAIT}. */
  private static final Duration FIRST_WAIT = Duration.ofSeconds(30);

  private static final Duration MAX_WAIT = Duration.ofMinutes(10);

  private final DeviceFlowClient client;
  private final Deque<String> unrevoked = new ArrayDeque<>();
  private final Clock clock;
  private DeviceFlowClient.Tokens tokens;
  private int refreshes;
  private Instant retryAt = Instant.MIN;
  private Duration wait = FIRST_WAIT;

  /** A store that refreshes through {@code client}. */
  public TokenStore(DeviceFlowClient client, Clock clock) {
    this.client = client;
    this.clock = clock;
  }

  /**
   * Keeps {@code fresh}, revoking the pair it replaces (a step-up leaves no stray token). If the
   * server cannot take the revocation now, it is tried again at a later store or refresh, after a
   * wait that doubles with each failure.
   */
  public synchronized void store(DeviceFlowClient.Tokens fresh) {
    DeviceFlowClient.Tokens old = tokens;
    tokens = fresh;
    retryRevocation();
    if (old != null
        && old.refreshToken() != null
        && !old.refreshToken().equals(fresh.refreshToken())) {
      revoke(old.refreshToken());
    }
  }

  private void retryRevocation() {
    if (clock.instant().isBefore(retryAt)) {
      return;
    }
    String token = unrevoked.poll();
    if (token != null) {
      revoke(token);
    }
  }

  private void revoke(String refreshToken) {
    try {
      client.revoke(refreshToken);
      retryAt = Instant.MIN;
      wait = FIRST_WAIT;
    } catch (UncheckedIOException e) {
      // The trace shows the failed request; keep the token for another try.
      if (unrevoked.size() >= MAX_UNREVOKED) {
        unrevoked.poll();
      }
      unrevoked.add(refreshToken);
      retryAt = clock.instant().plus(wait);
      wait = wait.multipliedBy(2).compareTo(MAX_WAIT) < 0 ? wait.multipliedBy(2) : MAX_WAIT;
    }
  }

  /** Forgets the tokens (after a 401: they were revoked). */
  public synchronized void clear() {
    tokens = null;
  }

  /** The scopes of the current tokens; empty when there are none. */
  public synchronized Set<String> scopes() {
    return tokens == null ? Set.of() : tokens.scopes();
  }

  /** The current tokens, if any. */
  public synchronized Optional<DeviceFlowClient.Tokens> current() {
    return Optional.ofNullable(tokens);
  }

  /** Refreshes done so far. */
  public synchronized int refreshes() {
    return refreshes;
  }

  /**
   * A live access token, refreshed first if it expires within {@link #REFRESH_SKEW}.
   *
   * @throws ConsentNeededException if there are no tokens, the refresh was refused, or the token is
   *     due and there is no refresh token
   */
  public synchronized String accessToken() {
    if (tokens == null) {
      throw new ConsentNeededException("no tokens: the user has not given consent");
    }
    if (!clock.instant().plus(REFRESH_SKEW).isBefore(tokens.expiresAt())) {
      if (tokens.refreshToken() == null) {
        tokens = null;
        throw new ConsentNeededException("the token expired and there is no refresh token");
      }
      try {
        tokens = client.refresh(tokens.refreshToken(), tokens.scopes());
        refreshes++;
        // Only here and in store, where the server is being talked to anyway.
        retryRevocation();
      } catch (DeviceFlowClient.ConsentDeclinedException e) {
        tokens = null;
        throw new ConsentNeededException("the refresh was refused: consent is needed again");
      }
    }
    return tokens.accessToken();
  }
}
