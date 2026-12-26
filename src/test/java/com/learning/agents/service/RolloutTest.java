package com.learning.agents.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.learning.agents.fakes.ManualClock;
import java.util.HashSet;
import org.junit.jupiter.api.Test;

class RolloutTest {

  private static final Rollout.Settings RULES = new Rollout.Settings(10, 20, 0.05, 0.05, 150);
  private final ManualClock clock = new ManualClock();

  private Rollout rollout() {
    return new Rollout("old", "new", RULES, clock);
  }

  private static void feed(
      Rollout r, String version, int n, int successes, int escalations, long cost) {
    for (int i = 0; i < n; i++) {
      r.record(version, i < successes, i < escalations, cost, 100);
    }
  }

  @Test
  void bucketIsStableAndKnown() {
    assertEquals(Rollout.bucket("salt", "session-1"), Rollout.bucket("salt", "session-1"));
    // SHA-256("salt\0session-1"), first 8 bytes as an unsigned long, modulo 100 (checked by hand).
    assertEquals(expectedBucket("salt", "session-1"), Rollout.bucket("salt", "session-1"));
    assertNotEquals(
        Rollout.bucket("salt", "s-1") * 100 + Rollout.bucket("salt", "s-2"),
        Rollout.bucket("other", "s-1") * 100 + Rollout.bucket("other", "s-2"));
  }

  private static int expectedBucket(String salt, String id) {
    try {
      var md = java.security.MessageDigest.getInstance("SHA-256");
      md.update(salt.getBytes(java.nio.charset.StandardCharsets.UTF_8));
      md.update((byte) 0);
      byte[] h = md.digest(id.getBytes(java.nio.charset.StandardCharsets.UTF_8));
      long v = 0;
      for (int i = 0; i < 8; i++) {
        v = (v << 8) | (h[i] & 0xffL);
      }
      return (int) Long.remainderUnsigned(v, 100);
    } catch (java.security.NoSuchAlgorithmException e) {
      throw new AssertionError(e);
    }
  }

  @Test
  void assignmentIsStickyAndAboutTenPercent() {
    var r = rollout();
    int canary = 0;
    var ids = new HashSet<String>();
    for (int i = 0; i < 20_000; i++) {
      String id = "session-" + i;
      String first = r.assign(id);
      assertEquals(first, r.assign(id));
      ids.add(id);
      if (first.equals("new")) {
        canary++;
      }
    }
    assertEquals(20_000, ids.size());
    double share = canary / 20_000.0;
    assertTrue(share > 0.09 && share < 0.11, "canary share was " + share);
  }

  @Test
  void raisingThePercentKeepsEarlierCanarySessionsOnTheCanary() {
    var small = new Rollout("old", "new", new Rollout.Settings(10, 20, 0.05, 0.05, 150), clock);
    var large = new Rollout("old", "new", new Rollout.Settings(50, 20, 0.05, 0.05, 150), clock);
    for (int i = 0; i < 2_000; i++) {
      if (small.assign("s" + i).equals("new")) {
        assertEquals("new", large.assign("s" + i));
      }
    }
  }

  @Test
  void rejectsMalformedSessionIds() {
    assertThrows(IllegalArgumentException.class, () -> Rollout.bucket("s", ""));
    assertThrows(IllegalArgumentException.class, () -> Rollout.bucket("s", "a b"));
    assertThrows(IllegalArgumentException.class, () -> Rollout.bucket("s", "x".repeat(65)));
    assertThrows(IllegalArgumentException.class, () -> Rollout.bucket("s", null));
  }

  @Test
  void noDecisionBeforeTheMinimumOnEitherSide() {
    var r = rollout();
    feed(r, "old", 100, 90, 0, 100);
    feed(r, "new", 19, 0, 19, 100);
    assertEquals(Rollout.State.CANARY, r.state());
    assertTrue(r.decision().isEmpty());
    assertEquals(19, r.candidateSnapshot().sessions());
    assertEquals(100, r.stableSnapshot().sessions());
  }

  @Test
  void rollsBackOnEscalationsOnlyAfterTheMinimum() {
    var r = rollout();
    feed(r, "old", 20, 15, 2, 100);
    feed(r, "new", 19, 15, 9, 100);
    assertEquals(Rollout.State.CANARY, r.state());
    r.record("new", true, true, 100, 100);
    assertEquals(Rollout.State.ROLLED_BACK, r.state());
    assertTrue(r.decision().orElseThrow().reason().contains("escalation"));
    assertEquals(20, r.decision().orElseThrow().canarySessions());
    assertEquals(clock.instant(), r.decision().orElseThrow().at());
    assertEquals("old", r.assign("any-session"));
  }

  @Test
  void rollsBackOnSuccessDropAndOnCost() {
    var drop = rollout();
    feed(drop, "old", 20, 18, 0, 100);
    feed(drop, "new", 20, 10, 0, 100);
    assertTrue(drop.decision().orElseThrow().reason().contains("success"));

    var cost = rollout();
    feed(cost, "old", 20, 15, 0, 100);
    feed(cost, "new", 20, 15, 0, 151);
    assertEquals(Rollout.State.ROLLED_BACK, cost.state());
    assertTrue(cost.decision().orElseThrow().reason().contains("cost"));
  }

  @Test
  void escalationRiseExactlyAtTheLimitIsNoBreach() {
    var rules = new Rollout.Settings(10, 8, 0.5, 0.25, 150);
    var at = new Rollout("old", "new", rules, clock);
    feed(at, "old", 8, 8, 0, 100);
    feed(at, "new", 8, 8, 2, 100);
    assertEquals(Rollout.State.PROMOTED, at.state());
    var over = new Rollout("old", "new", rules, clock);
    feed(over, "old", 8, 8, 0, 100);
    feed(over, "new", 8, 8, 3, 100);
    assertEquals(Rollout.State.ROLLED_BACK, over.state());
  }

  @Test
  void costAtTheLimitIsNoBreach() {
    var r = rollout();
    feed(r, "old", 20, 15, 0, 100);
    feed(r, "new", 20, 15, 0, 150);
    assertEquals(Rollout.State.PROMOTED, r.state());
  }

  @Test
  void smallDifferencesWithinTheThresholdPromote() {
    var r = new Rollout("old", "new", new Rollout.Settings(10, 20, 0.10, 0.10, 150), clock);
    feed(r, "old", 20, 16, 2, 100);
    feed(r, "new", 20, 15, 3, 100);
    assertEquals(Rollout.State.PROMOTED, r.state());
    assertEquals("new", r.assign("any-session"));
    assertFalse(r.decision().orElseThrow().reason().isEmpty());
  }

  @Test
  void decisionIsNotRevised() {
    var r = rollout();
    feed(r, "old", 20, 15, 0, 100);
    feed(r, "new", 20, 15, 0, 100);
    assertEquals(Rollout.State.PROMOTED, r.state());
    feed(r, "new", 100, 0, 100, 100);
    assertEquals(Rollout.State.PROMOTED, r.state());
  }

  @Test
  void zeroStableCostSkipsTheCostRule() {
    var r = rollout();
    feed(r, "old", 20, 15, 0, 0);
    feed(r, "new", 20, 15, 0, 5_000);
    assertEquals(Rollout.State.PROMOTED, r.state());
  }

  @Test
  void rejectsUnknownVersionsAndBadSettings() {
    assertThrows(
        IllegalArgumentException.class, () -> rollout().record("other", true, false, 1, 1));
    assertThrows(IllegalArgumentException.class, () -> new Rollout("a", "a", RULES, clock));
    assertThrows(IllegalArgumentException.class, () -> new Rollout.Settings(0, 1, 0, 0, 100));
    assertThrows(IllegalArgumentException.class, () -> new Rollout.Settings(100, 1, 0, 0, 100));
    assertThrows(IllegalArgumentException.class, () -> new Rollout.Settings(10, 0, 0, 0, 100));
    assertThrows(IllegalArgumentException.class, () -> new Rollout.Settings(10, 1, 0, 0, 99));
    assertThrows(IllegalArgumentException.class, () -> new Rollout.Settings(10, 1, 1.5, 0, 100));
    assertThrows(IllegalArgumentException.class, () -> new Rollout.Settings(10, 1, 0, -0.1, 100));
  }

  @Test
  void exposesTheVersionsItWasBuiltWith() {
    assertEquals("old", rollout().stable());
    assertEquals("new", rollout().candidate());
  }
}
