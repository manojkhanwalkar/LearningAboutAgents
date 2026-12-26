package com.learning.agents.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class RolloutMetricsTest {

  @Test
  void emptyMetricsAreZero() {
    var s = new RolloutMetrics().snapshot();
    assertEquals(0.0, s.successRate());
    assertEquals(0.0, s.escalationRate());
    assertEquals(0, s.costPerSessionMicros());
    assertEquals(0, s.meanLatencyMillis());
  }

  @Test
  void ratesAndMeans() {
    var m = new RolloutMetrics();
    m.record(true, false, 400, 100);
    m.record(false, true, 700, 301);
    m.record(true, false, 100, 200);
    m.record(true, false, 0, 0);
    var s = m.snapshot();
    assertEquals(4, s.sessions());
    assertEquals(0.75, s.successRate(), 1e-12);
    assertEquals(0.25, s.escalationRate(), 1e-12);
    assertEquals(300, s.costPerSessionMicros());
    assertEquals(150, s.meanLatencyMillis());
    assertEquals("n=4 success=75.0% escalated=25.0% cost=$0.000300 latency=150 ms", s.line());
  }

  @Test
  void rejectsNegativeInputsAndFormatsMoneyWithoutDoubles() {
    var m = new RolloutMetrics();
    assertThrows(IllegalArgumentException.class, () -> m.record(true, false, -1, 0));
    assertThrows(IllegalArgumentException.class, () -> m.record(true, false, 0, -1));
    assertEquals("$0.000005", RolloutMetrics.money(5));
    assertEquals("$12.345678", RolloutMetrics.money(12_345_678));
  }

  @Test
  void concurrentRecordsAddUp() {
    var m = new RolloutMetrics();
    IntStream.range(0, 4_000).parallel().forEach(i -> m.record(i % 2 == 0, i % 4 == 0, 3, 2));
    var s = m.snapshot();
    assertEquals(4_000, s.sessions());
    assertEquals(2_000, s.successes());
    assertEquals(1_000, s.escalations());
    assertEquals(12_000, s.costMicros());
    assertEquals(8_000, s.latencyMillis());
  }
}
