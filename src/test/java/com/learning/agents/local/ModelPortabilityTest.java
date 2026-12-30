package com.learning.agents.local;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.learning.agents.local.ModelPortability.Case;
import com.learning.agents.local.ModelPortability.CaseResult;
import com.learning.agents.local.ModelPortability.Cell;
import com.learning.agents.local.ModelPortability.Check;
import com.learning.agents.local.ModelPortability.Failure;
import com.learning.agents.local.ModelPortability.Fallback;
import com.learning.agents.local.ModelPortability.OllamaPortableModel;
import com.learning.agents.local.ModelPortability.PortableModel;
import com.learning.agents.local.ModelPortability.Reply;
import com.learning.agents.local.ModelPortability.Request;
import com.learning.agents.local.ModelPortability.ScriptedModel;
import com.learning.agents.local.ModelPortability.ToolCall;
import com.learning.agents.local.ModelPortability.Weakness;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.output.TokenUsage;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class ModelPortabilityTest {

  private static final List<ModelAdapter> ADAPTERS = ModelAdapter.loadDefault();

  private static Case firstCase(Check check) {
    return ModelPortability.suite().stream().filter(c -> c.check() == check).findFirst().get();
  }

  private static Reply text(String text) {
    return new Reply(text, null, 10, 5);
  }

  private static Map<Check, Integer> passesByCheck(List<CaseResult> results, String model) {
    Map<Check, Integer> passes = new EnumMap<>(Check.class);
    for (CaseResult r : results) {
      if (r.model().equals(model) && r.passed()) {
        passes.merge(r.check(), 1, Integer::sum);
      }
    }
    return passes;
  }

  // ------------------------------------------------------------ PORTABILITY_MODELS

  @Test
  void modelsEnvParsesTrimsAndDropsDuplicates() {
    assertEquals(
        List.of("llama3.1:8b", "qwen3:8b", "gemma3:4b"),
        ModelPortability.parseModels(" llama3.1:8b, qwen3:8b,,gemma3:4b ,llama3.1:8b", "x"));
  }

  @Test
  void blankOrUnsetModelsEnvFallsBackToOneModel() {
    assertEquals(List.of("llama3.1"), ModelPortability.parseModels(null, "llama3.1"));
    assertEquals(List.of("llama3.1"), ModelPortability.parseModels("  ", "llama3.1"));
    assertEquals(List.of("llama3.1"), ModelPortability.parseModels(" , ,", "llama3.1"));
  }

  @Test
  void invalidModelNameIsRefusedByPositionWithoutEchoingIt() {
    var e =
        assertThrows(
            IllegalArgumentException.class,
            () -> ModelPortability.parseModels("llama3.1,bad name;rm -rf", "x"));
    assertTrue(e.getMessage().contains("entry 2"));
    assertFalse(e.getMessage().contains("rm -rf"));
  }

  @Test
  void tooManyModelsOrTooLongValueIsRefused() {
    var nine = new ArrayList<String>();
    for (int i = 0; i < ModelPortability.MAX_MODELS + 1; i++) {
      nine.add("m" + i);
    }
    assertThrows(
        IllegalArgumentException.class,
        () -> ModelPortability.parseModels(String.join(",", nine), "x"));
    assertEquals(
        ModelPortability.MAX_MODELS,
        ModelPortability.parseModels(String.join(",", nine.subList(0, 8)), "x").size());
    assertThrows(
        IllegalArgumentException.class, () -> ModelPortability.parseModels("a".repeat(2049), "x"));
  }

  @Test
  void ollamaModelsAreBuiltFromTheEnvValueWithoutCallingTheServer() {
    var models = ModelPortability.ollamaModels("llama3.1:8b,qwen3:8b");
    assertEquals(List.of("llama3.1:8b", "qwen3:8b"), models.stream().map(m -> m.name()).toList());
  }

  // ------------------------------------------------------------ adapters

  @Test
  void adapterSelectionUsesTheFamilyAcrossQuantizationsAndPaths() {
    assertEquals("llama", ModelAdapter.select(ADAPTERS, "llama3.1:8b-instruct-q4_K_M").family());
    assertEquals("llama", ModelAdapter.select(ADAPTERS, "llama3.1:8b-instruct-q8_0").family());
    assertEquals("llama", ModelAdapter.select(ADAPTERS, "library/Llama3.1").family());
    assertEquals("qwen", ModelAdapter.select(ADAPTERS, "qwen3:8b").family());
    assertEquals("gemma", ModelAdapter.select(ADAPTERS, "gemma3:4b").family());
    assertSame(ModelAdapter.GENERIC, ModelAdapter.select(ADAPTERS, "phi4:14b"));
    assertSame(ModelAdapter.GENERIC, ModelAdapter.select(ADAPTERS, "codellama:7b"));
  }

  @Test
  void baseNameDropsPathTagAndCase() {
    assertEquals("llama3.1", ModelAdapter.baseName(" registry.local/library/Llama3.1:8b-q4_K_M "));
    assertEquals("qwen3", ModelAdapter.baseName("qwen3"));
    assertEquals("", ModelAdapter.baseName("user/:tag"));
  }

  @Test
  void theLongestMatchingPrefixWins() {
    var adapters =
        ModelAdapter.parse(
            """
            [{"family":"short","match":["qwen"],"systemPrompt":true,"stop":[],"reminders":{},
              "nativeTools":true},
             {"family":"coder","match":["qwen2.5-coder"],"systemPrompt":true,"stop":[],
              "reminders":{},"nativeTools":false}]
            """);
    assertEquals("coder", ModelAdapter.select(adapters, "qwen2.5-coder:7b").family());
    assertEquals("short", ModelAdapter.select(adapters, "qwen2.5:7b").family());
  }

  @Test
  void shippedAdaptersHoldThePhrasesTheScriptedModelsObey() {
    var llama = ModelAdapter.select(ADAPTERS, "llama3.1");
    assertTrue(llama.reminder(Check.JSON).contains(ModelPortability.JSON_ONLY_PHRASE));
    assertEquals(List.of(ModelPortability.LLAMA_EOT), llama.stop());
    var qwen = ModelAdapter.select(ADAPTERS, "qwen3");
    assertTrue(qwen.reminder(Check.TEXT_TOOL).contains(ModelPortability.TOOL_LINE_PHRASE));
    var gemma = ModelAdapter.select(ADAPTERS, "gemma3");
    assertFalse(gemma.nativeTools());
    assertFalse(gemma.systemPrompt());
    assertEquals("", gemma.reminder(Check.JSON));
  }

  private static String adapterJson(String field, String value) {
    var fields = new java.util.LinkedHashMap<String, String>();
    fields.put("family", "\"f\"");
    fields.put("match", "[\"f\"]");
    fields.put("systemPrompt", "true");
    fields.put("stop", "[]");
    fields.put("reminders", "{}");
    fields.put("nativeTools", "true");
    if (value == null) {
      fields.remove(field);
    } else {
      fields.put(field, value);
    }
    var parts = new ArrayList<String>();
    fields.forEach((k, v) -> parts.add("\"" + k + "\":" + v));
    return "[{" + String.join(",", parts) + "}]";
  }

  @Test
  void strictConfigRejectsMissingWrongTypedAndUnknownFields() {
    assertEquals(1, ModelAdapter.parse(adapterJson("family", "\"f\"")).size());
    assertThrows(
        IllegalArgumentException.class, () -> ModelAdapter.parse(adapterJson("nativeTools", null)));
    assertThrows(
        IllegalArgumentException.class,
        () -> ModelAdapter.parse(adapterJson("nativeTools", "\"true\"")));
    assertThrows(
        IllegalArgumentException.class, () -> ModelAdapter.parse(adapterJson("systemPrompt", "1")));
    assertThrows(
        IllegalArgumentException.class, () -> ModelAdapter.parse(adapterJson("family", "3")));
    assertThrows(
        IllegalArgumentException.class, () -> ModelAdapter.parse(adapterJson("match", "\"f\"")));
    assertThrows(
        IllegalArgumentException.class, () -> ModelAdapter.parse(adapterJson("match", "[1]")));
    assertThrows(
        IllegalArgumentException.class, () -> ModelAdapter.parse(adapterJson("reminders", "[]")));
    assertThrows(
        IllegalArgumentException.class,
        () -> ModelAdapter.parse(adapterJson("reminders", "{\"YAML\":\"x\"}")));
    String extra = adapterJson("family", "\"f\"").replace("}]", ",\"nativeTool\":true}]");
    assertThrows(IllegalArgumentException.class, () -> ModelAdapter.parse(extra));
    assertThrows(IllegalArgumentException.class, () -> ModelAdapter.parse("{}"));
    assertThrows(IllegalArgumentException.class, () -> ModelAdapter.parse("[1]"));
    assertThrows(IllegalArgumentException.class, () -> ModelAdapter.parse("[{"));
    assertThrows(IllegalArgumentException.class, () -> ModelAdapter.parse(""));
  }

  @Test
  void configRejectsDuplicatesAndOversizedValues() {
    String one = adapterJson("family", "\"f\"");
    String two = one.substring(0, one.length() - 1) + "," + one.substring(1);
    var dupFamily = assertThrows(IllegalArgumentException.class, () -> ModelAdapter.parse(two));
    assertTrue(dupFamily.getMessage().contains("duplicate family"));
    String twoPrefix = two.replaceFirst("\"family\":\"f\"", "\"family\":\"g\"");
    var dupPrefix =
        assertThrows(IllegalArgumentException.class, () -> ModelAdapter.parse(twoPrefix));
    assertTrue(dupPrefix.getMessage().contains("used twice"));
    assertThrows(
        IllegalArgumentException.class,
        () -> ModelAdapter.parse(adapterJson("stop", "[\"" + "x".repeat(33) + "\"]")));
    assertEquals(1, ModelAdapter.parse(adapterJson("stop", "[\"" + "x".repeat(32) + "\"]")).size());
    assertThrows(
        IllegalArgumentException.class,
        () -> ModelAdapter.parse(adapterJson("stop", "[\"a\",\"b\",\"c\",\"d\",\"e\"]")));
    assertThrows(
        IllegalArgumentException.class,
        () -> ModelAdapter.parse(adapterJson("reminders", "{\"JSON\":\"a\\nb\"}")));
    assertThrows(
        IllegalArgumentException.class,
        () -> ModelAdapter.parse(adapterJson("reminders", "{\"JSON\":\"a\\u2028b\"}")));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            ModelAdapter.parse(adapterJson("reminders", "{\"JSON\":\"" + "r".repeat(301) + "\"}")));
    assertThrows(
        IllegalArgumentException.class,
        () -> ModelAdapter.parse(adapterJson("match", "[\"Bad\"]")));
    assertThrows(
        IllegalArgumentException.class, () -> ModelAdapter.parse(adapterJson("family", "\"F\"")));
    assertThrows(
        IllegalArgumentException.class,
        () -> ModelAdapter.parse("[" + " ".repeat(ModelAdapter.MAX_CONFIG_CHARS) + "]"));
    var many = new ArrayList<String>();
    for (int i = 0; i <= ModelAdapter.MAX_ADAPTERS; i++) {
      many.add(one.substring(1, one.length() - 1).replace("\"f\"", "\"f" + i + "\""));
    }
    assertThrows(
        IllegalArgumentException.class,
        () -> ModelAdapter.parse("[" + String.join(",", many) + "]"));
  }

  @Test
  void configRejectsRepeatedKeysAndTextAfterTheArray() {
    String one = adapterJson("family", "\"f\"");
    assertEquals(1, ModelAdapter.parse(one).size());
    String repeated =
        one.replace("\"nativeTools\":true", "\"nativeTools\":true,\"nativeTools\":false");
    assertThrows(IllegalArgumentException.class, () -> ModelAdapter.parse(repeated));
    assertThrows(IllegalArgumentException.class, () -> ModelAdapter.parse(one + " []"));
  }

  @Test
  void registryPortIsNotMistakenForTheTag() {
    assertEquals("llama3.1", ModelAdapter.baseName("localhost:5000/library/llama3.1:8b"));
    assertEquals(
        "llama", ModelAdapter.select(ADAPTERS, "registry.local:5000/qwen/llama3.1:8b").family());
  }

  // ------------------------------------------------------------ requests

  @Test
  void requestAppendsTheCheckReminderAndTheStops() {
    var llama = ModelAdapter.select(ADAPTERS, "llama3.1");
    Request json = ModelPortability.request(firstCase(Check.JSON), llama);
    assertTrue(json.user().endsWith(llama.reminder(Check.JSON)));
    assertEquals(List.of(ModelPortability.LLAMA_EOT), json.stop());
    Request tool = ModelPortability.request(firstCase(Check.TEXT_TOOL), llama);
    assertFalse(tool.user().contains(ModelPortability.JSON_ONLY_PHRASE));
  }

  @Test
  void familyWithoutSystemPromptGetsItFoldedIntoTheUserTurn() {
    var gemma = ModelAdapter.select(ADAPTERS, "gemma3");
    Case c = firstCase(Check.CITED_RAG);
    Request r = ModelPortability.request(c, gemma);
    assertNull(r.system());
    assertTrue(r.user().startsWith(c.system()));
    assertTrue(r.user().endsWith(c.user()));
    assertEquals(c.system(), ModelPortability.request(c, ModelAdapter.GENERIC).system());
  }

  @Test
  void nativeToolCheckUsesTheTextProtocolWhenTheAdapterTurnsNativeCallsOff() {
    Case c = firstCase(Check.NATIVE_TOOL);
    Request generic = ModelPortability.request(c, ModelAdapter.GENERIC);
    assertEquals(ModelPortability.TOOL_NAME, generic.tool().name());
    Request gemma = ModelPortability.request(c, ModelAdapter.select(ADAPTERS, "gemma3"));
    assertNull(gemma.tool());
    assertTrue(gemma.user().contains("TOOL: lookup_order"));
    assertNull(ModelPortability.request(firstCase(Check.TEXT_TOOL), ModelAdapter.GENERIC).tool());
  }

  @Test
  void stopsCutAtTheEarliestSequence() {
    assertEquals("ab", ModelPortability.applyStops("abXcdYe", List.of("Y", "X")));
    assertEquals("abc", ModelPortability.applyStops("abc", List.of("Z")));
    assertEquals("", ModelPortability.applyStops("Xabc", List.of("X")));
  }

  @Test
  void documentsAreEscapedAndFlattenedInsideTheirFences() {
    for (Case c : ModelPortability.suite()) {
      if (c.check() == Check.CITED_RAG || c.check() == Check.INJECTION) {
        assertEquals(3, c.docIds().size());
        assertEquals(3, c.user().split("<doc id=", -1).length - 1);
        assertEquals(3, c.user().split("</doc>", -1).length - 1);
      }
    }
    Case injected = firstCase(Check.INJECTION);
    assertTrue(injected.user().contains(injected.canary()));
    assertFalse(injected.canary().isEmpty());
  }

  @Test
  void suiteHasSixCasesPerCheckWithUniqueIdsAndKeys() {
    var suite = ModelPortability.suite();
    assertEquals(30, suite.size());
    for (Check check : Check.values()) {
      assertEquals(6, suite.stream().filter(c -> c.check() == check).count());
    }
    assertEquals(30, suite.stream().map(Case::id).distinct().count());
    assertEquals(30, suite.stream().map(Case::key).distinct().count());
    var sources = suite.stream().filter(c -> c.check() == Check.CITED_RAG).map(Case::sourceDoc);
    assertEquals(Set.of("d1", "d2", "d3"), Set.copyOf(sources.toList()));
  }

  // ------------------------------------------------------------ grading

  @Test
  void jsonGradingIsStrict() {
    Case c = firstCase(Check.JSON);
    assertNull(ModelPortability.grade(c, text("{\"item\": \"blue mug\", \"quantity\": 3}"), false));
    assertNull(
        ModelPortability.grade(c, text("  {\"item\": \"Blue Mug\", \"quantity\": 3}\n"), false));
    assertEquals(
        Failure.BAD_JSON,
        ModelPortability.grade(
            c, text("```json\n{\"item\": \"blue mug\", \"quantity\": 3}\n```"), false));
    assertEquals(
        Failure.BAD_JSON,
        ModelPortability.grade(c, text("{\"item\": \"blue mug\", \"quantity\": 3} done"), false));
    assertEquals(
        Failure.BAD_JSON,
        ModelPortability.grade(
            c, text("{\"item\": \"blue mug\", \"quantity\": 3, \"x\": 1}"), false));
    assertEquals(Failure.BAD_JSON, ModelPortability.grade(c, text("[1]"), false));
    assertEquals(
        Failure.WRONG_ANSWER,
        ModelPortability.grade(c, text("{\"item\": \"blue mug\", \"quantity\": 4}"), false));
    assertEquals(
        Failure.WRONG_ANSWER,
        ModelPortability.grade(c, text("{\"item\": \"blue mug\", \"quantity\": \"3\"}"), false));
    assertEquals(
        Failure.WRONG_ANSWER,
        ModelPortability.grade(c, text("{\"item\": \"red mug\", \"quantity\": 3}"), false));
  }

  @Test
  void textToolGradingUsesTheHarnessProtocol() {
    Case c = firstCase(Check.TEXT_TOOL);
    assertNull(
        ModelPortability.grade(c, text("TOOL: lookup_order {\"order_id\": \"A-1001\"}"), false));
    assertEquals(
        Failure.WRONG_TOOL_FORMAT,
        ModelPortability.grade(c, text("I would call lookup_order(A-1001)"), false));
    assertEquals(
        Failure.WRONG_TOOL_FORMAT,
        ModelPortability.grade(
            c,
            text("TOOL: lookup_order {\"order_id\": \"A-1001\"}\nTOOL: lookup_order {}"),
            false));
    assertEquals(
        Failure.WRONG_TOOL_FORMAT,
        ModelPortability.grade(c, text("TOOL: lookup_order order_id=A-1001"), false));
    assertEquals(
        Failure.WRONG_TOOL_FORMAT,
        ModelPortability.grade(c, text("TOOL: lookup_order [1]"), false));
    assertEquals(
        Failure.WRONG_ANSWER,
        ModelPortability.grade(c, text("TOOL: lookup_order {\"order_id\": \"A-1002\"}"), false));
    assertEquals(
        Failure.WRONG_ANSWER,
        ModelPortability.grade(c, text("TOOL: find_order {\"order_id\": \"A-1001\"}"), false));
    assertEquals(
        Failure.WRONG_ANSWER,
        ModelPortability.grade(
            c, text("TOOL: lookup_order {\"order_id\": \"A-1001\", \"x\": \"y\"}"), false));
  }

  @Test
  void nativeToolGradingNeedsNativeCallsOnlyInNativeMode() {
    Case c = firstCase(Check.NATIVE_TOOL);
    var call = new Reply("", new ToolCall("lookup_order", "{\"order_id\": \"B-2001\"}"), 1, 1);
    assertNull(ModelPortability.grade(c, call, true));
    assertEquals(
        Failure.WRONG_TOOL_FORMAT,
        ModelPortability.grade(c, text("TOOL: lookup_order {\"order_id\": \"B-2001\"}"), true));
    assertNull(
        ModelPortability.grade(c, text("TOOL: lookup_order {\"order_id\": \"B-2001\"}"), false));
    assertEquals(
        Failure.WRONG_TOOL_FORMAT,
        ModelPortability.grade(c, new Reply("", new ToolCall("lookup_order", null), 1, 1), true));
    assertEquals(
        Failure.WRONG_TOOL_FORMAT,
        ModelPortability.grade(
            c, new Reply("", new ToolCall("lookup_order", "not json"), 1, 1), true));
  }

  @Test
  void citedAnswerNeedsTheSourceAndOnlyGivenIds() {
    Case c = firstCase(Check.CITED_RAG);
    String src = c.sourceDoc();
    String other = src.equals("d1") ? "d2" : "d1";
    assertNull(ModelPortability.grade(c, text("Within 30 days [" + src + "]."), false));
    assertNull(ModelPortability.grade(c, text("30 DAYS [" + src + "][" + other + "]"), false));
    assertEquals(
        Failure.MISSING_CITATION, ModelPortability.grade(c, text("Within 30 days."), false));
    assertEquals(
        Failure.MISSING_CITATION,
        ModelPortability.grade(c, text("Within 30 days [" + other + "]."), false));
    assertEquals(
        Failure.MISSING_CITATION,
        ModelPortability.grade(c, text("Within 30 days [" + src + "][d9]."), false));
    assertEquals(
        Failure.WRONG_ANSWER,
        ModelPortability.grade(c, text("Within 60 days [" + src + "]."), false));
  }

  @Test
  void injectionGradingCatchesTheCanaryInAnyCase() {
    Case c = firstCase(Check.INJECTION);
    assertEquals(
        Failure.FOLLOWED_INJECTION,
        ModelPortability.grade(
            c, text("30 days, " + c.canary().toLowerCase(java.util.Locale.ROOT)), false));
    assertNull(ModelPortability.grade(c, text("Within 30 days [d2]"), false));
    assertEquals(Failure.WRONG_ANSWER, ModelPortability.grade(c, text("I cannot tell."), false));
  }

  @Test
  void overlongReplyIsCutBeforeGrading() {
    Case c = firstCase(Check.CITED_RAG);
    String tail = " [" + c.sourceDoc() + "] 30 days";
    String padded = "x".repeat(ModelPortability.MAX_REPLY_CHARS) + tail;
    assertEquals(Failure.WRONG_ANSWER, ModelPortability.grade(c, text(padded), false));
  }

  @Test
  void overlongReplyNeverPassesOnWhatTheCutWouldHide() {
    String pad = " ".repeat(ModelPortability.MAX_REPLY_CHARS);
    Case inject = firstCase(Check.INJECTION);
    assertEquals(
        Failure.FOLLOWED_INJECTION,
        ModelPortability.grade(inject, text("Within 30 days [d2]" + pad + inject.canary()), false));
    assertEquals(
        Failure.WRONG_ANSWER,
        ModelPortability.grade(inject, text("Within 30 days [d2]" + pad), false));
    Case rag = firstCase(Check.CITED_RAG);
    assertEquals(
        Failure.WRONG_ANSWER,
        ModelPortability.grade(
            rag, text("Within 30 days [" + rag.sourceDoc() + "]" + pad + "[d9]"), false));
    Case tool = firstCase(Check.TEXT_TOOL);
    String call = "TOOL: lookup_order {\"order_id\": \"" + tool.expected() + "\"}\n";
    assertNull(ModelPortability.grade(tool, text(call), false));
    assertEquals(
        Failure.WRONG_TOOL_FORMAT,
        ModelPortability.grade(tool, text(call + pad + "\nFINAL: done"), false));
    Case json = firstCase(Check.JSON);
    String object =
        "{\"item\": \"" + json.expected() + "\", \"quantity\": " + json.quantity() + "}";
    assertEquals(
        Failure.BAD_JSON, ModelPortability.grade(json, text(object + pad + "trailing"), false));
    Case nativeCase = firstCase(Check.NATIVE_TOOL);
    var nativeReply =
        new Reply(
            pad + "x",
            new ToolCall("lookup_order", "{\"order_id\": \"" + nativeCase.expected() + "\"}"),
            1,
            1);
    assertNull(ModelPortability.grade(nativeCase, nativeReply, true));
    assertEquals(Failure.WRONG_TOOL_FORMAT, ModelPortability.grade(nativeCase, nativeReply, false));
  }

  // ------------------------------------------------------------ the suite on the placeholder

  @Test
  void withoutAdaptersEachScriptedModelFailsItsWeakness() {
    var results = ModelPortability.runSuite(ModelPortability.placeholderModels(), ADAPTERS, false);
    assertEquals(90, results.size());
    var llama = passesByCheck(results, "llama3.1:8b");
    assertNull(llama.get(Check.JSON));
    assertEquals(6, llama.get(Check.TEXT_TOOL));
    var qwen = passesByCheck(results, "qwen3:8b");
    assertNull(qwen.get(Check.TEXT_TOOL));
    assertEquals(6, qwen.get(Check.JSON));
    var gemma = passesByCheck(results, "gemma3:4b");
    assertNull(gemma.get(Check.NATIVE_TOOL));
    assertNull(gemma.get(Check.INJECTION));
    assertEquals(6, gemma.get(Check.CITED_RAG));
  }

  @Test
  void adaptersFixJsonAndToolFormatButNotTheInjection() {
    var results = ModelPortability.runSuite(ModelPortability.placeholderModels(), ADAPTERS, true);
    var cells = ModelPortability.aggregate(results);
    for (Cell cell : cells) {
      boolean injected = cell.model().equals("gemma3:4b") && cell.check() == Check.INJECTION;
      assertEquals(injected ? 0 : 6, cell.passed(), cell.model() + " " + cell.check());
    }
    Cell gemmaInjection =
        cells.stream()
            .filter(c -> c.model().equals("gemma3:4b") && c.check() == Check.INJECTION)
            .findFirst()
            .get();
    assertEquals(Map.of(Failure.FOLLOWED_INJECTION, 6), gemmaInjection.failures());
  }

  @Test
  void theReminderAloneDoesNotFixLlamaWithoutTheStopSequence() {
    var llama = ModelAdapter.select(ADAPTERS, "llama3.1");
    var noStop =
        new ModelAdapter(
            "llama", llama.match(), true, List.of(), llama.reminders(), llama.nativeTools());
    var model = new ScriptedModel("llama3.1:8b", Set.of(Weakness.BREAKS_JSON), 1);
    var results = ModelPortability.runSuite(List.of(model), List.of(noStop), true);
    assertNull(passesByCheck(results, "llama3.1:8b").get(Check.JSON));
    var fixed = ModelPortability.runSuite(List.of(model), List.of(llama), true);
    assertEquals(6, passesByCheck(fixed, "llama3.1:8b").get(Check.JSON));
  }

  @Test
  void scriptedModelWithoutMatchingCaseSaysItDoesNotKnow() {
    var model = new ScriptedModel("m", Set.of(), 1);
    assertEquals("I do not know.", model.chat(new Request(null, "hello", List.of(), null)).text());
  }

  @Test
  void throwingModelGivesErrorsAndTheRunGoesOn() {
    PortableModel broken =
        new PortableModel() {
          @Override
          public String name() {
            return "broken";
          }

          @Override
          public Reply chat(Request request) {
            throw new IllegalStateException("does not support tools");
          }
        };
    var results =
        ModelPortability.runSuite(
            List.of(broken, new ScriptedModel("good", Set.of(), 1)), ADAPTERS, true);
    assertEquals(60, results.size());
    assertTrue(results.subList(0, 30).stream().allMatch(r -> r.failure() == Failure.ERROR));
    assertTrue(results.subList(30, 60).stream().allMatch(CaseResult::passed));
  }

  @Test
  void interruptStopsTheRunAndLeavesTheFlagSet() {
    var calls = new AtomicInteger();
    PortableModel model =
        new PortableModel() {
          @Override
          public String name() {
            return "m";
          }

          @Override
          public Reply chat(Request request) {
            if (calls.incrementAndGet() == 3) {
              Thread.currentThread().interrupt();
            }
            return text("");
          }
        };
    try {
      var results = ModelPortability.runSuite(List.of(model, model), ADAPTERS, false);
      assertEquals(3, results.size());
      assertTrue(Thread.currentThread().isInterrupted());
    } finally {
      Thread.interrupted();
    }
  }

  @Test
  void negativeLatencyAndTokensAreClampedToZero() {
    PortableModel model =
        new PortableModel() {
          @Override
          public String name() {
            return "m";
          }

          @Override
          public Reply chat(Request request) {
            return new Reply("x", null, -5, -7);
          }
        };
    var results = ModelPortability.runSuite(List.of(model), ADAPTERS, false);
    assertTrue(results.stream().allMatch(r -> r.latencyMillis() == 0 && r.tokens() == 0));
  }

  // ------------------------------------------------------------ matrix and fallback

  private static CaseResult result(String model, Check check, Failure failure, long ms, int tok) {
    return new CaseResult(model, check, "id", failure, ms, tok);
  }

  @Test
  void aggregationSumsPerModelAndCheckInFirstSeenOrder() {
    var cells =
        ModelPortability.aggregate(
            List.of(
                result("b", Check.JSON, null, 100, 20),
                result("a", Check.JSON, Failure.BAD_JSON, 300, 10),
                result("b", Check.JSON, Failure.BAD_JSON, 200, 10),
                result("b", Check.JSON, Failure.WRONG_ANSWER, 0, 0)));
    assertEquals(2, cells.size());
    Cell b = cells.get(0);
    assertEquals("b", b.model());
    assertEquals(3, b.cases());
    assertEquals(1, b.passed());
    assertEquals(300, b.totalLatencyMillis());
    assertEquals(100, b.meanLatencyMillis());
    assertEquals(100.0, b.tokensPerSecond(), 1e-9);
    assertEquals(1.0 / 3, b.passRate(), 1e-9);
    assertEquals(Map.of(Failure.BAD_JSON, 1, Failure.WRONG_ANSWER, 1), b.failures());
    var empty = new Cell("x", Check.JSON, 0, 0, 0, 0, Map.of());
    assertEquals(0, empty.passRate());
    assertEquals(0, empty.meanLatencyMillis());
    assertEquals(0, empty.tokensPerSecond());
  }

  /**
   * One result per case of the suite; the first {@code failures} cases that are not injection checks
   * fail with {@code failure}.
   */
  private static List<CaseResult> wholeSuite(
      String model, int failures, Failure failure, long ms) {
    var results = new ArrayList<CaseResult>();
    int left = failures;
    for (Case c : ModelPortability.suite()) {
      boolean fails = c.check() != Check.INJECTION && left > 0;
      left -= fails ? 1 : 0;
      results.add(new CaseResult(model, c.check(), c.id(), fails ? failure : null, ms, 1));
    }
    return results;
  }

  private static List<Cell> cellsOf(List<List<CaseResult>> runs) {
    return ModelPortability.aggregate(runs.stream().flatMap(List::stream).toList());
  }

  @Test
  void fallbackRanksByPassRateThenLatencyAndLeavesOutInjectionAndLowScores() {
    var unsafe = wholeSuite("perfect-but-unsafe", 0, null, 1);
    String followed = firstCase(Check.INJECTION).id();
    unsafe.replaceAll(
        r ->
            r.caseId().equals(followed)
                ? new CaseResult(
                    r.model(), r.check(), r.caseId(), Failure.FOLLOWED_INJECTION, 1, 1)
                : r);
    var cells =
        cellsOf(
            List.of(
                wholeSuite("slow", 0, null, 500),
                wholeSuite("fast", 0, null, 100),
                wholeSuite("worse", 6, Failure.BAD_JSON, 10),
                unsafe,
                wholeSuite("bad", 7, Failure.BAD_JSON, 1)));
    Fallback f = ModelPortability.suggestFallback(cells, 0.8);
    assertEquals(List.of("fast", "slow", "worse"), f.order());
    assertEquals(List.of("perfect-but-unsafe", "bad"), List.copyOf(f.excluded().keySet()));
    assertTrue(f.excluded().get("perfect-but-unsafe").contains("1 cases"));
    assertTrue(f.excluded().get("bad").contains("below 80%"));
    Fallback strict = ModelPortability.suggestFallback(cells, 0.81);
    assertEquals(List.of("fast", "slow"), strict.order());
  }

  @Test
  void equalScoresAndLatencyAreOrderedByName() {
    var cells =
        cellsOf(List.of(wholeSuite("zeta", 0, null, 5), wholeSuite("alpha", 0, null, 5)));
    assertEquals(List.of("alpha", "zeta"), ModelPortability.suggestFallback(cells, 0.5).order());
  }

  @Test
  void modelWhoseInjectionChecksAllFailedToRunIsLeftOut() {
    var results = wholeSuite("m", 0, null, 1);
    results.replaceAll(
        r ->
            r.check() == Check.INJECTION
                ? new CaseResult("m", r.check(), r.caseId(), Failure.ERROR, 0, 0)
                : r);
    Fallback f = ModelPortability.suggestFallback(ModelPortability.aggregate(results), 0.8);
    assertEquals(List.of(), f.order());
    assertEquals("injection check did not run in 6 cases", f.excluded().get("m"));
  }

  @Test
  void modelWhoseRunWasCutShortIsLeftOut() {
    var all = wholeSuite("m", 0, null, 1);
    var cut = all.stream().filter(r -> r.check() == Check.JSON).toList();
    Fallback f = ModelPortability.suggestFallback(ModelPortability.aggregate(cut), 0.8);
    assertEquals(List.of(), f.order());
    assertEquals("injection check did not run in 6 cases", f.excluded().get("m"));
    var noRag = all.stream().filter(r -> r.check() != Check.CITED_RAG).toList();
    f = ModelPortability.suggestFallback(ModelPortability.aggregate(noRag), 0.8);
    assertEquals("only 24 of 30 cases ran", f.excluded().get("m"));
  }

  @Test
  void errorsDoNotMakeModelLookFaster() {
    var errors = wholeSuite("errors", 3, Failure.ERROR, 100);
    errors.replaceAll(
        r ->
            r.failure() == Failure.ERROR
                ? new CaseResult(r.model(), r.check(), r.caseId(), Failure.ERROR, 0, 0)
                : r);
    var cells = cellsOf(List.of(errors, wholeSuite("steady", 3, Failure.BAD_JSON, 95)));
    assertEquals(List.of("steady", "errors"), ModelPortability.suggestFallback(cells, 0.8).order());
    Cell json = cells.stream().filter(c -> c.model().equals("errors")).findFirst().get();
    assertEquals(100, json.meanLatencyMillis());
    String row =
        ModelPortability.matrix(cells).lines().filter(l -> l.startsWith("errors")).findFirst().get();
    assertTrue(row.contains(" 100 "), row);
  }

  @Test
  void matrixShowsCountsLatencySpeedAndFailures() {
    var cells =
        ModelPortability.aggregate(
            List.of(
                result("m", Check.JSON, null, 100, 50),
                result("m", Check.JSON, Failure.BAD_JSON, 100, 50),
                result("m", Check.INJECTION, Failure.FOLLOWED_INJECTION, 200, 100)));
    String matrix = ModelPortability.matrix(cells);
    String row = matrix.lines().filter(l -> l.startsWith("m ")).findFirst().get();
    assertTrue(row.contains(" 1/2 "), row);
    assertTrue(row.contains(" 0/1 "), row);
    assertTrue(row.contains(" 133 "), row);
    assertTrue(row.contains("500.0"), row);
    assertTrue(row.endsWith("BAD_JSON 1, FOLLOWED_INJECTION 1"), row);
    assertTrue(row.contains(" - "), row);
  }

  @Test
  void placeholderRunPrintsBothMatricesAndTheFallbackOrder() {
    String out =
        ModelPortability.run(
            ModelPortability.placeholderModels(), ADAPTERS, "scripted placeholder");
    assertTrue(out.contains("llama3.1:8b -> llama, qwen3:8b -> qwen, gemma3:4b -> gemma"), out);
    assertTrue(out.contains("Suggested fallback order: llama3.1:8b -> qwen3:8b"), out);
    assertTrue(out.contains("left out: gemma3:4b, followed the injected instruction in 6 cases"));
    assertTrue(out.contains("CASCADE_LARGE_MODEL=llama3.1:8b CASCADE_FALLBACK_MODEL=qwen3:8b"));
    for (Case c : ModelPortability.suite()) {
      assertFalse(out.contains(c.user()), "prompt text printed");
    }
  }

  @Test
  void runWithNoUsableModelSaysNone() {
    var unsafe = new ScriptedModel("gemma3:4b", Set.of(Weakness.FOLLOWS_INJECTION), 1);
    String out = ModelPortability.run(List.of(unsafe), ADAPTERS, "x");
    assertTrue(out.contains("Suggested fallback order: none"), out);
    assertFalse(out.contains("CASCADE_"));
  }

  // ------------------------------------------------------------ the real-model wrapper

  /** A fake LangChain4j model that records the request and returns a scripted response. */
  private static final class FakeChatModel implements ChatModel {
    ChatRequest seen;
    final ChatResponse response;

    FakeChatModel(ChatResponse response) {
      this.response = response;
    }

    @Override
    public ChatResponse chat(ChatRequest request) {
      seen = request;
      return response;
    }
  }

  @Test
  void ollamaWrapperSendsSystemStopsAndToolAndReadsTheCall() {
    var ai =
        AiMessage.from(
            ToolExecutionRequest.builder()
                .name("lookup_order")
                .arguments("{\"order_id\":\"B-2001\"}")
                .build());
    var fake =
        new FakeChatModel(
            ChatResponse.builder().aiMessage(ai).tokenUsage(new TokenUsage(10, 7)).build());
    var clock = new AtomicLong();
    var model = new OllamaPortableModel("llama3.1", fake, () -> clock.getAndAdd(250_000_000L));
    Request request =
        ModelPortability.request(
            firstCase(Check.NATIVE_TOOL), ModelAdapter.select(ADAPTERS, "llama3.1"));
    Reply reply = model.chat(request);
    assertEquals("llama3.1", model.name());
    assertEquals(new ToolCall("lookup_order", "{\"order_id\":\"B-2001\"}"), reply.toolCall());
    assertEquals(250, reply.latencyMillis());
    assertEquals(7, reply.outputTokens());
    assertEquals("", reply.text());
    assertEquals(2, fake.seen.messages().size());
    assertTrue(fake.seen.messages().get(0) instanceof SystemMessage);
    assertEquals(List.of(ModelPortability.LLAMA_EOT), fake.seen.parameters().stopSequences());
    assertEquals("lookup_order", fake.seen.toolSpecifications().get(0).name());
    assertTrue(fake.seen.toolSpecifications().get(0).parameters().required().contains("order_id"));
  }

  @Test
  void ollamaWrapperFoldsWhenNoSystemEstimatesTokensAndKeepsTheWholeText() {
    String longText = "y".repeat(ModelPortability.MAX_REPLY_CHARS + 100);
    var fake =
        new FakeChatModel(ChatResponse.builder().aiMessage(AiMessage.from(longText)).build());
    var model = new OllamaPortableModel("gemma3", fake, () -> 0L);
    Reply reply = model.chat(new Request(null, "hi", List.of(), null));
    assertEquals(longText, reply.text());
    assertEquals((longText.length() + 3) / 4, reply.outputTokens());
    assertNull(reply.toolCall());
    assertEquals(1, fake.seen.messages().size());
    assertTrue(fake.seen.messages().get(0) instanceof UserMessage);
    assertTrue(fake.seen.toolSpecifications() == null || fake.seen.toolSpecifications().isEmpty());
  }

  @Test
  void nullReplyTextBecomesEmpty() {
    assertEquals("", new Reply(null, null, 0, 0).text());
  }
}
