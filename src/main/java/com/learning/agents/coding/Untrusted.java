package com.learning.agents.coding;

import com.learning.agents.llm.PromptText;
import java.util.regex.Pattern;

/**
 * Puts untrusted text (file content, diffs, CI logs, reviewer comments) into a prompt: control
 * characters flattened, the length capped, {@code & < >} escaped so the text cannot close the tag
 * around it, and the whole thing fenced in a tag.
 */
final class Untrusted {

  private static final Pattern CONTROL = Pattern.compile("[\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}&&[^\\n]]");

  private Untrusted() {}

  /** Replaces control and format characters (except newline) with a space. */
  static String flatten(String text) {
    return CONTROL.matcher(text == null ? "" : text).replaceAll(" ");
  }

  /** Returns {@code <tag>...</tag>} around the cleaned, capped and escaped text. */
  static String fence(String tag, String text, int maxChars) {
    String clean = PromptText.truncate(flatten(text), maxChars);
    String note =
        clean.length() < flatten(text).length() ? "\n[cut at " + maxChars + " chars]" : "";
    return "<" + tag + ">\n" + PromptText.escape(clean) + note + "\n</" + tag + ">";
  }
}
