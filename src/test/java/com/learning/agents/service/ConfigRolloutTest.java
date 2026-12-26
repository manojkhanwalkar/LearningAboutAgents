package com.learning.agents.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.learning.agents.fakes.ManualClock;
import java.io.IOException;
import java.nio.file.Path;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ConfigRolloutTest {

  @TempDir Path dir;

  private final ManualClock clock = new ManualClock();
  private static final Rollout.Settings RULES = new Rollout.Settings(50, 5, 0.1, 0.1, 150);

  @Test
  void everyTraceCarriesTheVersionThatServedIt() {
    var service = new ConfigRollout("old", clock);
    var before = service.begin("s-0");
    assertEquals("old", before.configHash());
    assertEquals(0, before.rolloutId());
    service.startRollout("new", RULES);
    boolean sawOld = false;
    boolean sawNew = false;
    for (int i = 1; i < 200; i++) {
      var t = service.begin("s-" + i);
      assertEquals(Rollout.bucket("new", "s-" + i) < 50 ? "new" : "old", t.configHash());
      sawOld |= t.configHash().equals("old");
      sawNew |= t.configHash().equals("new");
    }
    assertTrue(sawOld && sawNew);
    assertEquals(200, service.traces().size());
    assertEquals(clock.instant(), service.traces().get(0).startedAt());
  }

  @Test
  void secondCanaryCannotStartWhileOneRuns() {
    var service = new ConfigRollout("old", clock);
    service.startRollout("new", RULES);
    assertThrows(IllegalStateException.class, () -> service.startRollout("newer", RULES));
  }

  @Test
  void promotionMakesTheCandidateTheStableVersion() {
    var service = new ConfigRollout("old", clock);
    service.startRollout("new", RULES);
    for (int i = 0; i < 200 && service.decisions().isEmpty(); i++) {
      var t = service.begin("s-" + i);
      service.finish(t, true, false, 10, 10);
    }
    assertEquals(1, service.decisions().size());
    assertEquals(Rollout.State.PROMOTED, service.decisions().get(0).state());
    assertEquals("new", service.stable());
    assertEquals("new", service.begin("later").configHash());
    service.startRollout("newer", RULES);
  }

  @Test
  void rollbackKeepsTheStableVersionAndLateFinishesAreCounted() {
    var service = new ConfigRollout("old", clock);
    service.startRollout("new", RULES);
    final var late = service.begin("late-1");
    for (int i = 0; i < 200 && service.decisions().isEmpty(); i++) {
      var t = service.begin("s-" + i);
      boolean canary = t.configHash().equals("new");
      service.finish(t, !canary, canary, 10, 10);
    }
    assertEquals(Rollout.State.ROLLED_BACK, service.decisions().get(0).state());
    assertEquals("old", service.stable());
    assertEquals("old", service.begin("after").configHash());
    service.finish(late, true, false, 1, 1);
    service.finish(service.begin("after-2"), true, false, 1, 1);
    assertEquals(2, service.ignoredFinishes());
  }

  @Test
  void sessionFromAnEarlierRolloutIsNotCountedInTheNextOne() {
    var service = new ConfigRollout("old", clock);
    service.startRollout("new", RULES);
    var early = service.begin("early");
    for (int i = 0; i < 200 && service.decisions().isEmpty(); i++) {
      service.finish(service.begin("s-" + i), true, false, 1, 1);
    }
    var second = service.startRollout("newer", RULES);
    service.finish(early, true, false, 1, 1);
    assertEquals(0, second.stableSnapshot().sessions() + second.candidateSnapshot().sessions());
    assertEquals(1, service.ignoredFinishes());
  }

  @Test
  void finishWithoutAnyRolloutIsIgnored() {
    var service = new ConfigRollout("old", clock);
    service.finish(service.begin("s"), true, false, 1, 1);
    assertEquals(1, service.ignoredFinishes());
  }

  @Test
  void repeatedFinishIsCountedOnce() {
    var service = new ConfigRollout("old", clock);
    var rollout = service.startRollout("new", RULES);
    var t = service.begin("s-1");
    service.finish(t, false, true, 10, 10);
    service.finish(t, false, true, 10, 10);
    assertEquals(1, rollout.stableSnapshot().sessions() + rollout.candidateSnapshot().sessions());
    assertEquals(1, service.ignoredFinishes());
  }

  @Test
  void forgedTraceIsNotCounted() {
    var service = new ConfigRollout("old", clock);
    var rollout = service.startRollout("new", RULES);
    var real = service.begin("s-1");
    String other = real.configHash().equals("new") ? "old" : "new";
    service.finish(new ConfigRollout.Trace("s-1", other, 1, clock.instant()), true, false, 1, 1);
    service.finish(new ConfigRollout.Trace("never", "new", 1, clock.instant()), true, false, 1, 1);
    assertEquals(0, rollout.stableSnapshot().sessions() + rollout.candidateSnapshot().sessions());
    assertEquals(2, service.ignoredFinishes());
    service.finish(real, true, false, 1, 1);
    assertEquals(1, rollout.stableSnapshot().sessions() + rollout.candidateSnapshot().sessions());
  }

  @Test
  void openSessionsAreBounded() {
    var service = new ConfigRollout("old", clock);
    var rollout = service.startRollout("new", RULES);
    var first = service.begin("s-0");
    for (int i = 1; i <= ConfigRollout.MAX_TRACES; i++) {
      service.begin("s-" + i);
    }
    service.finish(first, true, false, 1, 1);
    assertEquals(0, rollout.stableSnapshot().sessions() + rollout.candidateSnapshot().sessions());
    assertEquals(1, service.ignoredFinishes());
  }

  @Test
  void tracesAreBoundedAndDropsAreCounted() {
    var service = new ConfigRollout("old", clock);
    for (int i = 0; i < ConfigRollout.MAX_TRACES + 7; i++) {
      service.begin("s-" + i);
    }
    assertEquals(ConfigRollout.MAX_TRACES, service.traces().size());
    assertEquals(7, service.droppedTraces());
    assertEquals("s-7", service.traces().get(0).sessionId());
  }

  @Test
  void theSimulationPromotesVersionTwoAndRollsBackVersionThree() {
    var report = ConfigRollout.simulate(dir, 42, 2_000);
    assertEquals(2, report.decisions().size());
    assertEquals(Rollout.State.PROMOTED, report.decisions().get(0).state());
    assertEquals(Rollout.State.ROLLED_BACK, report.decisions().get(1).state());
    assertTrue(report.decisions().get(1).reason().contains("escalation"));
    var registry = new ConfigRegistry(dir);
    assertEquals(3, registry.versions().size());
    assertEquals(report.stableAtEnd(), registry.load(report.stableAtEnd()).hash());
    assertEquals(2_000, report.traces().size());
    assertEquals(
        2_000, report.traces().stream().map(ConfigRollout.Trace::sessionId).distinct().count());
    String text = String.join("\n", report.lines());
    assertTrue(text.contains("Canary v2 against v1: PROMOTED"), text);
    assertTrue(text.contains("Canary v3 against v2: ROLLED_BACK"), text);
    assertTrue(text.contains("not enough data yet"), text);
    assertTrue(text.contains("Version serving everyone at the end: v2"), text);
    var versions =
        report.traces().stream().map(ConfigRollout.Trace::configHash).collect(Collectors.toSet());
    assertEquals(3, versions.size());
  }

  @Test
  void theSimulationIsRepeatable() {
    var first = ConfigRollout.simulate(dir.resolve("a"), 7, 1_400).lines();
    var second = ConfigRollout.simulate(dir.resolve("b"), 7, 1_400).lines();
    assertEquals(first, second);
  }

  @Test
  void mainRunsAndCleansUp() throws IOException {
    var out = new java.io.ByteArrayOutputStream();
    var saved = System.out;
    System.setOut(new java.io.PrintStream(out, true, java.nio.charset.StandardCharsets.UTF_8));
    try {
      ConfigRollout.main(new String[0]);
    } finally {
      System.setOut(saved);
    }
    assertTrue(out.toString(java.nio.charset.StandardCharsets.UTF_8).contains("Scripted run"));
  }
}
