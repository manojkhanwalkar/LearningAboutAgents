package com.learning.agents;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.learning.agents.llm.JsonSpec;
import dev.langchain4j.model.chat.request.ResponseFormatType;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Building an Ollama client opens no connection, so the factories can be checked without a server.
 */
class OllamaConfigTest {

  @Test
  void settingsFallBackToDefaultsAndAreNeverBlank() {
    assertFalse(OllamaConfig.baseUrl().isBlank());
    assertFalse(OllamaConfig.modelName().isBlank());
    assertFalse(OllamaConfig.embeddingModelName().isBlank());
    assertFalse(OllamaConfig.visionModelName().isBlank());
    if (System.getenv("OLLAMA_EMBEDDING_MODEL") == null) {
      assertEquals(OllamaConfig.DEFAULT_EMBEDDING_MODEL, OllamaConfig.embeddingModelName());
    }
  }

  @Test
  void blankOrMissingVariablesFallBackToTheDefault() {
    assertEquals("d", OllamaConfig.orDefault(null, "d"));
    assertEquals("d", OllamaConfig.orDefault("  ", "d"));
    assertEquals("gemma3", OllamaConfig.orDefault("gemma3", "d"));
    assertEquals(
        OllamaConfig.modelName(), OllamaConfig.modelName("LEARNING_AGENTS_UNSET_MODEL_VARIABLE"));
  }

  @Test
  void factoriesBuildClientsWithoutConnecting() {
    assertNotNull(OllamaConfig.chatModel());
    assertNotNull(OllamaConfig.chatModel("gemma3"));
    assertNotNull(OllamaConfig.embeddingModel());
    assertNotNull(OllamaConfig.visionModel());
  }

  @Test
  void thinkingModelBuildsWithoutConnecting() {
    assertNotNull(OllamaConfig.thinkingModel());
  }

  @Test
  void schemaModelCarriesTheSchemaAsItsResponseFormatWithoutConnecting() {
    var spec =
        JsonSpec.object()
            .required("category", new JsonSpec.OneOf(List.of("billing", "bug")))
            .required("priority", new JsonSpec.Int(1, 5))
            .build();
    var schema = spec.toLangChain4j("ticket");

    var model = OllamaConfig.schemaModel("gemma3", schema);

    var format = model.defaultRequestParameters().responseFormat();
    assertEquals(ResponseFormatType.JSON, format.type());
    assertEquals(schema, format.jsonSchema());
    assertEquals("ticket", format.jsonSchema().name());
    // The plain chat model has no response format, so the option is what schemaModel adds.
    assertNull(OllamaConfig.chatModel("gemma3").defaultRequestParameters().responseFormat());
  }

  @Test
  void connectingFailsFastWhileReplyingMayTakeLong() throws Exception {
    // LangChain4j's builder timeout(...) sets the connect timeout too, so an unreachable host would
    // hold each of
    // the three attempts for the full reply timeout. Connecting gets its own short limit instead.
    Map<Object, Duration> replyTimeouts =
        Map.of(
            OllamaConfig.chatModel(), OllamaConfig.CHAT_TIMEOUT,
            OllamaConfig.streamingChatModel(), OllamaConfig.CHAT_TIMEOUT,
            OllamaConfig.embeddingModel(), OllamaConfig.EMBEDDING_TIMEOUT);
    for (var entry : replyTimeouts.entrySet()) {
      String name = entry.getKey().getClass().getSimpleName();
      HttpClient http = find(entry.getKey(), HttpClient.class).orElseThrow();
      assertEquals(Optional.of(OllamaConfig.CONNECT_TIMEOUT), http.connectTimeout(), name);
      assertEquals(
          entry.getValue(),
          find(entry.getKey(), Duration.class).orElseThrow(),
          name); // the read timeout
    }
  }

  /**
   * Finds the first value of {@code type} reachable through the fields of LangChain4j's own
   * objects.
   */
  private static <T> Optional<T> find(Object root, Class<T> type) throws IllegalAccessException {
    Set<Object> seen = Collections.newSetFromMap(new IdentityHashMap<>());
    var queue = new ArrayDeque<>(java.util.List.of(root));
    while (!queue.isEmpty()) {
      Object current = queue.poll();
      if (!seen.add(current)) {
        continue;
      }
      for (Class<?> c = current.getClass();
          c != null && c.getName().startsWith("dev.langchain4j.");
          c = c.getSuperclass()) {
        for (Field field : c.getDeclaredFields()) {
          if (Modifier.isStatic(field.getModifiers()) || field.getType().isPrimitive()) {
            continue;
          }
          field.setAccessible(true);
          Object value = field.get(current);
          if (type.isInstance(value)) {
            return Optional.of(type.cast(value));
          }
          if (value != null && value.getClass().getName().startsWith("dev.langchain4j.")) {
            queue.add(value);
          }
        }
      }
    }
    return Optional.empty();
  }
}
