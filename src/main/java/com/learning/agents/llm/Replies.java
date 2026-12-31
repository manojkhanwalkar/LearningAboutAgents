package com.learning.agents.llm;

import java.util.Optional;

/**
 * Reads labelled lines such as {@code ANSWER: ...} or {@code HANDOFF: billing} out of model
 * replies. Models decorate these lines ({@code **ANSWER:**}, {@code > FINAL:}) and often write a
 * sentence first, so the label may be on any line and may follow Markdown or punctuation.
 *
 * <p>This scans line by line instead of using a multi-line regex like {@code (?m)^\W*ANSWER:}: such
 * a pattern can cross newlines and retries from every line start, which takes quadratic time on a
 * long, mostly blank reply (a model stuck printing newlines). Here every character is looked at a
 * bounded number of times.
 */
public final class Replies {

  private Replies() {}

  /**
   * Finds the first line that starts with {@code label} (case-insensitive, after leading
   * decoration) and returns the rest of that line plus every following line, stripped of decoration
   * and whitespace. Bold opened around the label and closed at the end of that line ({@code
   * **ANSWER: x**}, {@code ANSWER: **x**}) is removed from both ends.
   */
  public static Optional<String> after(String reply, String label) {
    return find(reply, label, true);
  }

  /** Like {@link #after}, but returns only the rest of the matching line. */
  public static Optional<String> lineAfter(String reply, String label) {
    return find(reply, label, false);
  }

  /**
   * Returns {@code reply} from its first line that starts with one of {@code labels} (matched as
   * {@link #after} does: any case, after decoration), or an empty string when no line does.
   *
   * <p>Use it when a reply may hold an action or a final answer. The label that comes first decides
   * the step: a model often writes the action, invents its result and then "finishes" in the same
   * reply, and looking for the final label anywhere would drop the action and return the invented
   * answer. Test the text returned with {@link #startsWith}.
   */
  public static String fromFirstLabel(String reply, String... labels) {
    int start = 0;
    while (start < reply.length()) {
      for (String label : labels) {
        if (labelAt(reply, start, label)) {
          return reply.substring(start);
        }
      }
      int end = reply.indexOf('\n', start);
      start = end < 0 ? reply.length() : end + 1;
    }
    return "";
  }

  /**
   * Returns {@code block} up to its first line that starts with one of {@code labels} (matched as
   * {@link #after} does) and is outside a Markdown code fence, stripped. Use it on a multi-line
   * {@code SQL:} or {@code CODE:} block, so an invented result and answer written after it do not
   * become part of the query or program. A line that opens a {@code //} or {@code --} comment is
   * not a label.
   */
  public static String upToLabel(String block, String... labels) {
    boolean fenced = false;
    int start = 0;
    while (start < block.length()) {
      int end = block.indexOf('\n', start);
      int next = end < 0 ? block.length() : end + 1;
      String line = block.substring(start, next).strip();
      if (line.startsWith("```")) {
        fenced = !fenced;
      } else if (!fenced && !line.startsWith("//") && !line.startsWith("--")) {
        for (String label : labels) {
          if (labelAt(block, start, label)) {
            return block.substring(0, start).strip();
          }
        }
      }
      start = next;
    }
    return block.strip();
  }

  /**
   * Returns at most {@code cap} chars of {@code reply}, ending at a line end: a line the cap cuts is
   * dropped, so a cut {@code SCORE: 12} never reads as {@code SCORE: 1}.
   */
  public static String wholeLines(String reply, int cap) {
    String capped = PromptText.truncate(reply, cap);
    if (capped.length() == reply.length() || reply.charAt(capped.length()) == '\n') {
      return capped;
    }
    return capped.substring(0, Math.max(0, capped.lastIndexOf('\n')));
  }

  /** Whether the first line of {@code text} starts with {@code label}, after decoration. */
  public static boolean startsWith(String text, String label) {
    return labelAt(text, 0, label);
  }

  private static boolean labelAt(String s, int lineStart, String label) {
    int end = s.indexOf('\n', lineStart);
    int i = skipDecoration(s, lineStart, end < 0 ? s.length() : end);
    return s.regionMatches(true, i, label, 0, label.length());
  }

  /**
   * Shared scan for {@link #after} and {@link #lineAfter}: the text after the first line starting
   * with {@code label}, to the end of the reply or of that line, or empty when there is no such
   * line or nothing follows the label.
   */
  private static Optional<String> find(String reply, String label, boolean toEnd) {
    int start = 0;
    while (start <= reply.length()) {
      int end = reply.indexOf('\n', start);
      if (end < 0) {
        end = reply.length();
      }
      int i = skipDecoration(reply, start, end);
      if (reply.regionMatches(true, i, label, 0, label.length())) {
        int restStart = skipEmphasis(reply, i + label.length(), end);
        // **LABEL: x** or LABEL: **x** opens bold that the line closes; drop that closing run.
        // Only the stars touching the label open bold: a "* " list bullet opens nothing.
        int open =
            Math.abs(starsBefore(reply, start, i) - stars(reply, i + label.length(), restStart));
        String line = stripClosingStars(reply.substring(restStart, end).stripTrailing(), open);
        String rest = (toEnd ? line + reply.substring(end) : line).strip();
        return rest.isEmpty() ? Optional.empty() : Optional.of(rest);
      }
      start = end + 1;
    }
    return Optional.empty();
  }

  /** Counts the {@code *} characters in {@code s} from {@code from} up to {@code to}. */
  private static int stars(String s, int from, int to) {
    int n = 0;
    for (int i = from; i < to; i++) {
      if (s.charAt(i) == '*') {
        n++;
      }
    }
    return n;
  }

  /**
   * Counts the run of {@code *} characters that ends at {@code to}, not looking before {@code
   * from}.
   */
  private static int starsBefore(String s, int from, int to) {
    int i = to;
    while (i > from && s.charAt(i - 1) == '*') {
      i--;
    }
    return to - i;
  }

  /**
   * Removes up to {@code max} trailing {@code *} characters, the ones that close emphasis opened
   * before the content, then trailing whitespace. A {@code *} the content itself ends with stays
   * when nothing was left open.
   */
  private static String stripClosingStars(String line, int max) {
    int end = line.length();
    while (end > 0 && line.length() - end < max && line.charAt(end - 1) == '*') {
      end--;
    }
    return line.substring(0, end).stripTrailing();
  }

  /**
   * Skips leading spaces, Markdown and punctuation (anything but a letter or digit) within one
   * line.
   */
  private static int skipDecoration(String s, int from, int lineEnd) {
    int i = from;
    while (i < lineEnd && !Character.isLetterOrDigit(s.charAt(i))) {
      i++;
    }
    return i;
  }

  /**
   * After the label, skips only spaces and Markdown emphasis, so an answer like "-5" or "(a)" keeps
   * its first char.
   */
  private static int skipEmphasis(String s, int from, int lineEnd) {
    int i = from;
    while (i < lineEnd
        && (Character.isWhitespace(s.charAt(i)) || s.charAt(i) == '*' || s.charAt(i) == '_')) {
      i++;
    }
    return i;
  }
}
