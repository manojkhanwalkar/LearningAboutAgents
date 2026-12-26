package com.learning.agents.service;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * One canary rollout of a candidate config against the stable one. A session is assigned by a
 * stable hash of its id, so it stays on one version; the rollout watches both versions' metrics
 * and, once each has seen the minimum number of sessions, either rolls the canary back (it is worse
 * than a threshold) or promotes it to everyone. A decision is made once and never changed.
 * Thread-safe.
 */
public final class Rollout {

  /** Where the rollout stands. */
  public enum State {
    /** Canary traffic only; waiting for enough sessions. */
    CANARY,
    /** The candidate serves everyone. */
    PROMOTED,
    /** The candidate was withdrawn; the stable version serves everyone. */
    ROLLED_BACK
  }

  /**
   * The rollout's rules.
   *
   * @param canaryPercent share of sessions sent to the candidate, 1 to 99
   * @param minSessions sessions each version needs before a decision, at least 1
   * @param maxSuccessDrop roll back if the candidate's success rate is lower by more than this (a
   *     fraction, for example 0.05)
   * @param maxEscalationRise roll back if its escalation rate is higher by more than this
   * @param maxCostPercent roll back if its cost per session exceeds this percent of the stable
   *     version's (for example 150), ignored while the stable cost is zero
   */
  public record Settings(
      int canaryPercent,
      long minSessions,
      double maxSuccessDrop,
      double maxEscalationRise,
      int maxCostPercent) {

    /** Validates the rules. */
    public Settings {
      if (canaryPercent < 1 || canaryPercent > 99 || minSessions < 1 || maxCostPercent < 100) {
        throw new IllegalArgumentException("invalid rollout settings");
      }
      if (!(maxSuccessDrop >= 0 && maxSuccessDrop <= 1)
          || !(maxEscalationRise >= 0 && maxEscalationRise <= 1)) {
        throw new IllegalArgumentException("thresholds must be fractions from 0 to 1");
      }
    }
  }

  /**
   * The decision, once made.
   *
   * @param state {@link State#PROMOTED} or {@link State#ROLLED_BACK}
   * @param reason a fixed sentence naming the rule (no session content)
   * @param canarySessions how many canary sessions had been seen
   * @param at the injected clock's time
   */
  public record Decision(State state, String reason, long canarySessions, Instant at) {}

  private static final Pattern SESSION_ID = Pattern.compile("[A-Za-z0-9_.-]{1,64}");

  private final String stable;
  private final String candidate;
  private final Settings settings;
  private final Clock clock;
  private final RolloutMetrics stableMetrics = new RolloutMetrics();
  private final RolloutMetrics candidateMetrics = new RolloutMetrics();
  private State state = State.CANARY;
  private Decision decision;

  /**
   * Starts a rollout.
   *
   * @param stable the stable version's id (its config hash)
   * @param candidate the candidate version's id
   * @param settings the rules
   * @param clock the time source for the decision's timestamp
   */
  public Rollout(String stable, String candidate, Settings settings, Clock clock) {
    if (stable.equals(candidate)) {
      throw new IllegalArgumentException("the candidate is the stable version");
    }
    this.stable = stable;
    this.candidate = candidate;
    this.settings = settings;
    this.clock = clock;
  }

  /**
   * The bucket (0 to 99) of a session: the first 8 bytes of SHA-256 over the salt and the id,
   * reduced modulo 100. The same inputs always give the same bucket, on every JVM.
   *
   * @param salt a per-rollout value (the candidate's hash), so different rollouts pick different
   *     sessions
   * @param sessionId the session id, 1 to 64 characters of letters, digits, {@code _ . -}
   * @return the bucket
   * @throws IllegalArgumentException if the id is malformed
   */
  public static int bucket(String salt, String sessionId) {
    if (sessionId == null || !SESSION_ID.matcher(sessionId).matches()) {
      throw new IllegalArgumentException("invalid session id");
    }
    try {
      var digest = MessageDigest.getInstance("SHA-256");
      digest.update(salt.getBytes(StandardCharsets.UTF_8));
      digest.update((byte) 0);
      byte[] hash = digest.digest(sessionId.getBytes(StandardCharsets.UTF_8));
      return (int) Long.remainderUnsigned(ByteBuffer.wrap(hash).getLong(), 100);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 is required by every Java platform", e);
    }
  }

  /**
   * Chooses the version for a session: the candidate when its bucket is below the canary percent
   * (or after promotion), the stable one otherwise (or after a rollback).
   *
   * @param sessionId the session id
   * @return the stable or candidate id
   */
  public synchronized String assign(String sessionId) {
    int bucket = bucket(candidate, sessionId);
    return switch (state) {
      case PROMOTED -> candidate;
      case ROLLED_BACK -> stable;
      case CANARY -> bucket < settings.canaryPercent() ? candidate : stable;
    };
  }

  /**
   * Records one finished session and, if both versions now have enough sessions, decides.
   *
   * @param version the id the session ran on
   * @param success whether it succeeded
   * @param escalated whether it went to a person
   * @param costMicros cost in micro-dollars
   * @param latencyMillis latency in milliseconds
   * @throws IllegalArgumentException if {@code version} belongs to neither side
   */
  public synchronized void record(
      String version, boolean success, boolean escalated, long costMicros, long latencyMillis) {
    RolloutMetrics target;
    if (version.equals(stable)) {
      target = stableMetrics;
    } else if (version.equals(candidate)) {
      target = candidateMetrics;
    } else {
      throw new IllegalArgumentException("unknown version");
    }
    target.record(success, escalated, costMicros, latencyMillis);
    if (state == State.CANARY) {
      decide();
    }
  }

  private void decide() {
    var s = stableMetrics.snapshot();
    var c = candidateMetrics.snapshot();
    if (s.sessions() < settings.minSessions() || c.sessions() < settings.minSessions()) {
      return;
    }
    Optional<String> breach = breach(s, c);
    state = breach.isPresent() ? State.ROLLED_BACK : State.PROMOTED;
    decision =
        new Decision(
            state,
            breach.orElse("no guardrail breached after the minimum number of sessions"),
            c.sessions(),
            clock.instant());
  }

  private Optional<String> breach(RolloutMetrics.Snapshot s, RolloutMetrics.Snapshot c) {
    if (c.escalationRate() - s.escalationRate() > settings.maxEscalationRise()) {
      return Optional.of("escalation rate rose by more than the allowed amount");
    }
    if (s.successRate() - c.successRate() > settings.maxSuccessDrop()) {
      return Optional.of("success rate dropped by more than the allowed amount");
    }
    if (s.costPerSessionMicros() > 0
        && c.costPerSessionMicros() * 100 > s.costPerSessionMicros() * settings.maxCostPercent()) {
      return Optional.of("cost per session exceeded the allowed share of the stable version's");
    }
    return Optional.empty();
  }

  /** The current state. */
  public synchronized State state() {
    return state;
  }

  /** The decision, or empty while the rollout is still in {@link State#CANARY}. */
  public synchronized Optional<Decision> decision() {
    return Optional.ofNullable(decision);
  }

  /** The stable version's id. */
  public String stable() {
    return stable;
  }

  /** The candidate version's id. */
  public String candidate() {
    return candidate;
  }

  /** The stable version's metrics so far. */
  public RolloutMetrics.Snapshot stableSnapshot() {
    return stableMetrics.snapshot();
  }

  /** The candidate's metrics so far. */
  public RolloutMetrics.Snapshot candidateSnapshot() {
    return candidateMetrics.snapshot();
  }
}
