package com.learning.agents.rag;

import com.learning.agents.llm.LlmProvider;
import com.learning.agents.llm.ScriptedLlm;
import com.learning.agents.rag.KeywordRetriever.Doc;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.output.Response;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Hybrid search. Keyword search finds exact terms (error codes, product names) but misses
 * paraphrases; embedding search finds paraphrases but blurs exact terms. This sample runs both and
 * merges the two rankings with reciprocal rank fusion (RRF), measures recall@3 for each method on
 * labelled queries, and answers a question from the fused top 3 with citations.
 *
 * <pre>
 *   query --> KeywordRetriever (TF-IDF) --> ranking A --+
 *         --> VectorRetriever (embeddings) -> ranking B -+--> RRF --> top 3 --> LLM --> answer
 * </pre>
 */
public class HybridSearchRag {

  /** RRF's damping constant: the usual default, which keeps the top few ranks from dominating. */
  static final int RRF_K = 60;

  /** How many results each method contributes to the fusion. */
  static final int CANDIDATES = 5;

  /** How many fused results recall is measured on and the answer is built from. */
  static final int TOP = 3;

  /** Vector hits at or below this relevance score count as unrelated: 0.5 is a cosine of 0. */
  static final double MIN_VECTOR_SCORE = 0.55;

  static final String DEFAULT_QUESTION =
      "My card payment failed with E-4012. Can I get my money back?";

  /** Which retrieval method finds a labelled query's articles in its top {@link #TOP}. */
  enum FoundBy {
    KEYWORD_ONLY,
    EMBEDDING_ONLY,
    BOTH
  }

  /** A query with the ids of the articles that answer it, and which method finds them. */
  record Labelled(String query, Set<String> relevant, FoundBy foundBy) {}

  /** Short support articles: some hinge on exact terms, some on wording that users paraphrase. */
  static final List<Doc> ARTICLES =
      List.of(
          new Doc(
              "e4012",
              "Error E-4012 means the card issuer declined the payment. Ask the customer to contact"
                  + " their bank or use another card."),
          new Doc(
              "e5001",
              "Error E-5001 is a gateway timeout. Retry the payment after a minute; no money was"
                  + " taken."),
          new Doc(
              "refunds",
              "Getting your money back: we reimburse purchases within 30 days to the original"
                  + " payment method."),
          new Doc(
              "shipping",
              "Where is my parcel? Deliveries arrive within 3 to 5 working days; the courier emails"
                  + " a tracking link."),
          new Doc(
              "password",
              "Locked out? Use Forgot password on the sign-in page to choose new credentials."),
          new Doc("invoices", "Download invoices and receipts from Billing, then History, as PDF."),
          new Doc(
              "cancel",
              "To end your subscription, close it under Settings, then Plan; access continues until"
                  + " the period ends."),
          new Doc(
              "sku-77x",
              "Product SKU-77X is the travel adapter kit; it fits EU, UK and US sockets."),
          new Doc(
              "warranty",
              "Hardware is covered for 2 years against defects; we repair or replace faulty"
                  + " devices."),
          new Doc(
              "address",
              "Change your delivery address under Account, then Addresses, before the order"
                  + " ships."));

  /** Six labelled queries: two only keyword search gets, two only embeddings get, two both get. */
  static final List<Labelled> QUERIES =
      List.of(
          new Labelled("What does E-4012 mean?", Set.of("e4012"), FoundBy.KEYWORD_ONLY),
          new Labelled("Which plugs does SKU-77X take?", Set.of("sku-77x"), FoundBy.KEYWORD_ONLY),
          new Labelled(
              "I want a repayment for a purchase", Set.of("refunds"), FoundBy.EMBEDDING_ONLY),
          new Labelled("My package has not turned up", Set.of("shipping"), FoundBy.EMBEDDING_ONLY),
          new Labelled("How do I reset my password?", Set.of("password"), FoundBy.BOTH),
          new Labelled("Where can I download an invoice?", Set.of("invoices"), FoundBy.BOTH));

  private final KeywordRetriever keyword;
  private final VectorRetriever vector;
  private final Map<String, Doc> byId;

  /**
   * Indexes {@code docs} once for both searches: TF-IDF for keywords and {@code embeddings} for
   * vectors (one embedding call per batch of chunks). Document ids must be unique.
   */
  HybridSearchRag(List<Doc> docs, EmbeddingModel embeddings) {
    this.keyword = new KeywordRetriever(docs);
    var texts = new LinkedHashMap<String, String>();
    docs.forEach(d -> texts.put(d.id(), d.text()));
    this.vector = new VectorRetriever(embeddings).index(texts);
    this.byId = docs.stream().collect(Collectors.toMap(Doc::id, d -> d));
  }

  /** Keyword ranking: document ids, best first. */
  List<String> keywordRanking(String query) {
    return keyword.search(query, CANDIDATES).stream().map(h -> h.doc().id()).toList();
  }

  /** Embedding ranking: document ids, best first, one entry per document. */
  List<String> vectorRanking(String query) {
    return vector.search(query, CANDIDATES * 2, MIN_VECTOR_SCORE).stream()
        .map(VectorRetriever.Chunk::source)
        .distinct()
        .limit(CANDIDATES)
        .toList();
  }

  /** The fused ranking of both methods. */
  List<String> hybridRanking(String query) {
    return rankings(query).hybrid();
  }

  /** One query's three rankings, document ids best first. */
  record Rankings(List<String> keyword, List<String> vector, List<String> hybrid) {}

  /** All three rankings of {@code query}, embedding it once. */
  Rankings rankings(String query) {
    var byKeyword = keywordRanking(query);
    var byVector = vectorRanking(query);
    return new Rankings(byKeyword, byVector, rrf(List.of(byKeyword, byVector), RRF_K));
  }

  /**
   * Reciprocal rank fusion: each document scores the sum over rankings of {@code 1 / (k + rank)},
   * ranks counted from 1, and a ranking that lacks a document adds nothing. Ties go to the id that
   * sorts first, so the result is deterministic.
   */
  static List<String> rrf(List<List<String>> rankings, int k) {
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

  /**
   * The share of {@code relevant} ids found in the first {@code k} of {@code ranking}; 1 when
   * nothing is relevant.
   */
  static double recallAt(int k, List<String> ranking, Set<String> relevant) {
    long found = ranking.stream().limit(k).filter(relevant::contains).count();
    return relevant.isEmpty() ? 1.0 : found / (double) relevant.size();
  }

  /** Mean recall@{@link #TOP} of {@code method} over {@code queries}. */
  static double meanRecall(List<Labelled> queries, Function<String, List<String>> method) {
    return queries.stream()
        .mapToDouble(q -> recallAt(TOP, method.apply(q.query()), q.relevant()))
        .average()
        .orElse(0);
  }

  /**
   * Answers from the hybrid top 3, with the same grounded, fenced prompt as chapter 12 and the
   * question escaped. When neither search finds anything, returns {@link RagAgent#NO_ANSWER}
   * without calling {@code llm}.
   */
  String answer(Function<String, String> llm, String question) {
    return answer(llm, question, hybridRanking(question));
  }

  /** Same, from a hybrid ranking of {@code question} the caller already has. */
  String answer(Function<String, String> llm, String question, List<String> hybridRanking) {
    var hits =
        hybridRanking.stream()
            .limit(TOP)
            .map(byId::get)
            .map(d -> new KeywordRetriever.Hit(d, 0))
            .toList();
    if (hits.isEmpty()) {
      return RagAgent.NO_ANSWER; // as in chapter 12: nothing retrieved, so no model call
    }
    return llm.apply(RagAgent.prompt(question, hits)).strip();
  }

  /**
   * A placeholder embedding model that knows a little about meaning: words map to a handful of
   * concepts, so "refund", "money back" and "reimburse" land close together, while words it doesn't
   * know (error codes, product names) only count toward a shared "other" dimension. Real embedding
   * models do this across thousands of dimensions; this one is just enough to show the paraphrase
   * win that {@code HashingEmbeddingModel} cannot.
   */
  static final class ConceptEmbeddingModel implements EmbeddingModel {

    private static final List<Set<String>> CONCEPTS =
        List.of(
            Set.of("refund", "refunds", "money", "reimburse", "repayment", "repay", "back"),
            Set.of("purchase", "purchases", "order", "bought", "buy"),
            Set.of("parcel", "package", "delivery", "deliveries", "courier", "arrive", "turned"),
            Set.of("password", "credentials", "locked", "sign", "login", "reset"),
            Set.of("invoice", "invoices", "receipt", "receipts", "billing", "bill"),
            Set.of("cancel", "end", "subscription", "close", "terminate"),
            Set.of("card", "bank", "payment", "issuer", "declined", "pay"),
            Set.of("download", "pdf", "history"),
            Set.of("warranty", "defects", "repair", "replace", "faulty", "broken"),
            Set.of("adapter", "sockets", "travel"));

    /** Weight of words outside every concept; small, so concept words dominate the direction. */
    private static final float OTHER_WEIGHT = 0.2f;

    @Override
    public Response<List<Embedding>> embedAll(List<TextSegment> segments) {
      return Response.from(segments.stream().map(s -> embedText(s.text())).toList());
    }

    @Override
    public int dimension() {
      return CONCEPTS.size() + 1;
    }

    /**
     * Embeds {@code text} as one count per concept plus {@link #OTHER_WEIGHT} per unknown word,
     * scaled to unit length. Text with no words embeds as the pure "other" direction, so it is
     * never a zero vector.
     */
    static Embedding embedText(String text) {
      float[] v = new float[CONCEPTS.size() + 1];
      for (String word : text.toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{N}]+", -1)) {
        if (word.isEmpty()) {
          continue;
        }
        boolean known = false;
        for (int c = 0; c < CONCEPTS.size(); c++) {
          if (CONCEPTS.get(c).contains(word)) {
            v[c] += 1f;
            known = true;
          }
        }
        if (!known) {
          v[CONCEPTS.size()] += OTHER_WEIGHT;
        }
      }
      double norm = 0;
      for (float x : v) {
        norm += x * x;
      }
      if (norm == 0) {
        v[CONCEPTS.size()] = 1f;
        return Embedding.from(v);
      }
      float scale = (float) (1 / Math.sqrt(norm));
      for (int i = 0; i < v.length; i++) {
        v[i] *= scale;
      }
      return Embedding.from(v);
    }
  }

  /** Canned answer for the default question, citing the two articles hybrid search finds. */
  static ScriptedLlm placeholder() {
    return ScriptedLlm.create()
        .when(
            "Question: My card payment failed with E-4012",
            "E-4012 means your card issuer declined the payment, so ask your bank or use another"
                + " card [e4012]. If you were charged, refunds go back to the original payment"
                + " method within 30 days [refunds].")
        .otherwise(RagAgent.NO_ANSWER);
  }

  private static String cell(List<String> ranking) {
    return String.join(", ", ranking.stream().limit(TOP).toList());
  }

  /**
   * Prints each query's top 3 per method, recall@3 per method, then a cited answer. Each query is
   * ranked (and embedded) once; the table and the recall figures share those rankings.
   */
  public static void main(String[] args) {
    var rag =
        new HybridSearchRag(ARTICLES, LlmProvider.resolveEmbeddings(new ConceptEmbeddingModel()));
    var ranked = new LinkedHashMap<String, Rankings>();
    QUERIES.forEach(q -> ranked.put(q.query(), rag.rankings(q.query())));
    System.out.printf(
        Locale.ROOT, "%-36s %-34s %-34s %s%n", "query", "keyword", "embedding", "hybrid (RRF)");
    ranked.forEach((query, r) ->
        System.out.printf(
            Locale.ROOT,
            "%-36s %-34s %-34s %s%n",
            query,
            cell(r.keyword()),
            cell(r.vector()),
            cell(r.hybrid())));
    System.out.printf(
        Locale.ROOT,
        "%nrecall@3  keyword %.2f   embedding %.2f   hybrid %.2f%n",
        meanRecall(QUERIES, q -> ranked.get(q).keyword()),
        meanRecall(QUERIES, q -> ranked.get(q).vector()),
        meanRecall(QUERIES, q -> ranked.get(q).hybrid()));

    String question = args.length > 0 ? String.join(" ", args) : DEFAULT_QUESTION;
    var hybrid = rag.hybridRanking(question);
    System.out.println();
    System.out.println("Question: " + question);
    System.out.println("Hybrid top 3: " + cell(hybrid));
    System.out.println(
        "Answer: " + rag.answer(LlmProvider.resolve(placeholder()), question, hybrid));
  }
}
