package com.learning.agents.harness;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class ShapedTextTest {

  @Test
  void shortTextIsKeptAndNullIsEmpty() {
    assertEquals("one line", ShapedText.shape("one line"));
    assertTrue(ShapedText.shape(null).contains("empty result"));
  }

  @Test
  void longTextIsCutToTheDefaultLimitWithMarker() {
    String raw = String.join("\n", java.util.Collections.nCopies(200, "line of a long log"));

    String shaped = ShapedText.shape(raw);

    assertTrue(shaped.length() <= 900, "length " + shaped.length());
    assertTrue(shaped.contains("[..."), shaped);
  }
}
