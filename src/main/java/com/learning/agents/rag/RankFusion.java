package com.learning.agents.rag;

import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Merging several rankings of the same ids into one. Shared by the samples that search more than
 * once per question (hybrid search, multi-query, step-back), so they fuse the same way.
 */
public final class RankFusion {

  /** RRF's usual damping constant, from the original paper; keeps the top ranks from dominating. */
  public static final int DEFAULT_K = 60;

  private RankFusion() {}

  /**
   * Reciprocal rank fusion: each id scores the sum over rankings of {@code 1 / (k + rank)}, ranks
   * counted from 1, and a ranking that lacks an id adds nothing. Ties go to the id that sorts
   * first, so the result is deterministic.
   *
   * @throws IllegalArgumentException if {@code k} is negative, which would make a top rank score
   *     infinite or negative
   */
  public static List<String> rrf(List<List<String>> rankings, int k) {
    if (k < 0) {
      throw new IllegalArgumentException("k must be >= 0: " + k);
    }
    var scores = new HashMap<String, Double>();
    for (List<String> ranking : rankings) {
      for (int i = 0; i < ranking.size(); i++) {
        scores.merge(ranking.get(i), 1.0 / (k + i + 1), Double::sum);
      }
    }
    return scores.entrySet().stream()
        .sorted(
            Comparator.comparing(Map.Entry<String, Double>::getValue)
                .reversed()
                .thenComparing(Map.Entry::getKey))
        .map(Map.Entry::getKey)
        .toList();
  }
}
