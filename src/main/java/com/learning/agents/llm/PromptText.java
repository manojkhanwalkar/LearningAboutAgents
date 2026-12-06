package com.learning.agents.llm;

/**
 * Helpers for putting untrusted text (user messages, documents, stored memories) inside a prompt.
 */
public final class PromptText {

  private PromptText() {}

  /**
   * Escapes {@code &}, {@code <} and {@code >}, so untrusted text placed inside a tag such as
   * {@code <doc>} or {@code <memory>} can't close it early and smuggle in instructions. The model
   * still reads it fine.
   */
  public static String escape(String text) {
    return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
  }

  /**
   * Cuts {@code text} to at most {@code maxChars} UTF-16 chars, one fewer when the cut would split
   * a surrogate pair (an emoji, say): half a pair is not valid text, and a JSON writer or a model
   * server may reject it.
   *
   * @return {@code text} itself when it already fits
   * @throws IllegalArgumentException if {@code maxChars} is negative
   */
  public static String truncate(String text, int maxChars) {
    if (maxChars < 0) {
      throw new IllegalArgumentException("maxChars must be >= 0: " + maxChars);
    }
    if (text.length() <= maxChars) {
      return text;
    }
    int end =
        maxChars > 0 && Character.isHighSurrogate(text.charAt(maxChars - 1))
            ? maxChars - 1
            : maxChars;
    return text.substring(0, end);
  }
}
