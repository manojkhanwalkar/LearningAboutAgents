package com.learning.agents.harness.core;

/**
 * Reads a reviewer's reply: exactly one label line, {@code APPROVE: reason} or {@code CHANGES:
 * reason} (chapter 83). It is strict and fails closed, in the same way as {@link ReplyParser}: the
 * only thing that can approve is one well-formed {@code APPROVE:} line; everything else, a missing
 * label, two labels, an empty reason, a lower-case label, a decorated label, a reply over the size
 * limit, is {@link Kind#INVALID}, and a caller treats {@code INVALID} like {@code CHANGES}.
 *
 * <p>A <em>label line</em> is a line whose first letter starts {@code APPROVE:} or {@code CHANGES:}
 * in any case, whatever punctuation or digits come before it. Lines end at {@code \n}, {@code \r},
 * a vertical tab, a form feed, {@code U+0085}, {@code U+2028} or {@code U+2029} (see {@link
 * ReplyParser#isLineBreak}), so no separator hides a second label. Counting is lenient and
 * accepting is strict: a lower-case or decorated label line is counted (so it cannot hide behind
 * the real one) but is never accepted. The reason is the rest of the label line, cleaned like any
 * hook text: secrets replaced, line breaks and control characters turned to spaces, cut to {@value
 * #MAX_REASON_CHARS} chars. Other lines of the reply are ignored.
 *
 * <p>It parses the reviewer's <em>reply</em> only. The diff the reviewer read is data in the
 * prompt, and nothing in it is ever parsed as a label.
 */
public final class ReviewReply {

  /** A reply over this many chars is invalid (a cut reply could hide a label). */
  public static final int MAX_REPLY_CHARS = 4_000;

  /** The reason is cut to this many chars. */
  public static final int MAX_REASON_CHARS = 200;

  private static final String APPROVE = "APPROVE:";
  private static final String CHANGES = "CHANGES:";

  private ReviewReply() {}

  /** What the reply decided. */
  public enum Kind {
    /** One well-formed {@code APPROVE:} line. */
    APPROVE,
    /** One well-formed {@code CHANGES:} line. */
    CHANGES,
    /** Anything else; it must be treated as a refusal. */
    INVALID
  }

  /**
   * A parsed reply.
   *
   * @param kind the decision
   * @param reason one cleaned line; for {@link Kind#INVALID} a fixed message saying why
   */
  public record Parsed(Kind kind, String reason) {}

  /** Parses {@code reply}; a {@code null} reply is invalid. */
  public static Parsed parse(String reply) {
    if (reply == null || reply.length() > MAX_REPLY_CHARS) {
      return invalid("the reply is missing or too long");
    }
    int labels = 0;
    Kind kind = Kind.INVALID;
    String rest = "";
    boolean exact = false;
    int start = 0;
    while (start <= reply.length()) {
      int end = start;
      while (end < reply.length() && !ReplyParser.isLineBreak(reply.charAt(end))) {
        end++;
      }
      int first = start;
      while (first < end && !Character.isLetter(reply.charAt(first))) {
        first++;
      }
      boolean approve = reply.regionMatches(true, first, APPROVE, 0, APPROVE.length());
      boolean changes = !approve && reply.regionMatches(true, first, CHANGES, 0, CHANGES.length());
      if (approve || changes) {
        labels++;
        int lead = start;
        while (lead < end && Character.isWhitespace(reply.charAt(lead))) {
          lead++;
        }
        exact = lead == first && reply.startsWith(approve ? APPROVE : CHANGES, first);
        kind = approve ? Kind.APPROVE : Kind.CHANGES;
        rest = reply.substring(first + APPROVE.length(), end);
      }
      start = end + 1;
    }
    if (labels == 0) {
      return invalid("the reply has no APPROVE: or CHANGES: line");
    }
    if (labels > 1) {
      return invalid("the reply has more than one APPROVE: or CHANGES: line");
    }
    if (!exact) {
      return invalid("the label must be upper case at the start of its line");
    }
    String reason = HookedLoop.oneLine(rest, MAX_REASON_CHARS);
    if (reason.isEmpty()) {
      return invalid("the label has no reason");
    }
    return new Parsed(kind, reason);
  }

  private static Parsed invalid(String why) {
    return new Parsed(Kind.INVALID, why);
  }
}
