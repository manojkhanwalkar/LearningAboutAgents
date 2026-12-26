package com.learning.agents.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.learning.agents.fakes.ManualClock;
import java.time.Duration;
import org.junit.jupiter.api.Test;

class TokenBucketTest {

  private final ManualClock clock = new ManualClock();

  @Test
  void startsFullAndRefusesWhenEmpty() {
    var bucket = new TokenBucket(3, Duration.ofSeconds(1), clock);
    assertEquals(3, bucket.available());
    assertTrue(bucket.tryTake());
    assertTrue(bucket.tryTake(2));
    assertFalse(bucket.tryTake());
    assertEquals(0, bucket.available());
  }

  @Test
  void refusalTakesNothing() {
    var bucket = new TokenBucket(3, Duration.ofSeconds(1), clock);
    assertTrue(bucket.tryTake(2));
    assertFalse(bucket.tryTake(2));
    assertEquals(1, bucket.available());
  }

  @Test
  void refillsOneTokenPerIntervalAndKeepsPartialTime() {
    var bucket = new TokenBucket(2, Duration.ofSeconds(1), clock);
    assertTrue(bucket.tryTake(2));
    clock.advance(Duration.ofMillis(600));
    assertEquals(0, bucket.available());
    clock.advance(Duration.ofMillis(600));
    assertEquals(1, bucket.available());
    clock.advance(Duration.ofMillis(800));
    assertEquals(2, bucket.available());
  }

  @Test
  void neverHoldsMoreThanCapacity() {
    var bucket = new TokenBucket(2, Duration.ofSeconds(1), clock);
    clock.advance(Duration.ofHours(1));
    assertEquals(2, bucket.available());
    assertTrue(bucket.tryTake(2));
    assertFalse(bucket.tryTake());
  }

  @Test
  void fullBucketDoesNotBankIdleTime() {
    var bucket = new TokenBucket(1, Duration.ofSeconds(10), clock);
    clock.advance(Duration.ofSeconds(9));
    assertTrue(bucket.tryTake());
    clock.advance(Duration.ofSeconds(2));
    assertFalse(bucket.tryTake());
  }

  @Test
  void waitForReportsTimeToNextTokens() {
    var bucket = new TokenBucket(2, Duration.ofSeconds(4), clock);
    assertEquals(Duration.ZERO, bucket.waitFor(2));
    assertTrue(bucket.tryTake(2));
    clock.advance(Duration.ofSeconds(1));
    assertEquals(Duration.ofSeconds(3), bucket.waitFor(1));
    assertEquals(Duration.ofSeconds(7), bucket.waitFor(2));
  }

  @Test
  void fillingUpDropsTheLeftoverTime() {
    var bucket = new TokenBucket(1, Duration.ofSeconds(1), clock);
    assertTrue(bucket.tryTake());
    clock.advance(Duration.ofMillis(1_500));
    assertTrue(bucket.tryTake(), "refilled to full; the extra 500 ms is not kept");
    clock.advance(Duration.ofMillis(500));
    assertFalse(bucket.tryTake());
  }

  @Test
  void rejectsBadArguments() {
    assertThrows(
        IllegalArgumentException.class, () -> new TokenBucket(0, Duration.ofSeconds(1), clock));
    assertThrows(IllegalArgumentException.class, () -> new TokenBucket(1, Duration.ZERO, clock));
    assertThrows(
        IllegalArgumentException.class, () -> new TokenBucket(1, Duration.ofSeconds(-1), clock));
    var bucket = new TokenBucket(2, Duration.ofSeconds(1), clock);
    assertThrows(IllegalArgumentException.class, () -> bucket.tryTake(0));
    assertThrows(IllegalArgumentException.class, () -> bucket.tryTake(3));
    assertThrows(IllegalArgumentException.class, () -> bucket.waitFor(0));
    assertThrows(IllegalArgumentException.class, () -> bucket.waitFor(3));
    assertEquals(2, bucket.capacity());
  }
}
