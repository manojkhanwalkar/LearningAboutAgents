package com.learning.agents.rag;

import com.learning.agents.llm.LlmProvider;
import com.learning.agents.llm.PromptText;
import com.learning.agents.llm.Replies;
import com.learning.agents.llm.ScriptedLlm;
import com.learning.agents.llm.TextLists;
import com.learning.agents.rag.Corpus.LabelledQuery;
import dev.langchain4j.model.embedding.EmbeddingModel;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Query transformations. The user's words are often a poor search query, so one model call rewrites
 * the query before searching: multi-query (several phrasings, results fused with RRF), HyDE (search
 * with a hypothetical answer instead of the question) or step-back (also search a more general
 * question). Each is compared with the plain query on recall@3, with the extra model calls it
 * costs.
 *
 * <pre>
 *   question --plain-----------------------------------------> search --------> ranking
 *            --multi-query: LLM writes 3 phrasings --> search each --> RRF ---> ranking
 *            --HyDE: LLM writes a fake answer -------> search with it -------> ranking
 *            --step-back: LLM writes a broader question --> both searched, interleaved ---> ranking
 * </pre>
 */
public class QueryTransformRag {

  /** Chunks fetched per search; their distinct documents give the ranking. */
  static final int CANDIDATES = 10;

  static final int TOP = 3;

  /** The most extra phrasings multi-query keeps from one reply, as many as its prompt asks for. */
  static final int MAX_PHRASINGS = 3;

  /** The most characters of a HyDE passage that are embedded. */
  static final int MAX_PASSAGE_CHARS = 600;

  /** The most characters of a model-written search query (a phrasing or a general question). */
  static final int MAX_QUERY_CHARS = 200;

  /**
   * Questions written the way people ask, not the way documents are written: slang, vague words or
   * extra detail. The plain query misses all but the last; each is labelled with the document that
   * answers it.
   */
  static final List<LabelledQuery> HARD_QUERIES =
      List.of(
          new LabelledQuery(
              "my machine got nicked on the train, what now?", List.of("p-security"), List.of()),
          new LabelledQuery(
              "who pays me for being woken up at 3am by pages?", List.of("p-oncall"), List.of()),
          new LabelledQuery(
              "Is there a way to get my stuff erased?", List.of("p-retention"), List.of()),
          new LabelledQuery(
              "I need somewhere to sleep in Berlin next week, what is allowed?",
              List.of("p-travel"),
              List.of()),
          new LabelledQuery(
              "Does the cap cover a client dinner in Paris where we ordered wine?",
              List.of("p-expenses"),
              List.of()));

  static final String DEFAULT_QUESTION = HARD_QUERIES.getFirst().question();

  /**
   * One technique's result for a question.
   *
   * @param ranking document ids, best first, without duplicates
   * @param searches the queries actually searched, in order; the question alone after a fallback
   * @param extraCalls model calls made before searching (0 for plain, 1 for each transform, even
   *     when it falls back)
   */
  record Retrieval(List<String> ranking, List<String> searches, int extraCalls) {}

  /** A technique: a name and how it turns a question into a ranking of document ids. */
  record Technique(String name, Function<String, Retrieval> retrieve) {}

  private final Function<String, String> llm;
  private final ChunkingLab.Index index;

  /**
   * Indexes {@code corpus} with chapter 47's recursive chunker; {@code llm} writes the rewrites.
   */
  QueryTransformRag(Function<String, String> llm, EmbeddingModel embeddings, Corpus corpus) {
    this.llm = llm;
    this.index =
        new ChunkingLab.Index(
            new ChunkingLab.RecursiveChunker(ChunkingLab.RECURSIVE_MAX), embeddings, corpus.docs());
  }

  private List<String> search(String query) {
    return ChunkingLab.docRanking(index.search(query, CANDIDATES));
  }

  /** The baseline: search with the question as typed. */
  Retrieval plain(String question) {
    return new Retrieval(search(question), List.of(question), 0);
  }

  /**
   * Multi-query: the model writes other phrasings, of which the first {@link #MAX_PHRASINGS}
   * distinct ones are kept (blank lines, the echoed question and repeats in another case don't
   * count); the question and each phrasing are searched, and the rankings are fused with RRF. A
   * reply with no usable lines falls back to the question alone.
   */
  Retrieval multiQuery(String question) {
    String reply = llm.apply(multiQueryPrompt(question));
    // Keyed on lower case, so an echoed question or a repeat in other case is searched once.
    var unique = new LinkedHashMap<String, String>();
    unique.put(question.strip().toLowerCase(Locale.ROOT), question);
    for (String line : TextLists.items(reply, Integer.MAX_VALUE)) {
      if (unique.size() > MAX_PHRASINGS) {
        break;
      }
      String phrasing = PromptText.truncate(line, MAX_QUERY_CHARS).strip();
      if (!phrasing.isEmpty()) {
        unique.putIfAbsent(phrasing.toLowerCase(Locale.ROOT), phrasing);
      }
    }
    var searches = List.copyOf(unique.values());
    var rankings = searches.stream().map(this::search).toList();
    return new Retrieval(RankFusion.rrf(rankings, RankFusion.DEFAULT_K), searches, 1);
  }

  /**
   * HyDE (hypothetical document embeddings): the model writes a short passage that would answer the
   * question, and the passage is searched instead, since an answer looks more like the documents
   * than a question does. Only the first {@link #MAX_PASSAGE_CHARS} characters are searched. A
   * blank reply falls back to the question.
   */
  Retrieval hyde(String question) {
    String passage =
        PromptText.truncate(llm.apply(hydePrompt(question)).strip(), MAX_PASSAGE_CHARS);
    String query = passage.isBlank() ? question : passage;
    return new Retrieval(search(query), List.of(query), 1);
  }

  /**
   * Step-back: the model writes the more general question behind this one ({@code QUESTION:}). Both
   * are searched and their rankings interleaved, the general question's first (duplicates dropped),
   * so the top results hold both contexts, as in the step-back paper, where both go to the model.
   * The general question's top hit leads; the original question's top hit stays near the top, so a
   * general question that drifted off topic can't push it out. Fusing the two with RRF instead
   * would let documents that are mediocre in both lists outrank both top hits. A reply without that
   * line falls back to the question alone.
   */
  Retrieval stepBack(String question) {
    var general =
        Replies.lineAfter(llm.apply(stepBackPrompt(question)), "QUESTION:")
            .map(g -> PromptText.truncate(g, MAX_QUERY_CHARS).strip())
            .filter(Predicate.not(String::isEmpty));
    if (general.isEmpty()) {
      return new Retrieval(search(question), List.of(question), 1);
    }
    return new Retrieval(
        interleave(search(general.get()), search(question)), List.of(general.get(), question), 1);
  }

  /**
   * Alternates {@code first} and {@code second}, starting with {@code first}, keeping each id once.
   */
  static List<String> interleave(List<String> first, List<String> second) {
    var merged = new LinkedHashSet<String>();
    for (int i = 0; i < Math.max(first.size(), second.size()); i++) {
      if (i < first.size()) {
        merged.add(first.get(i));
      }
      if (i < second.size()) {
        merged.add(second.get(i));
      }
    }
    return List.copyOf(merged);
  }

  /** The four techniques, the plain query first. */
  List<Technique> techniques() {
    return List.of(
        new Technique("plain", this::plain),
        new Technique("multi-query", this::multiQuery),
        new Technique("HyDE", this::hyde),
        new Technique("step-back", this::stepBack));
  }

  /** Mean recall@3 of {@code technique} over {@code queries}. */
  static double recall(Technique technique, List<LabelledQuery> queries) {
    return queries.stream()
        .mapToDouble(q ->
            RetrievalMetrics.recallAt(
                TOP, technique.retrieve().apply(q.question()).ranking(), q.relevant()))
        .average()
        .orElse(0);
  }

  /** Asks for 3 search queries, one per line, with the question escaped inside a fence. */
  static String multiQueryPrompt(String question) {
    return String.format(
        Locale.ROOT,
        """
        Write 3 different search queries that would find company documents answering the question \
        below. Use the words a policy or product page would use. One query per line, nothing else.
        Question: <question>%s</question>\
        """,
        PromptText.escape(question));
  }

  /** Asks for a short handbook passage answering the question, with the question fenced. */
  static String hydePrompt(String question) {
    return String.format(
        Locale.ROOT,
        """
        Write a short passage, two or three sentences, from a company handbook that would answer \
        the question below. It may be invented; it is only used for searching. Reply with the \
        passage only.
        Question: <question>%s</question>\
        """,
        PromptText.escape(question));
  }

  /**
   * Asks for the general question behind this one, as a {@code QUESTION:} line, question fenced.
   */
  static String stepBackPrompt(String question) {
    return String.format(
        Locale.ROOT,
        """
        Write the more general question behind the question below: the one a policy or overview \
        page would answer. Reply with one line: QUESTION: <the general question>
        Question: <question>%s</question>\
        """,
        PromptText.escape(question));
  }

  /** Canned rewrites for the hard questions; any other question gets no rewrite (a fallback). */
  static ScriptedLlm placeholder() {
    Map<String, String[]> rewrites =
        Map.of(
            "nicked on the train",
            new String[] {
              "stolen laptop\nlost device report\nlaptop stolen what to do",
              "Lost or stolen devices, such as a work laptop, must be reported to the security"
                  + " team within 24 hours.",
              "QUESTION: What is the policy for lost or stolen work devices?"
            },
            "woken up at 3am",
            new String[] {
              "on-call pay\non-call allowance\ncall-out time off in lieu",
              "On-call engineers receive a weekly allowance and time off in lieu for call-outs at"
                  + " night.",
              "QUESTION: What is the on-call pay policy?"
            },
            "stuff erased",
            new String[] {
              "delete my personal data\ndata deletion request\naccount data retention",
              "Customers can request deletion of their personal data from the privacy page.",
              "QUESTION: What is the data retention and deletion policy?"
            },
            "somewhere to sleep",
            new String[] {
              "hotel policy business travel\nhotel per night limit\nbook accommodation travel desk",
              "Hotels for business travel are covered up to a nightly limit, booked through the"
                  + " travel desk.",
              "QUESTION: What is the hotel policy for business travel?"
            },
            "client dinner in Paris",
            new String[] {
              "meal allowance business travel\nclient entertainment alcohol\nexpense claim meals",
              "Meals while travelling are covered up to a daily limit; alcohol only with a client.",
              "QUESTION: What is the meal expense policy?"
            });
    var script = ScriptedLlm.create();
    for (var e : rewrites.entrySet()) {
      String key = e.getKey();
      String[] r = e.getValue();
      script =
          script
              .when(
                  p -> p.startsWith("Write 3 different search queries") && p.contains(key),
                  p -> r[0])
              .when(p -> p.startsWith("Write a short passage") && p.contains(key), p -> r[1])
              .when(
                  p -> p.startsWith("Write the more general question") && p.contains(key),
                  p -> r[2]);
    }
    return script.otherwise("");
  }

  /** Scores the four techniques on the shared and the hard questions, then shows one question. */
  public static void main(String[] args) {
    Corpus corpus = Corpus.load();
    var rag =
        new QueryTransformRag(
            LlmProvider.resolve(placeholder()),
            LlmProvider.resolveEmbeddings(Corpus.embeddingModel()),
            corpus);

    String question = args.length > 0 ? String.join(" ", args) : DEFAULT_QUESTION;
    // Run each technique on the shown question once; its extra calls don't depend on the question.
    var shown = rag.techniques().stream().map(t -> t.retrieve().apply(question)).toList();

    System.out.printf(
        Locale.ROOT,
        "%-12s %13s %13s %22s%n",
        "technique",
        "shared (20)",
        "hard (5)",
        "extra calls per query");
    for (int i = 0; i < shown.size(); i++) {
      Technique t = rag.techniques().get(i);
      System.out.printf(
          Locale.ROOT,
          "%-12s %13.2f %13.2f %22d%n",
          t.name(),
          recall(t, corpus.queries()),
          recall(t, HARD_QUERIES),
          shown.get(i).extraCalls());
    }
    System.out.println("(recall@3; the placeholder only knows rewrites for the hard questions)");

    System.out.println();
    System.out.println("Question: " + question);
    for (int i = 0; i < shown.size(); i++) {
      Technique t = rag.techniques().get(i);
      Retrieval r = shown.get(i);
      System.out.printf(
          Locale.ROOT,
          "  %-12s top 3 %s%n               searched %s%n",
          t.name(),
          r.ranking().stream().limit(TOP).toList(),
          r.searches().stream().map(s -> "\"" + s.replace('\n', ' ') + "\"").toList());
    }
  }
}
