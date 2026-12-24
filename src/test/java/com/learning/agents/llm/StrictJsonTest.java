package com.learning.agents.llm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class StrictJsonTest {

  private static final String EMOJI = Character.toString(0x1F600);

  private static StrictJson.SyntaxException rejected(String text) {
    return assertThrows(StrictJson.SyntaxException.class, () -> StrictJson.parse(text), text);
  }

  @Test
  void parsesTheSubsetInInsertionOrder() {
    Object value =
        StrictJson.parse(" \t\r\n{\"b\": 1, \"a\" :\"x\" ,\"c\":true,\"d\":false,\"n\":-12}\n ");

    var map = assertInstanceOfMap(value);
    assertEquals(List.of("b", "a", "c", "d", "n"), List.copyOf(map.keySet()));
    assertEquals(1L, map.get("b"));
    assertEquals("x", map.get("a"));
    assertEquals(true, map.get("c"));
    assertEquals(false, map.get("d"));
    assertEquals(-12L, map.get("n"));
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> assertInstanceOfMap(Object value) {
    assertTrue(value instanceof Map);
    return (Map<String, Object>) value;
  }

  @Test
  void parsesScalarsAndEmptyObjects() {
    assertEquals(Map.of(), StrictJson.parse("{}"));
    assertEquals(Map.of(), StrictJson.parse("{ }"));
    assertEquals("hi", StrictJson.parse("\"hi\""));
    assertEquals(0L, StrictJson.parse("0"));
    assertEquals(0L, StrictJson.parse("-0"));
    assertEquals(true, StrictJson.parse("true"));
    assertEquals(999_999_999_999_999_999L, StrictJson.parse("999999999999999999"));
  }

  @Test
  void readsEscapesAndUnicode() {
    assertEquals("\"\\/\b\f\n\r\t", StrictJson.parse("\"\\\"\\\\\\/\\b\\f\\n\\r\\t\""));
    assertEquals("Aé", StrictJson.parse("\"\\u0041\\u00E9\""));
    assertEquals(EMOJI, StrictJson.parse("\"\\ud83d\\ude00\""));
    assertEquals(EMOJI, StrictJson.parse("\"" + EMOJI + "\""));
  }

  @Test
  void rejectsInvisibleWhitespaceAroundTheValue() {
    rejected("{\"a\":1}" + (char) 0xA0);
    rejected((char) 0xFEFF + "{\"a\":1}");
    rejected("\u000b{\"a\":1}");
  }

  @Test
  void rejectsDuplicateKeys() {
    var e = rejected("{\"priority\":5,\"priority\":4}");
    assertTrue(e.getMessage().startsWith("duplicate property name at position"));
    rejected("{\"a\":{\"x\":1,\"x\":2}}");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "{\"a\":1,}",
        "{,}",
        "{\"a\":1}}",
        "{\"a\":1} {\"b\":2}",
        "{\"a\":1} x",
        "```json\n{\"a\":1}\n```",
        "Here you go: {\"a\":1}",
        "{\"a\":1} // note",
        "{\"a\":1,\"b\"}",
        "{\"a\" 1}",
        "{a:1}",
        "{'a':1}",
        "{\"a\":1 \"b\":2}",
        "{\"a\":",
        "{\"a\"",
        "{",
        "",
        "   "
      })
  void rejectsGarbageAndAnythingAroundTheValue(String text) {
    rejected(text);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "1.0",
        "1.5",
        "1e3",
        "1E3",
        "+1",
        "01",
        "-01",
        "-",
        "--1",
        "- 1",
        "1_000",
        "１",
        "0x10",
        "1234567890123456789",
        "-1234567890123456789"
      })
  void rejectsEverythingButPlainIntegers(String text) {
    rejected(text);
    rejected("{\"n\":" + text + "}");
  }

  @ParameterizedTest
  @ValueSource(strings = {"null", "[]", "[1]", "{\"a\":null}", "{\"a\":[1]}", "tru", "True", "nan"})
  void rejectsValuesTheSubsetDoesNotHave(String text) {
    rejected(text);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "\"abc",
        "\"a\nb\"",
        "\"a\tb\"",
        "\"\\x\"",
        "\"\\u12\"",
        "\"\\u12G4\"",
        "\"\\u１１１１\"",
        "\"\\\"",
        "\"\\ud83d\"",
        "\"\\ude00\"",
        "\"\\ud83dx\"",
        "\"\\ud83d\\u0041\""
      })
  void rejectsBadStrings(String text) {
    rejected(text);
  }

  @Test
  void rejectsLoneSurrogatesTypedDirectly() {
    rejected("\"" + (char) 0xD83D + "\"");
    rejected("\"" + (char) 0xDE00 + "\"");
  }

  @Test
  void limitsNestingDepth() {
    assertEquals(4, depth(StrictJson.parse("{\"a\":{\"b\":{\"c\":{}}}}")));
    var e = rejected("{\"a\":{\"b\":{\"c\":{\"d\":{}}}}}");
    assertTrue(e.getMessage().contains("nested deeper than 4"));
    // A hostile reply cannot overflow the stack: it is cut off at the limit, far below it.
    rejected("{\"a\":".repeat(500) + "1" + "}".repeat(500));
  }

  private static int depth(Object value) {
    return value instanceof Map<?, ?> map
        ? 1 + map.values().stream().mapToInt(StrictJsonTest::depth).max().orElse(0)
        : 0;
  }

  @Test
  void limitsTheSizeOfTheInput() {
    String atLimit = "\"" + "x".repeat(StrictJson.MAX_CHARS - 2) + "\"";
    assertEquals(StrictJson.MAX_CHARS, atLimit.length());
    assertEquals(StrictJson.MAX_CHARS - 2, ((String) StrictJson.parse(atLimit)).length());

    var e = rejected(atLimit + " ");
    assertEquals("reply is 4001 characters, over the 4000 limit", e.getMessage());
  }

  @Test
  void limitsThePropertiesInAnObject() {
    var ok = new StringBuilder("{");
    for (int i = 0; i < StrictJson.MAX_PROPERTIES; i++) {
      ok.append(i == 0 ? "" : ",").append("\"k").append(i).append("\":1");
    }
    assertEquals(StrictJson.MAX_PROPERTIES, assertInstanceOfMap(StrictJson.parse(ok + "}")).size());
    var e = rejected(ok + ",\"extra\":1}");
    assertTrue(e.getMessage().contains("more than 32 properties"));
  }

  @Test
  void errorsNamePositionAndNeverRepeatTheReplyText() {
    var e = rejected("{\"secret-token-1234\": nope}");
    assertFalse(e.getMessage().contains("secret"));
    assertFalse(e.getMessage().contains("nope"));
    assertTrue(e.getMessage().matches(".* at position \\d+"));
    assertEquals(
        "expected a value but the text ended at position 5", rejected("{\"a\":").getMessage());
  }

  @Test
  void nullInputIsProgrammingError() {
    assertThrows(NullPointerException.class, () -> StrictJson.parse(null));
  }
}
