package com.learning.agents.harness;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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

  @Test
  void logCanBeShapedWithChosenLimitsAndKeepsItsTail() {
    var lines = new java.util.ArrayList<String>();
    for (int i = 0; i < 200; i++) {
      lines.add("noise " + i);
    }
    lines.add("SUMMARY failed: the-test");
    String shaped = ShapedText.shape(String.join("\n", lines), 600, 20, 3, 5);
    assertTrue(shaped.contains("noise 0"));
    assertTrue(shaped.endsWith("SUMMARY failed: the-test"));
    assertTrue(shaped.contains("lines omitted"));
    assertTrue(ShapedText.shape(null, 600, 20, 3, 5).contains("empty result"));
    org.junit.jupiter.api.Assertions.assertThrows(
        IllegalArgumentException.class, () -> ShapedText.shape("x", 10, 20, 3, 5));
  }

  @Test
  void chosenHeadAndTailCountsAreKeptApart() {
    var lines = new java.util.ArrayList<String>();
    for (int i = 0; i < 50; i++) {
      lines.add("line " + i);
    }
    String shaped = ShapedText.shape(String.join("\n", lines), 600, 10, 2, 6);
    assertTrue(shaped.contains("line 1\n"), shaped);
    assertFalse(shaped.contains("line 2\n"), shaped);
    assertTrue(shaped.contains("line 44"), shaped);
    assertFalse(shaped.contains("line 43"), shaped);
  }
}
