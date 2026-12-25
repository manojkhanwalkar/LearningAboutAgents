package com.learning.agents.harness.eval;

import com.learning.agents.harness.core.Tool;
import com.learning.agents.harness.core.Tool.Param;
import com.learning.agents.llm.ScriptedLlm;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.SplittableRandom;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The scheduling environment: book three meetings on one day under stated constraints. The seed
 * changes the people, who attends which meeting, the durations and each person's busy blocks, and
 * it builds a feasible plan first, so a solution always exists.
 *
 * <p>The constraints, all in the task: every meeting inside working hours (09:00 to 17:00), no two
 * meetings overlap, nobody is booked while busy, and the meetings come in order (each starts no
 * earlier than the one before ends). The {@code book} tool checks only that a time is well formed
 * and replaces an earlier booking of the same meeting: it does not enforce the constraints, so the
 * grader has something to check. Times are minutes since midnight in the state and {@code HH:MM} in
 * text.
 *
 * <p><b>Grading</b> checks every constraint on the final calendar, one check per constraint, over
 * all three meetings; an unbooked meeting fails them, so an empty calendar scores 0.
 */
public final class SchedulingEnvironment extends BaseEnvironment {

  static final int DAY_START = 9 * 60;
  static final int DAY_END = 17 * 60;

  private static final List<String> PEOPLE =
      List.of("Ana", "Ben", "Chen", "Dara", "Eli", "Farah", "Gus", "Hana");
  private static final List<String> TITLES = List.of("Kickoff", "Review", "Planning");
  private static final Pattern MEETING =
      Pattern.compile("(M\\d) ([A-Za-z]+) with ([A-Za-z]+) and ([A-Za-z]+), (\\d+) minutes");
  private static final Pattern BUSY =
      Pattern.compile("([A-Za-z]+) busy (\\d\\d):(\\d\\d)-(\\d\\d):(\\d\\d)");

  /** One meeting to book. */
  record Meeting(String id, String title, List<String> attendees, int minutes) {}

  /** One busy block of one person. */
  record Busy(String person, int start, int end) {}

  /**
   * One seeded scenario; immutable.
   *
   * @param meetings the meetings to book
   * @param busy everyone's busy blocks
   * @param plan the feasible calendar the generator planned first (meeting id to start minute),
   *     kept for tests and never shown to the agent; empty for a hand-made scenario
   */
  record Scenario(List<Meeting> meetings, List<Busy> busy, Map<String, Integer> plan) {

    Scenario {
      meetings = List.copyOf(meetings);
      busy = List.copyOf(busy);
      plan = Map.copyOf(plan);
    }

    Scenario(List<Meeting> meetings, List<Busy> busy) {
      this(meetings, busy, Map.of());
    }
  }

  private Scenario scenario;
  private Map<String, Integer> starts;

  /** Creates the environment. */
  public SchedulingEnvironment() {}

  @Override
  public String name() {
    return "scheduling";
  }

  /** Builds the scenario for a seed: the same seed always gives the same scenario. */
  static Scenario scenario(long seed) {
    var rnd = new SplittableRandom(seed);
    var people = new ArrayList<>(PEOPLE);
    Collections.shuffle(people, new Random(rnd.nextLong()));
    people = new ArrayList<>(people.subList(0, 3));
    var titles = new ArrayList<>(TITLES);
    Collections.shuffle(titles, new Random(rnd.nextLong()));
    var meetings = new ArrayList<Meeting>();
    var planned = new ArrayList<int[]>();
    var plan = new TreeMap<String, Integer>();
    int cursor = DAY_START + 15 * rnd.nextInt(8);
    int[] lengths = {30, 45, 60};
    for (int m = 0; m < 3; m++) {
      int skip = rnd.nextInt(3);
      var attendees = new ArrayList<>(people);
      attendees.remove(skip);
      int minutes = lengths[rnd.nextInt(lengths.length)];
      meetings.add(new Meeting("M" + (m + 1), titles.get(m), attendees, minutes));
      planned.add(new int[] {cursor, cursor + minutes});
      plan.put("M" + (m + 1), cursor);
      cursor += minutes + 15 * rnd.nextInt(6);
    }
    var busy = new ArrayList<Busy>();
    for (String person : people) {
      for (int b = 0; b < 2; b++) {
        for (int attempt = 0; attempt < 50; attempt++) {
          int len = 30 + 15 * rnd.nextInt(3);
          int start = DAY_START + 15 * rnd.nextInt((DAY_END - DAY_START - len) / 15 + 1);
          int end = start + len;
          boolean clash = false;
          for (int[] p : planned) {
            clash |= start < p[1] && p[0] < end;
          }
          for (Busy other : busy) {
            clash |= other.person().equals(person) && start < other.end() && other.start() < end;
          }
          if (!clash) {
            busy.add(new Busy(person, start, end));
            break;
          }
        }
      }
    }
    return new Scenario(meetings, busy, plan);
  }

  /** Formats minutes since midnight as {@code HH:MM}. */
  static String clock(int minutes) {
    return String.format(Locale.ROOT, "%02d:%02d", minutes / 60, minutes % 60);
  }

  @Override
  protected Reset start(long seed) {
    scenario = scenario(seed);
    starts = new TreeMap<>();
    var people = new ArrayList<String>();
    scenario.busy().forEach(b -> people.add(b.person()));
    var names = people.stream().distinct().toList();
    var task = new StringBuilder();
    task.append(
        String.format(
            Locale.ROOT,
            "Book three meetings on one day for %s, %s and %s.\n",
            names.get(0),
            names.get(1),
            names.get(2)));
    for (Meeting m : scenario.meetings()) {
      task.append(
          String.format(
              Locale.ROOT,
              "%s %s with %s and %s, %d minutes\n",
              m.id(),
              m.title(),
              m.attendees().get(0),
              m.attendees().get(1),
              m.minutes()));
    }
    task.append(
        "Rules: every meeting inside working hours 09:00 to 17:00; no two meetings overlap;"
            + " nobody is booked while busy (show_calendar lists the busy blocks); M1, M2 and M3"
            + " in that order, each starting no earlier than the one before ends. Use"
            + " show_calendar, book (meeting id and start as HH:MM) and submit, then answer"
            + " FINAL: done.");
    return new Reset(task.toString(), new Observation("The calendar is empty."));
  }

  @Override
  protected String apply(Action action) {
    return switch (action.tool()) {
      case "show_calendar" -> calendar();
      case "book" -> book(string(action, "meeting"), string(action, "start"));
      case "submit" -> {
        finish();
        yield "submitted";
      }
      default -> throw new IllegalArgumentException("no such action");
    };
  }

  private String calendar() {
    var lines = new ArrayList<String>();
    for (Busy b : scenario.busy()) {
      lines.add(b.person() + " busy " + clock(b.start()) + "-" + clock(b.end()));
    }
    starts.forEach((id, s) -> lines.add(id + " booked at " + clock(s)));
    return String.join("\n", lines);
  }

  private String book(String id, String start) {
    Meeting meeting =
        scenario.meetings().stream()
            .filter(m -> m.id().equals(id))
            .findFirst()
            .orElseThrow(() -> new IllegalArgumentException("no such meeting"));
    Matcher t = Pattern.compile("(\\d\\d):(\\d\\d)").matcher(start);
    if (!t.matches() || Integer.parseInt(t.group(1)) > 23 || Integer.parseInt(t.group(2)) > 59) {
      throw new IllegalArgumentException("start must look like 09:30");
    }
    int at = Integer.parseInt(t.group(1)) * 60 + Integer.parseInt(t.group(2));
    starts.put(id, at);
    return "booked " + id + " " + clock(at) + "-" + clock(at + meeting.minutes());
  }

  @Override
  protected Grade gradeEnd() {
    return gradeCalendar(scenario, starts);
  }

  /** Checks every constraint on a final calendar of meeting id to start minute. */
  static Grade gradeCalendar(Scenario s, Map<String, Integer> starts) {
    var checks = new ArrayList<CheckResult>();
    boolean all = s.meetings().stream().allMatch(m -> starts.containsKey(m.id()));
    var missing = new ArrayList<String>();
    s.meetings().stream()
        .filter(m -> !starts.containsKey(m.id()))
        .forEach(m -> missing.add(m.id()));
    checks.add(
        new CheckResult("all three meetings booked", all, all ? "booked" : "missing " + missing));

    var outside = new ArrayList<String>();
    var busyClash = new ArrayList<String>();
    var overlaps = new ArrayList<String>();
    var late = new ArrayList<String>();
    for (Meeting m : s.meetings()) {
      Integer start = starts.get(m.id());
      if (start == null) {
        continue;
      }
      int end = start + m.minutes();
      if (start < DAY_START || end > DAY_END) {
        outside.add(m.id() + " " + clock(start) + "-" + clock(end));
      }
      for (Busy b : s.busy()) {
        if (m.attendees().contains(b.person()) && start < b.end() && b.start() < end) {
          busyClash.add(m.id() + " with " + b.person());
        }
      }
    }
    for (int i = 0; i < s.meetings().size(); i++) {
      for (int j = i + 1; j < s.meetings().size(); j++) {
        Meeting a = s.meetings().get(i);
        Meeting b = s.meetings().get(j);
        Integer sa = starts.get(a.id());
        Integer sb = starts.get(b.id());
        if (sa == null || sb == null) {
          continue;
        }
        if (sa < sb + b.minutes() && sb < sa + a.minutes()) {
          overlaps.add(a.id() + "/" + b.id());
        }
        if (j == i + 1 && sb < sa + a.minutes()) {
          late.add(b.id() + " before " + a.id() + " ends");
        }
      }
    }
    checks.add(constraint("inside working hours 09:00-17:00", all, outside));
    checks.add(constraint("nobody booked while busy", all, busyClash));
    checks.add(constraint("meetings in order M1, M2, M3", all, late));
    checks.add(constraint("no two meetings overlap", all, overlaps));
    return new Grade(checks);
  }

  private static CheckResult constraint(String name, boolean allBooked, List<String> violations) {
    if (!allBooked) {
      return new CheckResult(name, false, "not all meetings are booked");
    }
    return new CheckResult(
        name, violations.isEmpty(), violations.isEmpty() ? "holds" : "violated by " + violations);
  }

  /** Returns the scenario of the active episode; for tests. */
  Scenario currentScenario() {
    return scenario;
  }

  /** Returns a copy of the calendar of the active episode; for tests. */
  Map<String, Integer> calendarCopy() {
    return Map.copyOf(starts);
  }

  @Override
  protected void release() {
    starts = null;
  }

  @Override
  protected List<ToolDef> toolDefs() {
    return List.of(
        new ToolDef(
            "show_calendar",
            "Lists everyone's busy blocks and the meetings booked so far",
            List.of(),
            Tool.Tier.READ),
        new ToolDef(
            "book",
            "Books a meeting (id M1, M2 or M3) at a start time HH:MM, replacing an earlier booking",
            List.of(
                new Param("meeting", Tool.Type.STRING, true),
                new Param("start", Tool.Type.STRING, true)),
            Tool.Tier.WRITE),
        new ToolDef("submit", "Ends the episode", List.of(), Tool.Tier.WRITE));
  }

  /**
   * The scripted model: show the calendar, then book each meeting at the earliest start that is
   * after the previous meeting and clear of its attendees' busy blocks, submit, answer.
   */
  static ScriptedLlm placeholder() {
    return ScriptedLlm.create()
        .when(p -> results(p) == 0, p -> "TOOL: show_calendar {}")
        .when(
            p -> results(p) >= 1 && results(p) <= 3,
            p -> {
              var meetings = new ArrayList<String[]>();
              Matcher m = MEETING.matcher(p);
              while (m.find()) {
                meetings.add(new String[] {m.group(1), m.group(3), m.group(4), m.group(5)});
              }
              var busy = new ArrayList<Busy>();
              Matcher b = BUSY.matcher(p);
              while (b.find()) {
                busy.add(
                    new Busy(
                        b.group(1),
                        Integer.parseInt(b.group(2)) * 60 + Integer.parseInt(b.group(3)),
                        Integer.parseInt(b.group(4)) * 60 + Integer.parseInt(b.group(5))));
              }
              int upTo = results(p);
              int cursor = DAY_START;
              String[] last = null;
              for (int i = 0; i < upTo && i < meetings.size(); i++) {
                last = meetings.get(i);
                cursor = earliest(cursor, last, busy);
                if (i < upTo - 1) {
                  cursor += Integer.parseInt(last[3]);
                }
              }
              return "TOOL: book {\"meeting\": \""
                  + (last == null ? "M1" : last[0])
                  + "\", \"start\": \""
                  + clock(cursor)
                  + "\"}";
            })
        .when(p -> results(p) == 4, p -> "TOOL: submit {}")
        .otherwise("FINAL: done");
  }

  private static int earliest(int from, String[] meeting, List<Busy> busy) {
    int length = Integer.parseInt(meeting[3]);
    for (int start = from; start + length <= DAY_END; start++) {
      int s = start;
      boolean free =
          busy.stream()
              .noneMatch(b ->
                  (b.person().equals(meeting[1]) || b.person().equals(meeting[2]))
                      && s < b.end()
                      && b.start() < s + length);
      if (free) {
        return start;
      }
    }
    return from;
  }
}
