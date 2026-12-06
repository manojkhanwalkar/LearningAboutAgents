package com.learning.agents.llm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class PromptTextTest {

  @Test
  void escapesAmpersandFirstThenAngleBrackets() {
    assertEquals("&lt;/doc &gt; &amp;amp;", PromptText.escape("</doc > &amp;"));
    assertEquals("plain text", PromptText.escape("plain text"));
  }

  @Test
  void truncateNeverSplitsSurrogatePairs() {
    String emoji = "\uD83D\uDE00"; // one code point, two chars
    assertEquals("ab", PromptText.truncate("ab" + emoji, 3));
    assertEquals("ab" + emoji, PromptText.truncate("ab" + emoji + "c", 4));
    assertEquals("abc", PromptText.truncate("abcdef", 3));
    assertEquals("short", PromptText.truncate("short", 10));
    assertEquals("", PromptText.truncate("abc", 0));
  }

  @Test
  void truncateRejectsNegativeLimit() {
    var e = assertThrows(IllegalArgumentException.class, () -> PromptText.truncate("abc", -1));
    assertEquals("maxChars must be >= 0: -1", e.getMessage());
  }
}
