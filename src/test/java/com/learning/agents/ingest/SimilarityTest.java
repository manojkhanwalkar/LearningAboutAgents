package com.learning.agents.ingest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import org.junit.jupiter.api.Test;

class SimilarityTest {

  @Test
  void normalizingFoldsCaseAndPunctuation() {
    assertEquals("hello world 42", Similarity.normalize("  Hello,   WORLD! 42 "));
    assertEquals(
        Similarity.hash(Similarity.normalize("A b")),
        Similarity.hash(Similarity.normalize("a, B.")));
  }

  @Test
  void shinglesAreWordWindows() {
    assertEquals(Set.of("a b c", "b c d"), Similarity.shingles("a b c d"));
    assertEquals(Set.of("a b"), Similarity.shingles("a b"));
    assertTrue(Similarity.shingles("").isEmpty());
  }

  @Test
  void jaccardIsTheShareInCommon() {
    assertEquals(1.0, Similarity.jaccard(Set.of("a"), Set.of("a")));
    assertEquals(0.0, Similarity.jaccard(Set.of(), Set.of()));
    assertEquals(0.4, Similarity.jaccard(Set.of("a", "b", "c"), Set.of("b", "c", "d", "e")), 1e-9);
  }
}
