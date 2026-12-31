package com.learning.agents.llm;

import com.learning.agents.OllamaConfig;
import dev.langchain4j.model.embedding.EmbeddingModel;
import java.time.Duration;
import java.util.Locale;
import java.util.function.Function;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Chooses the LLM for a sample: the sample's scripted placeholder, or a real Ollama model.
 *
 * <p>Every sample is written against a plain {@code Function<String, String>} (prompt in, reply
 * out), so moving from the placeholder to a real model is a configuration change, not a code
 * change. The environment variable {@value #ENV} picks the backend:
 *
 * <ul>
 *   <li>unset, blank or {@code placeholder}: the scripted replies (no server needed)
 *   <li>{@code ollama}: {@link OllamaConfig#chatModel()}, so {@code OLLAMA_BASE_URL} and {@code
 *       OLLAMA_MODEL} apply (for example {@code OLLAMA_MODEL=gemma3})
 * </ul>
 */
public final class LlmProvider {

  public static final String ENV = "LLM_BACKEND";

  private static final Logger log = LoggerFactory.getLogger(LlmProvider.class);

  private LlmProvider() {}

  /**
   * A sample's deadline for model calls: {@code ollama} when {@code backend} (the value of {@value
   * #ENV}) names Ollama, where a call takes far longer than a scripted reply, else {@code
   * placeholder}.
   */
  public static Duration timeoutFor(String backend, Duration placeholder, Duration ollama) {
    return backend != null && backend.strip().equalsIgnoreCase("ollama") ? ollama : placeholder;
  }

  /** Returns the backend named by {@value #ENV}, falling back to {@code placeholder}. */
  public static Function<String, String> resolve(Function<String, String> placeholder) {
    return resolve(
        System.getenv(ENV),
        placeholder,
        () -> {
          log.info("Chat model: {}", OllamaConfig.modelName());
          return OllamaConfig.chatModel()::chat;
        });
  }

  /**
   * Like {@link #resolve(Function)}, but with a custom Ollama factory, for samples that use several
   * models (for example a small and a large one, each from its own environment variable).
   */
  public static Function<String, String> resolve(
      Function<String, String> placeholder, Supplier<Function<String, String>> ollama) {
    return resolve(System.getenv(ENV), placeholder, ollama);
  }

  /**
   * Picks {@code placeholder} or the Ollama-backed value, given the backend name; package-private
   * so it can be tested.
   *
   * @throws IllegalArgumentException if {@code backend} is not a known name
   */
  static <T> T resolve(String backend, T placeholder, Supplier<T> ollama) {
    String name =
        backend == null || backend.isBlank()
            ? "placeholder"
            : backend.strip().toLowerCase(Locale.ROOT);
    return switch (name) {
      case "placeholder" -> {
        log.info("Using the placeholder model. Set {}=ollama to call a real model.", ENV);
        yield placeholder;
      }
      case "ollama" -> {
        log.info("Using Ollama at {}", OllamaConfig.baseUrl());
        yield ollama.get();
      }
      default ->
          throw new IllegalArgumentException(
              "Unknown %s '%s'. Use 'placeholder' or 'ollama'.".formatted(ENV, backend));
    };
  }

  /**
   * Picks {@code placeholder} or the value {@code ollama} builds, by {@value #ENV}, for samples
   * whose model isn't a {@code Function<String, String>} (for example one that also takes an
   * image). {@code ollama} is called only when the Ollama backend is chosen.
   *
   * @throws IllegalArgumentException if {@value #ENV} names an unknown backend
   */
  public static <T> T resolveBackend(T placeholder, Supplier<T> ollama) {
    return resolve(System.getenv(ENV), placeholder, ollama);
  }

  /**
   * Returns the embedding model for the backend named by {@value #ENV}: {@code placeholder}
   * (usually a {@link HashingEmbeddingModel}), or {@link OllamaConfig#embeddingModel()} when it is
   * {@code ollama}.
   */
  public static EmbeddingModel resolveEmbeddings(EmbeddingModel placeholder) {
    return resolve(
        System.getenv(ENV),
        placeholder,
        () -> {
          log.info("Embedding model: {}", OllamaConfig.embeddingModelName());
          return OllamaConfig.embeddingModel();
        });
  }

  /**
   * Returns the streaming model for the backend named by {@value #ENV}: {@code placeholder}, or
   * Ollama streaming.
   */
  public static StreamingLlm resolveStreaming(StreamingLlm placeholder) {
    return resolve(
        System.getenv(ENV),
        placeholder,
        () -> {
          log.info("Streaming chat model: {}", OllamaConfig.modelName());
          return new OllamaStreamingLlm(OllamaConfig.streamingChatModel());
        });
  }
}
