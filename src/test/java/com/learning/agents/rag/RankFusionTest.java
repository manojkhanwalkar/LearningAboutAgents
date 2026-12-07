package com.learning.agents.rag;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import org.junit.jupiter.api.Test;

class RankFusionTest {

  @Test
  void rrfOrdersBySummedReciprocalRanks() {
    var fused = RankFusion.rrf(List.of(List.of("a", "b", "c"), List.of("b", "c", "a")), 60);

    // b: 1/62 + 1/61; a: 1/61 + 1/63; c: 1/63 + 1/62
    assertEquals(List.of("b", "a", "c"), fused);
  }

  @Test
  void documentInOnlyOneListStillCountsButLessThanOneInBoth() {
    var fused = RankFusion.rrf(List.of(List.of("solo", "both"), List.of("both")), 60);

    assertEquals(List.of("both", "solo"), fused);
    assertEquals(List.of(), RankFusion.rrf(List.of(List.of(), List.of()), 60));
  }

  @Test
  void tiesGoToTheIdThatSortsFirst() {
    var fused = RankFusion.rrf(List.of(List.of("zeta"), List.of("alpha")), 60);

    assertEquals(List.of("alpha", "zeta"), fused);
  }

  @Test
  void dampingDecidesBetweenOneTopRankAndAgreementLowerDown() {
    // y is second in one list and third in the other; x and z are each first in one list only.
    var rankings = List.of(List.of("x", "y"), List.of("z", "w", "y"));

    // K = 60: y = 1/62 + 1/63 beats x = z = 1/61, so agreement wins.
    assertEquals(List.of("y", "x", "z", "w"), RankFusion.rrf(rankings, 60));
    // K = 0: x = z = 1 beat y = 1/2 + 1/3, so a single top rank wins.
    assertEquals(List.of("x", "z", "y", "w"), RankFusion.rrf(rankings, 0));
  }

  @Test
  void negativeDampingIsRejected() {
    var rankings = List.of(List.of("a", "b"), List.of("b"));

    assertThrows(IllegalArgumentException.class, () -> RankFusion.rrf(rankings, -1));
    assertEquals(List.of("b", "a"), RankFusion.rrf(rankings, 0));
  }

  @Test
  void hybridSearchUsesTheSharedDefault() {
    assertEquals(RankFusion.DEFAULT_K, HybridSearchRag.RRF_K);
  }
}
