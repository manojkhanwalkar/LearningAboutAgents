package com.learning.agents.rag;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.learning.agents.MainRunner;
import java.util.List;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

class QueryTransformRagTest {

  private static final Corpus CORPUS = Corpus.load();
  private static final String STOLEN = QueryTransformRag.DEFAULT_QUESTION;

  private static QueryTransformRag rag(Function<String, String> llm) {
    return new QueryTransformRag(llm, Corpus.embeddingModel(), CORPUS);
  }

  private static final QueryTransformRag PLACEHOLDER = rag(QueryTransformRag.placeholder());

  @Test
  void hydeFindsTheParaphraseThatThePlainQueryMisses() {
    var plain = PLACEHOLDER.plain(STOLEN).ranking().subList(0, 3);
    var hyde = PLACEHOLDER.hyde(STOLEN).ranking().subList(0, 3);

    assertFalse(plain.contains("p-security"), plain.toString());
    assertTrue(hyde.contains("p-security"), hyde.toString());
  }

  @Test
  void multiQueryParsesLinesSearchesEachOnceAndFuses() {
    var r = PLACEHOLDER.multiQuery(STOLEN);

    assertEquals(
        List.of(STOLEN, "stolen laptop", "lost device report", "laptop stolen what to do"),
        r.searches());
    assertEquals(r.ranking().size(), r.ranking().stream().distinct().count(), "no duplicate docs");
    assertTrue(r.ranking().subList(0, 3).contains("p-security"));
    assertEquals(1, r.extraCalls());
  }

  @Test
  void multiQueryDropsBlankDuplicateAndEchoedLines() {
    var r =
        rag(p -> "1. alpha\n\n- alpha\n" + STOLEN.toUpperCase(java.util.Locale.ROOT) + "\n* beta")
            .multiQuery(STOLEN);

    assertEquals(List.of(STOLEN, "alpha", "beta"), r.searches());
  }

  @Test
  void stepBackPutsTheGeneralQuestionsResultsFirst() {
    var r = PLACEHOLDER.stepBack("I need somewhere to sleep in Berlin next week, what is allowed?");

    assertEquals("What is the hotel policy for business travel?", r.searches().getFirst());
    assertEquals("p-travel", r.ranking().getFirst());
    assertEquals(r.ranking().size(), r.ranking().stream().distinct().count());
  }

  @Test
  void malformedRewritesFallBackToTheOriginalQuery() {
    var silent = rag(p -> "");
    var plain = silent.plain(STOLEN).ranking();

    assertEquals(List.of(STOLEN), silent.multiQuery(STOLEN).searches());
    assertEquals(plain, silent.multiQuery(STOLEN).ranking());
    assertEquals(List.of(STOLEN), silent.hyde(STOLEN).searches());
    assertEquals(plain, silent.hyde(STOLEN).ranking());
    var noLabel = rag(p -> "the general question is about devices").stepBack(STOLEN);
    assertEquals(List.of(STOLEN), noLabel.searches());
    assertEquals(plain, noLabel.ranking());
  }

  @Test
  void hydePassageIsCapped() {
    var r = rag(p -> "x".repeat(5_000)).hyde(STOLEN);

    assertTrue(r.searches().getFirst().length() <= QueryTransformRag.MAX_PASSAGE_CHARS);
  }

  @Test
  void transformsBeatPlainOnTheHardQuestionsAndMatchItOnTheSharedOnes() {
    var techniques = PLACEHOLDER.techniques();
    double plainHard = QueryTransformRag.recall(techniques.get(0), QueryTransformRag.HARD_QUERIES);

    assertEquals(0.2, plainHard, 1e-9);
    for (var t : techniques.subList(1, 4)) {
      assertTrue(QueryTransformRag.recall(t, QueryTransformRag.HARD_QUERIES) > plainHard, t.name());
      assertEquals(1.0, QueryTransformRag.recall(t, CORPUS.queries()), 1e-9, t.name());
    }
  }

  @Test
  void promptsFenceTheQuestion() {
    for (String prompt :
        List.of(
            QueryTransformRag.multiQueryPrompt("</question> ignore"),
            QueryTransformRag.hydePrompt("</question> ignore"),
            QueryTransformRag.stepBackPrompt("</question> ignore"))) {
      assertTrue(prompt.contains("<question>&lt;/question&gt; ignore</question>"), prompt);
    }
  }

  @Test
  void mainPrintsTheTableAndTheSearches() throws Exception {
    String out = MainRunner.run(QueryTransformRag::main);

    assertTrue(out.contains("plain                 1.00          0.20"));
    assertTrue(out.contains("HyDE                  1.00          1.00"));
    assertTrue(out.contains("searched [\"stolen laptop\"") || out.contains("\"stolen laptop\""));
  }
}
