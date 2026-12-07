package com.learning.agents.rag;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.learning.agents.MainRunner;
import com.learning.agents.rag.ChunkingLab.Chunk;
import com.learning.agents.rag.ChunkingLab.FixedSizeChunker;
import com.learning.agents.rag.ChunkingLab.Index;
import com.learning.agents.rag.ChunkingLab.ParentChildChunker;
import com.learning.agents.rag.ChunkingLab.RecursiveChunker;
import com.learning.agents.rag.ChunkingLab.SentenceWindowChunker;
import com.learning.agents.rag.Corpus.Doc;
import java.util.List;
import org.junit.jupiter.api.Test;

class ChunkingLabTest {

  private static final Corpus CORPUS = Corpus.load();

  private static final Doc DOC =
      new Doc(
          "d",
          "t",
          "2026-01-01",
          "none",
          "global",
          "public",
          """
          ## First
          One two three. Four five six.

          ## Second
          Seven eight nine. Ten eleven twelve. Thirteen fourteen.\
          """);

  private static Index index(ChunkingLab.Chunker chunker) {
    return new Index(chunker, Corpus.embeddingModel(), CORPUS.docs());
  }

  @Test
  void fixedSizeChunksOverlapAndLoseNoCharacters() {
    var chunks = new FixedSizeChunker(30, 10).chunk(DOC);

    for (int i = 0; i + 1 < chunks.size(); i++) {
      String a = chunks.get(i).text();
      String b = chunks.get(i + 1).text();
      assertEquals(30, a.length());
      assertEquals(a.substring(20), b.substring(0, 10), "10-character overlap");
    }
    var rebuilt = new StringBuilder(chunks.getFirst().text());
    chunks.stream().skip(1).forEach(c -> rebuilt.append(c.text().substring(10)));
    assertEquals(DOC.body(), rebuilt.toString());
    assertThrows(IllegalArgumentException.class, () -> new FixedSizeChunker(10, 10));
  }

  @Test
  void recursiveChunksStayUnderMaxAndKeepEveryWord() {
    var chunks = new RecursiveChunker(30).chunk(DOC);

    assertTrue(chunks.stream().allMatch(c -> c.text().length() <= 30), chunks.toString());
    String words = String.join(" ", chunks.stream().map(Chunk::text).toList());
    assertEquals(
        DOC.body().replaceAll("\\s+", " "), words.replaceAll("\\s+", " "), "no lost characters");
  }

  @Test
  void recursiveSplitsOverlongSentencesByWords() {
    var longDoc =
        new Doc("x", "t", "d", "p", "r", "a", "alpha beta gamma delta epsilon zeta eta theta");

    var chunks = new RecursiveChunker(12).chunk(longDoc);

    assertTrue(chunks.size() > 1);
    assertTrue(chunks.stream().allMatch(c -> c.text().length() <= 12));
  }

  @Test
  void sentenceWindowKeepsNeighbours() {
    var chunks = new SentenceWindowChunker(1).chunk(DOC);

    var middle =
        chunks.stream()
            .filter(c -> c.text().equals("Ten eleven twelve."))
            .findFirst()
            .orElseThrow();
    assertEquals("Seven eight nine. Ten eleven twelve. Thirteen fourteen.", middle.context());
    assertEquals("## First One two three.", chunks.getFirst().context());
  }

  @Test
  void parentChildSearchesSentencesButReturnsTheSection() {
    var chunks = new ParentChildChunker().chunk(DOC);

    var ten =
        chunks.stream()
            .filter(c -> c.text().equals("Ten eleven twelve."))
            .findFirst()
            .orElseThrow();
    assertEquals(
        "## Second\nSeven eight nine. Ten eleven twelve. Thirteen fourteen.", ten.context());
    assertTrue(ten.id().startsWith("d#p1."), "parent id kept in the chunk id");
    assertEquals(2, ChunkingLab.sections(DOC.body()).size());
  }

  @Test
  void boundaryQuestionIsCutByFixedSizeButFoundByParentChild() {
    var fixed = index(new FixedSizeChunker(ChunkingLab.FIXED_SIZE, ChunkingLab.FIXED_OVERLAP));
    var parentChild = index(new ParentChildChunker());

    assertTrue(ChunkingLab.boundaryView(fixed).startsWith("CUT:"));
    assertTrue(ChunkingLab.boundaryView(parentChild).startsWith("complete:"));
    assertFalse(
        ChunkingLab.answerAt(
            ChunkingLab.TOP,
            fixed.search(ChunkingLab.BOUNDARY_QUESTION, ChunkingLab.CANDIDATES),
            ChunkingLab.BOUNDARY_ANSWER));
    assertTrue(
        ChunkingLab.answerAt(
            ChunkingLab.TOP,
            parentChild.search(ChunkingLab.BOUNDARY_QUESTION, ChunkingLab.CANDIDATES),
            ChunkingLab.BOUNDARY_ANSWER));
  }

  @Test
  void scoresReportEveryStrategy() {
    var scores =
        ChunkingLab.strategies().stream()
            .map(c -> ChunkingLab.score(index(c), CORPUS.queries()))
            .toList();

    assertEquals(4, scores.size());
    var fixed = scores.get(0);
    var recursive = scores.get(1);
    assertTrue(recursive.answerAt3() > fixed.answerAt3(), scores.toString());
    assertTrue(scores.stream().allMatch(s -> s.recallAt3() >= 0.9), scores.toString());
  }

  @Test
  void metricsOnHandMadeRankings() {
    assertEquals(1.0, RetrievalMetrics.recallAt(3, List.of("x", "a", "y"), List.of("a")));
    assertEquals(0.5, RetrievalMetrics.recallAt(3, List.of("a", "a", "x"), List.of("a", "b")));
    assertEquals(1.0, RetrievalMetrics.recallAt(3, List.of(), List.of()));
    assertEquals(0.5, RetrievalMetrics.reciprocalRank(List.of("x", "a"), List.of("a")));
    assertEquals(0.0, RetrievalMetrics.reciprocalRank(List.of("x"), List.of("a")));
    assertEquals(
        List.of("a", "b"),
        ChunkingLab.docRanking(
            List.of(
                new Chunk("1", "a", "", ""),
                new Chunk("2", "a", "", ""),
                new Chunk("3", "b", "", ""))));
  }

  @Test
  void recallCountsRepeatedRelevantIdsOnce() {
    assertEquals(1.0, RetrievalMetrics.recallAt(3, List.of("a"), List.of("a", "a")));
  }

  @Test
  void chunkerSettingsAndEmptyQueriesAreRejected() {
    assertThrows(IllegalArgumentException.class, () -> new RecursiveChunker(0));
    assertThrows(IllegalArgumentException.class, () -> new SentenceWindowChunker(-1));
    assertThrows(
        IllegalArgumentException.class,
        () -> ChunkingLab.score(index(new ParentChildChunker()), List.of()));
  }

  @Test
  void boundaryViewLooksOnlyAtTheTopContextsAndIgnoresCase() {
    String complete = "Refunded pro rata: the rest, MINUS A 10 PERCENT EARLY-TERMINATION FEE.";
    var other = new Chunk("o", "x", "", "unrelated");
    var hit = new Chunk("h", "p-refunds", "", complete);

    assertTrue(ChunkingLab.boundaryView(List.of(other, hit)).startsWith("complete:"));
    assertEquals("not in the top 3", ChunkingLab.boundaryView(List.of(other, other, other, hit)));
  }

  @Test
  void answerFromTheBestStrategyCitesTheRefundPolicy() {
    String answer =
        ChunkingLab.answer(
            ChunkingLab.placeholder(),
            index(new ParentChildChunker()),
            ChunkingLab.BOUNDARY_QUESTION);

    assertTrue(answer.contains("[p-refunds]"));
  }

  @Test
  void mainShowsTheTableAndTheCut() throws Exception {
    String out = MainRunner.run(ChunkingLab::main);

    assertTrue(out.contains("30 documents, 20 labelled queries"));
    assertTrue(out.contains("fixed 240/40       CUT:"));
    assertTrue(out.contains("parent-child       complete:"));
  }
}
