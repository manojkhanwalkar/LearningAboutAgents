package com.learning.agents.memory;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.store.embedding.CosineSimilarity;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Long-term memory as a small JSON file of facts that outlives the process, plus embedding search
 * over it. The file holds only the fact texts; embeddings are recomputed (in one batch) on load, so
 * changing the embedding model never leaves stale vectors behind. Facts loaded from the file go
 * through the same rules as {@link #add}: normalised, de-duplicated, at most {@link
 * #MAX_FACT_CHARS} long, and only the newest {@link #MAX_FACTS} kept. Writes go to a temporary file
 * that is then moved into place, so a crash mid-write never leaves a half-written memory. There is
 * no expiry: a fact stays until it is forgotten or pushed out by newer ones. Not thread-safe: use
 * one instance per user, from one thread.
 */
public final class FactStore {

  static final int MAX_FACTS = 200;
  static final int MAX_FACT_CHARS = 200;

  /**
   * Far more than {@link #MAX_FACTS} facts of {@link #MAX_FACT_CHARS} need; a larger file wasn't
   * written by this store.
   */
  static final long MAX_FILE_BYTES = 1024 * 1024;

  private static final Pattern WORD_BREAK = Pattern.compile("[^\\p{L}\\p{N}]+");

  /** Words that name nothing on their own, so "forget" followed only by them removes nothing. */
  private static final Set<String> FILLER =
      Set.of(
          "it", "this", "that", "these", "those", "them", "me", "my", "i", "a", "an", "the", "user",
          "all", "about");

  private static final ObjectMapper JSON = new ObjectMapper();

  /** A stored fact with its embedding. */
  private record Entry(String text, Embedding embedding) {}

  private final Path file;
  private final EmbeddingModel embeddings;
  private final List<Entry> entries = new ArrayList<>();

  /**
   * Opens the store, loading any facts already saved in {@code file}.
   *
   * @throws UncheckedIOException if the file exists but cannot be read, is larger than {@link
   *     #MAX_FILE_BYTES}, is not a JSON list of strings, or holds nulls
   */
  public FactStore(Path file, EmbeddingModel embeddings) {
    this.file = file;
    this.embeddings = embeddings;
    if (!Files.exists(file)) {
      return;
    }
    List<String> saved;
    try {
      byte[] bytes;
      try (var in = Files.newInputStream(file)) {
        bytes =
            in.readNBytes(
                (int) MAX_FILE_BYTES + 1); // one read, so a swapped file can't dodge the cap
      }
      if (bytes.length > MAX_FILE_BYTES) {
        throw new IOException("memory file is larger than " + MAX_FILE_BYTES + " bytes");
      }
      saved = JSON.readValue(bytes, new TypeReference<>() {});
      if (saved == null || saved.stream().anyMatch(Objects::isNull)) {
        throw new IOException("memory file must be a JSON list of strings");
      }
    } catch (IOException e) {
      throw new UncheckedIOException("Cannot read memory file " + file, e);
    }
    List<String> kept = new ArrayList<>();
    Set<String> seen =
        new HashSet<>(); // lower-cased, so de-duplicating stays linear in the file size
    for (String fact : saved) {
      String text = normalize(fact);
      if (isAcceptable(text) && seen.add(text.toLowerCase(Locale.ROOT))) {
        kept.add(text);
      }
    }
    // Keep the newest facts, as add() does, and embed them in one batch rather than one call per
    // fact.
    List<String> newest = kept.subList(Math.max(0, kept.size() - MAX_FACTS), kept.size());
    if (!newest.isEmpty()) {
      List<Embedding> vectors =
          embeddings.embedAll(newest.stream().map(TextSegment::from).toList()).content();
      for (int i = 0; i < newest.size(); i++) {
        entries.add(new Entry(newest.get(i), vectors.get(i)));
      }
    }
  }

  /**
   * Adds a fact unless it is blank, longer than {@link #MAX_FACT_CHARS}, or already stored
   * (ignoring case and spacing); drops the oldest fact beyond {@link #MAX_FACTS} and saves the
   * file.
   *
   * @return whether the fact was added
   */
  public boolean add(String fact) {
    String text = normalize(fact);
    if (!isAcceptable(text) || entries.stream().anyMatch(e -> sameFact(e.text(), text))) {
      return false;
    }
    entries.add(new Entry(text, embed(text)));
    while (entries.size() > MAX_FACTS) {
      entries.removeFirst();
    }
    save();
    return true;
  }

  /**
   * Removes every fact that {@linkplain #mentions mentions} {@code phrase} (whole words, any case)
   * and saves. A blank phrase, or one of only words such as "it" or "me", removes nothing, so
   * "Forget it." can never wipe the memory by accident.
   *
   * @return how many facts were removed
   */
  public int forget(String phrase) {
    if (phrase == null || phrase.isBlank()) {
      return 0;
    }
    int before = entries.size();
    entries.removeIf(e -> mentions(e.text(), phrase));
    int removed = before - entries.size();
    if (removed > 0) {
      save();
    }
    return removed;
  }

  /**
   * Whether {@code text} holds {@code phrase} as whole words: no letter or digit right before or
   * after it, ignoring case and treating any white space as one space. A phrase with no word that
   * names something ("it", "that", "me", "the user") is in no text.
   */
  static boolean mentions(String text, String phrase) {
    String needle = normalize(phrase).toLowerCase(Locale.ROOT);
    if (WORD_BREAK.splitAsStream(needle).allMatch(w -> w.isEmpty() || FILLER.contains(w))) {
      return false;
    }
    String hay = normalize(text).toLowerCase(Locale.ROOT);
    for (int at = hay.indexOf(needle); at >= 0; at = hay.indexOf(needle, at + 1)) {
      int end = at + needle.length();
      if ((at == 0 || !Character.isLetterOrDigit(hay.codePointBefore(at)))
          && (end == hay.length() || !Character.isLetterOrDigit(hay.codePointAt(end)))) {
        return true;
      }
    }
    return false;
  }

  /** A recalled fact and its cosine similarity to the query. */
  public record Match(String text, double score) {}

  /**
   * Returns up to {@code k} facts whose cosine similarity to {@code query} is at least {@code
   * minScore}, best first. This is raw cosine (-1 to 1, 0 = unrelated), not the (cosine + 1) / 2
   * relevance score of LangChain4j stores. A blank query recalls nothing.
   */
  public List<String> recall(String query, int k, double minScore) {
    return search(query, k, minScore).stream().map(Match::text).toList();
  }

  /** Like {@link #recall} but keeps each fact's score, so a caller can say why it was chosen. */
  public List<Match> search(String query, int k, double minScore) {
    if (query == null || query.isBlank()) {
      return List.of();
    }
    Embedding q = embed(query);
    return entries.stream()
        .map(e -> new Match(e.text(), CosineSimilarity.between(q, e.embedding())))
        .filter(scored -> scored.score() >= minScore)
        .sorted(Comparator.comparingDouble(Match::score).reversed())
        .limit(k)
        .toList();
  }

  /**
   * Removes the one fact whose text equals {@code text} exactly (ignoring case) and saves.
   *
   * @return whether a fact was removed
   */
  public boolean remove(String text) {
    String needle = normalize(text);
    boolean removed = entries.removeIf(e -> sameFact(e.text(), needle));
    if (removed) {
      save();
    }
    return removed;
  }

  /** Returns a snapshot of the stored facts, oldest first. */
  public List<String> all() {
    return entries.stream().map(Entry::text).toList();
  }

  private static String normalize(String fact) {
    return fact.strip().replaceAll("\\s+", " ");
  }

  private static boolean isAcceptable(String text) {
    return !text.isEmpty() && text.length() <= MAX_FACT_CHARS;
  }

  private static boolean sameFact(String a, String b) {
    return a.toLowerCase(Locale.ROOT).equals(b.toLowerCase(Locale.ROOT));
  }

  private Embedding embed(String text) {
    return embeddings.embed(TextSegment.from(text)).content();
  }

  /**
   * Writes all facts to the file through a temp file and an atomic move, so a crash never leaves a
   * half-written file; throws {@link UncheckedIOException} on failure.
   */
  private void save() {
    Path tmp = null;
    try {
      Path parent = file.toAbsolutePath().getParent();
      Files.createDirectories(parent);
      tmp = Files.createTempFile(parent, "memory", ".tmp");
      JSON.writeValue(tmp.toFile(), all());
      Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    } catch (IOException e) {
      deleteQuietly(tmp);
      throw new UncheckedIOException("Cannot write memory file " + file, e);
    }
  }

  private static void deleteQuietly(Path tmp) {
    if (tmp == null) {
      return;
    }
    try {
      Files.deleteIfExists(tmp);
    } catch (IOException _) {
      // Best effort: the write already failed, and that is the error the caller needs to see.
    }
  }
}
