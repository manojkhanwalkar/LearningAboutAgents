package com.learning.agents.llm;

import java.util.regex.Pattern;

/**
 * Helpers for putting untrusted text (user messages, documents, stored memories) inside a prompt.
 */
public final class PromptText {

  /** Every character a parser may take for a line break, and the rest of the controls (C0, C1). */
  private static final Pattern BREAKS = Pattern.compile("[\\p{Cc}\\p{Zl}\\p{Zp}]+");

  /** {@link #BREAKS} plus the invisible format characters (bidi overrides, zero width). */
  private static final Pattern UNPRINTABLE = Pattern.compile("[\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}]");

  private PromptText() {}

  /**
   * Puts {@code text} on one line: each run of control characters and Unicode line or paragraph
   * separators becomes one space. The control class alone misses U+2028 and U+2029, which {@code ^}
   * in a multi-line regex takes for the start of a line, so untrusted text could forge a label.
   * Format characters stay: emoji and several scripts need them. Ends are not stripped.
   */
  public static String flatten(String text) {
    return BREAKS.matcher(text).replaceAll(" ");
  }

  /**
   * Cuts {@code text} to {@code maxChars} (as {@link #truncate}) and replaces every control, format
   * and line-separator character with {@code ?}, so untrusted text printed to a terminal can't move
   * the cursor, reorder the line or start a new one.
   */
  public static String printable(String text, int maxChars) {
    return UNPRINTABLE.matcher(truncate(text, maxChars)).replaceAll("?");
  }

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
