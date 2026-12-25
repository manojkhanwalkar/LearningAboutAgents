package com.learning.agents.fakes;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicReference;

/**
 * A clock that moves only when told to, shared by the fake services, the clients and the tests, so
 * expiry, rate limits, deadlines and schedules can be tested without sleeping. Thread-safe.
 */
public final class ManualClock extends Clock {

  /** The instant every seeded run starts at: Monday 2 March 2026, 09:00 UTC. */
  public static final Instant START = Instant.parse("2026-03-02T09:00:00Z");

  private final AtomicReference<Instant> now;

  /** Starts at {@link #START}. */
  public ManualClock() {
    this(START);
  }

  /** Starts at {@code start}. */
  public ManualClock(Instant start) {
    this.now = new AtomicReference<>(start);
  }

  /**
   * Moves time forward.
   *
   * @throws IllegalArgumentException if {@code by} is negative
   */
  public void advance(Duration by) {
    if (by.isNegative()) {
      throw new IllegalArgumentException("time does not go backwards");
    }
    now.updateAndGet(t -> t.plus(by));
  }

  @Override
  public Instant instant() {
    return now.get();
  }

  @Override
  public ZoneId getZone() {
    return ZoneOffset.UTC;
  }

  @Override
  public Clock withZone(ZoneId zone) {
    throw new UnsupportedOperationException("the manual clock is always UTC");
  }
}
