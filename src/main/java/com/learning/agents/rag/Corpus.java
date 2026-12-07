package com.learning.agents.rag;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.learning.agents.llm.ConceptEmbeddingModel;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;

/**
 * The shared corpus for the retrieval samples: 30 short internal documents of a fictional company,
 * Fernhill Software (policies, product pages, team pages and incident notes), plus about 20
 * labelled questions. Each document has frontmatter (id, title, date, product, region, access) and
 * a body of {@code ## } sections, so samples can chunk, filter and cite it.
 *
 * <p>The files live in {@code src/main/resources/corpus/}; {@code index.txt} lists the document
 * ids, because a classpath folder can't be listed reliably inside a jar. A loaded corpus is
 * immutable, so one instance can be shared.
 */
public final class Corpus {

  /** One document: its frontmatter fields and its body (the text after the frontmatter). */
  public record Doc(
      String id,
      String title,
      String date,
      String product,
      String region,
      String access,
      String body) {}

  /**
   * A labelled question: the ids of the documents that answer it, and phrases a complete answer's
   * context must contain.
   */
  public record LabelledQuery(String question, List<String> relevant, List<String> answer) {
    /** Rejects missing fields and copies the lists, so a query can't change after loading. */
    public LabelledQuery {
      Objects.requireNonNull(question, "question");
      relevant = List.copyOf(relevant);
      answer = List.copyOf(answer);
    }
  }

  static final String ROOT = "corpus/";

  /**
   * Concepts the placeholder embedding model knows for this corpus: words in one set mean roughly
   * the same thing ("holiday" and "leave", "stolen" and "lost").
   */
  public static final List<Set<String>> CONCEPTS =
      List.of(
          Set.of("leave", "holiday", "holidays", "vacation", "pto"),
          Set.of("carry", "unused", "roll", "rollover"),
          Set.of("remote", "remotely", "home", "wfh"),
          Set.of("meal", "meals", "food", "lunch", "dinner"),
          Set.of("expense", "expenses", "claim", "claims", "reimburse", "reimbursed", "file"),
          Set.of("lost", "stolen", "missing"),
          Set.of("laptop", "laptops", "device", "devices", "computer"),
          Set.of("rota", "pager", "page", "allowance"),
          Set.of("refund", "refunds", "refunded", "money", "cancel", "cancelled", "cancellation"),
          Set.of("retention", "kept", "deleted", "deletion", "retain"),
          Set.of("hotel", "hotels", "accommodation"),
          Set.of("price", "prices", "cost", "costs", "pricing", "fee", "fees"),
          Set.of("stored", "store", "residency", "region"),
          Set.of("export", "exports", "csv"),
          Set.of("monitor", "monitors", "check", "checks", "interval"),
          Set.of("alarm", "alarms", "alert", "alerts", "false"),
          Set.of("email", "emails", "mail"),
          Set.of("lead", "leads", "led", "head", "manager"),
          Set.of("charge", "charged", "charges", "twice", "duplicate", "double"),
          Set.of("certificate", "cert", "tls", "ssl", "expired", "expiry"),
          Set.of("hours", "staffed", "opening", "open"));

  /** Hashed word dimensions added to the concepts, so exact names and numbers still match. */
  static final int WORD_DIMENSIONS = 256;

  /** Weight of each hashed word, against 1 for a concept word, so concepts lead the direction. */
  static final float WORD_WEIGHT = 0.35f;

  private static final ObjectMapper JSON = new ObjectMapper();

  private final List<Doc> docs;
  private final List<LabelledQuery> queries;

  private Corpus(List<Doc> docs, List<LabelledQuery> queries) {
    this.docs = List.copyOf(docs);
    this.queries = List.copyOf(queries);
  }

  /**
   * Loads every document listed in {@code corpus/index.txt} and the labelled queries.
   *
   * @throws IllegalStateException if a listed file is missing, or its id doesn't match its index
   *     entry or repeats
   * @throws IllegalArgumentException if a document's frontmatter is missing or incomplete
   * @throws java.io.UncheckedIOException if {@code queries.json} can't be read or parsed
   */
  public static Corpus load() {
    List<String> ids = read(ROOT + "index.txt").lines().map(String::strip).toList();
    List<Doc> docs = parseAll(ids, id -> read(ROOT + id + ".md"));
    try {
      List<LabelledQuery> queries =
          JSON.readValue(read(ROOT + "queries.json"), new TypeReference<>() {});
      return new Corpus(docs, queries);
    } catch (IOException e) {
      throw new UncheckedIOException("corpus/queries.json is not valid", e);
    }
  }

  /**
   * Parses the document of each non-blank id in {@code ids}, read by {@code source}.
   *
   * @throws IllegalStateException if a document's frontmatter id differs from its index entry, or
   *     an id is listed twice
   */
  static List<Doc> parseAll(List<String> ids, Function<String, String> source) {
    var docs = new ArrayList<Doc>();
    var seen = new HashSet<String>();
    for (String id : ids) {
      if (id.isEmpty()) {
        continue;
      }
      Doc doc = parse(source.apply(id));
      if (!doc.id().equals(id)) {
        throw new IllegalStateException("index entry " + id + " holds document " + doc.id());
      }
      if (!seen.add(id)) {
        throw new IllegalStateException("document " + id + " is listed twice");
      }
      docs.add(doc);
    }
    return docs;
  }

  /**
   * Parses one document: frontmatter between two {@code ---} lines, then the body.
   *
   * @throws IllegalArgumentException if the frontmatter or one of its six fields is missing
   */
  static Doc parse(String text) {
    String normalized = text.replace("\r\n", "\n");
    if (!normalized.startsWith("---\n")) {
      throw new IllegalArgumentException("document has no frontmatter");
    }
    int end = normalized.indexOf("\n---\n", 3);
    if (end < 0) {
      throw new IllegalArgumentException("frontmatter is not closed");
    }
    Map<String, String> fields = new LinkedHashMap<>();
    for (String line : normalized.substring(4, Math.max(4, end)).lines().toList()) {
      int colon = line.indexOf(':');
      if (colon > 0) {
        fields.put(line.substring(0, colon).strip(), line.substring(colon + 1).strip());
      }
    }
    for (String key : List.of("id", "title", "date", "product", "region", "access")) {
      if (fields.getOrDefault(key, "").isEmpty()) {
        throw new IllegalArgumentException("frontmatter has no " + key);
      }
    }
    return new Doc(
        fields.get("id"),
        fields.get("title"),
        fields.get("date"),
        fields.get("product"),
        fields.get("region"),
        fields.get("access"),
        normalized.substring(end + 5).strip());
  }

  private static String read(String path) {
    try (InputStream in = Corpus.class.getClassLoader().getResourceAsStream(path)) {
      if (in == null) {
        throw new IllegalStateException("missing classpath resource " + path);
      }
      return new String(in.readAllBytes(), StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /** The placeholder embedding model for this corpus: its concepts plus hashed words. */
  public static ConceptEmbeddingModel embeddingModel() {
    return new ConceptEmbeddingModel(CONCEPTS, WORD_DIMENSIONS, WORD_WEIGHT);
  }

  /** Every document, in index order. */
  public List<Doc> docs() {
    return docs;
  }

  /** The labelled questions. */
  public List<LabelledQuery> queries() {
    return queries;
  }
}
