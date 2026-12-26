package com.learning.agents.service;

import java.time.Clock;
import java.time.Duration;

/**
 * A token bucket: holds up to {@code capacity} tokens, refills at a steady rate, and lets a request
 * through only when it can take its tokens. Shared by the HTTP service (chapter 110) and the
 * per-tenant limits (chapter 111). Time comes from an injected {@link Clock}, so tests never sleep.
 * Thread-safe: every method is synchronized, and the arithmetic is in whole nanoseconds of refill
 * time, so no rounding drift builds up.
 */
public final class TokenBucket {

  private final long capacity;
  private final long nanosPerToken;
  private final Clock clock;
  private long tokens;
  private long lastRefillNanos;
  private long carryNanos;

  /**
   * Creates a full bucket.
   *
   * @param capacity the most tokens the bucket holds (the largest burst), at least 1
   * @param refillEvery the time it takes to add one token, positive
   * @param clock the time source
   * @throws IllegalArgumentException if {@code capacity} is below 1 or {@code refillEvery} is not
   *     positive
   */
  public TokenBucket(long capacity, Duration refillEvery, Clock clock) {
    if (capacity < 1) {
      throw new IllegalArgumentException("capacity must be at least 1");
    }
    if (refillEvery.isNegative() || refillEvery.isZero()) {
      throw new IllegalArgumentException("refill interval must be positive");
    }
    this.capacity = capacity;
    this.nanosPerToken = refillEvery.toNanos();
    this.clock = clock;
    this.tokens = capacity;
    this.lastRefillNanos = nowNanos();
  }

  /**
   * Takes {@code n} tokens if all of them are available, and none otherwise.
   *
   * @return true if the tokens were taken
   * @throws IllegalArgumentException if {@code n} is below 1 or above the capacity
   */
  public synchronized boolean tryTake(long n) {
    if (n < 1 || n > capacity) {
      throw new IllegalArgumentException("can take 1 to " + capacity + " tokens");
    }
    refill();
    if (tokens < n) {
      return false;
    }
    tokens -= n;
    return true;
  }

  /** Takes one token if one is available. */
  public boolean tryTake() {
    return tryTake(1);
  }

  /** The tokens available now. */
  public synchronized long available() {
    refill();
    return tokens;
  }

  /**
   * How long until {@code n} tokens will be available, zero if they are now. Use it for a {@code
   * Retry-After} header (round up to whole seconds).
   */
  public synchronized Duration waitFor(long n) {
    if (n < 1 || n > capacity) {
      throw new IllegalArgumentException("can take 1 to " + capacity + " tokens");
    }
    refill();
    if (tokens >= n) {
      return Duration.ZERO;
    }
    long missing = n - tokens;
    return Duration.ofNanos(Math.max(0, missing * nanosPerToken - carryNanos));
  }

  /** The most tokens the bucket holds. */
  public long capacity() {
    return capacity;
  }

  private void refill() {
    long now = nowNanos();
    long elapsed = now - lastRefillNanos;
    lastRefillNanos = now;
    if (elapsed <= 0) {
      return;
    }
    if (tokens >= capacity) {
      carryNanos = 0;
      return;
    }
    long total = carryNanos + elapsed;
    long added = total / nanosPerToken;
    if (added >= capacity - tokens) {
      tokens = capacity;
      carryNanos = 0;
    } else {
      tokens += added;
      carryNanos = total % nanosPerToken;
    }
  }

  private long nowNanos() {
    var instant = clock.instant();
    return Math.addExact(
        Math.multiplyExact(instant.getEpochSecond(), 1_000_000_000L), instant.getNano());
  }
}
