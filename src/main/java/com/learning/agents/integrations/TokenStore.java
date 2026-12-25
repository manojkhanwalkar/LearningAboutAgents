package com.learning.agents.integrations;

import java.time.Clock;
import java.time.Duration;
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

  private final DeviceFlowClient client;
  private final Clock clock;
  private DeviceFlowClient.Tokens tokens;
  private int refreshes;

  /** A store that refreshes through {@code client}. */
  public TokenStore(DeviceFlowClient client, Clock clock) {
    this.client = client;
    this.clock = clock;
  }

  /** Keeps {@code fresh}, revoking the pair it replaces (a step-up leaves no stray token). */
  public synchronized void store(DeviceFlowClient.Tokens fresh) {
    DeviceFlowClient.Tokens old = tokens;
    tokens = fresh;
    if (old != null && !old.refreshToken().equals(fresh.refreshToken())) {
      client.revoke(old.refreshToken());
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
   * @throws ConsentNeededException if there are no tokens or the refresh was refused
   */
  public synchronized String accessToken() {
    if (tokens == null) {
      throw new ConsentNeededException("no tokens: the user has not given consent");
    }
    if (!clock.instant().plus(REFRESH_SKEW).isBefore(tokens.expiresAt())) {
      try {
        tokens = client.refresh(tokens.refreshToken());
        refreshes++;
      } catch (DeviceFlowClient.ConsentDeclinedException e) {
        tokens = null;
        throw new ConsentNeededException("the refresh was refused: consent is needed again");
      }
    }
    return tokens.accessToken();
  }
}
