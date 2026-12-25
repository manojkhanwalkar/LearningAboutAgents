package com.learning.agents.harness;

/**
 * A public door to {@link ResultShaper} (chapter 76) for code outside this package, such as the
 * harness benchmark of chapter 88. It adds no behaviour: it shapes a text with the shaper's default
 * limits and no header, and returns only the text.
 */
public final class ShapedText {

  private static final ResultShaper SHAPER = new ResultShaper(ResultShaper.DEFAULT);

  private ShapedText() {}

  /**
   * Shapes a tool result: at most 900 chars, long texts cut in the middle with a marker that says
   * what is missing, control characters masked.
   *
   * @param raw the raw result, or {@code null} for an empty one
   * @return the shaped text, never {@code null}
   */
  public static String shape(String raw) {
    return SHAPER.text(raw, 1, null, null).text();
  }
}
