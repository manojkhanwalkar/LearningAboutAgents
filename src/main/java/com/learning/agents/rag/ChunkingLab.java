package com.learning.agents.rag;

import com.learning.agents.llm.LlmProvider;
import com.learning.agents.llm.ScriptedLlm;
import com.learning.agents.rag.Corpus.Doc;
import com.learning.agents.rag.Corpus.LabelledQuery;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.store.embedding.EmbeddingSearchRequest;
import dev.langchain4j.store.embedding.inmemory.InMemoryEmbeddingStore;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * Chunking strategies. How you split documents decides what retrieval can find: the same corpus and
 * labelled queries are indexed four ways (fixed size with overlap, recursive, sentence window,
 * parent-child) and scored side by side on recall@3, MRR and whether a single retrieved context
 * holds the complete answer.
 *
 * <pre>
 *   corpus --chunker--> chunks --embed--> store      query --embed--> top chunks
 *                                                       |                |
 *                        (search on chunk text)   +--> what goes to the model: the chunk,
 *                                                      its sentence window, or its parent section
 * </pre>
 */
public class ChunkingLab {

  static final int FIXED_SIZE = 240;
  static final int FIXED_OVERLAP = 40;
  static final int RECURSIVE_MAX = 240;
  static final int SENTENCE_WINDOW = 1;

  /** Chunks fetched per query; the distinct documents among them give the document ranking. */
  static final int CANDIDATES = 10;

  static final int TOP = 3;

  /** The question whose answer a fixed-size chunk boundary cuts in half. */
  static final String BOUNDARY_QUESTION =
      "How are refunds calculated for an annual plan cancelled after the first month?";

  private static final Pattern SENTENCE_END = Pattern.compile("(?<=[.!?])\\s+|\\n+");

  /**
   * One chunk: what is embedded and searched ({@code text}) and what is handed to the model when it
   * is retrieved ({@code context}): the same text, a sentence window or the parent section.
   */
  record Chunk(String id, String docId, String text, String context) {}

  /** Splits one document into chunks. */
  interface Chunker {
    /** A short name for the report. */
    String name();

    /** The chunks of {@code doc}, in document order. */
    List<Chunk> chunk(Doc doc);
  }

  /** Fixed-size character windows that overlap by {@code overlap} characters. */
  record FixedSizeChunker(int size, int overlap) implements Chunker {
    FixedSizeChunker {
      if (size <= overlap || overlap < 0) {
        throw new IllegalArgumentException("size must be larger than a non-negative overlap");
      }
    }

    @Override
    public String name() {
      return "fixed " + size + "/" + overlap;
    }

    @Override
    public List<Chunk> chunk(Doc doc) {
      var chunks = new ArrayList<Chunk>();
      String body = doc.body();
      for (int start = 0, n = 0; start < body.length(); start += size - overlap, n++) {
        String piece = body.substring(start, Math.min(body.length(), start + size));
        chunks.add(new Chunk(doc.id() + "#f" + n, doc.id(), piece, piece));
        if (start + size >= body.length()) {
          break;
        }
      }
      return chunks;
    }
  }

  /**
   * Recursive splitting, like LangChain4j's {@code DocumentSplitters.recursive}: paragraphs first,
   * then sentences, then words, merging neighbours back up to {@code max} characters.
   */
  record RecursiveChunker(int max) implements Chunker {
    RecursiveChunker {
      if (max <= 0) {
        throw new IllegalArgumentException("max must be positive");
      }
    }

    @Override
    public String name() {
      return "recursive " + max;
    }

    @Override
    public List<Chunk> chunk(Doc doc) {
      var pieces = new ArrayList<String>();
      for (String paragraph : doc.body().split("\\n\\s*\\n", -1)) {
        split(paragraph.strip(), pieces);
      }
      var merged = new ArrayList<String>();
      mergeUpTo(pieces, merged);
      var chunks = new ArrayList<Chunk>();
      for (int i = 0; i < merged.size(); i++) {
        chunks.add(new Chunk(doc.id() + "#r" + i, doc.id(), merged.get(i), merged.get(i)));
      }
      return chunks;
    }

    /**
     * Adds {@code text} to {@code out} whole if it fits in {@code max} characters, otherwise its
     * sentences (each split again), and, for a single overlong sentence, runs of whole words.
     */
    private void split(String text, List<String> out) {
      if (text.isEmpty()) {
        return;
      }
      if (text.length() <= max) {
        out.add(text);
        return;
      }
      List<String> sentences = sentences(text);
      if (sentences.size() > 1) {
        sentences.forEach(s -> split(s, out));
        return;
      }
      mergeUpTo(List.of(text.split("\\s+", -1)), out);
    }

    /**
     * Joins neighbouring {@code pieces} with single spaces into runs of at most {@code max}
     * characters (a single longer piece stays whole) and adds them to {@code out}.
     */
    private void mergeUpTo(List<String> pieces, List<String> out) {
      var current = new StringBuilder();
      for (String piece : pieces) {
        if (current.length() > 0 && current.length() + 1 + piece.length() > max) {
          out.add(current.toString());
          current.setLength(0);
        }
        current.append(current.length() > 0 ? " " : "").append(piece);
      }
      if (current.length() > 0) {
        out.add(current.toString());
      }
    }
  }

  /**
   * One sentence per chunk; the model gets the sentence with {@code window} neighbours each side.
   */
  record SentenceWindowChunker(int window) implements Chunker {
    SentenceWindowChunker {
      if (window < 0) {
        throw new IllegalArgumentException("window must not be negative");
      }
    }

    @Override
    public String name() {
      return "sentence window " + window;
    }

    @Override
    public List<Chunk> chunk(Doc doc) {
      List<String> sentences = sentences(doc.body());
      var chunks = new ArrayList<Chunk>();
      for (int i = 0; i < sentences.size(); i++) {
        String context =
            String.join(
                " ",
                sentences.subList(
                    Math.max(0, i - window), Math.min(sentences.size(), i + window + 1)));
        chunks.add(new Chunk(doc.id() + "#s" + i, doc.id(), sentences.get(i), context));
      }
      return chunks;
    }
  }

  /**
   * "Small to big": search small chunks (sentences) but hand the model their parent section, the
   * text under one {@code ## } heading.
   */
  record ParentChildChunker() implements Chunker {
    @Override
    public String name() {
      return "parent-child";
    }

    @Override
    public List<Chunk> chunk(Doc doc) {
      var chunks = new ArrayList<Chunk>();
      int section = 0;
      for (String parent : sections(doc.body())) {
        int child = 0;
        for (String sentence : sentences(parent)) {
          chunks.add(
              new Chunk(doc.id() + "#p" + section + "." + child++, doc.id(), sentence, parent));
        }
        section++;
      }
      return chunks;
    }
  }

  /** The sentences of {@code text}, a heading line counting as one. */
  static List<String> sentences(String text) {
    return SENTENCE_END.splitAsStream(text).map(String::strip).filter(s -> !s.isEmpty()).toList();
  }

  /** The {@code ## } sections of a body, each with its heading line. */
  static List<String> sections(String body) {
    var sections = new ArrayList<String>();
    var current = new StringBuilder();
    for (String line : body.split("\\n", -1)) {
      if (line.startsWith("## ") && !current.toString().isBlank()) {
        sections.add(current.toString().strip());
        current.setLength(0);
      }
      current.append(line).append('\n');
    }
    if (!current.toString().isBlank()) {
      sections.add(current.toString().strip());
    }
    return sections;
  }

  /** An index of one strategy's chunks. */
  static final class Index {
    private final Chunker chunker;
    private final EmbeddingModel embeddings;
    private final InMemoryEmbeddingStore<TextSegment> store = new InMemoryEmbeddingStore<>();
    private final Map<String, Chunk> byStoreId = new HashMap<>();
    private final List<Chunk> chunks = new ArrayList<>();

    Index(Chunker chunker, EmbeddingModel embeddings, List<Doc> docs) {
      this.chunker = chunker;
      this.embeddings = embeddings;
      for (Doc doc : docs) {
        chunks.addAll(chunker.chunk(doc));
      }
      var segments = chunks.stream().map(c -> TextSegment.from(c.text())).toList();
      var vectors = embeddings.embedAll(segments).content();
      for (int i = 0; i < chunks.size(); i++) {
        byStoreId.put(store.add(vectors.get(i), segments.get(i)), chunks.get(i));
      }
    }

    /** The best {@code k} chunks for {@code query}. */
    List<Chunk> search(String query, int k) {
      var request =
          EmbeddingSearchRequest.builder()
              .queryEmbedding(embeddings.embed(query).content())
              .maxResults(k)
              .build();
      return store.search(request).matches().stream()
          .map(m -> byStoreId.get(m.embeddingId()))
          .toList();
    }

    List<Chunk> chunks() {
      return chunks;
    }

    Chunker chunker() {
      return chunker;
    }
  }

  /** One strategy's scores over the labelled queries. */
  record Score(
      String strategy,
      int chunks,
      double avgChars,
      double recallAt3,
      double mrr,
      double answerAt3) {}

  /** Distinct document ids of {@code chunks}, in rank order. */
  static List<String> docRanking(List<Chunk> chunks) {
    return chunks.stream().map(Chunk::docId).distinct().toList();
  }

  /**
   * Whether one of the first {@code k} contexts holds every answer phrase (ignoring case), so the
   * model could answer from a single retrieved piece of text.
   */
  static boolean answerAt(int k, List<Chunk> chunks, List<String> answer) {
    return chunks.stream()
        .limit(k)
        .map(c -> c.context().toLowerCase(Locale.ROOT))
        .anyMatch(ctx -> answer.stream().allMatch(a -> ctx.contains(a.toLowerCase(Locale.ROOT))));
  }

  /**
   * Scores {@code index} on every labelled query.
   *
   * @throws IllegalArgumentException if {@code queries} is empty, since every score is an average
   */
  static Score score(Index index, List<LabelledQuery> queries) {
    if (queries.isEmpty()) {
      throw new IllegalArgumentException("no labelled queries to score");
    }
    double recall = 0;
    double rr = 0;
    double answers = 0;
    for (LabelledQuery q : queries) {
      List<Chunk> hits = index.search(q.question(), CANDIDATES);
      List<String> docs = docRanking(hits);
      recall += RetrievalMetrics.recallAt(TOP, docs, q.relevant());
      rr += RetrievalMetrics.reciprocalRank(docs, q.relevant());
      answers += answerAt(TOP, hits, q.answer()) ? 1 : 0;
    }
    int n = queries.size();
    double avg = index.chunks().stream().mapToInt(c -> c.text().length()).average().orElse(0);
    return new Score(
        index.chunker().name(), index.chunks().size(), avg, recall / n, rr / n, answers / n);
  }

  /** The four strategies, with this chapter's settings. */
  static List<Chunker> strategies() {
    return List.of(
        new FixedSizeChunker(FIXED_SIZE, FIXED_OVERLAP),
        new RecursiveChunker(RECURSIVE_MAX),
        new SentenceWindowChunker(SENTENCE_WINDOW),
        new ParentChildChunker());
  }

  /**
   * Answers {@code question} from the top contexts of {@code index}, with chapter 12's grounded
   * prompt ({@link RagAgent#prompt}), one {@code <doc>} per distinct context.
   */
  static String answer(Function<String, String> llm, Index index, String question) {
    return answer(llm, question, index.search(question, TOP));
  }

  /**
   * Answers {@code question} from {@code chunks} already retrieved, with chapter 12's grounded
   * prompt ({@link RagAgent#prompt}), one {@code <doc>} per distinct context. With no chunks it
   * returns {@link RagAgent#NO_ANSWER} without a model call.
   */
  static String answer(Function<String, String> llm, String question, List<Chunk> chunks) {
    if (chunks.isEmpty()) {
      return RagAgent.NO_ANSWER;
    }
    var hits =
        chunks.stream()
            .map(c -> new KeywordRetriever.Doc(c.docId(), c.context()))
            .distinct()
            .map(d -> new KeywordRetriever.Hit(d, 0))
            .toList();
    return llm.apply(RagAgent.prompt(question, hits)).strip();
  }

  /** Canned answer for the boundary question, from the context that holds both halves. */
  static ScriptedLlm placeholder() {
    return ScriptedLlm.create()
        .when(
            p -> p.contains("Question: " + BOUNDARY_QUESTION) && p.contains("refunded pro rata"),
            p ->
                "After the first 30 days it is refunded pro rata: the fees for each whole month"
                    + " left, minus a 10 percent early-termination fee [p-refunds].")
        .otherwise("I don't know.");
  }

  /** The two halves of the boundary question's answer, which sit 81 characters apart. */
  static final List<String> BOUNDARY_ANSWER =
      List.of("refunded pro rata", "minus a 10 percent early-termination fee");

  /**
   * For the boundary question: whether one of the top {@link #TOP} contexts of {@code index} (the
   * ones the answer step would send) holds the first half of the answer, and whether that same
   * context also holds the second half or the chunk boundary cut it off.
   */
  static String boundaryView(Index index) {
    return boundaryView(index.search(BOUNDARY_QUESTION, TOP));
  }

  /** {@link #boundaryView(Index)} over ranked {@code hits}, matching phrases as answer@3 does. */
  static String boundaryView(List<Chunk> hits) {
    String first = BOUNDARY_ANSWER.get(0).toLowerCase(Locale.ROOT);
    String second = BOUNDARY_ANSWER.get(1).toLowerCase(Locale.ROOT);
    return hits.stream()
        .limit(TOP)
        .map(Chunk::context)
        .filter(c -> c.toLowerCase(Locale.ROOT).contains(first))
        .findFirst()
        .map(c ->
            c.toLowerCase(Locale.ROOT).contains(second)
                ? "complete: \"..." + first + " ... " + second + "\""
                : "CUT: \"..."
                    + c.substring(c.toLowerCase(Locale.ROOT).indexOf(first)).replace('\n', ' ')
                    + "\"")
        .orElse("not in the top " + TOP);
  }

  /** Scores every strategy, shows the boundary question, and answers it from the best one. */
  public static void main(String[] args) {
    Corpus corpus = Corpus.load();
    EmbeddingModel embeddings = LlmProvider.resolveEmbeddings(Corpus.embeddingModel());
    var indexes = strategies().stream().map(c -> new Index(c, embeddings, corpus.docs())).toList();

    System.out.printf(
        Locale.ROOT,
        "%d documents, %d labelled queries%n%n%-18s %7s %10s %9s %6s %9s%n",
        corpus.docs().size(),
        corpus.queries().size(),
        "strategy",
        "chunks",
        "avg chars",
        "recall@3",
        "MRR",
        "answer@3");
    Index best = indexes.getFirst();
    Score bestScore = null;
    for (Index index : indexes) {
      Score s = score(index, corpus.queries());
      System.out.printf(
          Locale.ROOT,
          "%-18s %7d %10.0f %9.2f %6.2f %9.2f%n",
          s.strategy(),
          s.chunks(),
          s.avgChars(),
          s.recallAt3(),
          s.mrr(),
          s.answerAt3());
      if (bestScore == null
          || s.answerAt3() > bestScore.answerAt3()
          || (s.answerAt3() == bestScore.answerAt3() && s.mrr() > bestScore.mrr())) {
        best = index;
        bestScore = s;
      }
    }

    String question = args.length > 0 ? String.join(" ", args) : BOUNDARY_QUESTION;
    System.out.println();
    System.out.println("Question: " + question);
    if (question.equals(BOUNDARY_QUESTION)) {
      for (Index index : indexes) {
        System.out.printf(Locale.ROOT, "  %-18s %s%n", index.chunker().name(), boundaryView(index));
      }
    }
    System.out.println();
    System.out.println("Answer from " + best.chunker().name() + ":");
    System.out.println(answer(LlmProvider.resolve(placeholder()), best, question));
  }
}
