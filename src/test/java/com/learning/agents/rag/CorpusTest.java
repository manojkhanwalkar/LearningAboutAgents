package com.learning.agents.rag;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.learning.agents.llm.ConceptEmbeddingModel;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class CorpusTest {

  private static final Corpus CORPUS = Corpus.load();

  @Test
  void loadsThirtyDocumentsWithFrontmatterAndSections() {
    assertEquals(30, CORPUS.docs().size());
    for (var doc : CORPUS.docs()) {
      assertTrue(doc.body().startsWith("## "), doc.id());
      assertTrue(Set.of("public", "internal", "restricted").contains(doc.access()), doc.id());
      assertTrue(doc.date().matches("\\d{4}-\\d{2}-\\d{2}"), doc.id());
    }
    assertEquals(30, CORPUS.docs().stream().map(Corpus.Doc::id).collect(Collectors.toSet()).size());
  }

  @Test
  void everyLabelledQueryPointsAtRealDocumentsAndRealAnswerText() {
    var byId = CORPUS.docs().stream().collect(Collectors.toMap(Corpus.Doc::id, Corpus.Doc::body));

    assertEquals(20, CORPUS.queries().size());
    for (var q : CORPUS.queries()) {
      for (String id : q.relevant()) {
        assertTrue(byId.containsKey(id), q.question() + " -> " + id);
      }
      for (String phrase : q.answer()) {
        assertTrue(
            q.relevant().stream().anyMatch(id -> byId.get(id).contains(phrase)),
            q.question() + " -> " + phrase);
      }
    }
  }

  @Test
  void parseRejectsBrokenFrontmatter() {
    assertThrows(IllegalArgumentException.class, () -> Corpus.parse("no frontmatter"));
    assertThrows(IllegalArgumentException.class, () -> Corpus.parse("---\nid: x\n"));
    assertThrows(
        IllegalArgumentException.class, () -> Corpus.parse("---\nid: x\ntitle: y\n---\nbody"));
    var doc =
        Corpus.parse(
            "---\r\nid: a\ntitle: T\ndate: 2026-01-01\nproduct: p\nregion: r\naccess: public\n"
                + "---\n## S\nText.");
    assertEquals("## S\nText.", doc.body());
  }

  @Test
  void conceptModelWithWordsMatchesParaphrasesAndExactTerms() {
    ConceptEmbeddingModel model = Corpus.embeddingModel();
    float[] holiday = model.embedText("unused holiday").vector();
    float[] leave = model.embedText("carry over leave days").vector();
    float[] laptop = model.embedText("stolen laptop").vector();
    float[] datev = model.embedText("DATEV export").vector();
    float[] datevDoc = model.embedText("export the general ledger in the DATEV format").vector();

    assertTrue(cosine(holiday, leave) > cosine(holiday, laptop));
    assertTrue(cosine(datev, datevDoc) > 0.5);
    assertEquals(Corpus.CONCEPTS.size() + 1 + 256, model.dimension());
  }

  @Test
  void conceptModelRejectsNegativeSettingsAndHandlesEmptyText() {
    assertThrows(
        IllegalArgumentException.class, () -> new ConceptEmbeddingModel(List.of(), -1, 0f));
    assertThrows(
        IllegalArgumentException.class, () -> new ConceptEmbeddingModel(List.of(), 0, -1f));
    var model = new ConceptEmbeddingModel(List.of(Set.of("a")), 4, 0.5f);
    assertEquals(1f, model.embedText("...").vector()[1]);
  }

  @Test
  void parseRejectsEmptyFrontmatterAsMissingFields() {
    var e =
        assertThrows(IllegalArgumentException.class, () -> Corpus.parse("---\n---\n## S\nText"));
    assertEquals("frontmatter has no id", e.getMessage());
  }

  @Test
  void docsMustMatchTheirIndexEntryAndAppearOnce() {
    Function<String, String> source =
        id ->
            "---\nid: a\ntitle: T\ndate: 2026-01-01\nproduct: p\nregion: r\naccess: public\n"
                + "---\n## S\nText.";

    assertEquals(1, Corpus.parseAll(List.of("a", ""), source).size());
    assertThrows(IllegalStateException.class, () -> Corpus.parseAll(List.of("b"), source));
    assertThrows(IllegalStateException.class, () -> Corpus.parseAll(List.of("a", "a"), source));
  }

  @Test
  void labelledQueriesAreImmutableAndComplete() {
    var relevant = new ArrayList<>(List.of("a"));
    var query = new Corpus.LabelledQuery("q", relevant, List.of("x"));
    relevant.add("b");

    assertEquals(List.of("a"), query.relevant());
    assertThrows(UnsupportedOperationException.class, () -> query.answer().add("y"));
    assertThrows(NullPointerException.class, () -> new Corpus.LabelledQuery("q", List.of(), null));
    assertThrows(
        UnsupportedOperationException.class, () -> CORPUS.queries().getFirst().relevant().clear());
  }

  @Test
  void conceptModelCopiesAndLowerCasesItsConcepts() {
    var concept = new HashSet<>(Set.of("Refund"));
    var model = new ConceptEmbeddingModel(List.of(concept), 0, 0f);
    concept.add("money");

    assertEquals(1f, model.embedText("refund").vector()[0]);
    assertEquals(0f, model.embedText("money").vector()[0]);
    assertThrows(
        IllegalArgumentException.class, () -> new ConceptEmbeddingModel(List.of(), 0, Float.NaN));
  }

  private static double cosine(float[] a, float[] b) {
    double dot = 0;
    double na = 0;
    double nb = 0;
    for (int i = 0; i < a.length; i++) {
      dot += a[i] * b[i];
      na += a[i] * a[i];
      nb += b[i] * b[i];
    }
    return dot / Math.sqrt(na * nb);
  }
}
