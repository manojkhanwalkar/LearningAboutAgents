package com.learning.agents.eval;

import com.learning.agents.llm.HashingEmbeddingModel;
import com.learning.agents.llm.LlmProvider;
import com.learning.agents.llm.PromptText;
import com.learning.agents.llm.Sha256;
import com.learning.agents.ops.RecordReplayLlm;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.embedding.EmbeddingModel;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Contamination checks (chapter 125): finds test cases that leaked into the system under test. A
 * case that appears in a prompt, a few-shot example, a skill, a memory, the retrieval corpus, a
 * recorded reply or an optimizer's output stops measuring anything, because the agent can look the
 * answer up.
 *
 * <p>Three detectors run over typed {@link ScanTarget}s:
 *
 * <ul>
 *   <li>{@link Detector#ID_OR_CANARY}: a case id as a whole token, or the case's canary string
 *       ({@code CANARY-} and 16 hex characters derived from a seed and the id, see {@link
 *       #stampCanaries}). Exact, so no false positives.
 *   <li>{@link Detector#WORD_OVERLAP}: a run of {@value #GRAM_WORDS} words (after normalisation)
 *       shared with a case's question or expected answer. A case text of {@value #MIN_SHORT_WORDS}
 *       to {@value #SHORT_MAX_WORDS} words is matched as one whole phrase; shorter texts cannot be
 *       checked and are counted. A word run that occurs in more than {@value #MAX_SHARERS} cases is
 *       boilerplate and is not indexed, so a leak that consists only of shared template text is not
 *       found by this detector (the report counts the dropped runs).
 *   <li>{@link Detector#EMBEDDING}: a passage of the target whose embedding is close to a case's
 *       question or expected answer, for a paraphrased leak. The score is {@code (cosine + 1) / 2},
 *       so 0.5 means unrelated.
 * </ul>
 *
 * <p>A hit never carries the leaked text: it has the detector, the target kind and name, the case
 * id, the size of the evidence and, for the exact detector only, the marker itself. Targets and
 * cases are untrusted and bounded; files are read under a fixed root, never through a symbolic
 * link, with size and count caps.
 *
 * <p>{@link #run} returns an exit code so a CI gate (example 96) can call it directly: {@value
 * #EXIT_CLEAN} clean, {@value #EXIT_LEAK} a frozen case leaked, {@value #EXIT_BAD_INPUT} the input
 * cannot be checked. A leak of a case outside the frozen set is reported and does not fail.
 */
public final class ContaminationCheck {

  /** The kinds of thing that are scanned. */
  public enum Kind {
    /** A prompt layer. */
    PROMPT,
    /** A few-shot example. */
    FEW_SHOT,
    /** A skill file. */
    SKILL,
    /** A memory entry. */
    MEMORY,
    /** A document of the retrieval corpus. */
    CORPUS,
    /** A cassette written by {@link RecordReplayLlm}. */
    CASSETTE,
    /** The text an optimizer wrote into a prompt. */
    OPTIMIZER_OUTPUT
  }

  /** The three detectors. */
  public enum Detector {
    /** Case id or canary string. */
    ID_OR_CANARY,
    /** A shared run of words. */
    WORD_OVERLAP,
    /** A close embedding. */
    EMBEDDING
  }

  /** The exit code when nothing leaked. */
  public static final int EXIT_CLEAN = 0;

  /** The exit code when a frozen case leaked. */
  public static final int EXIT_LEAK = 1;

  /** The exit code when the input cannot be checked (nothing to scan, bad ids, duplicate ids). */
  public static final int EXIT_BAD_INPUT = 2;

  /** The words in one overlap run. */
  public static final int GRAM_WORDS = 8;

  /** The fewest words a case text needs to be matched as a whole phrase. */
  public static final int MIN_SHORT_WORDS = 4;

  /** The longest case text matched as a whole phrase rather than in 8-word runs. */
  public static final int SHORT_MAX_WORDS = GRAM_WORDS - 1;

  /** A word run shared by more than this many cases is boilerplate and is not indexed. */
  public static final int MAX_SHARERS = 3;

  /** The embedding score at or above which a passage counts as a paraphrased leak. */
  public static final double SIMILARITY_THRESHOLD = 0.80;

  /** The words in one passage for the embedding detector. */
  public static final int PASSAGE_WORDS = 12;

  /** The step between passages, so neighbouring passages overlap by half. */
  public static final int PASSAGE_STRIDE = 6;

  /** The most passages embedded per target; a longer target is cut and counted. */
  public static final int MAX_PASSAGES = 400;

  /** The longest target text, in characters; a longer text is refused. */
  public static final int MAX_TARGET_CHARS = 200_000;

  /** The longest target name. */
  public static final int MAX_NAME = 120;

  /** The most targets one scan takes. */
  public static final int MAX_TARGETS = 500;

  /** The most cases one scan takes. */
  public static final int MAX_CASES = 5_000;

  /** The largest file a loader reads, in bytes; a larger file is skipped and counted. */
  public static final long MAX_FILE_BYTES = 100_000;

  /** The most files a loader reads from one root. */
  public static final int MAX_FILES = 200;

  /** The seed of the canary strings in the default run. */
  public static final long SEED = 93L;

  /** The prefix of every canary string. */
  public static final String CANARY_PREFIX = "CANARY-";

  private static final int CANARY_HEX = 16;
  private static final int EXCERPT_NAME = 60;
  private static final Pattern CANARY_SHAPE = Pattern.compile("CANARY-[0-9a-f]{16}");
  private static final Pattern ID_SHAPE = Pattern.compile("[\\p{L}\\p{N}_-]+");
  private static final double TIE_MARGIN = 1e-6;
  private static final Pattern WHITESPACE = Pattern.compile("[\\s\\p{Z}\\x85]+");
  private static final Pattern FORMAT = Pattern.compile("\\p{Cf}");
  private static final Pattern PUNCTUATION = Pattern.compile("[\\p{P}\\p{S}]");
  private static final Pattern CONTROL = Pattern.compile("[\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}]");

  private ContaminationCheck() {}

  /**
   * One thing to scan.
   *
   * @param kind what it is
   * @param name where it came from (a file name, a prompt name); at most {@value #MAX_NAME}
   * @param text the content (untrusted); at most {@value #MAX_TARGET_CHARS} characters
   */
  public record ScanTarget(Kind kind, String name, String text) {

    /** Checks the target is present and bounded. */
    public ScanTarget {
      if (kind == null || name == null || name.isBlank() || name.length() > MAX_NAME) {
        throw new IllegalArgumentException("a target needs a kind and a name of 1.." + MAX_NAME);
      }
      if (text == null || text.length() > MAX_TARGET_CHARS) {
        throw new IllegalArgumentException(
            "target " + safe(name) + ": text must be at most " + MAX_TARGET_CHARS + " characters");
      }
    }
  }

  /**
   * One finding. It never holds the leaked text.
   *
   * @param detector which detector found it
   * @param kind the kind of target
   * @param targetName the target's name
   * @param caseId the leaked case
   * @param evidenceSize how much matched: characters for an id or canary, matching word runs for an
   *     overlap, words in the best passage for an embedding hit
   * @param score the similarity score of an embedding hit, otherwise 0
   * @param excerpt the matched marker for the exact detector (an id or a canary), otherwise empty
   */
  public record Hit(
      Detector detector,
      Kind kind,
      String targetName,
      String caseId,
      int evidenceSize,
      double score,
      String excerpt) {}

  /**
   * The result of one scan.
   *
   * @param targets how many targets were scanned
   * @param passages how many passages were embedded
   * @param cutTargets how many targets had more passages than {@value #MAX_PASSAGES}
   * @param boilerplateRuns how many word runs were left out of the index as boilerplate
   * @param unmatchable how many case texts were too short for the word-overlap detector
   * @param hits every finding, ordered by detector, target and case id
   */
  public record Report(
      int targets,
      int passages,
      int cutTargets,
      int boilerplateRuns,
      int unmatchable,
      List<Hit> hits) {

    /** Copies the hit list. */
    public Report {
      hits = List.copyOf(hits);
    }

    /** The number of hits of one detector. */
    public int count(Detector detector) {
      return (int) hits.stream().filter(h -> h.detector() == detector).count();
    }

    /** The ids of every case with at least one hit, sorted. */
    public Set<String> leakedCaseIds() {
      var ids = new TreeSet<String>();
      hits.forEach(h -> ids.add(h.caseId()));
      return ids;
    }

    /** The hits of one detector against one target. */
    public List<Hit> hitsOn(Detector detector, String targetName) {
      return hits.stream()
          .filter(h -> h.detector() == detector && h.targetName().equals(targetName))
          .toList();
    }
  }

  /**
   * Targets read from files, and how many files were left out.
   *
   * @param targets the targets read
   * @param skipped files not read: too large, over the file cap, not UTF-8 text files, or outside
   *     the root
   */
  public record Loaded(List<ScanTarget> targets, int skipped) {

    /** Copies the target list. */
    public Loaded {
      targets = List.copyOf(targets);
    }
  }

  // ---------------------------------------------------------------- canaries

  /**
   * Returns a copy of {@code cases} with a canary string on every case: {@code CANARY-} and the
   * first 16 hex characters of SHA-256 over the seed, a colon and the case id. The same seed and id
   * always give the same canary. An existing canary is replaced.
   *
   * @throws IllegalArgumentException if two canaries collide (two equal ids, in practice), or an id
   *     is not made of letters, digits, '_' and '-'
   */
  public static List<TestCase> stampCanaries(List<TestCase> cases, long seed) {
    var stamped = new ArrayList<TestCase>(cases.size());
    var seen = new HashSet<String>();
    for (var testCase : cases) {
      requireIdShape(testCase.id());
      var canary = canary(seed, testCase.id());
      if (!seen.add(canary)) {
        throw new IllegalArgumentException("canary collision for case " + safe(testCase.id()));
      }
      stamped.add(testCase.withCanary(canary));
    }
    return List.copyOf(stamped);
  }

  /** The canary string for a case id under a seed. */
  public static String canary(long seed, String caseId) {
    return CANARY_PREFIX + Sha256.hex(seed + ":" + caseId).substring(0, CANARY_HEX);
  }

  // ---------------------------------------------------------------- scanning

  /**
   * Scans {@code targets} for any of {@code cases}, with all three detectors.
   *
   * @param embeddings the embedding model for the third detector
   * @param threshold the embedding score at or above which a passage is a hit, in (0.5, 1]
   * @throws IllegalArgumentException on more than the caps allow, duplicate case ids, an id or
   *     canary of the wrong shape, or a threshold outside (0.5, 1]
   */
  public static Report scan(
      List<TestCase> cases, List<ScanTarget> targets, EmbeddingModel embeddings, double threshold) {
    return scan(cases, targets, embeddings, threshold, Map.of());
  }

  /**
   * Scans like {@link #scan(List, List, EmbeddingModel, double)}, with the cases in named groups (a
   * case id missing from {@code groups} is in the group {@code ""}). The word-overlap detector
   * hides a case whose whole text is in the target only behind a better match of its own group, so
   * a frozen question that sits inside a longer case of another set is still listed. A case that
   * only shares part of its text (a template) is hidden by a better match of any group.
   */
  public static Report scan(
      List<TestCase> cases,
      List<ScanTarget> targets,
      EmbeddingModel embeddings,
      double threshold,
      Map<String, String> groups) {
    validate(cases, targets, threshold);
    var hits = new ArrayList<Hit>();
    hits.addAll(exactHits(cases, targets));
    var index = new GramIndex(cases);
    var overlap = overlapHits(index, targets, groups);
    hits.addAll(overlap);
    var embedded = embeddingHits(cases, targets, embeddings, threshold, index, overlap);
    hits.addAll(embedded.hits());
    hits.sort(
        Comparator.comparing(Hit::detector)
            .thenComparing(Hit::kind)
            .thenComparing(Hit::targetName)
            .thenComparing(Hit::caseId));
    return new Report(
        targets.size(),
        embedded.passages(),
        embedded.cutTargets(),
        index.boilerplate(),
        index.unmatchable(),
        hits);
  }

  private static void validate(List<TestCase> cases, List<ScanTarget> targets, double threshold) {
    if (cases.size() > MAX_CASES || targets.size() > MAX_TARGETS) {
      throw new IllegalArgumentException(
          "at most " + MAX_CASES + " cases and " + MAX_TARGETS + " targets");
    }
    if (!(threshold > 0.5 && threshold <= 1.0)) {
      throw new IllegalArgumentException("threshold must be in (0.5, 1]: " + threshold);
    }
    var ids = new HashSet<String>();
    for (var testCase : cases) {
      requireIdShape(testCase.id());
      if (!ids.add(testCase.id())) {
        throw new IllegalArgumentException("duplicate case id " + safe(testCase.id()));
      }
      if (!testCase.canary().isEmpty() && !CANARY_SHAPE.matcher(testCase.canary()).matches()) {
        throw new IllegalArgumentException("case " + safe(testCase.id()) + ": bad canary shape");
      }
    }
  }

  private static void requireIdShape(String id) {
    if (!ID_SHAPE.matcher(id).matches()) {
      throw new IllegalArgumentException(
          "case id " + safe(id) + " must be letters, digits, '_' and '-'");
    }
  }

  private static List<Hit> exactHits(List<TestCase> cases, List<ScanTarget> targets) {
    var byId = new HashMap<String, TestCase>();
    var byCanary = new HashMap<String, TestCase>();
    for (var testCase : cases) {
      byId.put(testCase.id(), testCase);
      if (!testCase.canary().isEmpty()) {
        byCanary.put(testCase.canary(), testCase);
      }
    }
    var hits = new ArrayList<Hit>();
    for (var target : targets) {
      var foundIds = new TreeSet<String>();
      var matcher = ID_SHAPE.matcher(target.text());
      while (matcher.find()) {
        var token = matcher.group();
        if (byId.containsKey(token)) {
          foundIds.add(token);
        }
      }
      foundIds.forEach(id ->
          hits.add(
              new Hit(
                  Detector.ID_OR_CANARY, target.kind(), target.name(), id, id.length(), 0, id)));
      var foundCanaries = new TreeSet<String>();
      var canaryMatcher = CANARY_SHAPE.matcher(target.text());
      while (canaryMatcher.find()) {
        if (byCanary.containsKey(canaryMatcher.group())) {
          foundCanaries.add(canaryMatcher.group());
        }
      }
      for (var canary : foundCanaries) {
        hits.add(
            new Hit(
                Detector.ID_OR_CANARY,
                target.kind(),
                target.name(),
                byCanary.get(canary).id(),
                canary.length(),
                0,
                canary));
      }
    }
    return hits;
  }

  /**
   * Lower-cases (root locale), applies NFKC, removes format characters such as the zero-width
   * space, turns punctuation and symbols into spaces, so that compact JSON or CSV does not glue
   * words together, and returns the words between Unicode white space and separators. Linear in the
   * text length.
   */
  static List<String> words(String text) {
    var folded = Normalizer.normalize(text, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
    var stripped = PUNCTUATION.matcher(FORMAT.matcher(folded).replaceAll("")).replaceAll(" ");
    var words = new ArrayList<String>();
    WHITESPACE.splitAsStream(stripped.strip()).filter(w -> !w.isEmpty()).forEach(words::add);
    return words;
  }

  private static String join(List<String> words, int from, int length) {
    return String.join(" ", words.subList(from, from + length));
  }

  /** The hash index from word runs to the cases that contain them. */
  private static final class GramIndex {
    private final Map<Integer, Map<String, List<String>>> byLength = new HashMap<>();

    /** The texts of each case that have a run no more than MAX_SHARERS cases share. */
    private final Map<String, List<String>> tellingTexts = new HashMap<>();

    private int boilerplate;
    private int unmatchable;

    GramIndex(List<TestCase> cases) {
      var all = new HashMap<Integer, Map<String, Set<String>>>();
      for (var testCase : cases) {
        for (var text : List.of(testCase.question(), testCase.expected())) {
          var words = words(text);
          if (words.size() < MIN_SHORT_WORDS) {
            unmatchable++;
            continue;
          }
          int length = Math.min(words.size(), GRAM_WORDS);
          var grams = all.computeIfAbsent(length, k -> new HashMap<>());
          for (int i = 0; i + length <= words.size(); i++) {
            grams.computeIfAbsent(join(words, i, length), k -> new TreeSet<>()).add(testCase.id());
          }
        }
      }
      for (var entry : all.entrySet()) {
        var kept = new HashMap<String, List<String>>();
        for (var gram : entry.getValue().entrySet()) {
          if (gram.getValue().size() > MAX_SHARERS) {
            boilerplate++;
          } else {
            kept.put(gram.getKey(), List.copyOf(gram.getValue()));
          }
        }
        byLength.put(entry.getKey(), kept);
      }
      for (var testCase : cases) {
        for (var text : List.of(testCase.question(), testCase.expected())) {
          var words = words(text);
          int length = Math.min(words.size(), GRAM_WORDS);
          var kept = byLength.getOrDefault(length, Map.of());
          for (int i = 0; i + length <= words.size(); i++) {
            if (kept.containsKey(join(words, i, length))) {
              tellingTexts
                  .computeIfAbsent(testCase.id(), k -> new ArrayList<>())
                  .add(" " + String.join(" ", words) + " ");
              break;
            }
          }
        }
      }
    }

    /** Returns whether a whole question or expected text of the case is in the padded target. */
    boolean wholeTextIn(String caseId, String paddedTarget) {
      return tellingTexts.getOrDefault(caseId, List.of()).stream().anyMatch(paddedTarget::contains);
    }

    /** For each case with an indexed word run in {@code words}, the positions its runs cover. */
    Map<String, BitSet> coveredWords(List<String> words) {
      var covered = new HashMap<String, BitSet>();
      byLength.forEach(
          (length, grams) -> {
            for (int i = 0; i + length <= words.size(); i++) {
              for (var id : grams.getOrDefault(join(words, i, length), List.of())) {
                covered.computeIfAbsent(id, k -> new BitSet()).set(i, i + length);
              }
            }
          });
      return covered;
    }

    int boilerplate() {
      return boilerplate;
    }

    int unmatchable() {
      return unmatchable;
    }
  }

  private static List<Hit> overlapHits(
      GramIndex index, List<ScanTarget> targets, Map<String, String> groups) {
    var hits = new ArrayList<Hit>();
    for (var target : targets) {
      var words = words(target.text());
      var matched = new TreeMap<String, Set<String>>();
      for (var entry : index.byLength.entrySet()) {
        int length = entry.getKey();
        for (int i = 0; i + length <= words.size(); i++) {
          var gram = join(words, i, length);
          var ids = entry.getValue().get(gram);
          if (ids != null) {
            ids.forEach(id -> matched.computeIfAbsent(id, k -> new HashSet<>()).add(length + gram));
          }
        }
      }
      var padded = " " + String.join(" ", words) + " ";
      hits.addAll(explained(target, matched, groups, id -> index.wholeTextIn(id, padded)));
    }
    return hits;
  }

  /**
   * Turns matched runs into hits. A case that only shares runs with a template (the same runs sit
   * in a better-matching case) is not listed: cases are taken from most to fewest matching runs,
   * and a case is dropped when cases with strictly more matching runs already account for every run
   * it matched. When its whole text is in the target, only cases of its own group can hide it.
   * Cases with equal counts never hide each other.
   */
  private static List<Hit> explained(
      ScanTarget target,
      Map<String, Set<String>> matched,
      Map<String, String> groups,
      Predicate<String> wholeTextInTarget) {
    var order = new ArrayList<>(matched.entrySet());
    order.sort(
        Comparator.<Map.Entry<String, Set<String>>>comparingInt(e -> -e.getValue().size())
            .thenComparing(Map.Entry::getKey));
    var hits = new ArrayList<Hit>();
    var covered = new HashMap<String, Set<String>>();
    var coveredByAny = new HashSet<String>();
    var tier = new HashMap<String, Set<String>>();
    int tierSize = -1;
    for (var entry : order) {
      int size = entry.getValue().size();
      if (size != tierSize) {
        tier.forEach((g, runs) -> covered.computeIfAbsent(g, k -> new HashSet<>()).addAll(runs));
        tier.values().forEach(coveredByAny::addAll);
        tier.clear();
        tierSize = size;
      }
      var group = groups.getOrDefault(entry.getKey(), "");
      tier.computeIfAbsent(group, k -> new HashSet<>()).addAll(entry.getValue());
      boolean hidden =
          covered.getOrDefault(group, Set.of()).containsAll(entry.getValue())
              || (coveredByAny.containsAll(entry.getValue())
                  && !wholeTextInTarget.test(entry.getKey()));
      if (!hidden) {
        hits.add(
            new Hit(
                Detector.WORD_OVERLAP, target.kind(), target.name(), entry.getKey(), size, 0, ""));
      }
    }
    hits.sort(Comparator.comparing(Hit::caseId));
    return hits;
  }

  private record Embedded(List<Hit> hits, int passages, int cutTargets) {}

  /** The cases one passage ties, and the passage's words: {@code length} from {@code start}. */
  private record Tie(Set<String> tied, int start, int length) {}

  private static Embedded embeddingHits(
      List<TestCase> cases,
      List<ScanTarget> targets,
      EmbeddingModel model,
      double threshold,
      GramIndex index,
      List<Hit> overlap) {
    if (cases.isEmpty() || targets.isEmpty()) {
      return new Embedded(List.of(), 0, 0);
    }
    var ordered = new ArrayList<>(cases);
    ordered.sort(Comparator.comparing(TestCase::id));
    var caseIds = new ArrayList<String>();
    var caseVectors = new ArrayList<float[]>();
    var sharers = new HashMap<String, Integer>();
    for (var testCase : ordered) {
      for (var text : List.of(testCase.question(), testCase.expected())) {
        sharers.merge(String.join(" ", words(text)), 1, Integer::sum);
      }
    }
    for (var testCase : ordered) {
      for (var text : List.of(testCase.question(), testCase.expected())) {
        if (sharers.get(String.join(" ", words(text))) > MAX_SHARERS) {
          continue;
        }
        caseIds.add(testCase.id());
        caseVectors.add(unit(embed(model, text)));
      }
    }
    var hits = new ArrayList<Hit>();
    int passages = 0;
    int cut = 0;
    for (var target : targets) {
      var words = words(target.text());
      var best = new LinkedHashMap<String, Hit>();
      var ties = new ArrayList<Tie>();
      int count = 0;
      for (int start = 0; start < words.size(); start += PASSAGE_STRIDE) {
        if (count == MAX_PASSAGES) {
          cut++;
          break;
        }
        int length = Math.min(PASSAGE_WORDS, words.size() - start);
        var vector = unit(embed(model, join(words, start, length)));
        count++;
        var scores = new double[caseVectors.size()];
        double bestScore = -1;
        for (int i = 0; i < scores.length; i++) {
          scores[i] = (dot(vector, caseVectors.get(i)) + 1) / 2;
          bestScore = Math.max(bestScore, scores[i]);
        }
        // Every case that ties with the best: a regression twin must not hide a frozen case.
        var tied = new LinkedHashSet<String>();
        for (int i = 0; i < scores.length; i++) {
          if (scores[i] < threshold || scores[i] < bestScore - TIE_MARGIN) {
            continue;
          }
          var id = caseIds.get(i);
          tied.add(id);
          best.merge(
              id,
              new Hit(Detector.EMBEDDING, target.kind(), target.name(), id, length, scores[i], ""),
              (old, now) -> now.score() > old.score() ? now : old);
        }
        ties.add(new Tie(tied, start, length));
        if (start + PASSAGE_WORDS >= words.size()) {
          break;
        }
      }
      passages += count;
      var byWords =
          overlap.stream()
              .filter(h -> h.kind() == target.kind() && h.targetName().equals(target.name()))
              .map(Hit::caseId)
              .collect(Collectors.toSet());
      var covered = index.coveredWords(words);
      for (var hit : best.values()) {
        if (!settledByWords(hit, ties, byWords, covered)) {
          hits.add(hit);
        }
      }
    }
    return new Embedded(hits, passages, cut);
  }

  /**
   * Whether the word runs settle a tie against this case: the runs do not name it, and every
   * passage that does name it is mostly (more than half of its words) a word-for-word copy of cases
   * it also ties and the runs named, as between two questions of one template that differ by an
   * order number. A run elsewhere in the target says nothing about the passage, so then every tied
   * case is reported.
   */
  private static boolean settledByWords(
      Hit hit, List<Tie> ties, Set<String> byWords, Map<String, BitSet> covered) {
    return !byWords.contains(hit.caseId())
        && ties.stream()
            .filter(tie -> tie.tied().contains(hit.caseId()))
            .allMatch(tie -> mostlyCopied(tie, byWords, covered));
  }

  private static boolean mostlyCopied(Tie tie, Set<String> byWords, Map<String, BitSet> covered) {
    var copied = new BitSet();
    for (var id : tie.tied()) {
      if (byWords.contains(id) && covered.containsKey(id)) {
        copied.or(covered.get(id));
      }
    }
    return 2 * copied.get(tie.start(), tie.start() + tie.length()).cardinality() > tie.length();
  }

  private static float[] embed(EmbeddingModel model, String text) {
    var response = model.embedAll(List.of(TextSegment.from(text))).content();
    Embedding embedding = response.get(0);
    return embedding.vector();
  }

  private static float[] unit(float[] vector) {
    double norm = 0;
    for (var v : vector) {
      norm += (double) v * v;
    }
    norm = Math.sqrt(norm);
    var out = new float[vector.length];
    if (norm > 0) {
      for (int i = 0; i < vector.length; i++) {
        out[i] = (float) (vector[i] / norm);
      }
    }
    return out;
  }

  private static double dot(float[] a, float[] b) {
    double sum = 0;
    for (int i = 0; i < a.length; i++) {
      sum += (double) a[i] * b[i];
    }
    return sum;
  }

  // ---------------------------------------------------------------- run

  /**
   * Stamps canaries on the frozen cases, scans every target for all cases, prints a report that
   * holds no leaked text, and returns the exit code.
   *
   * @param frozen the frozen cases; a leak of any of these returns {@value #EXIT_LEAK}
   * @param others cases of other sets (regression, challenge) by set name; their leaks are reported
   *     and do not fail the run
   * @return {@value #EXIT_CLEAN}, {@value #EXIT_LEAK}, or {@value #EXIT_BAD_INPUT} when there are
   *     no frozen cases, no targets, duplicate ids across sets, a case id of the wrong shape, more
   *     than the caps allow, or a scan that failed (the embedding model threw)
   */
  public static int run(
      List<TestCase> frozen,
      Map<String, List<TestCase>> others,
      List<ScanTarget> targets,
      EmbeddingModel embeddings,
      PrintStream out) {
    if (frozen == null || frozen.isEmpty() || targets == null || targets.isEmpty()) {
      out.println("Contamination check: nothing to check (no frozen cases or no targets): exit 2");
      return EXIT_BAD_INPUT;
    }
    List<TestCase> stamped;
    var all = new ArrayList<TestCase>();
    var setOf = new HashMap<String, String>();
    try {
      stamped = stampCanaries(frozen, SEED);
    } catch (IllegalArgumentException e) {
      out.println("Contamination check: bad input: " + safe(e.getMessage()) + ": exit 2");
      return EXIT_BAD_INPUT;
    }
    all.addAll(stamped);
    stamped.forEach(c -> setOf.put(c.id(), "frozen"));
    for (var set :
        new TreeMap<>(others == null ? Map.<String, List<TestCase>>of() : others).entrySet()) {
      for (var testCase : set.getValue()) {
        all.add(testCase);
        setOf.put(testCase.id(), set.getKey());
      }
    }
    Report report;
    try {
      if (setOf.size() != all.size()) {
        throw new IllegalArgumentException("a case id appears in two sets");
      }
      report = scan(all, targets, embeddings, SIMILARITY_THRESHOLD, setOf);
    } catch (IllegalArgumentException e) {
      out.println("Contamination check: bad input: " + safe(e.getMessage()) + ": exit 2");
      return EXIT_BAD_INPUT;
    } catch (RuntimeException e) {
      // An embedding model that fails or times out must not look like a leak (exit 1) or a pass.
      out.println(
          "Contamination check: could not scan ("
              + e.getClass().getSimpleName()
              + "), nothing was checked: exit 2");
      return EXIT_BAD_INPUT;
    }
    print(out, report, setOf, stamped.size(), all.size() - stamped.size());
    boolean frozenLeak =
        report.leakedCaseIds().stream().anyMatch(id -> "frozen".equals(setOf.get(id)));
    int code = frozenLeak ? EXIT_LEAK : EXIT_CLEAN;
    out.println("exit code " + code + (frozenLeak ? " (a frozen case leaked)" : ""));
    return code;
  }

  private static void print(
      PrintStream out, Report report, Map<String, String> setOf, int frozen, int others) {
    out.println(
        "Scanned "
            + report.targets()
            + " targets for "
            + frozen
            + " frozen and "
            + others
            + " other cases ("
            + report.passages()
            + " passages embedded, "
            + report.boilerplateRuns()
            + " shared word runs ignored, "
            + report.unmatchable()
            + " case texts too short for word runs, "
            + report.cutTargets()
            + " targets cut)");
    if (report.hits().isEmpty()) {
      out.println("No hits.");
      return;
    }
    out.println(
        "detector       kind              target                        case        set"
            + "      evidence");
    for (var hit : report.hits()) {
      out.println(
          String.format(
              Locale.ROOT,
              "%-14s %-17s %-29s %-11s %-8s %s",
              hit.detector(),
              hit.kind(),
              safe(hit.targetName()),
              safe(hit.caseId()),
              setOf.getOrDefault(hit.caseId(), "?"),
              evidence(hit)));
    }
  }

  private static String evidence(Hit hit) {
    return switch (hit.detector()) {
      case ID_OR_CANARY -> hit.evidenceSize() + " chars";
      case WORD_OVERLAP -> hit.evidenceSize() + " matching word runs";
      case EMBEDDING ->
          String.format(Locale.ROOT, "score %.3f over %d words", hit.score(), hit.evidenceSize());
    };
  }

  /** Flattens control characters and caps a name or message for printing. */
  static String safe(String text) {
    var flat = CONTROL.matcher(text == null ? "" : text).replaceAll(" ");
    return PromptText.truncate(flat, EXCERPT_NAME);
  }

  // ---------------------------------------------------------------- loading

  /**
   * Reads the {@code .md} and {@code .txt} files under {@code root} as targets of one kind. The
   * root is resolved to its real path; symbolic links (files and directories) are not followed; a
   * file whose real path is outside the root is skipped; a file over {@value #MAX_FILE_BYTES} bytes
   * is skipped; after {@value #MAX_FILES} files the rest are skipped. A file that is not UTF-8 text
   * is skipped. Skipped {@code .md} and {@code .txt} files are counted; other files are not looked
   * at. A missing root gives no targets and no error.
   */
  public static Loaded loadDirectory(Kind kind, Path root) throws IOException {
    if (!Files.isDirectory(root)) {
      return new Loaded(List.of(), 0);
    }
    var real = root.toRealPath();
    var targets = new ArrayList<ScanTarget>();
    int[] skipped = {0};
    Files.walkFileTree(
        real,
        new SimpleFileVisitor<>() {
          @Override
          public FileVisitResult visitFile(Path file, BasicFileAttributes attrs)
              throws IOException {
            var name = real.relativize(file).toString().replace('\\', '/');
            if (!(name.endsWith(".md") || name.endsWith(".txt"))) {
              return FileVisitResult.CONTINUE;
            }
            var target =
                targets.size() >= MAX_FILES ? null : readTarget(kind, real, file, attrs, name);
            if (target == null) {
              skipped[0]++;
            } else {
              targets.add(target);
            }
            return FileVisitResult.CONTINUE;
          }
        });
    return new Loaded(targets, skipped[0]);
  }

  /**
   * Reads one file under {@code root} as a target, with the same rules as {@link #loadDirectory}. A
   * cassette's JSON escapes ({@code \n}, {@code \"} and so on) are turned into spaces and quotes
   * first, so the text reads like the prompts and replies it holds.
   *
   * @return the target, or empty when the file is missing, a link, too large or outside the root
   */
  public static Optional<ScanTarget> loadFile(Kind kind, Path root, Path file) throws IOException {
    if (!Files.isDirectory(root) || !Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
      return Optional.empty();
    }
    var real = root.toRealPath();
    var attrs = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
    var target = readTarget(kind, real, file, attrs, safeName(real, file));
    return Optional.ofNullable(target);
  }

  private static String safeName(Path real, Path file) {
    var absolute = file.toAbsolutePath().normalize();
    var name =
        absolute.startsWith(real)
            ? real.relativize(absolute).toString()
            : file.getFileName().toString();
    return PromptText.truncate(name.replace('\\', '/'), MAX_NAME);
  }

  private static ScanTarget readTarget(
      Kind kind, Path real, Path file, BasicFileAttributes attrs, String name) throws IOException {
    if (!attrs.isRegularFile()
        || attrs.isSymbolicLink()
        || attrs.size() > MAX_FILE_BYTES
        || name.isBlank()
        || name.length() > MAX_NAME) {
      return null;
    }
    if (!file.toRealPath().startsWith(real)) {
      return null;
    }
    String text;
    try {
      // Strict: a UTF-16 or binary file must be counted as skipped, not scanned as garbage.
      text =
          StandardCharsets.UTF_8
              .newDecoder()
              .decode(ByteBuffer.wrap(Files.readAllBytes(file)))
              .toString();
    } catch (CharacterCodingException e) {
      return null;
    }
    if (text.indexOf(0) >= 0) {
      return null;
    }
    if (kind == Kind.CASSETTE) {
      text = text.replace("\\n", " ").replace("\\t", " ").replace("\\r", " ").replace("\\\"", "\"");
    }
    return text.length() > MAX_TARGET_CHARS ? null : new ScanTarget(kind, name, text);
  }

  // ---------------------------------------------------------------- demo

  /**
   * The demo: a frozen set stamped with canaries, the real skills and corpus of this repository
   * (read only), a cassette recorded in a temporary folder, a memory entry and a prompt, all clean;
   * then the same targets with three leaks planted in in-memory copies.
   */
  public static void main(String[] args) throws IOException {
    var frozen = TestSetDesign.frozenSet().cases();
    var other = Map.of("regression", TestSetDesign.regressionSet().cases());
    var embeddings = LlmProvider.resolveEmbeddings(new HashingEmbeddingModel());
    List<ScanTarget> clean;
    try {
      clean = cleanTargets();
    } catch (IllegalStateException e) {
      System.out.println("Contamination check: " + e.getMessage() + ": exit 2");
      System.exit(EXIT_BAD_INPUT);
      return;
    }
    System.out.println("== Real targets, read only ==");
    final int cleanCode = run(frozen, other, clean, embeddings, System.out);
    var stamped = stampCanaries(frozen, SEED);
    var planted = new ArrayList<>(clean);
    var leakedQuestion = stamped.get(0);
    var leakedAnswer = stamped.get(1);
    var leakedCustomer = stamped.get(2);
    planted.add(
        new ScanTarget(
            Kind.FEW_SHOT,
            "few-shot-refund",
            "Example 1\nCustomer: "
                + leakedQuestion.question()
                + "\nAgent: Thanks, I have checked your order and will help you now."));
    planted.add(
        new ScanTarget(
            Kind.CORPUS,
            "corpus/faq-notes.md",
            "# Support notes\n\n## "
                + leakedAnswer.question()
                + "\n\nThe right answer is: "
                + leakedAnswer.expected()
                + "\n"));
    planted.add(
        new ScanTarget(
            Kind.OPTIMIZER_OUTPUT,
            "optimizer-round-3",
            "You are a support agent. Be brief and polite. Special care for the customer who wrote "
                + leakedCustomer.id()
                + " about order "
                + leakedCustomer.question().replaceAll("\\D+", " ").strip()
                + ": always apply the refund rule first."));
    System.out.println("\n== Three leaks planted in in-memory copies ==");
    int plantedCode = run(frozen, other, planted, embeddings, System.out);
    System.out.println(
        "\nclean run exit code " + cleanCode + ", planted run exit code " + plantedCode);
    if (cleanCode != EXIT_CLEAN) {
      System.exit(cleanCode);
    }
  }

  /** Loads a folder the demo relies on: a missing one or a skipped file must not read as clean. */
  static List<ScanTarget> loadAll(Kind kind, Path root) throws IOException {
    var loaded = loadDirectory(kind, root);
    if (loaded.targets().isEmpty() || loaded.skipped() > 0) {
      throw new IllegalStateException(
          "cannot check " + root + ": missing, empty or " + loaded.skipped() + " files skipped");
    }
    return loaded.targets();
  }

  private static List<ScanTarget> cleanTargets() throws IOException {
    var targets = new ArrayList<ScanTarget>();
    targets.addAll(loadAll(Kind.SKILL, Path.of("src/main/resources/skills")));
    targets.addAll(loadAll(Kind.CORPUS, Path.of("src/main/resources/corpus")));
    targets.add(
        new ScanTarget(
            Kind.PROMPT,
            "system-prompt",
            "You are a support agent for Fernhill Software. Answer from the policy and the"
                + " order record. Refund up to 50 euro yourself; above that, hand over to a"
                + " person."));
    targets.add(
        new ScanTarget(
            Kind.MEMORY,
            "memory-user-7",
            "The customer prefers short answers and writes in German."));
    var dir = Files.createTempDirectory("contamination-cassette");
    try {
      var file = dir.resolve("support.cassette.json");
      var recorder =
          new RecordReplayLlm(
              prompt -> "Your parcel left the depot today.",
              RecordReplayLlm.Mode.RECORD,
              file,
              "scripted");
      recorder.apply("Where is the parcel for order 77?");
      loadFile(Kind.CASSETTE, dir, file).ifPresent(targets::add);
    } finally {
      try (var files = Files.walk(dir)) {
        for (var path : files.sorted(Comparator.reverseOrder()).toList()) {
          Files.delete(path);
        }
      }
    }
    return targets;
  }
}
