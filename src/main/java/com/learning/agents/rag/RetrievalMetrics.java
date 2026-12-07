package com.learning.agents.rag;

import java.util.Collection;
import java.util.List;

/**
 * Ranking metrics for labelled retrieval: recall@k and reciprocal rank. Shared by the retrieval
 * samples, so every chapter reports the same numbers the same way.
 */
public final class RetrievalMetrics {

  private RetrievalMetrics() {}

  /**
   * The share of {@code relevant} ids among the first {@code k} of {@code ranking}; 1 when nothing
   * is relevant, since there was nothing to miss.
   */
  public static double recallAt(int k, List<String> ranking, Collection<String> relevant) {
    if (relevant.isEmpty()) {
      return 1.0;
    }
    long found = ranking.stream().limit(k).distinct().filter(relevant::contains).count();
    return found / (double) relevant.size();
  }

  /** 1 / the rank of the first relevant id (ranks from 1), or 0 when none is ranked. */
  public static double reciprocalRank(List<String> ranking, Collection<String> relevant) {
    for (int i = 0; i < ranking.size(); i++) {
      if (relevant.contains(ranking.get(i))) {
        return 1.0 / (i + 1);
      }
    }
    return 0.0;
  }
}
