package com.learning.agents.harness.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.learning.agents.harness.core.Tool.Param;
import com.learning.agents.harness.core.Tool.Tier;
import com.learning.agents.harness.core.Tool.Validated;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ToolTest {

  private static Tool tool(Param... params) {
    return new Tool("t", "a test tool", List.of(params), Tier.READ, args -> "ok");
  }

  private static final Tool MIXED =
      tool(
          new Param("s", Tool.Type.STRING, true),
          new Param("i", Tool.Type.INTEGER, true),
          new Param("n", Tool.Type.NUMBER, true),
          new Param("b", Tool.Type.BOOLEAN, false));

  private static void assertRefused(Tool tool, String json, String messagePart) {
    Validated v = tool.validate(json);
    assertFalse(v.ok(), json);
    assertTrue(v.error().contains(messagePart), v.error());
    assertEquals(null, v.args());
  }

  @Test
  void validArgumentsComeBackTypedInSchemaOrder() {
    Validated v = MIXED.validate("{\"n\": 8, \"i\": 3, \"s\": \"hi\", \"b\": true}");

    assertTrue(v.ok());
    assertEquals(List.of("s", "i", "n", "b"), new ArrayList<>(v.args().keySet()));
    assertEquals(Map.of("s", "hi", "i", 3L, "n", 8.0, "b", true), v.args());
  }

  @Test
  void anOptionalKeyMayBeLeftOut() {
    assertTrue(MIXED.validate("{\"s\":\"x\",\"i\":1,\"n\":1.5}").ok());
  }

  @Test
  void missingRequiredKeyIsRefused() {
    assertRefused(MIXED, "{\"s\":\"x\",\"n\":1}", "missing required argument 'i'");
  }

  @Test
  void wrongTypesAreRefused() {
    assertRefused(MIXED, "{\"s\":1,\"i\":1,\"n\":1}", "'s' must be string");
    assertRefused(MIXED, "{\"s\":\"x\",\"i\":\"1\",\"n\":1}", "'i' must be integer");
    assertRefused(MIXED, "{\"s\":\"x\",\"i\":1,\"n\":\"1\"}", "'n' must be number");
    assertRefused(MIXED, "{\"s\":\"x\",\"i\":1,\"n\":1,\"b\":\"true\"}", "'b' must be boolean");
  }

  @Test
  void nullArrayAndObjectValuesAreRefused() {
    assertRefused(MIXED, "{\"s\":null,\"i\":1,\"n\":1}", "'s' must be string");
    assertRefused(MIXED, "{\"s\":[\"x\"],\"i\":1,\"n\":1}", "'s' must be string");
    assertRefused(MIXED, "{\"s\":{\"x\":1},\"i\":1,\"n\":1}", "'s' must be string");
    assertRefused(MIXED, "{\"s\":\"x\",\"i\":[1],\"n\":1}", "'i' must be integer");
  }

  @Test
  void anIntegerMustBeAnIntegerThatFitsTheLong() {
    assertRefused(MIXED, "{\"s\":\"x\",\"i\":1.0,\"n\":1}", "'i' must be integer");
    assertRefused(MIXED, "{\"s\":\"x\",\"i\":1e2,\"n\":1}", "'i' must be integer");
    assertRefused(MIXED, "{\"s\":\"x\",\"i\":9223372036854775808,\"n\":1}", "'i' must be integer");
    assertTrue(MIXED.validate("{\"s\":\"x\",\"i\":-9223372036854775808,\"n\":1}").ok());
  }

  @Test
  void hugeNumbersAreRefused() {
    assertRefused(MIXED, "{\"s\":\"x\",\"i\":1,\"n\":1e999}", "'n' must be number");
    assertRefused(MIXED, "{\"s\":\"x\",\"i\":1,\"n\":-1e999}", "'n' must be number");
    String digits = "9".repeat(60);
    assertRefused(MIXED, "{\"s\":\"x\",\"i\":1,\"n\":" + digits + "}", "not one valid JSON");
    assertRefused(MIXED, "{\"s\":\"x\",\"i\":" + digits + ",\"n\":1}", "not one valid JSON");
  }

  @Test
  void anUnknownKeyIsRefused() {
    assertRefused(MIXED, "{\"s\":\"x\",\"i\":1,\"n\":1,\"extra\":1}", "unknown argument 'extra'");
  }

  @Test
  void anEchoedKeyIsCutShort() {
    String key = "k".repeat(300);
    Validated v = MIXED.validate("{\"s\":\"x\",\"i\":1,\"n\":1,\"" + key + "\":1}");

    assertFalse(v.ok());
    assertTrue(v.error().length() < 100, v.error());
  }

  @Test
  void duplicateKeyIsRefused() {
    assertRefused(MIXED, "{\"s\":\"x\",\"s\":\"y\",\"i\":1,\"n\":1}", "not one valid JSON");
  }

  @Test
  void textAfterTheObjectIsRefused() {
    assertRefused(MIXED, "{\"s\":\"x\",\"i\":1,\"n\":1} {\"s\":\"y\"}", "not one valid JSON");
    assertRefused(MIXED, "{\"s\":\"x\",\"i\":1,\"n\":1}**", "not one valid JSON");
  }

  @Test
  void invalidJsonIsRefused() {
    for (String text :
        List.of(
            "{",
            "{'s':'x'}",
            "{\"s\":\"x\",}",
            "{\"s\":NaN,\"i\":1,\"n\":1}",
            "{/*c*/\"s\":\"x\",\"i\":1,\"n\":1}")) {
      assertRefused(MIXED, text, "not one valid JSON");
    }
  }

  @Test
  void theTopLevelMustBeAnObject() {
    assertRefused(MIXED, "[1]", "must be one JSON object");
    assertRefused(MIXED, "\"s\"", "must be one JSON object");
    assertRefused(MIXED, "7", "must be one JSON object");
    assertRefused(MIXED, "", "must be one JSON object");
    assertRefused(MIXED, "   ", "must be one JSON object");
  }

  @Test
  void deepNestingIsRefused() {
    assertRefused(MIXED, "{\"s\":" + "[".repeat(400) + "]".repeat(400) + "}", "not one valid JSON");
  }

  @Test
  void longStringValueIsRefused() {
    String ok = "x".repeat(Tool.MAX_STRING_CHARS);
    assertTrue(MIXED.validate("{\"s\":\"" + ok + "\",\"i\":1,\"n\":1}").ok());
    assertRefused(MIXED, "{\"s\":\"" + ok + "x\",\"i\":1,\"n\":1}", "'s' is over 500 chars");
  }

  @Test
  void hugeArgumentTextIsRefusedBySizeAlone() {
    Validated v = MIXED.validate("{\"s\":\"" + "x".repeat(1_000_000) + "\"}");

    assertFalse(v.ok());
    assertTrue(v.error().contains("over the 1000 limit"), v.error());
    assertFalse(v.error().contains("xxxx"));
  }

  @Test
  void theSizeLimitIsExact() {
    String pad = " ".repeat(Tool.MAX_ARGS_CHARS - "{}".length());
    Tool none = tool();

    assertTrue(none.validate("{}" + pad).ok());
    assertRefused(none, "{}" + pad + " ", "over the 1000 limit");
  }

  @Test
  void canonicalIgnoresKeyOrderSpacingAndNumberSpelling() {
    var a = MIXED.validate("{\"s\":\"x\",\"i\":1,\"n\":8}").args();
    var b = MIXED.validate("{ \"n\" : 8.0 , \"i\" : 1, \"s\":\"x\" }").args();
    var c = MIXED.validate("{\"n\":8e0,\"s\":\"x\",\"i\":1}").args();

    assertEquals(Tool.canonical("t", a), Tool.canonical("t", b));
    assertEquals(Tool.canonical("t", a), Tool.canonical("t", c));
  }

  @Test
  void canonicalSortsKeysWhateverOrderTheMapHas() {
    var ab = new LinkedHashMap<String, Object>();
    ab.put("a", 1L);
    ab.put("b", "x");
    var ba = new LinkedHashMap<String, Object>();
    ba.put("b", "x");
    ba.put("a", 1L);

    assertEquals("t(a=1,b=\"x\")", Tool.canonical("t", ba));
    assertEquals(Tool.canonical("t", ab), Tool.canonical("t", ba));
  }

  @Test
  void canonicalTreatsTwoZerosAsOne() {
    var a = MIXED.validate("{\"s\":\"x\",\"i\":1,\"n\":0.0}").args();
    var b = MIXED.validate("{\"s\":\"x\",\"i\":1,\"n\":-0.0}").args();

    assertEquals(Tool.canonical("t", a), Tool.canonical("t", b));
  }

  @Test
  void canonicalSeparatesDifferentCalls() {
    var base = MIXED.validate("{\"s\":\"x\",\"i\":1,\"n\":8}").args();
    var otherNumber = MIXED.validate("{\"s\":\"x\",\"i\":1,\"n\":8.5}").args();
    var otherString = MIXED.validate("{\"s\":\"y\",\"i\":1,\"n\":8}").args();

    assertNotEquals(Tool.canonical("t", base), Tool.canonical("t", otherNumber));
    assertNotEquals(Tool.canonical("t", base), Tool.canonical("t", otherString));
    assertNotEquals(Tool.canonical("t", base), Tool.canonical("u", base));
  }

  @Test
  void canonicalQuotesStringsSoTwoValuesCannotCollide() {
    Tool two = tool(new Param("s", Tool.Type.STRING, true), new Param("t", Tool.Type.STRING, true));
    var a = two.validate("{\"s\":\"a\\\",t=\\\"b\",\"t\":\"c\"}").args();
    var b = two.validate("{\"s\":\"a\",\"t\":\"b\\\",t=\\\"c\"}").args();

    assertNotEquals(Tool.canonical("t", a), Tool.canonical("t", b));
  }

  @Test
  void signatureShowsTypesAndOptionalKeys() {
    assertEquals(
        "t(s: string, i: integer, n: number, b?: boolean): a test tool", MIXED.signature());
  }

  @Test
  void toolMustBeWellFormed() {
    var handler = (Tool.ToolHandler) args -> "";
    List<Param> none = List.of();
    assertThrows(
        IllegalArgumentException.class, () -> new Tool("Bad", "d", none, Tier.READ, handler));
    assertThrows(
        IllegalArgumentException.class, () -> new Tool(null, "d", none, Tier.READ, handler));
    assertThrows(NullPointerException.class, () -> new Tool("ok", null, none, Tier.READ, handler));
    assertThrows(NullPointerException.class, () -> new Tool("ok", "d", none, null, handler));
    assertThrows(NullPointerException.class, () -> new Tool("ok", "d", none, Tier.READ, null));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new Tool(
                "ok",
                "d",
                List.of(
                    new Param("a", Tool.Type.STRING, true), new Param("a", Tool.Type.STRING, true)),
                Tier.READ,
                handler));
    var many = new ArrayList<Param>();
    for (int i = 0; i <= Tool.MAX_PARAMS; i++) {
      many.add(new Param("p" + i, Tool.Type.STRING, false));
    }
    assertThrows(
        IllegalArgumentException.class, () -> new Tool("ok", "d", many, Tier.READ, handler));
    assertThrows(
        IllegalArgumentException.class, () -> new Param("Bad Name", Tool.Type.STRING, true));
    assertThrows(NullPointerException.class, () -> new Param("ok", null, true));
  }

  @Test
  void messageAndEventRejectNulls() {
    assertThrows(NullPointerException.class, () -> new Message(null, "x"));
    assertThrows(NullPointerException.class, () -> new Message(Message.Role.USER, null));
    assertThrows(
        NullPointerException.class, () -> new AgentEvent(1, null, 1, null, 0, 0, 0, null, null));
  }

  @Test
  void toolIsNotIdempotentUnlessItSaysSo() {
    assertFalse(new Tool("a", "d", List.of(), Tier.READ, args -> "").idempotent());
    assertTrue(new Tool("a", "d", List.of(), Tier.READ, args -> "", true).idempotent());
  }

  @Test
  void registryKeepsOrderAndRefusesDuplicates() {
    Tool a = new Tool("a", "d", List.of(), Tier.READ, args -> "");
    Tool b = new Tool("b", "d", List.of(), Tier.WRITE, args -> "");
    var registry = ToolRegistry.of(List.of(b, a));

    assertEquals(List.of("b", "a"), registry.names());
    assertEquals(List.of("b(): d", "a(): d"), registry.signatures());
    assertTrue(registry.find("a").isPresent());
    assertTrue(registry.find("missing").isEmpty());
    assertThrows(IllegalArgumentException.class, () -> ToolRegistry.of(List.of(a, a)));
    var tooMany = new ArrayList<Tool>();
    for (int i = 0; i <= ToolRegistry.MAX_TOOLS; i++) {
      tooMany.add(new Tool("t" + i, "d", List.of(), Tier.READ, args -> ""));
    }
    assertThrows(IllegalArgumentException.class, () -> ToolRegistry.of(tooMany));
  }
}
