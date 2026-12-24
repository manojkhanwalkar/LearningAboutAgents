package com.learning.agents.llm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.langchain4j.model.chat.request.json.JsonBooleanSchema;
import dev.langchain4j.model.chat.request.json.JsonEnumSchema;
import dev.langchain4j.model.chat.request.json.JsonIntegerSchema;
import dev.langchain4j.model.chat.request.json.JsonObjectSchema;
import dev.langchain4j.model.chat.request.json.JsonStringSchema;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class JsonSpecTest {

  private static final JsonSpec.Obj TICKET =
      JsonSpec.object()
          .required("category", new JsonSpec.OneOf(List.of("billing", "bug")))
          .required("priority", new JsonSpec.Int(1, 5))
          .required("summary", new JsonSpec.Str(10))
          .optional("flag", new JsonSpec.Bool())
          .build();

  private static final String VALID = "{\"category\":\"bug\",\"priority\":3,\"summary\":\"x\"}";

  private static String error(String reply) {
    var result = TICKET.validate(reply);
    assertEquals(JsonSpec.Kind.SCHEMA, result.kind(), reply);
    assertNull(result.value());
    return result.error();
  }

  @Test
  void acceptsValidReplyAndReturnsParsedValue() {
    var result = TICKET.validate(VALID);

    assertEquals(JsonSpec.Kind.OK, result.kind());
    assertNull(result.error());
    assertEquals(Map.of("category", "bug", "priority", 3L, "summary", "x"), result.value());
    assertEquals(JsonSpec.Kind.OK, TICKET.validate(VALID.replace("}", ",\"flag\":true}")).kind());
  }

  @Test
  void syntaxFailuresAreReportedAsSyntaxNotSchema() {
    for (String reply :
        List.of("```json\n" + VALID + "\n```", VALID + ",", "{\"priority\":1.0}", "")) {
      var result = TICKET.validate(reply);
      assertEquals(JsonSpec.Kind.SYNTAX, result.kind(), reply);
      assertNull(result.value());
      assertFalse(result.error().isBlank());
    }
  }

  @Test
  void rejectsValueOfWrongType() {
    assertEquals("$.priority: expected an integer", error(VALID.replace("3", "\"3\"")));
    assertEquals("$.priority: expected an integer", error(VALID.replace("3", "true")));
    assertEquals("$.summary: expected a string", error(VALID.replace("\"x\"", "7")));
    assertEquals("$.category: expected a string", error(VALID.replace("\"bug\"", "{}")));
    assertEquals("$.flag: expected true or false", error(VALID.replace("}", ",\"flag\":\"yes\"}")));
    assertEquals("$: expected an object", error("\"bug\""));
    assertEquals("$: expected an object", error("3"));
  }

  @Test
  void rejectsIntegerWrittenWithFraction() {
    var result = TICKET.validate(VALID.replace("3", "3.0"));

    assertEquals(JsonSpec.Kind.SYNTAX, result.kind());
    assertTrue(result.error().contains("not integers"));
  }

  @Test
  void rangesIncludeBothEnds() {
    assertEquals(JsonSpec.Kind.OK, TICKET.validate(VALID.replace("3", "1")).kind());
    assertEquals(JsonSpec.Kind.OK, TICKET.validate(VALID.replace("3", "5")).kind());
    assertEquals("$.priority: 0 is outside 1 to 5", error(VALID.replace("3", "0")));
    assertEquals("$.priority: 6 is outside 1 to 5", error(VALID.replace("3", "6")));
    assertEquals("$.priority: -4 is outside 1 to 5", error(VALID.replace("3", "-4")));
  }

  @Test
  void enumsAreCaseSensitiveAndExact() {
    assertEquals(
        "$.category: \"Bug\" is not one of billing, bug",
        error(VALID.replace("\"bug\"", "\"Bug\"")));
    assertTrue(error(VALID.replace("\"bug\"", "\"bug \"")).contains("is not one of"));
    assertTrue(error(VALID.replace("\"bug\"", "\"\"")).contains("is not one of"));
  }

  @Test
  void stringLengthCountsCodePoints() {
    String tenEmoji = Character.toString(0x1F600).repeat(10);
    assertEquals(
        JsonSpec.Kind.OK, TICKET.validate(VALID.replace("\"x\"", "\"" + tenEmoji + "\"")).kind());
    assertEquals(
        "$.summary: 11 characters, the limit is 10",
        error(VALID.replace("\"x\"", "\"" + tenEmoji + "x\"")));
  }

  @Test
  void rejectsMissingRequiredPropertiesInSchemaOrder() {
    assertEquals(
        "$: missing required property \"priority\"; $: missing required property \"summary\"",
        error("{\"category\":\"bug\"}"));
    assertEquals(
        "$: missing required property \"category\"; $: missing required property \"priority\";"
            + " $: missing required property \"summary\"",
        error("{}"));
  }

  @Test
  void optionalPropertiesMayBeMissing() {
    assertEquals(JsonSpec.Kind.OK, TICKET.validate(VALID).kind());
  }

  @Test
  void rejectsExtraPropertiesEvenWhenEverythingElseIsRight() {
    assertEquals(
        "$: unexpected property \"confidence\"",
        error(VALID.replace("}", ",\"confidence\":\"high\"}")));
    assertEquals(
        "$: unexpected property \"Category\"", error(VALID.replace("}", ",\"Category\":\"bug\"}")));
  }

  @Test
  void errorMessagesCutAndCleanUntrustedText() {
    String longValue = "z".repeat(100);
    String message = error(VALID.replace("\"bug\"", "\"" + longValue + "\\n\\u0007\""));
    assertTrue(message.contains("\"" + "z".repeat(JsonSpec.MAX_SHOWN) + "...\""));
    assertFalse(message.contains("z".repeat(JsonSpec.MAX_SHOWN + 1)));

    String key = error(VALID.replace("}", ",\"a\\nb\":1}"));
    assertEquals("$: unexpected property \"a b\"", key);
  }

  @Test
  void reportsAtMostFiveViolations() {
    var wide = JsonSpec.object();
    for (int i = 0; i < 8; i++) {
      wide.required("p" + i, new JsonSpec.Bool());
    }

    var result = wide.build().validate("{}");

    assertEquals(JsonSpec.MAX_ERRORS, result.error().split("; ").length);
    assertTrue(result.error().contains("\"p4\""));
    assertFalse(result.error().contains("\"p5\""));
  }

  @Test
  void stopsCheckingValuesOnceTheLimitOfViolationsIsReached() {
    String extras = ",\"e1\":1,\"e2\":1,\"e3\":1,\"e4\":1,\"e5\":1";

    String message =
        error("{\"category\":\"nope\",\"priority\":3,\"summary\":\"x\"" + extras + "}");

    assertEquals(JsonSpec.MAX_ERRORS, message.split("; ").length);
    assertFalse(message.contains("$.category"));
  }

  @Test
  void checksNestedObjectsWithPath() {
    var spec =
        JsonSpec.object()
            .required("owner", JsonSpec.object().required("age", new JsonSpec.Int(0, 150)).build())
            .build();

    assertEquals(JsonSpec.Kind.OK, spec.validate("{\"owner\":{\"age\":3}}").kind());
    assertEquals(
        "$.owner.age: 200 is outside 0 to 150", spec.validate("{\"owner\":{\"age\":200}}").error());
    assertEquals(
        "$.owner: unexpected property \"x\"",
        spec.validate("{\"owner\":{\"age\":1,\"x\":1}}").error());
    assertEquals("$.owner: expected an object", spec.validate("{\"owner\":1}").error());
  }

  @Test
  void checkWorksOnAlreadyParsedValues() {
    assertTrue(new JsonSpec.Int(1, 2).check(1L).isEmpty());
    assertEquals("$: expected an integer", new JsonSpec.Int(1, 2).check(1).orElseThrow());
    assertEquals("$: expected an integer", new JsonSpec.Int(1, 2).check(null).orElseThrow());
  }

  @Test
  void printsTheSchemaForThePrompt() {
    assertEquals(
        "{\"type\":\"object\",\"properties\":{"
            + "\"category\":{\"type\":\"string\",\"enum\":[\"billing\",\"bug\"]},"
            + "\"priority\":{\"type\":\"integer\",\"minimum\":1,\"maximum\":5},"
            + "\"summary\":{\"type\":\"string\",\"maxLength\":10},"
            + "\"flag\":{\"type\":\"boolean\"}},"
            + "\"required\":[\"category\",\"priority\",\"summary\"],"
            + "\"additionalProperties\":false}",
        TICKET.toJson());
  }

  @Test
  void printedSchemaEscapesNamesAndEnumValues() {
    var spec =
        JsonSpec.object()
            .required("say \"hi\"", new JsonSpec.OneOf(List.of("a, b", "c\\d", "e\tf")))
            .build();

    assertEquals(
        // The tab prints as backslash-u0009; the literal is split so Checkstyle sees no escape.
        "{\"type\":\"object\",\"properties\":{\"say \\\"hi\\\"\":"
            + "{\"type\":\"string\",\"enum\":[\"a, b\",\"c\\\\d\",\"e\\"
            + "u0009f\"]}},"
            + "\"required\":[\"say \\\"hi\\\"\"],\"additionalProperties\":false}",
        spec.toJson());
  }

  @Test
  void theResponseFormatKeepsTypesEnumsRequiredAndClosedObjectsOnly() {
    var schema = TICKET.toLangChain4j("ticket");

    assertEquals("ticket", schema.name());
    var root = (JsonObjectSchema) schema.rootElement();
    assertEquals(List.of("category", "priority", "summary"), root.required());
    assertEquals(false, root.additionalProperties());
    assertEquals(
        List.of("category", "priority", "summary", "flag"),
        List.copyOf(root.properties().keySet()));
    assertEquals(
        List.of("billing", "bug"),
        ((JsonEnumSchema) root.properties().get("category")).enumValues());
    assertTrue(root.properties().get("priority") instanceof JsonIntegerSchema);
    assertTrue(root.properties().get("summary") instanceof JsonStringSchema);
    assertTrue(root.properties().get("flag") instanceof JsonBooleanSchema);
    // The range and the length are not in the response format; only validate() enforces them.
    assertFalse(root.properties().get("priority").toString().contains("5"));
  }

  @Test
  void rejectsBadSpecs() {
    assertThrows(IllegalArgumentException.class, () -> new JsonSpec.Str(-1));
    assertThrows(IllegalArgumentException.class, () -> new JsonSpec.Int(2, 1));
    assertThrows(IllegalArgumentException.class, () -> new JsonSpec.OneOf(List.of()));
    assertThrows(IllegalArgumentException.class, () -> new JsonSpec.OneOf(List.of("a", " ")));
    assertThrows(
        IllegalArgumentException.class, () -> new JsonSpec.Obj(Map.of(), List.of("missing")));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            JsonSpec.object()
                .required("a", new JsonSpec.Bool())
                .optional("a", new JsonSpec.Bool()));
    var many = JsonSpec.object();
    for (int i = 0; i <= StrictJson.MAX_PROPERTIES; i++) {
      many.optional("p" + i, new JsonSpec.Bool());
    }
    assertThrows(IllegalArgumentException.class, many::build);
  }
}
