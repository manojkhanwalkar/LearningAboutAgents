package com.learning.agents.ingest;

import java.util.Locale;
import java.util.regex.Pattern;

/** Small text helpers shared by the extractors. */
final class Text {

  private static final Pattern CONTROL_OR_SPACE = Pattern.compile("[\\p{Cc}\\p{Zl}\\p{Zp}\\s]+");
  private static final Pattern DIGITS = Pattern.compile("\\d+");
  private static final Pattern SPACES = Pattern.compile("\\s+");

  private Text() {}

  /** Replaces control characters and runs of white space with one space, trimmed. */
  static String flatten(String text) {
    return CONTROL_OR_SPACE.matcher(text).replaceAll(" ").strip();
  }

  /** Flattens, then cuts to {@code max} characters. */
  static String flattenAndCap(String text, int max) {
    String flat = flatten(text);
    return flat.length() <= max ? flat : flat.substring(0, max).strip();
  }

  /** A key for "the same line on another page": lower case, digits as {@code #}, spaces folded. */
  static String lineKey(String line) {
    String digits = DIGITS.matcher(line.toLowerCase(Locale.ROOT)).replaceAll("#");
    return SPACES.matcher(digits).replaceAll(" ").strip();
  }
}
