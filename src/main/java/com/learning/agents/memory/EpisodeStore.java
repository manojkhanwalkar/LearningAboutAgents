package com.learning.agents.memory;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.learning.agents.llm.PromptText;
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
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The memory of {@link EpisodicMemoryAgent}: <em>episodes</em> (a ticket and the team it was
 * correctly routed to, searched by embedding similarity) and <em>rules</em> (one-line lessons
 * learned from wrong routings, each with a use count and a failure count).
 *
 * <p>Limits: at most {@link #MAX_EPISODES} episodes and {@link #MAX_RULES} rules. When an add goes
 * over a limit, one entry is evicted: for episodes the least used, ties broken by the oldest; for
 * rules a retired rule first, then the same order. The entry just added is never the victim, so a
 * full memory can still learn.
 *
 * <p>The file holds texts and counters only. Embeddings are recomputed on load, so a changed
 * embedding model can never leave vectors of the wrong size behind. Writes go to a temporary file
 * in the same directory that is then moved into place. A file is read in one bounded read of at
 * most {@link #MAX_FILE_BYTES} bytes and validated field by field; a file that is too big, is not
 * JSON, has a wrong type, a negative count, a duplicate id, a team not in {@link #TEAMS}, a text
 * over its cap or more entries than the limits is ignored whole (the store starts empty and {@link
 * #loadStatus()} says why; the first save replaces it). Entries that pass but look like secrets are
 * dropped on load, as they are refused on add.
 *
 * <p>Not thread-safe: use one instance from one thread. The caller decides when to {@link #save()}.
 */
public final class EpisodeStore {

  /** The teams a ticket can be routed to; the only values the store accepts as a team. */
  static final List<String> TEAMS =
      List.of("billing-team", "finance-lead", "security-team", "engineering", "support-general");

  static final int MAX_EPISODES = 200;
  static final int MAX_RULES = 50;
  static final int MAX_TEXT_CHARS = 200;

  /** A rule that is shown and followed by this many failures is retired. */
  static final int RETIRE_AFTER_FAILURES = 2;

  /** Min cosine similarity for an episode to be shown as a worked example (0 = unrelated). */
  static final double MIN_EXAMPLE_SCORE = 0.1;

  /** Far more than the limits need (about 100 KB); a larger file was not written by this store. */
  static final int MAX_FILE_BYTES = 1024 * 1024;

  private static final Pattern RULE_ID = Pattern.compile("R[0-9]{1,9}");
  private static final int MAX_COUNT = 1_000_000;

  private static final ObjectMapper JSON =
      JsonMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build();

  /** A stored episode as shown to callers. */
  public record EpisodeView(String ticket, String team, int uses) {}

  /** A stored rule as shown to callers. */
  public record RuleView(
      String id,
      String text,
      String team,
      String source,
      int uses,
      int failures,
      boolean retired) {}

  private static final class Episode {
    long seq;
    String ticket;
    String team;
    int uses;
    Embedding embedding;
  }

  private static final class Rule {
    long seq;
    String id;
    String text;
    String team;
    String source;
    int uses;
    int failures;
    boolean retired;
    Embedding embedding;

    RuleView view() {
      return new RuleView(id, text, team, source, uses, failures, retired);
    }
  }

  private record Scored(Episode episode, double score) {}

  private final Path file;
  private final EmbeddingModel embeddings;
  private final List<Episode> episodes = new ArrayList<>();
  private final List<Rule> rules = new ArrayList<>();
  private long nextEpisodeSeq;
  private long nextRuleNumber = 1;
  private String loadStatus = "new memory (no file yet)";

  /** Opens the store, loading {@code file} if it exists; a bad file is ignored, not fatal. */
  public EpisodeStore(Path file, EmbeddingModel embeddings) {
    this.file = file;
    this.embeddings = embeddings;
    if (!Files.exists(file)) {
      return;
    }
    try {
      load();
    } catch (IOException | IllegalArgumentException e) {
      episodes.clear();
      rules.clear();
      nextEpisodeSeq = 0;
      nextRuleNumber = 1;
      loadStatus = "ignored an unreadable or invalid memory file (" + reason(e) + ")";
    }
  }

  /** What happened when the file was opened: new, loaded (with counts), or ignored (and why). */
  public String loadStatus() {
    return loadStatus;
  }

  /**
   * Stores a correctly routed ticket. The text is whitespace-normalised and cut to {@link
   * #MAX_TEXT_CHARS}. Refused (false) when it is blank, looks like a secret, the team is unknown,
   * the same ticket and team are already stored, or the episode counter is used up.
   */
  public boolean addEpisode(String ticket, String team) {
    String text = PromptText.truncate(normalize(ticket), MAX_TEXT_CHARS);
    if (text.isEmpty()
        || !TEAMS.contains(team)
        || LongTermMemoryAgent.containsSecret(text)
        || nextEpisodeSeq >= MAX_COUNT
        || episodes.stream()
            .anyMatch(e -> e.team.equals(team) && e.ticket.equalsIgnoreCase(text))) {
      return false;
    }
    var episode = new Episode();
    episode.seq = nextEpisodeSeq++;
    episode.ticket = text;
    episode.team = team;
    episode.embedding = embeddings.embed(TextSegment.from(text)).content();
    episodes.add(episode);
    if (episodes.size() > MAX_EPISODES) {
      episodes.remove(
          episodes.stream()
              .filter(e -> e != episode)
              .min(Comparator.<Episode>comparingInt(e -> e.uses).thenComparingLong(e -> e.seq))
              .orElseThrow());
    }
    return true;
  }

  /**
   * Returns up to {@code k} episodes whose cosine similarity to {@code query} is at least {@link
   * #MIN_EXAMPLE_SCORE}, best first (equal scores: older first), and counts one use on each.
   */
  public List<EpisodeView> examplesFor(String query, int k) {
    if (query == null || query.isBlank() || k <= 0 || episodes.isEmpty()) {
      return List.of();
    }
    Embedding q = embeddings.embed(TextSegment.from(query)).content();
    List<Scored> best =
        episodes.stream()
            .map(e -> new Scored(e, CosineSimilarity.between(q, e.embedding)))
            .filter(s -> s.score() >= MIN_EXAMPLE_SCORE)
            .sorted(Comparator.comparingDouble(Scored::score).reversed())
            .limit(k)
            .toList();
    best.forEach(s -> s.episode().uses = Math.min(s.episode().uses + 1, MAX_COUNT));
    return best.stream()
        .map(s -> new EpisodeView(s.episode().ticket, s.episode().team, s.episode().uses))
        .toList();
  }

  /**
   * Stores a lesson {@code text} ("when ... route to <team>") learned from the ticket described by
   * {@code source}. Refused (empty) when the text is blank or over {@link #MAX_TEXT_CHARS}, looks
   * like a secret, the team is unknown or does not end the text, the condition itself says "route
   * to" or names another team (the failure count blames a rule only for the team at its end, so a
   * rule that steers to another team would never be retired), or the same text is stored already,
   * even as a retired rule: a retired lesson cannot come back by being proposed again ({@link
   * #forget} removes it for good). Also refused when the rule counter is used up.
   *
   * @return the new rule's id, unique across runs
   */
  public Optional<String> addRule(String text, String team, String source) {
    String rule = normalize(text);
    if (rule.isEmpty()
        || rule.length() > MAX_TEXT_CHARS
        || !wellFormedRule(rule, team)
        || nextRuleNumber >= MAX_COUNT
        || LongTermMemoryAgent.containsSecret(rule)
        || rules.stream().anyMatch(r -> r.text.equalsIgnoreCase(rule))) {
      return Optional.empty();
    }
    var added = new Rule();
    added.seq = nextRuleNumber;
    added.id = "R" + nextRuleNumber++;
    added.text = rule;
    added.team = team;
    added.source = PromptText.truncate(normalize(source), MAX_TEXT_CHARS);
    added.embedding = embeddings.embed(TextSegment.from(rule)).content();
    rules.add(added);
    if (rules.size() > MAX_RULES) {
      rules.remove(
          rules.stream()
              .filter(r -> r != added)
              .min(
                  Comparator.<Rule, Boolean>comparing(r -> !r.retired)
                      .thenComparingInt(r -> r.uses)
                      .thenComparingLong(r -> r.seq))
              .orElseThrow());
    }
    return Optional.of(added.id);
  }

  /** Returns up to {@code max} rules that are not retired, oldest first. */
  public List<RuleView> activeRules(int max) {
    return rules.stream().filter(r -> !r.retired).limit(Math.max(0, max)).map(Rule::view).toList();
  }

  /**
   * Returns up to {@code max} rules that are not retired, oldest first. When more are active than
   * fit, the ones whose text is most similar to {@code query} are chosen (equal scores: older
   * first), so a lesson learned after the first {@code max} can still be shown, used and retired.
   */
  public List<RuleView> rulesFor(String query, int max) {
    List<Rule> active = rules.stream().filter(r -> !r.retired).toList();
    int limit = Math.max(0, max);
    if (active.size() <= limit || query == null || query.isBlank()) {
      return active.stream().limit(limit).map(Rule::view).toList();
    }
    Embedding q = embeddings.embed(TextSegment.from(query)).content();
    Set<Rule> chosen =
        new HashSet<>(
            active.stream()
                .sorted(
                    Comparator.comparingDouble((Rule r) -> CosineSimilarity.between(q, r.embedding))
                        .reversed())
                .limit(limit)
                .toList());
    return active.stream().filter(chosen::contains).map(Rule::view).toList();
  }

  /** Counts one use on each listed rule (the caller passes each id once per ticket). */
  public void markUsed(List<String> ruleIds) {
    rules.stream()
        .filter(r -> ruleIds.contains(r.id))
        .forEach(r -> r.uses = Math.min(r.uses + 1, MAX_COUNT));
  }

  /**
   * Counts one failure on a rule and retires it once it has {@link #RETIRE_AFTER_FAILURES}.
   *
   * @return true if this call retired the rule
   */
  public boolean markFailure(String ruleId) {
    for (Rule r : rules) {
      if (r.id.equals(ruleId) && !r.retired) {
        r.failures++;
        r.retired = r.failures >= RETIRE_AFTER_FAILURES;
        return r.retired;
      }
    }
    return false;
  }

  /** Removes a rule by hand, retired or not; returns whether it existed. */
  public boolean forget(String ruleId) {
    return rules.removeIf(r -> r.id.equals(ruleId));
  }

  /** Returns a snapshot of the episodes, oldest first. */
  public List<EpisodeView> episodes() {
    return episodes.stream().map(e -> new EpisodeView(e.ticket, e.team, e.uses)).toList();
  }

  /** Returns a snapshot of all rules, retired ones too, oldest first. */
  public List<RuleView> rules() {
    return rules.stream().map(Rule::view).toList();
  }

  /**
   * Writes everything to the file through a temporary file in the same directory and an atomic
   * move, so a crash never leaves half a file.
   *
   * @throws UncheckedIOException if the write fails
   */
  public void save() {
    ObjectNode root = JSON.createObjectNode();
    root.put("version", 1);
    root.put("nextEpisodeSeq", nextEpisodeSeq);
    root.put("nextRuleNumber", nextRuleNumber);
    ArrayNode eps = root.putArray("episodes");
    for (Episode e : episodes) {
      eps.addObject()
          .put("seq", e.seq)
          .put("ticket", e.ticket)
          .put("team", e.team)
          .put("uses", e.uses);
    }
    ArrayNode rs = root.putArray("rules");
    for (Rule r : rules) {
      rs.addObject()
          .put("id", r.id)
          .put("text", r.text)
          .put("team", r.team)
          .put("source", r.source)
          .put("uses", r.uses)
          .put("failures", r.failures)
          .put("retired", r.retired);
    }
    Path tmp = null;
    try {
      Path parent = file.toAbsolutePath().getParent();
      Files.createDirectories(parent);
      tmp = Files.createTempFile(parent, "episodes", ".tmp");
      JSON.writeValue(tmp.toFile(), root);
      Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    } catch (IOException e) {
      deleteQuietly(tmp);
      throw new UncheckedIOException("Cannot write episode file " + file, e);
    }
  }

  private void load() throws IOException {
    byte[] bytes;
    try (var in = Files.newInputStream(file)) {
      // One bounded read, so a file swapped or grown meanwhile cannot dodge the cap.
      bytes = in.readNBytes(MAX_FILE_BYTES + 1);
    }
    if (bytes.length > MAX_FILE_BYTES) {
      throw new IllegalArgumentException("file is larger than " + MAX_FILE_BYTES + " bytes");
    }
    JsonNode root = JSON.readTree(bytes);
    if (root == null || !root.isObject() || root.path("version").asInt(-1) != 1) {
      throw new IllegalArgumentException("not a version 1 episode file");
    }
    long epCounter = requireCount(root, "nextEpisodeSeq");
    long ruleCounter = requireCount(root, "nextRuleNumber");
    JsonNode epNodes = requireArray(root, "episodes", MAX_EPISODES);
    JsonNode ruleNodes = requireArray(root, "rules", MAX_RULES);

    List<Episode> loadedEpisodes = new ArrayList<>();
    Set<Long> seqs = new HashSet<>();
    int dropped = 0;
    for (JsonNode n : epNodes) {
      var e = new Episode();
      e.seq = requireCount(n, "seq");
      e.ticket = requireText(n, "ticket");
      e.team = requireTeam(n);
      e.uses = (int) requireCount(n, "uses");
      if (e.seq >= MAX_COUNT
          || !seqs.add(e.seq)
          || e.ticket.isEmpty()
          || !e.ticket.equals(normalize(e.ticket))) {
        throw new IllegalArgumentException("duplicate or malformed episode");
      }
      if (LongTermMemoryAgent.containsSecret(e.ticket)) {
        dropped++;
      } else {
        loadedEpisodes.add(e);
      }
    }
    List<Rule> loadedRules = new ArrayList<>();
    Set<String> ids = new HashSet<>();
    Set<String> texts = new HashSet<>();
    for (JsonNode n : ruleNodes) {
      var r = new Rule();
      r.id = requireText(n, "id");
      r.text = requireText(n, "text");
      r.team = requireTeam(n);
      r.source = requireText(n, "source");
      r.uses = (int) requireCount(n, "uses");
      r.failures = (int) requireCount(n, "failures");
      if (!n.path("retired").isBoolean()) {
        throw new IllegalArgumentException("retired must be a boolean");
      }
      r.retired = n.get("retired").asBoolean() || r.failures >= RETIRE_AFTER_FAILURES;
      if (!RULE_ID.matcher(r.id).matches()
          || !ids.add(r.id)
          || !texts.add(r.text.toLowerCase(Locale.ROOT))
          || !r.text.equals(normalize(r.text))
          || !wellFormedRule(r.text, r.team)) {
        throw new IllegalArgumentException("duplicate or malformed rule");
      }
      r.seq = Long.parseLong(r.id.substring(1));
      if (r.seq >= MAX_COUNT) {
        throw new IllegalArgumentException("rule id is out of range");
      }
      ruleCounter = Math.max(ruleCounter, r.seq + 1);
      if (LongTermMemoryAgent.containsSecret(r.text)
          || LongTermMemoryAgent.containsSecret(r.source)) {
        dropped++;
      } else {
        loadedRules.add(r);
      }
    }
    for (Episode e : loadedEpisodes) {
      epCounter = Math.max(epCounter, e.seq + 1);
    }
    if (!loadedEpisodes.isEmpty()) {
      List<Embedding> vectors =
          embeddings
              .embedAll(loadedEpisodes.stream().map(e -> TextSegment.from(e.ticket)).toList())
              .content();
      for (int i = 0; i < loadedEpisodes.size(); i++) {
        loadedEpisodes.get(i).embedding = vectors.get(i);
      }
    }
    if (!loadedRules.isEmpty()) {
      List<Embedding> vectors =
          embeddings
              .embedAll(loadedRules.stream().map(r -> TextSegment.from(r.text)).toList())
              .content();
      for (int i = 0; i < loadedRules.size(); i++) {
        loadedRules.get(i).embedding = vectors.get(i);
      }
    }
    loadedEpisodes.sort(Comparator.comparingLong(e -> e.seq));
    loadedRules.sort(Comparator.comparingLong(r -> r.seq));
    episodes.addAll(loadedEpisodes);
    rules.addAll(loadedRules);
    nextEpisodeSeq = epCounter;
    nextRuleNumber = ruleCounter;
    loadStatus =
        String.format(
            Locale.ROOT,
            "loaded %d episodes and %d rules (%d dropped as secret-like)",
            episodes.size(),
            rules.size(),
            dropped);
  }

  private static JsonNode requireArray(JsonNode parent, String name, int max) {
    JsonNode node = parent.path(name);
    if (!node.isArray() || node.size() > max) {
      throw new IllegalArgumentException(name + " must be an array of at most " + max);
    }
    return node;
  }

  private static long requireCount(JsonNode parent, String name) {
    JsonNode node = parent.path(name);
    if (!node.isIntegralNumber() || !node.canConvertToLong()) {
      throw new IllegalArgumentException(name + " must be an integer");
    }
    long value = node.asLong();
    if (value < 0 || value > MAX_COUNT) {
      throw new IllegalArgumentException(name + " is out of range");
    }
    return value;
  }

  private static String requireText(JsonNode parent, String name) {
    JsonNode node = parent.path(name);
    if (!node.isTextual() || node.asText().length() > MAX_TEXT_CHARS) {
      throw new IllegalArgumentException(name + " must be text of at most " + MAX_TEXT_CHARS);
    }
    return node.asText();
  }

  private static String requireTeam(JsonNode parent) {
    String team = requireText(parent, "team");
    if (!TEAMS.contains(team)) {
      throw new IllegalArgumentException("unknown team");
    }
    return team;
  }

  /**
   * True for {@code when <condition> route to <team>} with a known team whose condition neither
   * says "route to" nor names another team, so the team at the end is the only team the rule steers
   * to.
   */
  static boolean wellFormedRule(String text, String team) {
    String suffix = " route to " + team;
    if (!TEAMS.contains(team)
        || !text.regionMatches(true, 0, "when ", 0, 5)
        || !text.endsWith(suffix)
        || text.length() < 5 + suffix.length()) {
      return false;
    }
    String condition = text.substring(5, text.length() - suffix.length()).toLowerCase(Locale.ROOT);
    return !condition.contains("route to")
        && TEAMS.stream().filter(t -> !t.equals(team)).noneMatch(condition::contains);
  }

  /** Our own validation messages only: a parser's message can quote the hostile file. */
  private static String reason(Exception e) {
    if (e instanceof IllegalArgumentException) {
      return e.getMessage();
    }
    return e instanceof JsonProcessingException ? "not valid JSON" : "cannot read the file";
  }

  private static String normalize(String text) {
    return text == null ? "" : text.strip().replaceAll("\\s+", " ");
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
