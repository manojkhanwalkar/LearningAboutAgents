package com.learning.agents;

import dev.langchain4j.http.client.HttpClientBuilder;
import dev.langchain4j.http.client.HttpClientBuilderLoader;
import dev.langchain4j.model.chat.request.ResponseFormat;
import dev.langchain4j.model.chat.request.ResponseFormatType;
import dev.langchain4j.model.chat.request.json.JsonSchema;
import dev.langchain4j.model.ollama.OllamaChatModel;
import dev.langchain4j.model.ollama.OllamaEmbeddingModel;
import dev.langchain4j.model.ollama.OllamaStreamingChatModel;
import java.time.Duration;

/**
 * Central place for building Ollama-backed models.
 *
 * <p>Settings come from environment variables so examples run unchanged on any machine:
 *
 * <ul>
 *   <li>{@code OLLAMA_BASE_URL} – default {@value #DEFAULT_BASE_URL}
 *   <li>{@code OLLAMA_MODEL} – default {@value #DEFAULT_MODEL} (must support tool calling for
 *       {@code ToolCallingAgent})
 *   <li>{@code OLLAMA_EMBEDDING_MODEL} – default {@value #DEFAULT_EMBEDDING_MODEL}, used by the
 *       embedding samples
 *   <li>{@code OLLAMA_VISION_MODEL} – default {@value #DEFAULT_VISION_MODEL}, a model that accepts
 *       images, used by {@code VisionAgent}
 * </ul>
 */
public final class OllamaConfig {

  public static final String DEFAULT_BASE_URL = "http://localhost:11434";
  public static final String DEFAULT_MODEL = "llama3.1";
  public static final String DEFAULT_EMBEDDING_MODEL = "nomic-embed-text";

  /** Accepts images in its 4B and larger sizes; {@code llava} also works. */
  public static final String DEFAULT_VISION_MODEL = "gemma3";

  /**
   * How long to wait for a connection to Ollama; separate from the reply timeouts, which must allow
   * slow generation.
   */
  static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);

  /** The most one chat call may take. */
  public static final Duration CHAT_TIMEOUT = Duration.ofMinutes(2);

  static final Duration EMBEDDING_TIMEOUT = Duration.ofMinutes(1);

  private OllamaConfig() {}

  /** Returns the Ollama server URL from {@code OLLAMA_BASE_URL}, or the default. */
  public static String baseUrl() {
    return env("OLLAMA_BASE_URL", DEFAULT_BASE_URL);
  }

  /** Returns the chat model name from {@code OLLAMA_MODEL}, or the default. */
  public static String modelName() {
    return env("OLLAMA_MODEL", DEFAULT_MODEL);
  }

  /**
   * The model named by {@code envVar}, or {@link #modelName()} when it is unset or blank, for
   * samples that let each role pick its own model (e.g. {@code CASCADE_SMALL_MODEL}).
   */
  public static String modelName(String envVar) {
    return env(envVar, modelName());
  }

  /** Returns the embedding model name from {@code OLLAMA_EMBEDDING_MODEL}, or the default. */
  public static String embeddingModelName() {
    return env("OLLAMA_EMBEDDING_MODEL", DEFAULT_EMBEDDING_MODEL);
  }

  /** Returns the vision model name from {@code OLLAMA_VISION_MODEL}, or the default. */
  public static String visionModelName() {
    return env("OLLAMA_VISION_MODEL", DEFAULT_VISION_MODEL);
  }

  /** Builds a chat model that accepts images, for {@link #visionModelName()}. */
  public static OllamaChatModel visionModel() {
    return chatModel(visionModelName());
  }

  /** Builds the chat model for {@link #modelName()}. */
  public static OllamaChatModel chatModel() {
    return chatModel(modelName());
  }

  /**
   * A chat model like {@link #chatModel()} but for a named model, for samples that use more than
   * one.
   */
  public static OllamaChatModel chatModel(String modelName) {
    return chatModel(modelName, null);
  }

  /**
   * A chat model for a named model with its own retry count. Pass {@code 0} when the caller retries
   * itself, so a failing call isn't retried by two layers at once; {@code null} keeps LangChain4j's
   * default.
   */
  public static OllamaChatModel chatModel(String modelName, Integer maxRetries) {
    return OllamaChatModel.builder()
        .baseUrl(baseUrl())
        .modelName(modelName)
        .maxRetries(maxRetries)
        .temperature(0.2)
        .httpClientBuilder(http(CHAT_TIMEOUT))
        .logRequests(false)
        .logResponses(false)
        .build();
  }

  /**
   * A chat model with no retries and explicit sampling options, for samples that measure run-to-run
   * variation: {@code temperature} and {@code seed} go to Ollama as the {@code temperature} and
   * {@code seed} options. A {@code null} seed leaves the server's sampling unseeded.
   *
   * @throws IllegalArgumentException if {@code temperature} is negative or not a number
   */
  public static OllamaChatModel chatModelWithSampling(
      String modelName, double temperature, Integer seed) {
    if (Double.isNaN(temperature) || temperature < 0) {
      throw new IllegalArgumentException("temperature must be >= 0: " + temperature);
    }
    return OllamaChatModel.builder()
        .baseUrl(baseUrl())
        .modelName(modelName)
        .maxRetries(0)
        .temperature(temperature)
        .seed(seed)
        .httpClientBuilder(http(CHAT_TIMEOUT))
        .logRequests(false)
        .logResponses(false)
        .build();
  }

  /**
   * A chat model like {@link #chatModel(String, Integer)} with no retries and an explicit context
   * window: {@code numCtx} goes to Ollama as the {@code num_ctx} option (the builder's {@code
   * numCtx}) and replaces the server's default for this model's requests.
   *
   * @throws IllegalArgumentException if {@code numCtx} is not positive
   */
  public static OllamaChatModel chatModelWithContext(String modelName, int numCtx) {
    if (numCtx <= 0) {
      throw new IllegalArgumentException("numCtx must be > 0: " + numCtx);
    }
    return OllamaChatModel.builder()
        .baseUrl(baseUrl())
        .modelName(modelName)
        .maxRetries(0)
        .numCtx(numCtx)
        .temperature(0.2)
        .httpClientBuilder(http(CHAT_TIMEOUT))
        .logRequests(false)
        .logResponses(false)
        .build();
  }

  /**
   * A chat model with Ollama's native thinking mode on: the model reasons first and the server
   * returns that reasoning separately from the answer ({@code think} and {@code returnThinking}).
   * The model is named by {@code THINKING_MODEL}, or {@link #modelName()} when it is unset; it must
   * be one that supports thinking (for example {@code qwen3}), or the server rejects the call.
   */
  public static OllamaChatModel thinkingModel() {
    return OllamaChatModel.builder()
        .baseUrl(baseUrl())
        .modelName(modelName("THINKING_MODEL"))
        .think(true)
        .returnThinking(true)
        .temperature(0.2)
        .httpClientBuilder(http(CHAT_TIMEOUT))
        .logRequests(false)
        .logResponses(false)
        .build();
  }

  /**
   * A chat model whose generation is constrained to {@code schema} (Ollama's structured outputs,
   * through {@code responseFormat}). It has the same settings as {@link #chatModel(String)}. The
   * schema classes carry types, enums, {@code required} and {@code additionalProperties}, not
   * integer ranges or string lengths, so the reply still has to be validated in code. A server or
   * model that does not support the option fails when the model is called, not when it is built.
   */
  public static OllamaChatModel schemaModel(String modelName, JsonSchema schema) {
    return OllamaChatModel.builder()
        .baseUrl(baseUrl())
        .modelName(modelName)
        .temperature(0.2)
        .responseFormat(
            ResponseFormat.builder().type(ResponseFormatType.JSON).jsonSchema(schema).build())
        .httpClientBuilder(http(CHAT_TIMEOUT))
        .logRequests(false)
        .logResponses(false)
        .build();
  }

  /**
   * A streaming chat model with the same settings as {@link #chatModel()}, for samples that print
   * tokens as they arrive.
   */
  public static OllamaStreamingChatModel streamingChatModel() {
    return OllamaStreamingChatModel.builder()
        .baseUrl(baseUrl())
        .modelName(modelName())
        .temperature(0.2)
        .httpClientBuilder(http(CHAT_TIMEOUT))
        .build();
  }

  /**
   * The embedding model the embedding samples (RAG, memory) use when {@code LLM_BACKEND=ollama}.
   */
  public static OllamaEmbeddingModel embeddingModel() {
    return OllamaEmbeddingModel.builder()
        .baseUrl(baseUrl())
        .modelName(embeddingModelName())
        .httpClientBuilder(http(EMBEDDING_TIMEOUT))
        .build();
  }

  /**
   * An HTTP client with a short connect timeout and a long read timeout. LangChain4j's {@code
   * timeout(...)} builder option sets both to the same value, so an unreachable host would hold
   * every attempt (three, with the default retries) for the full reply time instead of failing in
   * seconds.
   */
  private static HttpClientBuilder http(Duration readTimeout) {
    return HttpClientBuilderLoader.loadHttpClientBuilder()
        .connectTimeout(CONNECT_TIMEOUT)
        .readTimeout(readTimeout);
  }

  private static String env(String name, String defaultValue) {
    return orDefault(System.getenv(name), defaultValue);
  }

  /**
   * {@code value}, or {@code defaultValue} when it is null or blank: an empty variable means "not
   * set".
   */
  static String orDefault(String value, String defaultValue) {
    return value == null || value.isBlank() ? defaultValue : value;
  }
}
