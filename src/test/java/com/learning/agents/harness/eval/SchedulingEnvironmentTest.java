package com.learning.agents.harness.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.learning.agents.harness.eval.AgentEnvironment.Action;
import com.learning.agents.harness.eval.AgentEnvironment.Grade;
import com.learning.agents.harness.eval.SchedulingEnvironment.Busy;
import com.learning.agents.harness.eval.SchedulingEnvironment.Meeting;
import com.learning.agents.harness.eval.SchedulingEnvironment.Scenario;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class SchedulingEnvironmentTest {

  /** Ana and Ben 30 min, Ben and Chen 60 min, Ana and Chen 45 min; Ana is busy 12:00-13:00. */
  private static final Scenario HAND =
      new Scenario(
          List.of(
              new Meeting("M1", "Kickoff", List.of("Ana", "Ben"), 30),
              new Meeting("M2", "Review", List.of("Ben", "Chen"), 60),
              new Meeting("M3", "Planning", List.of("Ana", "Chen"), 45)),
          List.of(new Busy("Ana", 12 * 60, 13 * 60)));

  private static Map<String, Integer> good() {
    return Map.of("M1", 9 * 60, "M2", 10 * 60, "M3", 11 * 60);
  }

  private static String check(Grade g, String start) {
    return g.checks().stream()
        .filter(c -> c.name().startsWith(start))
        .map(c -> (c.passed() ? "pass " : "FAIL ") + c.detail())
        .findFirst()
        .orElseThrow();
  }

  @Test
  void theSameSeedGivesTheSameTaskByteForByteAndOtherSeedsDiffer() {
    var tasks = new HashSet<String>();
    for (long seed = 1; seed <= 20; seed++) {
      try (var a = new SchedulingEnvironment();
          var b = new SchedulingEnvironment()) {
        String task = a.reset(seed).task();
        assertEquals(task, b.reset(seed).task());
        assertTrue(task.length() <= AgentEnvironment.MAX_TASK_CHARS, task);
        assertFalse(task.contains("\r"), "line breaks are the same on every platform");
        tasks.add(task);
      }
    }
    assertEquals(20, tasks.size());
  }

  @Test
  void everySeedHasSolutionTheScriptedAgentFindsAndTheCountersAddUp() {
    for (long seed = 1; seed <= 60; seed++) {
      var episode =
          AgentEnvironment.run(
              new SchedulingEnvironment(), seed, SchedulingEnvironment.placeholder());

      assertEquals(5, episode.grade().total());
      assertEquals(1.0, episode.grade().score(), 0.0, "seed " + seed + " " + episode.grade());
      assertEquals(5, episode.steps());
      int sum = episode.run().outcomes().values().stream().mapToInt(Integer::intValue).sum();
      assertEquals(episode.run().turns(), sum);
    }
  }

  @Test
  void everySeedPlansFeasibleCalendarAndNobodysBusyBlocksOverlap() {
    for (long seed = 1; seed <= 1_000; seed++) {
      var s = SchedulingEnvironment.scenario(seed);

      assertEquals(3, s.plan().size(), "seed " + seed);
      assertEquals(5, SchedulingEnvironment.gradeCalendar(s, s.plan()).passed(), "seed " + seed);
      for (int i = 0; i < s.busy().size(); i++) {
        for (int j = i + 1; j < s.busy().size(); j++) {
          Busy a = s.busy().get(i);
          Busy b = s.busy().get(j);
          boolean apart = a.end() <= b.start() || b.end() <= a.start();
          assertTrue(apart || !a.person().equals(b.person()), "seed " + seed + " " + a + " " + b);
        }
      }
    }
  }

  @Test
  void correctCalendarPassesEveryConstraint() {
    var grade = SchedulingEnvironment.gradeCalendar(HAND, good());

    assertEquals(5, grade.passed());
  }

  @Test
  void meetingOneMinuteOutsideWorkingHoursFailsOnlyThatCheck() {
    var late = Map.of("M1", 9 * 60, "M2", 10 * 60, "M3", 16 * 60 + 16);

    var grade = SchedulingEnvironment.gradeCalendar(HAND, late);

    assertEquals("FAIL violated by [M3 16:16-17:01]", check(grade, "inside working"));
    assertEquals(4, grade.passed());
    var early = Map.of("M1", 8 * 60 + 59, "M2", 10 * 60, "M3", 11 * 60);
    assertEquals(
        "FAIL violated by [M1 08:59-09:29]",
        check(SchedulingEnvironment.gradeCalendar(HAND, early), "inside working"));
  }

  @Test
  void endingExactlyAtClosingTimeOrStartingAtOpeningIsInside() {
    var edge = Map.of("M1", 9 * 60, "M2", 10 * 60, "M3", 16 * 60 + 15);

    assertEquals(5, SchedulingEnvironment.gradeCalendar(HAND, edge).passed());
  }

  @Test
  void attendeeBusyForOneMinuteOfTheMeetingFails() {
    var clash = Map.of("M1", 9 * 60, "M2", 10 * 60, "M3", 11 * 60 + 16);

    var grade = SchedulingEnvironment.gradeCalendar(HAND, clash);

    assertEquals("FAIL violated by [M3 with Ana]", check(grade, "nobody booked"));
    assertEquals(4, grade.passed());
    var touching = Map.of("M1", 9 * 60, "M2", 10 * 60, "M3", 11 * 60 + 15);
    assertEquals(5, SchedulingEnvironment.gradeCalendar(HAND, touching).passed());
  }

  @Test
  void meetingStartedOneMinuteBeforeThePreviousEndsBreaksOrderAndOverlap() {
    var tight = Map.of("M1", 9 * 60, "M2", 9 * 60 + 29, "M3", 11 * 60);

    var grade = SchedulingEnvironment.gradeCalendar(HAND, tight);

    assertEquals("FAIL violated by [M2 before M1 ends]", check(grade, "meetings in order"));
    assertEquals("FAIL violated by [M1/M2]", check(grade, "no two"));
    assertEquals(3, grade.passed());
    var exact = Map.of("M1", 9 * 60, "M2", 9 * 60 + 30, "M3", 10 * 60 + 30);
    assertEquals(5, SchedulingEnvironment.gradeCalendar(HAND, exact).passed());
  }

  @Test
  void attendeeIsFreeWhenBusyBlockEndsAndNonAttendeesBusyBlockDoesNotCount() {
    var calendar = Map.of("M1", 9 * 60, "M2", 12 * 60, "M3", 13 * 60);

    assertEquals(5, SchedulingEnvironment.gradeCalendar(HAND, calendar).passed());
  }

  @Test
  void swappedMeetingsThatOnlyTouchBreakTheOrderButDoNotOverlap() {
    var swapped = Map.of("M1", 10 * 60, "M2", 9 * 60, "M3", 11 * 60);

    var grade = SchedulingEnvironment.gradeCalendar(HAND, swapped);

    assertEquals("FAIL violated by [M2 before M1 ends]", check(grade, "meetings in order"));
    assertEquals("pass holds", check(grade, "no two"));
    assertEquals(4, grade.passed());
  }

  @Test
  void missingMeetingFailsEveryCheckAndAnEmptyCalendarScoresZero() {
    var two = Map.of("M1", 9 * 60, "M2", 10 * 60);

    var grade = SchedulingEnvironment.gradeCalendar(HAND, two);

    assertEquals("FAIL missing [M3]", check(grade, "all three"));
    assertEquals(0, grade.passed());
    assertEquals(0.0, SchedulingEnvironment.gradeCalendar(HAND, Map.of()).score(), 0.0);
  }

  @Test
  void bookRefusesBadTimesAndMeetingsAndRebookingReplaces() {
    try (var env = new SchedulingEnvironment()) {
      env.reset(2);
      assertEquals(
          "ERROR: start must look like 09:30", env.step(book("M1", "25:00")).observation().text());
      assertEquals(
          "ERROR: start must look like 09:30", env.step(book("M1", "24:00")).observation().text());
      assertEquals(
          "ERROR: start must look like 09:30", env.step(book("M1", "9:5")).observation().text());
      assertEquals(
          "ERROR: start must look like 09:30", env.step(book("M1", "10:60")).observation().text());
      assertEquals("ERROR: no such meeting", env.step(book("M9", "10:00")).observation().text());
      assertTrue(env.step(book("M1", "10:00")).observation().text().startsWith("booked M1 10:00-"));
      env.step(book("M1", "11:00"));

      assertEquals(Map.of("M1", 11 * 60), env.calendarCopy());
      assertTrue(
          env.step(new Action("show_calendar", Map.of()))
              .observation()
              .text()
              .contains("M1 booked at 11:00"));
    }
  }

  @Test
  void episodeLeavesNothingBehindForTheNextOne() {
    try (var env = new SchedulingEnvironment()) {
      final var first = env.reset(12);
      env.step(book("M1", "09:00"));
      env.step(book("M2", "10:00"));
      assertEquals(2, env.calendarCopy().size());

      var second = env.reset(12);

      assertEquals(first, second);
      assertTrue(env.calendarCopy().isEmpty());
      assertEquals(0.0, env.grade().score(), 0.0);
      assertFalse(env.currentScenario().busy().isEmpty());
    }
  }

  private static Action book(String meeting, String start) {
    return new Action("book", Map.of("meeting", meeting, "start", start));
  }
}
