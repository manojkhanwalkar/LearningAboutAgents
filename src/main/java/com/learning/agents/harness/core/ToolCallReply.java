package com.learning.agents.harness.core;

import java.util.Optional;

/**
 * A public view of the harness's text tool protocol for code outside this package (chapter 118
 * grades replies with it): a reply is a call only when {@link ReplyParser} reads exactly one {@code
 * TOOL: name {json args}} line and no other label, so the rules are the harness's own, not a copy.
 * A {@code FINAL:} reply, an invalid reply and a reply over {@value #MAX_REPLY_CHARS} chars are not
 * calls.
 */
public final class ToolCallReply {

  /** A longer reply is not read at all (a cut reply could hide a second label). */
  public static final int MAX_REPLY_CHARS = 4_000;

  private ToolCallReply() {}

  /**
   * One well-formed call line.
   *
   * @param toolName the name, matching {@code [a-z][a-z0-9_]{0,31}}
   * @param argsText the rest of the line, trimmed and still unvalidated
   */
  public record Call(String toolName, String argsText) {}

  /** Returns the call in {@code reply}, or empty when it is not exactly one call line. */
  public static Optional<Call> parse(String reply) {
    if (reply == null || reply.length() > MAX_REPLY_CHARS) {
      return Optional.empty();
    }
    return ReplyParser.parse(reply) instanceof ReplyParser.Call c
        ? Optional.of(new Call(c.toolName(), c.argsText()))
        : Optional.empty();
  }
}
