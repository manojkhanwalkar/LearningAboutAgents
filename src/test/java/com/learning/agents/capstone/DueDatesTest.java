package com.learning.agents.capstone;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class DueDatesTest {

  private static final LocalDate FRIDAY = LocalDate.of(2026, 3, 6);

  private static Optional<LocalDate> on(String phrase, LocalDate meeting) {
    return DueDates.resolve(phrase, meeting);
  }

  private static void assertDue(String expected, String phrase, LocalDate meeting) {
    assertEquals(Optional.of(LocalDate.parse(expected)), on(phrase, meeting), phrase);
  }

  @Test
  void nextFridayOnFridayIsSevenDaysLater() {
    assertEquals(DayOfWeek.FRIDAY, FRIDAY.getDayOfWeek());
    assertDue("2026-03-13", "next Friday", FRIDAY);
    assertDue("2026-03-13", "on next friday.", FRIDAY);
  }

  @Test
  void nextFridayOnOtherDaysIsTheFridayOfNextWeek() {
    assertDue("2026-03-13", "next friday", LocalDate.of(2026, 3, 2)); // Monday: +11
    assertDue("2026-03-13", "next friday", LocalDate.of(2026, 3, 4)); // Wednesday
    assertDue("2026-03-13", "next friday", LocalDate.of(2026, 3, 8)); // Sunday: week is Mon-Sun
    assertDue("2026-03-09", "next monday", LocalDate.of(2026, 3, 8)); // Sunday: next day
    assertDue("2026-03-09", "next monday", LocalDate.of(2026, 3, 4)); // Wednesday
  }

  @Test
  void bareWeekdayIsTheNextOneStrictlyAfterTheMeeting() {
    assertDue("2026-03-13", "Friday", FRIDAY);
    assertDue("2026-03-13", "on Friday", FRIDAY);
    assertDue("2026-03-06", "friday", LocalDate.of(2026, 3, 2));
    assertDue("2026-03-09", "monday", FRIDAY);
    assertDue("2026-03-08", "sunday", FRIDAY);
  }

  @Test
  void todayAndTomorrowIncludingYearEnd() {
    assertDue("2026-03-06", "today", FRIDAY);
    assertDue("2026-03-07", "tomorrow", FRIDAY);
    assertDue("2027-01-01", "tomorrow", LocalDate.of(2026, 12, 31));
  }

  @Test
  void inCountsDaysAndWeeksFromNumbersAndWords() {
    assertDue("2026-03-20", "in two weeks", FRIDAY);
    assertDue("2026-03-20", "in 2 weeks", FRIDAY);
    assertDue("2026-03-13", "in a week", FRIDAY);
    assertDue("2026-03-09", "in 3 days", FRIDAY);
    assertDue("2026-03-07", "in one day", FRIDAY);
    assertDue("2026-05-29", "in twelve weeks", FRIDAY);
    assertDue("2026-03-20", "  IN   Two  Weeks  ", FRIDAY);
  }

  @Test
  void inCountsOutsideTheRangeAreNotResolved() {
    assertTrue(on("in 0 days", FRIDAY).isEmpty());
    assertTrue(on("in 61 days", FRIDAY).isEmpty());
    assertTrue(on("in many weeks", FRIDAY).isEmpty());
    assertTrue(on("in 9999 days", FRIDAY).isEmpty());
    assertDue("2026-05-05", "in 60 days", FRIDAY);
  }

  @Test
  void endOfMonthCoversThirtyOneDayThirtyDayAndFebruaryMonths() {
    assertDue("2026-03-31", "end of month", FRIDAY);
    assertDue("2026-03-31", "end of the month", FRIDAY);
    assertDue("2026-03-31", "EOM", FRIDAY);
    assertDue("2026-04-30", "end of the month", LocalDate.of(2026, 4, 2));
    assertDue("2026-02-28", "end of month", LocalDate.of(2026, 2, 10));
    assertDue("2028-02-29", "end of month", LocalDate.of(2028, 2, 10));
    assertDue("2100-02-28", "end of month", LocalDate.of(2100, 2, 1));
    assertDue("2000-02-29", "end of month", LocalDate.of(2000, 2, 1));
    assertDue("2026-12-31", "end of month", LocalDate.of(2026, 12, 5));
  }

  @Test
  void endOfMonthOnTheLastDayIsThatDay() {
    assertDue("2026-03-31", "end of month", LocalDate.of(2026, 3, 31));
  }

  @Test
  void endOfNextMonthCrossesYearAndLeapDay() {
    assertDue("2027-01-31", "end of next month", LocalDate.of(2026, 12, 15));
    assertDue("2028-02-29", "end of next month", LocalDate.of(2028, 1, 31));
    assertDue("2027-02-28", "end of next month", LocalDate.of(2027, 1, 31));
  }

  @Test
  void isoDatesAreAcceptedOnlyWhenRealAndInRange() {
    assertDue("2026-03-20", "2026-03-20", FRIDAY);
    assertDue("2026-03-06", "2026-03-06", FRIDAY);
    assertDue("2028-02-29", "2028-02-29", FRIDAY);
    assertTrue(on("2026-02-30", FRIDAY).isEmpty());
    assertTrue(on("2027-02-29", FRIDAY).isEmpty());
    assertTrue(on("2026-13-01", FRIDAY).isEmpty());
    assertTrue(on("2026-03-05", FRIDAY).isEmpty(), "before the meeting");
    assertTrue(on("2029-03-06", FRIDAY).isEmpty(), "more than two years ahead");
    assertDue("2028-03-06", "2028-03-06", FRIDAY);
    assertTrue(on("2028-03-07", FRIDAY).isEmpty());
  }

  @Test
  void vagueOrOddPhrasesBecomeQuestions() {
    for (String phrase :
        new String[] {
          "soon",
          "asap",
          "later",
          "next week",
          "tbd",
          "",
          "   ",
          "friday-ish",
          "next quarter",
          "in a while",
          "when ready",
          "before the offsite",
          "end of week",
          "Friday 13th"
        }) {
      assertTrue(on(phrase, FRIDAY).isEmpty(), phrase);
    }
    assertTrue(on(null, FRIDAY).isEmpty());
    assertTrue(on("x".repeat(DueDates.MAX_PHRASE_CHARS + 1), FRIDAY).isEmpty());
  }
}
