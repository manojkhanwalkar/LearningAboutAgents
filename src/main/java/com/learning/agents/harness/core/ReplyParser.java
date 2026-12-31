package com.learning.agents.harness.core;

/**
 * Reads the harness's reply protocol: exactly one line of {@code TOOL: name {json args}} or {@code
 * FINAL: answer} in the whole reply. It fails closed: a reply with no protocol line, with two or
 * more (an empty label counts), or with a {@code TOOL:} and a {@code FINAL:} together is invalid
 * and nothing runs.
 *
 * <p>A protocol line is a line that starts, after leading spaces, punctuation and digits, with
 * {@code TOOL:} or {@code FINAL:} in any case. A line break is {@code \n}, {@code \r}, a vertical
 * tab, a form feed, {@code U+0085}, {@code U+2028} or {@code U+2029}: anything a viewer may show as
 * a new line ends one here too, so no line separator can hide a second label. Decoration is
 * <em>counted</em> (so it cannot hide a second line) but not <em>forgiven</em>: {@code **TOOL: add
 * {}**} is read as a call whose arguments are {@code {}**}, which fails validation. A label in the
 * middle of a line is plain text. A loop reads a reply through {@link #parseWhole}, which refuses
 * one over its size limit without looking for labels: a cut copy could hide a second label.
 *
 * <p>Scanning looks at each character a bounded number of times (no backtracking pattern).
 */
final class ReplyParser {

  private static final String TOOL = "TOOL:";
  private static final String FINAL = "FINAL:";

  private ReplyParser() {}

  /** The result of parsing a reply. */
  sealed interface Parsed {}

  /**
   * A well-formed call line; the arguments are still unvalidated text.
   *
   * @param toolName the name, matching {@code [a-z][a-z0-9_]{0,31}}
   * @param argsText the rest of the line, trimmed
   */
  record Call(String toolName, String argsText) implements Parsed {}

  /**
   * A final answer.
   *
   * @param answer the rest of the line and every later line, trimmed and never empty
   */
  record Final(String answer) implements Parsed {}

  /**
   * An unusable reply.
   *
   * @param reason a fixed message safe to show the model
   */
  record Invalid(String reason) implements Parsed {}

  /**
   * Parses a reply as the model sent it: one longer than {@code maxChars} is invalid, because
   * parsing a cut copy could miss a second label or return half an answer.
   */
  static Parsed parseWhole(String raw, int maxChars) {
    if (raw.length() > maxChars) {
      return new Invalid("the reply is over " + maxChars + " chars; send exactly one short line");
    }
    return parse(raw);
  }

  static Parsed parse(String reply) {
    int toolLines = 0;
    int finalLines = 0;
    int labelEnd = -1;
    int lineEnd = -1;
    boolean firstIsFinal = false;
    int start = 0;
    while (start <= reply.length()) {
      int end = endOfLine(reply, start);
      int i = skipDecoration(reply, start, end);
      boolean isTool = reply.regionMatches(true, i, TOOL, 0, TOOL.length());
      boolean isFinal = !isTool && reply.regionMatches(true, i, FINAL, 0, FINAL.length());
      if (isTool || isFinal) {
        if (toolLines + finalLines == 0) {
          firstIsFinal = isFinal;
          labelEnd = i + (isFinal ? FINAL.length() : TOOL.length());
          lineEnd = end;
        }
        if (isTool) {
          toolLines++;
        } else {
          finalLines++;
        }
      }
      start = end + 1;
    }
    if (toolLines + finalLines == 0) {
      return new Invalid("the reply has no TOOL: or FINAL: line");
    }
    if (toolLines + finalLines > 1) {
      return new Invalid("the reply has more than one TOOL: or FINAL: line; send exactly one");
    }
    if (firstIsFinal) {
      String answer = reply.substring(labelEnd).strip();
      return answer.isEmpty() ? new Invalid("the FINAL: line is empty") : new Final(answer);
    }
    return call(reply.substring(labelEnd, lineEnd).strip());
  }

  private static Parsed call(String rest) {
    int n = 0;
    while (n < rest.length() && !Character.isWhitespace(rest.charAt(n)) && rest.charAt(n) != '{') {
      n++;
    }
    String name = rest.substring(0, n);
    if (!Tool.NAME.matcher(name).matches()) {
      return new Invalid("the TOOL: line needs a tool name of lower-case letters, digits and _");
    }
    return new Call(name, rest.substring(n).strip());
  }

  /** The index of the next line break at or after {@code from}, or the length. */
  private static int endOfLine(String s, int from) {
    int i = from;
    while (i < s.length() && !isLineBreak(s.charAt(i))) {
      i++;
    }
    return i;
  }

  /** Whether {@code c} ends a line: the ASCII breaks and Unicode's line separators. */
  static boolean isLineBreak(char c) {
    return switch (c) {
      case '\n', '\r', '\u000B', '\f', '\u0085', '\u2028', '\u2029' -> true;
      default -> false;
    };
  }

  /**
   * Skips anything but a letter within one line, so list numbering ({@code 2. TOOL: ...}) cannot
   * hide a label.
   */
  private static int skipDecoration(String s, int from, int lineEnd) {
    int i = from;
    while (i < lineEnd && !Character.isLetter(s.charAt(i))) {
      i++;
    }
    return i;
  }
}
