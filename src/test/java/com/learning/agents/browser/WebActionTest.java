package com.learning.agents.browser;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Optional;
import org.junit.jupiter.api.Test;

class WebActionTest {

  @Test
  void parsesEachVerb() throws Exception {
    assertEquals(new WebAction.Click(12), WebAction.parse("click 12"));
    assertEquals(new WebAction.ReadText(3), WebAction.parse("read_text 3"));
    assertEquals(
        new WebAction.Type(15, "Fern \"Lamp\""), WebAction.parse("type 15 \"Fern \\\"Lamp\\\"\""));
    assertEquals(new WebAction.Select(7, "2026-02"), WebAction.parse("select 7 \"2026-02\""));
    assertEquals(new WebAction.Navigate("/orders"), WebAction.parse("navigate \"/orders\""));
    assertEquals(new WebAction.WaitFor("Orders"), WebAction.parse("wait_for \"Orders\""));
    assertEquals(
        new WebAction.TypeSecret(5, "shop_password"),
        WebAction.parse("type_secret 5 shop_password"));
    assertEquals(new WebAction.Type(1, "a\\b"), WebAction.parse("type 1 \"a\\\\b\""));
  }

  @Test
  void readsTheActionLineOfReply() throws Exception {
    assertEquals(
        Optional.of(new WebAction.Click(4)),
        WebAction.fromReply("Thinking...\n**ACTION: click 4**\nmore"));
    assertEquals(Optional.empty(), WebAction.fromReply("FINAL: done"));
  }

  @Test
  void refusesAnythingElse() {
    for (String bad :
        new String[] {
          "",
          "click",
          "click 1 2",
          "click -1",
          "click 1234567",
          "click abc",
          "click \"5\"",
          "click 5x",
          "type 5 hello",
          "type 5",
          "type 5 \"unclosed",
          "type 5 \"a\"\"b\"",
          "type 5 \"a\"b",
          "navigate http://x",
          "navigate \"a\" \"b\"",
          "wait_for",
          "type_secret 5 Password",
          "type_secret 5 \"pw\"",
          "type_secret 5",
          "type 5 \"line\tbreak\"",
          "type 5 \"" + "x".repeat(WebAction.MAX_TEXT_CHARS + 1) + "\"",
          "rm -rf /",
          "CLICK 5",
          "click 5; click 6"
        }) {
      assertThrows(WebAction.ParseException.class, () -> WebAction.parse(bad), bad);
    }
  }
}
