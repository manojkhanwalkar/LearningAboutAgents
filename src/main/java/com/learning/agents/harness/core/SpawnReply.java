package com.learning.agents.harness.core;

import java.util.ArrayList;
import java.util.List;

/**
 * Reads the lead agent's reply in the subagent protocol (chapter 85): exactly one of
 *
 * <ul>
 *   <li>{@code SPAWN: agent | task}, one line;
 *   <li>{@code SPAWN_ALL:} alone on its line, then one {@code agent | task} line per subagent (one
 *       to {@value #MAX_ITEMS}), which run in parallel;
 *   <li>{@code FINAL: answer}.
 * </ul>
 *
 * <p>It is strict and fails closed in the way {@link ReplyParser} and {@link ReviewReply} do: a
 * reply with no label, two labels, a lower-case or decorated label, an empty part or a reply over
 * {@value #MAX_REPLY_CHARS} chars is {@link Invalid} and nothing runs. A label line is a line whose
 * first letter starts a label in any case, so decoration and case cannot hide a second label; only
 * an upper-case label at the start of its line (after white space) is accepted. Lines end at every
 * break {@link ReplyParser#isLineBreak} knows, including {@code U+0085}, {@code U+2028} and {@code
 * U+2029}. A label in the <em>middle</em> of a line, such as {@code SPAWN:} inside a task, is data.
 *
 * <p>The parser reads only the lead agent's reply. A subagent's summary is never parsed here, so a
 * {@code SPAWN:} line in it cannot start anything.
 */
public final class SpawnReply {

  /** A reply over this many chars is invalid (a cut reply could hide a label). */
  public static final int MAX_REPLY_CHARS = 4_000;

  /** The most subagents one {@code SPAWN_ALL:} may start. */
  public static final int MAX_ITEMS = 3;

  /** The longest agent name in a request. */
  public static final int MAX_NAME_CHARS = 64;

  private static final String SPAWN_ALL = "SPAWN_ALL:";
  private static final String SPAWN = "SPAWN:";
  private static final String FINAL = "FINAL:";

  private SpawnReply() {}

  /** What a reply asked for. */
  public sealed interface Parsed permits Spawn, SpawnAll, Final, Invalid {}

  /**
   * One subagent to start.
   *
   * @param agent the name as written (the caller folds and looks it up)
   * @param task the task text, non-empty, on one line
   */
  public record Request(String agent, String task) {}

  /**
   * One subagent.
   *
   * @param request what to start
   */
  public record Spawn(Request request) implements Parsed {}

  /**
   * Several subagents, in the order of the request.
   *
   * @param requests one to {@value #MAX_ITEMS} requests
   */
  public record SpawnAll(List<Request> requests) implements Parsed {}

  /**
   * The lead agent's answer.
   *
   * @param answer the rest of the reply, trimmed and never empty
   */
  public record Final(String answer) implements Parsed {}

  /**
   * An unusable reply.
   *
   * @param reason a fixed message safe to show the model
   */
  public record Invalid(String reason) implements Parsed {}

  /** Parses {@code reply}; a {@code null} reply is invalid. */
  public static Parsed parse(String reply) {
    if (reply == null || reply.length() > MAX_REPLY_CHARS) {
      return new Invalid("the reply is missing or too long");
    }
    var lines = lines(reply);
    int labels = 0;
    int labelLine = -1;
    String label = "";
    int labelEnd = 0;
    boolean exact = false;
    for (int i = 0; i < lines.size(); i++) {
      int start = lines.get(i)[0];
      int end = lines.get(i)[1];
      int first = start;
      while (first < end && !Character.isLetter(reply.charAt(first))) {
        first++;
      }
      String found = labelAt(reply, first);
      if (found == null) {
        continue;
      }
      labels++;
      if (labels == 1) {
        labelLine = i;
        label = found;
        labelEnd = first + found.length();
        exact = blank(reply, start, first) && reply.startsWith(found, first);
      }
    }
    if (labels == 0) {
      return new Invalid("the reply has no SPAWN:, SPAWN_ALL: or FINAL: line");
    }
    if (labels > 1) {
      return new Invalid("the reply has more than one SPAWN:, SPAWN_ALL: or FINAL: line");
    }
    if (!exact) {
      return new Invalid("the label must be upper case at the start of its line");
    }
    return switch (label) {
      case FINAL -> {
        String answer = reply.substring(labelEnd).strip();
        yield answer.isEmpty() ? new Invalid("the FINAL: line is empty") : new Final(answer);
      }
      case SPAWN -> single(reply.substring(labelEnd, lines.get(labelLine)[1]));
      default -> all(reply, lines, labelLine, labelEnd);
    };
  }

  private static Parsed single(String rest) {
    Request request = request(rest);
    return request == null
        ? new Invalid("SPAWN: needs 'agent | task' on one line")
        : new Spawn(request);
  }

  private static Parsed all(String reply, List<int[]> lines, int labelLine, int labelEnd) {
    if (!reply.substring(labelEnd, lines.get(labelLine)[1]).isBlank()) {
      return new Invalid("SPAWN_ALL: stands alone; put one 'agent | task' per following line");
    }
    var requests = new ArrayList<Request>();
    for (int i = labelLine + 1; i < lines.size(); i++) {
      String text = reply.substring(lines.get(i)[0], lines.get(i)[1]);
      if (text.isBlank()) {
        continue;
      }
      Request request = request(text);
      if (request == null) {
        return new Invalid("every SPAWN_ALL: line needs 'agent | task'");
      }
      requests.add(request);
    }
    if (requests.isEmpty() || requests.size() > MAX_ITEMS) {
      return new Invalid("SPAWN_ALL: takes one to " + MAX_ITEMS + " lines");
    }
    return new SpawnAll(List.copyOf(requests));
  }

  private static Request request(String text) {
    int bar = text.indexOf('|');
    if (bar < 0) {
      return null;
    }
    String agent = text.substring(0, bar).strip();
    String task = text.substring(bar + 1).strip();
    if (agent.isEmpty() || agent.length() > MAX_NAME_CHARS || task.isEmpty()) {
      return null;
    }
    return new Request(agent, task);
  }

  /** The label that starts at {@code at} in any case, longest first, or {@code null}. */
  private static String labelAt(String reply, int at) {
    for (String label : List.of(SPAWN_ALL, SPAWN, FINAL)) {
      if (reply.regionMatches(true, at, label, 0, label.length())) {
        return label;
      }
    }
    return null;
  }

  private static boolean blank(String s, int from, int to) {
    for (int i = from; i < to; i++) {
      if (!Character.isWhitespace(s.charAt(i))) {
        return false;
      }
    }
    return true;
  }

  /** The start and end of each line, ends being line-break characters or the end of the text. */
  private static List<int[]> lines(String s) {
    var out = new ArrayList<int[]>();
    int start = 0;
    while (start <= s.length()) {
      int end = start;
      while (end < s.length() && !ReplyParser.isLineBreak(s.charAt(end))) {
        end++;
      }
      out.add(new int[] {start, end});
      start = end + 1;
    }
    return out;
  }
}
