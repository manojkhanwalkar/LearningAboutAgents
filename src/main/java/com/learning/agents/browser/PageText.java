package com.learning.agents.browser;

import com.learning.agents.llm.PromptText;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;

/**
 * Makes text from a web page safe to put in a prompt line: control and line-break characters become
 * spaces, the characters that could fake the snapshot's own notation (square brackets, double
 * quotes, backticks) are replaced, markup characters are escaped, and the length is capped.
 */
public final class PageText {

  private static final Pattern BREAKS = Pattern.compile("[\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}\\s]+");

  private PageText() {}

  /** Cleans {@code text} to at most {@code maxChars} before escaping, marking a cut with "...". */
  public static String clean(String text, int maxChars) {
    return cut(flat(text), maxChars);
  }

  /**
   * Like {@link #clean(String, int)}, with {@code scrubber} applied to the flattened text before
   * the cut, so the cut cannot leave a part of a secret behind.
   */
  static String clean(String text, int maxChars, UnaryOperator<String> scrubber) {
    return cut(scrubber.apply(flat(text)), maxChars);
  }

  /** One line with the notation characters replaced, not yet cut or escaped. */
  static String flat(String text) {
    String flat = BREAKS.matcher(text == null ? "" : text).replaceAll(" ").strip();
    return flat.replace('"', '\'').replace('`', '\'').replace('[', '(').replace(']', ')');
  }

  private static String cut(String flat, int maxChars) {
    String cut = PromptText.truncate(flat, maxChars);
    return PromptText.escape(cut) + (cut.length() < flat.length() ? "..." : "");
  }
}
