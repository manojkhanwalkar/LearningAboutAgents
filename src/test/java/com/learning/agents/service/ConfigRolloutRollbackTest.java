package com.learning.agents.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.learning.agents.fakes.ManualClock;
import org.junit.jupiter.api.Test;

class ConfigRolloutRollbackTest {

  private static final String V1 = "a".repeat(64);
  private static final String V2 = "b".repeat(64);
  private static final String V3 = "c".repeat(64);

  private static void run(ConfigRollout service, int sessions, String prefix) {
    for (int i = 0; i < sessions; i++) {
      var trace = service.begin(prefix + i);
      service.finish(trace, true, false, 100, 100);
    }
  }

  @Test
  void rollbackNeedsPromotionFirst() {
    var service = new ConfigRollout(V1, new ManualClock());
    assertThrows(IllegalStateException.class, service::rollback);
    assertEquals(V1, service.stable());
  }

  @Test
  void rollbackRestoresPreviousVersionOnceAndEndsRunningCanary() {
    var service = new ConfigRollout(V1, new ManualClock());
    var rules = new Rollout.Settings(50, 5, 0.1, 0.1, 150);
    service.startRollout(V2, rules);
    run(service, 60, "a-");
    assertEquals(V2, service.stable());
    service.startRollout(V3, rules);
    assertEquals(V1, service.rollback());
    assertEquals(V1, service.stable());
    assertEquals(V1, service.begin("later").configHash());
    assertThrows(IllegalStateException.class, service::rollback);
    long ignored = service.ignoredFinishes();
    run(service, 3, "b-");
    assertTrue(service.ignoredFinishes() >= ignored);
    assertEquals(V1, service.stable());
    service.startRollout(V3, rules);
  }
}
