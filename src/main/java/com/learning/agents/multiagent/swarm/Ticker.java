package com.learning.agents.multiagent.swarm;

/**
 * A monotonic clock in nanoseconds. Code that needs the time takes a {@code Ticker} so a test can
 * move time by hand instead of sleeping.
 */
@FunctionalInterface
public interface Ticker {

  /** Nanoseconds since an arbitrary fixed point; compare two readings only by subtraction. */
  long nanos();

  /** The real clock, {@link System#nanoTime()}. */
  static Ticker system() {
    return System::nanoTime;
  }
}
