package com.learning.agents.llm;

import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.output.Response;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * A placeholder embedding model that knows a little about meaning. Words map to a handful of
 * concepts, so "refund", "money back" and "reimburse" land close together, which {@link
 * HashingEmbeddingModel} (shared words only) can't show. Words outside every concept count toward a
 * shared "other" dimension and, optionally, toward hashed word dimensions, so exact terms still
 * match.
 *
 * <p>Real embedding models do this across thousands of learned dimensions; this one is just enough
 * for the retrieval samples to behave like retrieval without Ollama. Stateless and thread-safe.
 */
public final class ConceptEmbeddingModel implements EmbeddingModel {

  /** Weight of a word outside every concept on the "other" dimension. */
  static final float OTHER_WEIGHT = 0.2f;

  private final List<Set<String>> concepts;
  private final int wordDimensions;
  private final float wordWeight;

  /**
   * Creates a model over {@code concepts} (each a set of lower-case words that mean roughly the
   * same thing) with no word dimensions: only concepts and "other".
   */
  public ConceptEmbeddingModel(List<Set<String>> concepts) {
    this(concepts, 0, 0f);
  }

  /**
   * Creates a model over {@code concepts} plus {@code wordDimensions} hashed word dimensions, where
   * each word (stop words dropped, as in {@link HashingEmbeddingModel}) adds {@code wordWeight}.
   * The concept sets are copied and lower-cased, so later changes to them have no effect.
   */
  public ConceptEmbeddingModel(List<Set<String>> concepts, int wordDimensions, float wordWeight) {
    if (wordDimensions < 0 || !(wordWeight >= 0)) {
      throw new IllegalArgumentException("word dimensions and weight must not be negative");
    }
    this.concepts =
        concepts.stream()
            .map(set ->
                set.stream()
                    .map(w -> w.toLowerCase(Locale.ROOT))
                    .collect(Collectors.toUnmodifiableSet()))
            .toList();
    this.wordDimensions = wordDimensions;
    this.wordWeight = wordWeight;
  }

  @Override
  public Response<List<Embedding>> embedAll(List<TextSegment> segments) {
    return Response.from(segments.stream().map(s -> embedText(s.text())).toList());
  }

  @Override
  public int dimension() {
    return concepts.size() + 1 + wordDimensions;
  }

  /**
   * Embeds {@code text}: one count per concept, {@link #OTHER_WEIGHT} per word outside every
   * concept, and the hashed word dimensions; scaled to unit length. Text with no words embeds as
   * the pure "other" direction, so it is never a zero vector.
   */
  public Embedding embedText(String text) {
    int other = concepts.size();
    float[] v = new float[dimension()];
    for (String word : text.toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{N}]+", -1)) {
      if (word.isEmpty()) {
        continue;
      }
      boolean known = false;
      for (int c = 0; c < concepts.size(); c++) {
        if (concepts.get(c).contains(word)) {
          v[c] += 1f;
          known = true;
        }
      }
      if (!known) {
        v[other] += OTHER_WEIGHT;
      }
    }
    if (wordDimensions > 0) {
      for (String word : HashingEmbeddingModel.words(text)) {
        int hash = word.hashCode();
        v[other + 1 + Math.floorMod(hash, wordDimensions)] +=
            ((hash >>> 16) & 1) == 0 ? wordWeight : -wordWeight;
      }
    }
    double norm = 0;
    for (float x : v) {
      norm += x * x;
    }
    if (norm == 0) {
      v[other] = 1f;
      return Embedding.from(v);
    }
    float scale = (float) (1 / Math.sqrt(norm));
    for (int i = 0; i < v.length; i++) {
      v[i] *= scale;
    }
    return Embedding.from(v);
  }
}
