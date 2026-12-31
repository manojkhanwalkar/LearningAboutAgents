package com.learning.agents.llm;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.junit.jupiter.api.Test;

class TextListsTest {

  @Test
  void aMarkerNeverEatsContent() {
    String text = "3.5 GB of RAM\n-5 degrees\n**Step one**\n1.5x faster\n-item\n2.Second\n1) a";

    assertEquals(
        List.of(
            "3.5 GB of RAM",
            "-5 degrees",
            "**Step one**",
            "1.5x faster",
            "item",
            "Second",
            "a"),
        TextLists.items(text, 10));
  }
}
