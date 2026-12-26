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

  /**
   * Shapes a long text with chosen limits, for logs whose useful lines sit at the end (a CI log
   * ends with its summary). Lines are cut at 120 chars, control characters are masked, and the cut
   * marker says how many lines were left out.
   *
   * @param raw the raw text, or {@code null} for an empty one
   * @param maxChars the most chars kept (500 to 100000)
   * @param maxLines the most lines shown whole (2 to 1000)
   * @param headLines the lines kept from the start of a cut text (1 or more)
   * @param tailLines the lines kept from its end (0 or more; head plus tail at most {@code
   *     maxLines})
   * @return the shaped text, never {@code null}
   * @throws IllegalArgumentException if a limit is out of range
   */
  public static String shape(String raw, int maxChars, int maxLines, int headLines, int tailLines) {
    var shaper =
        new ResultShaper(new ResultShaper.Limits(maxChars, maxLines, 120, headLines, tailLines));
    return shaper.text(raw, 1, null, null).text();
  }
}
