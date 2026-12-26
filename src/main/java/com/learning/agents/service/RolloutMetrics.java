package com.learning.agents.service;

import java.util.Locale;

/**
 * Online metrics for one config version: how many sessions, how many succeeded or were escalated to
 * a person, what they cost and how long they took. Only counters are kept, so memory does not grow
 * with traffic. Money is in whole micro-dollars ({@code long}), never a {@code double}.
 * Thread-safe. The monitoring chapter's dashboards can reuse this class.
 */
public final class RolloutMetrics {

  /** A consistent copy of the counters. */
  public record Snapshot(
      long sessions, long successes, long escalations, long costMicros, long latencyMillis) {

    /** Fraction of sessions that succeeded, 0 when there are none. */
    public double successRate() {
      return sessions == 0 ? 0.0 : (double) successes / sessions;
    }

    /** Fraction of sessions escalated to a person, 0 when there are none. */
    public double escalationRate() {
      return sessions == 0 ? 0.0 : (double) escalations / sessions;
    }

    /** Mean cost per session in micro-dollars (rounded down), 0 when there are none. */
    public long costPerSessionMicros() {
      return sessions == 0 ? 0 : costMicros / sessions;
    }

    /** Mean latency per session in milliseconds (rounded down), 0 when there are none. */
    public long meanLatencyMillis() {
      return sessions == 0 ? 0 : latencyMillis / sessions;
    }

    /** One line for the printed table. */
    public String line() {
      return String.format(
          Locale.ROOT,
          "n=%d success=%.1f%% escalated=%.1f%% cost=%s latency=%d ms",
          sessions,
          successRate() * 100,
          escalationRate() * 100,
          money(costPerSessionMicros()),
          meanLatencyMillis());
    }
  }

  private long sessions;
  private long successes;
  private long escalations;
  private long costMicros;
  private long latencyMillis;

  /**
   * Records one finished session.
   *
   * @param success whether the session reached its goal
   * @param escalated whether it was handed to a person
   * @param costMicros what it cost, in micro-dollars, not negative
   * @param latencyMillis how long it took, in milliseconds, not negative
   */
  public synchronized void record(
      boolean success, boolean escalated, long costMicros, long latencyMillis) {
    if (costMicros < 0 || latencyMillis < 0) {
      throw new IllegalArgumentException("cost and latency cannot be negative");
    }
    sessions++;
    if (success) {
      successes++;
    }
    if (escalated) {
      escalations++;
    }
    this.costMicros = Math.addExact(this.costMicros, costMicros);
    this.latencyMillis = Math.addExact(this.latencyMillis, latencyMillis);
  }

  /**
   * Returns the counters as they are now.
   *
   * @return a snapshot
   */
  public synchronized Snapshot snapshot() {
    return new Snapshot(sessions, successes, escalations, costMicros, latencyMillis);
  }

  /**
   * Formats micro-dollars as {@code $0.000400}, with {@link Locale#ROOT}.
   *
   * @param micros micro-dollars
   * @return the text
   */
  public static String money(long micros) {
    return String.format(Locale.ROOT, "$%d.%06d", micros / 1_000_000, micros % 1_000_000);
  }
}
