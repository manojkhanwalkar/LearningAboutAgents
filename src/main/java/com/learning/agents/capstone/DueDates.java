package com.learning.agents.capstone;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns a spoken due phrase into a date, in code, relative to the meeting date that is passed in
 * (never the system clock). A phrase this class does not know yields {@link Optional#empty()}: the
 * caller then asks a person, it never guesses.
 *
 * <p>The rules, all counted from the meeting date {@code m}:
 *
 * <ul>
 *   <li>{@code today} is {@code m}; {@code tomorrow} is {@code m + 1}.
 *   <li>{@code in N days} and {@code in N weeks} (N is a number or a word from one to twelve;
 *       {@code a} and {@code an} mean one) add that many days; N is at most {@value #MAX_COUNT}.
 *   <li>A bare weekday ({@code friday}, {@code on friday}) is the first such day strictly after
 *       {@code m}: on a Friday, "Friday" means the Friday a week later.
 *   <li>{@code next <weekday>} is that weekday in the calendar week (Monday to Sunday) after the
 *       week of {@code m}. On a Friday, "next Friday" is {@code m + 7}; on a Monday it is {@code m
 *       + 11}. People mean different things by "next Friday"; this is the one rule, documented.
 *   <li>{@code end of month} (also {@code end of the month}, {@code eom}) is the last day of {@code
 *       m}'s month, which is {@code m} itself on that day; {@code end of next month} is the last
 *       day of the following month. Leap years come from {@link YearMonth}.
 *   <li>An ISO date {@code yyyy-MM-dd} is itself, if it is a real date, not before {@code m} and at
 *       most {@value #MAX_YEARS_AHEAD} years after it.
 * </ul>
 *
 * <p>"next week", "soon", "asap", "later" and the like are not resolved.
 */
public final class DueDates {

  /** The largest N accepted in "in N days" and "in N weeks". */
  public static final int MAX_COUNT = 60;

  /** How many years after the meeting an explicit date may be. */
  public static final int MAX_YEARS_AHEAD = 2;

  /** The longest phrase looked at; a longer one is not a due date. */
  public static final int MAX_PHRASE_CHARS = 60;

  private static final DateTimeFormatter ISO =
      DateTimeFormatter.ofPattern("uuuu-MM-dd", Locale.ROOT)
          .withResolverStyle(ResolverStyle.STRICT);

  private static final Pattern ISO_SHAPE = Pattern.compile("\\d{4}-\\d{2}-\\d{2}");
  private static final String DAYS = "(monday|tuesday|wednesday|thursday|friday|saturday|sunday)";
  private static final Pattern BARE = Pattern.compile("(?:on )?" + DAYS);
  private static final Pattern NEXT = Pattern.compile("(?:on )?next " + DAYS);
  private static final Pattern IN_N = Pattern.compile("in (\\w{1,10}) (day|days|week|weeks)");
  private static final Pattern END_OF_MONTH =
      Pattern.compile("(?:end of (?:the )?month|eom|end of this month)");
  private static final Pattern END_OF_NEXT_MONTH = Pattern.compile("end of next month");

  private static final Map<String, Integer> WORDS =
      Map.ofEntries(
          Map.entry("a", 1),
          Map.entry("an", 1),
          Map.entry("one", 1),
          Map.entry("two", 2),
          Map.entry("three", 3),
          Map.entry("four", 4),
          Map.entry("five", 5),
          Map.entry("six", 6),
          Map.entry("seven", 7),
          Map.entry("eight", 8),
          Map.entry("nine", 9),
          Map.entry("ten", 10),
          Map.entry("eleven", 11),
          Map.entry("twelve", 12));

  private DueDates() {}

  /**
   * Resolves {@code phrase} against {@code meeting}.
   *
   * @return the date, or empty when the phrase is blank, too long, unknown or an impossible date
   */
  public static Optional<LocalDate> resolve(String phrase, LocalDate meeting) {
    if (phrase == null || phrase.length() > MAX_PHRASE_CHARS) {
      return Optional.empty();
    }
    String p =
        phrase.strip().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ").replaceAll("[.,;!]+$", "");
    if (p.isEmpty()) {
      return Optional.empty();
    }
    if (ISO_SHAPE.matcher(p).matches()) {
      return iso(p, meeting);
    }
    if (p.equals("today")) {
      return Optional.of(meeting);
    }
    if (p.equals("tomorrow")) {
      return Optional.of(meeting.plusDays(1));
    }
    if (END_OF_MONTH.matcher(p).matches()) {
      return Optional.of(YearMonth.from(meeting).atEndOfMonth());
    }
    if (END_OF_NEXT_MONTH.matcher(p).matches()) {
      return Optional.of(YearMonth.from(meeting).plusMonths(1).atEndOfMonth());
    }
    Matcher in = IN_N.matcher(p);
    if (in.matches()) {
      return inCount(in.group(1), in.group(2).startsWith("week") ? 7 : 1, meeting);
    }
    Matcher next = NEXT.matcher(p);
    if (next.matches()) {
      DayOfWeek target = day(next.group(1));
      int toNextMonday = 8 - meeting.getDayOfWeek().getValue();
      return Optional.of(meeting.plusDays(toNextMonday + target.getValue() - 1L));
    }
    Matcher bare = BARE.matcher(p);
    if (bare.matches()) {
      DayOfWeek target = day(bare.group(1));
      int ahead = Math.floorMod(target.getValue() - meeting.getDayOfWeek().getValue(), 7);
      return Optional.of(meeting.plusDays(ahead == 0 ? 7 : ahead));
    }
    return Optional.empty();
  }

  private static DayOfWeek day(String name) {
    return DayOfWeek.valueOf(name.toUpperCase(Locale.ROOT));
  }

  private static Optional<LocalDate> iso(String text, LocalDate meeting) {
    try {
      LocalDate date = LocalDate.parse(text, ISO);
      boolean inRange =
          !date.isBefore(meeting) && !date.isAfter(meeting.plusYears(MAX_YEARS_AHEAD));
      return inRange ? Optional.of(date) : Optional.empty();
    } catch (DateTimeParseException e) {
      return Optional.empty();
    }
  }

  private static Optional<LocalDate> inCount(String count, int unitDays, LocalDate meeting) {
    Integer n = WORDS.get(count);
    if (n == null && count.matches("\\d{1,3}")) {
      n = Integer.parseInt(count);
    }
    if (n == null || n < 1 || n > MAX_COUNT) {
      return Optional.empty();
    }
    return Optional.of(meeting.plusDays((long) n * unitDays));
  }
}
