package com.learning.agents.eval;

import com.learning.agents.eval.AnnotationStore.Label;
import com.learning.agents.eval.LabDataset.LabCase;
import com.learning.agents.fakes.Json;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.SplittableRandom;
import java.util.TreeMap;
import java.util.function.Predicate;
import java.util.function.ToDoubleFunction;

/**
 * The annotation workflow of chapter 129: written guidelines, an assignment with overlap and
 * known-answer checks, agreement (Cohen's kappa for pairs, Krippendorff's alpha for all), a third
 * person who adjudicates disagreements, a measured guideline revision and an export in the lab
 * dataset format. It fails closed: agreement that was not measured in full is never reported as
 * meeting the target.
 */
public final class AnnotationWorkflow {

  /** Agreement below this is not good enough to trust the labels. */
  public static final double TARGET_ALPHA = 0.67;

  /** The share of the cases of a round that a second labeller also scores. */
  public static final double OVERLAP = 0.20;

  /** The number of known-answer checks every labeller gets. */
  public static final int KNOWN_CHECKS = 5;

  /** The lowest accuracy on the known-answer checks that is not flagged (4 of 5). */
  public static final double MIN_KNOWN_ACCURACY = 0.8;

  /** The fewest answers with two labels before agreement can meet the target. */
  public static final int MIN_PAIRED = 10;

  /** The real cases of the first round; the others are the fresh sample of the revision. */
  public static final int FIRST_ROUND_CASES = 40;

  private static final int RESAMPLES = 2000;
  private static final int MAX_DISPUTED = 5;
  private static final long SEED = 97;
  private static final List<String> LABELLERS = List.of("ana", "ben", "cleo");
  private static final String ADJUDICATOR = "dana";
  private static final String NO_RULING = "a disagreement has no ruling";

  private AnnotationWorkflow() {}

  /** Returns the guidelines text of {@code version} (1 or 2) from the class path. */
  public static String guidelines(int version) {
    String resource = "/eval/annotation-guidelines-v" + version + ".md";
    try (InputStream in = AnnotationWorkflow.class.getResourceAsStream(resource)) {
      if (in == null) {
        throw new IllegalArgumentException("no guidelines version " + version);
      }
      return new String(in.readNBytes(64 * 1024), StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new UncheckedIOException("cannot read " + resource, e);
    }
  }

  /**
   * A known-answer check.
   *
   * @param key the answer
   * @param score the right score
   */
  public record Known(String key, int score) {}

  /**
   * Who labels what. A case is assigned with all three of its answers.
   *
   * @param labellers the labellers
   * @param cases the case ids of the round
   * @param byCase for each case id, who labels it
   * @param known the known-answer checks, from cases outside the round
   * @param seed the seed that made it
   */
  public record Plan(
      List<String> labellers,
      List<String> cases,
      Map<String, List<String>> byCase,
      List<Known> known,
      long seed) {

    /** Returns the answers of the round, without the checks. */
    public List<String> items() {
      var items = new ArrayList<String>();
      for (String id : cases) {
        for (String version : LabDataset.VERSIONS) {
          items.add(id + "/" + version);
        }
      }
      return items;
    }

    /** Returns the answers {@code labeller} labels, checks mixed in, in the order shown. */
    public List<String> queue(String labeller) {
      var queue = new ArrayList<String>();
      for (String id : cases) {
        if (byCase.get(id).contains(labeller)) {
          for (String version : LabDataset.VERSIONS) {
            queue.add(id + "/" + version);
          }
        }
      }
      known.forEach(k -> queue.add(k.key()));
      Collections.shuffle(queue, new Random(seed * 31 + labellers.indexOf(labeller)));
      return queue;
    }
  }

  /**
   * Chooses the known-answer checks: {@link #KNOWN_CHECKS} answers, each from a different case, on
   * which both annotators and the adjudicator of the dataset agree.
   *
   * @throws IllegalArgumentException if the dataset does not hold enough
   */
  public static List<Known> knownChecks(List<LabCase> cases, long seed) {
    var shuffled = new ArrayList<>(cases);
    Collections.shuffle(shuffled, new Random(seed));
    var known = new ArrayList<Known>();
    for (LabCase c : shuffled) {
      String version = LabDataset.VERSIONS.get(known.size() % LabDataset.VERSIONS.size());
      var labels = c.labels(version);
      if (!labels.disagree() && labels.annotator1() == labels.adjudicated()) {
        known.add(new Known(c.id() + "/" + version, labels.adjudicated()));
        if (known.size() == KNOWN_CHECKS) {
          return known;
        }
      }
    }
    throw new IllegalArgumentException("not enough unanimous cases for the known-answer checks");
  }

  /**
   * Assigns the cases: equal shares, with the first {@code cases % labellers} labellers getting one
   * more, and {@code round(overlap * cases)} (half up) of them also going to a second labeller,
   * spread evenly.
   *
   * @throws IllegalArgumentException if there are fewer than two labellers or a repeated one, no
   *     cases, or an overlap outside 0 to 1
   */
  public static Plan plan(
      List<String> caseIds, List<String> labellers, double overlap, List<Known> known, long seed) {
    int n = labellers.size();
    if (n < 2 || n != labellers.stream().distinct().count()) {
      throw new IllegalArgumentException("need at least two different labellers");
    }
    if (caseIds.isEmpty() || !(overlap >= 0 && overlap <= 1)) {
      throw new IllegalArgumentException("need cases and an overlap from 0 to 1");
    }
    var cases = new ArrayList<>(caseIds);
    Collections.shuffle(cases, new Random(seed));
    int shared = (int) Math.round(overlap * cases.size());
    var byCase = new LinkedHashMap<String, List<String>>();
    for (int i = 0; i < cases.size(); i++) {
      String first = labellers.get(i % n);
      byCase.put(
          cases.get(i), i < shared ? List.of(first, labellers.get((i + 1) % n)) : List.of(first));
    }
    return new Plan(List.copyOf(labellers), List.copyOf(cases), byCase, List.copyOf(known), seed);
  }

  /** Whether the agreement is good enough. */
  public enum Status {
    /**
     * Alpha reaches the target, also without the labellers who failed the known-answer checks, and
     * every answer that two people should score has both scores.
     */
    MET,
    /** Alpha is below the target. */
    BELOW,
    /**
     * It cannot be told: alpha is undefined, scores are missing, there are too few, or the target
     * is reached only with the scores of a labeller who failed the known-answer checks.
     */
    NOT_ESTABLISHED
  }

  /**
   * Cohen's kappa of one pair.
   *
   * @param pair the two labellers, such as {@code ana-ben}
   * @param n the answers both scored
   * @param cases the cases those answers come from
   * @param kappa NaN when undefined
   * @param bootstrap its interval, resampling cases and not their answers
   */
  public record Pair(String pair, int n, int cases, double kappa, Stats.Bootstrap bootstrap) {}

  /**
   * The agreement of one round.
   *
   * @param alpha Krippendorff's alpha, NaN when undefined
   * @param bootstrap its interval, resampling cases and not their answers
   * @param paired the answers with at least two scores
   * @param assignedPairs the answers assigned to at least two people
   * @param missing assigned scores that are missing or skipped, checks left out
   * @param pairs kappa per pair
   * @param flagged the labellers who failed the known-answer checks
   * @param attentiveAlpha alpha without the flagged labellers, NaN when undefined
   * @param attentivePaired the answers with at least two scores from labellers not flagged
   * @param status the verdict
   */
  public record Agreement(
      double alpha,
      Stats.Bootstrap bootstrap,
      int paired,
      int assignedPairs,
      int missing,
      List<Pair> pairs,
      List<String> flagged,
      double attentiveAlpha,
      int attentivePaired,
      Status status) {}

  private static int score(AnnotationStore store, String labeller, String item) {
    Label label = store.label(labeller, item);
    return label == null ? Stats.MISSING : label.score();
  }

  /**
   * The bootstrap resamples whole cases: the three answers of a case are alike and come from the
   * same labellers, so resampling single answers would make the interval too narrow.
   */
  private static Stats.Bootstrap bootstrap(
      List<List<int[]>> byCase, ToDoubleFunction<List<int[]>> statistic) {
    if (byCase.isEmpty()) {
      return new Stats.Bootstrap(new Stats.Interval(Double.NaN, Double.NaN), RESAMPLES, 0);
    }
    return Stats.bootstrap(
        byCase.size(),
        RESAMPLES,
        0.95,
        SEED,
        drawn -> {
          var units = new ArrayList<int[]>();
          for (int index : drawn) {
            units.addAll(byCase.get(index));
          }
          return statistic.applyAsDouble(units);
        });
  }

  /** Keeps the answers that {@code test} accepts, and the cases that still have one. */
  private static List<List<int[]>> keep(List<List<int[]>> byCase, Predicate<int[]> test) {
    return byCase.stream()
        .map(units -> units.stream().filter(test).toList())
        .filter(units -> !units.isEmpty())
        .toList();
  }

  private static List<int[]> flat(List<List<int[]>> byCase) {
    return byCase.stream().flatMap(List::stream).toList();
  }

  private static boolean twoScores(int[] column) {
    return Arrays.stream(column).filter(score -> score != Stats.MISSING).count() > 1;
  }

  /** Measures the agreement on the answers of the round (the known-answer checks left out). */
  public static Agreement agreement(Plan plan, AnnotationStore store) {
    List<String> people = plan.labellers();
    List<String> flagged = flagged(plan, store);
    var all = new ArrayList<List<int[]>>();
    int assignedPairs = 0;
    int missing = 0;
    boolean overlapGap = false;
    for (String id : plan.cases()) {
      List<String> assigned = plan.byCase().get(id);
      var columns = new ArrayList<int[]>();
      for (String version : LabDataset.VERSIONS) {
        int[] column = new int[people.size()];
        for (int p = 0; p < people.size(); p++) {
          column[p] = score(store, people.get(p), id + "/" + version);
          if (column[p] == Stats.MISSING && assigned.contains(people.get(p))) {
            missing++;
            overlapGap |= assigned.size() > 1;
          }
        }
        if (assigned.size() > 1) {
          assignedPairs++;
        }
        columns.add(column);
      }
      all.add(columns);
    }
    List<List<int[]>> byCase = keep(all, AnnotationWorkflow::twoScores);
    var pairs = new ArrayList<Pair>();
    for (int a = 0; a < people.size(); a++) {
      for (int b = a + 1; b < people.size(); b++) {
        pairs.add(pair(people, a, b, byCase));
      }
    }
    List<int[]> paired = flat(byCase);
    List<int[]> attentive =
        paired.stream()
            .map(column -> without(column, people, flagged))
            .filter(AnnotationWorkflow::twoScores)
            .toList();
    double alpha = alpha(paired, people.size());
    double attentiveAlpha = alpha(attentive, people.size());
    Status status;
    if (Double.isNaN(alpha) || overlapGap || paired.size() < MIN_PAIRED) {
      status = Status.NOT_ESTABLISHED;
    } else if (alpha < TARGET_ALPHA) {
      status = Status.BELOW;
    } else {
      boolean holds = attentiveAlpha >= TARGET_ALPHA && attentive.size() >= MIN_PAIRED;
      status = holds ? Status.MET : Status.NOT_ESTABLISHED;
    }
    return new Agreement(
        alpha,
        bootstrap(byCase, units -> alpha(units, people.size())),
        paired.size(),
        assignedPairs,
        missing,
        pairs,
        flagged,
        attentiveAlpha,
        attentive.size(),
        status);
  }

  private static int[] without(int[] column, List<String> people, List<String> flagged) {
    int[] kept = column.clone();
    for (int p = 0; p < kept.length; p++) {
      if (flagged.contains(people.get(p))) {
        kept[p] = Stats.MISSING;
      }
    }
    return kept;
  }

  private static double alpha(List<int[]> units, int coders) {
    int[][] labels = new int[coders][units.size()];
    for (int u = 0; u < units.size(); u++) {
      for (int c = 0; c < coders; c++) {
        labels[c][u] = units.get(u)[c];
      }
    }
    return Stats.krippendorffAlpha(labels, LabDataset.MAX_SCORE + 1);
  }

  private static double kappa(List<int[]> units, int a, int b) {
    return Stats.cohensKappa(
        units.stream().mapToInt(u -> u[a]).toArray(),
        units.stream().mapToInt(u -> u[b]).toArray(),
        LabDataset.MAX_SCORE + 1);
  }

  private static Pair pair(List<String> people, int a, int b, List<List<int[]>> byCase) {
    var both = keep(byCase, u -> u[a] != Stats.MISSING && u[b] != Stats.MISSING);
    List<int[]> units = flat(both);
    return new Pair(
        people.get(a) + "-" + people.get(b),
        units.size(),
        both.size(),
        kappa(units, a, b),
        bootstrap(both, drawn -> kappa(drawn, a, b)));
  }

  /**
   * A labeller's result on the known-answer checks.
   *
   * @param labeller who
   * @param correct checks scored right; a skipped or unanswered check is not right
   * @param total the number of checks
   * @param flagged whether the accuracy is below {@link #MIN_KNOWN_ACCURACY} or there were no
   *     checks
   */
  public record Attention(String labeller, int correct, int total, boolean flagged) {}

  /** Scores every labeller on the known-answer checks. */
  public static List<Attention> attention(Plan plan, AnnotationStore store) {
    var result = new ArrayList<Attention>();
    for (String labeller : plan.labellers()) {
      int correct = 0;
      for (Known k : plan.known()) {
        if (score(store, labeller, k.key()) == k.score()) {
          correct++;
        }
      }
      int total = plan.known().size();
      result.add(
          new Attention(
              labeller, correct, total, total == 0 || correct < MIN_KNOWN_ACCURACY * total));
    }
    return result;
  }

  private static List<String> flagged(Plan plan, AnnotationStore store) {
    return attention(plan, store).stream()
        .filter(Attention::flagged)
        .map(Attention::labeller)
        .toList();
  }

  /**
   * An answer whose scores differ.
   *
   * @param item the answer
   * @param scores each labeller's score (skips left out)
   */
  public record Dispute(String item, Map<String, Integer> scores) {

    int spread() {
      return Collections.max(scores.values()) - Collections.min(scores.values());
    }
  }

  private static Map<String, Integer> scores(Plan plan, AnnotationStore store, String item) {
    var scores = new LinkedHashMap<String, Integer>();
    for (String labeller : plan.labellers()) {
      int score = score(store, labeller, item);
      if (score >= 0) {
        scores.put(labeller, score);
      }
    }
    return scores;
  }

  /** Returns the answers with differing scores, the widest gap first, then by id. */
  public static List<Dispute> disputes(Plan plan, AnnotationStore store) {
    var disputes = new ArrayList<Dispute>();
    for (String item : plan.items()) {
      var scores = scores(plan, store, item);
      if (scores.values().stream().distinct().count() > 1) {
        disputes.add(new Dispute(item, scores));
      }
    }
    disputes.sort(Comparator.comparingInt(Dispute::spread).reversed().thenComparing(Dispute::item));
    return disputes;
  }

  /**
   * The final label of a disputed answer.
   *
   * @param item the answer
   * @param adjudicator the third person
   * @param score the final score
   * @param reason why
   */
  public record Ruling(String item, String adjudicator, int score, String reason) {}

  /**
   * Records the ruling of a third person on a dispute.
   *
   * @throws IllegalArgumentException if the ruling names another answer than the dispute, the
   *     adjudicator is blank or scored the answer, the reason is blank or too long, the score is
   *     off the rubric, or the answer already has a ruling
   */
  public static void adjudicate(Map<String, Ruling> rulings, Dispute dispute, Ruling ruling) {
    if (!dispute.item().equals(ruling.item()) || rulings.containsKey(ruling.item())) {
      throw new IllegalArgumentException("wrong answer or already ruled: " + ruling.item());
    }
    if (ruling.adjudicator().isBlank() || dispute.scores().containsKey(ruling.adjudicator())) {
      throw new IllegalArgumentException("the adjudicator must be a third person");
    }
    if (ruling.reason().isBlank() || ruling.reason().length() > AnnotationStore.MAX_NOTE) {
      throw new IllegalArgumentException("a reason of 1 to 300 characters is required");
    }
    if (ruling.score() < 0 || ruling.score() > LabDataset.MAX_SCORE) {
      throw new IllegalArgumentException("score off the rubric");
    }
    rulings.put(ruling.item(), ruling);
  }

  /**
   * An export.
   *
   * @param json the dataset text, or null when no case qualified
   * @param cases the cases written
   * @param repeated answers with one labeller, written with that score as both annotators
   * @param leftOut case ids left out, with the reason
   */
  public record Export(String json, int cases, int repeated, Map<String, String> leftOut) {}

  /**
   * Writes the labels in the lab dataset format. A case is written only when all three answers have
   * two scores, none from a labeller who failed the known-answer checks (the file names no
   * labellers, so a reader could not tell), and, where they differ, a ruling that equals one of
   * them (the format allows no third score). With {@code repeatSingle} an answer with one score is
   * written with it as both annotators: the agreement in such a file is then not a measurement.
   * With three scores, the first and the first one that differs from it are written.
   */
  public static Export export(
      Plan plan,
      AnnotationStore store,
      Map<String, Ruling> rulings,
      List<LabCase> cases,
      boolean repeatSingle) {
    var byId = new LinkedHashMap<String, LabCase>();
    cases.forEach(c -> byId.put(c.id(), c));
    var rows = new ArrayList<Map<String, Object>>();
    var leftOut = new LinkedHashMap<String, String>();
    List<String> flagged = flagged(plan, store);
    int repeated = 0;
    for (String id : plan.cases()) {
      var labels = new LinkedHashMap<String, Object>();
      int single = 0;
      for (String version : LabDataset.VERSIONS) {
        String item = id + "/" + version;
        var scores = scores(plan, store, item);
        var values = new ArrayList<>(scores.values());
        if (values.isEmpty() || (values.size() == 1 && !repeatSingle)) {
          leftOut.put(id, "an answer has fewer than two scores");
          break;
        }
        if (scores.keySet().stream().anyMatch(flagged::contains)) {
          leftOut.put(id, "a labeller failed the known-answer checks");
          break;
        }
        int first = values.get(0);
        // With three scores, one that differs is written, so a disagreement is never exported as
        // agreement.
        int second = values.stream().filter(v -> v != first).findFirst().orElse(first);
        int adjudicated = first;
        if (values.stream().distinct().count() > 1) {
          Ruling ruling = rulings.get(item);
          if (ruling == null) {
            leftOut.put(id, NO_RULING);
            break;
          }
          if (ruling.score() != first && ruling.score() != second) {
            leftOut.put(id, "a ruling gives a score the format cannot hold");
            break;
          }
          adjudicated = ruling.score();
        }
        single += values.size() == 1 ? 1 : 0;
        var one = new LinkedHashMap<String, Object>();
        one.put("annotator1", first);
        one.put("annotator2", second);
        one.put("adjudicated", adjudicated);
        labels.put(version, one);
      }
      if (leftOut.containsKey(id)) {
        continue;
      }
      repeated += single;
      rows.add(row(byId.get(id), labels));
    }
    String json = rows.isEmpty() ? null : Json.write(Map.of("cases", rows));
    if (json != null) {
      LabDataset.parse(json);
    }
    return new Export(json, rows.size(), repeated, leftOut);
  }

  private static Map<String, Object> row(LabCase c, Map<String, Object> labels) {
    var row = new LinkedHashMap<String, Object>();
    row.put("id", c.id());
    row.put("intent", lower(c.intent()));
    row.put("difficulty", lower(c.difficulty()));
    row.put("style", lower(c.style()));
    row.put("risk", lower(c.risk()));
    row.put("userMessage", c.userMessage());
    row.put("retrievedContext", c.retrievedContext());
    var outputs = new LinkedHashMap<String, Object>();
    LabDataset.VERSIONS.forEach(v -> outputs.put(v, c.output(v)));
    row.put("outputs", outputs);
    row.put("labels", labels);
    return row;
  }

  private static String lower(Enum<?> value) {
    return value.name().toLowerCase(java.util.Locale.ROOT);
  }

  /** Returns the screens of a labeller's queue. */
  static List<AnnotationConsole.Screen> screens(List<String> queue, List<LabCase> cases) {
    var byId = new LinkedHashMap<String, LabCase>();
    cases.forEach(c -> byId.put(c.id(), c));
    return queue.stream()
        .map(key -> {
          int slash = key.indexOf('/');
          LabCase c = byId.get(key.substring(0, slash));
          return new AnnotationConsole.Screen(
              key, c.userMessage(), c.retrievedContext(), c.output(key.substring(slash + 1)));
        })
        .toList();
  }

  /** The habits of the scripted labellers. */
  private enum Habit {
    CAREFUL,
    LENIENT,
    INATTENTIVE
  }

  /**
   * A scripted person: starts from the dataset's adjudicated score and departs from it by habit.
   * The rates are chosen so that version 1 of the guidelines gives low agreement and version 2 a
   * higher one; this is designed in and is not evidence that a revision helps.
   */
  private static int scripted(Habit habit, int truth, String item, int version) {
    var random = new SplittableRandom(SEED + habit.name().hashCode() * 7919L + item.hashCode());
    double slip = random.nextDouble();
    return switch (habit) {
      case CAREFUL -> slip < 0.04 ? Math.abs(truth - 1) : truth;
      case LENIENT -> slip < (version == 1 ? 0.65 : 0.10) ? Math.min(2, truth + 1) : truth;
      case INATTENTIVE -> slip < (version == 1 ? 0.45 : 0.10) ? random.nextInt(3) : truth;
    };
  }

  /** Fills a store as the three scripted labellers would. */
  static AnnotationStore scriptedRound(Plan plan, List<LabCase> cases, int version) {
    var byId = new LinkedHashMap<String, LabCase>();
    cases.forEach(c -> byId.put(c.id(), c));
    var store = AnnotationStore.inMemory(round(plan, cases, version));
    for (int p = 0; p < plan.labellers().size(); p++) {
      String labeller = plan.labellers().get(p);
      Habit habit = Habit.values()[p % Habit.values().length];
      for (String item : plan.queue(labeller)) {
        int slash = item.indexOf('/');
        int truth =
            byId.get(item.substring(0, slash)).labels(item.substring(slash + 1)).adjudicated();
        boolean check = plan.known().stream().anyMatch(k -> k.key().equals(item));
        // Checks are clear-cut: attentive people get them right; the inattentive one always says 2.
        int score =
            check
                ? (habit == Habit.INATTENTIVE ? 2 : truth)
                : scripted(habit, truth, item, version);
        store.add(new Label(labeller, item, score, "", 1000));
      }
    }
    return store;
  }

  /**
   * Names a round: guidelines version, seed, labellers and a digest of the guidelines and of every
   * text shown, the known-answer checks included.
   */
  static String round(Plan plan, List<LabCase> cases, int version) {
    try {
      var shown = new ArrayList<>(plan.items());
      plan.known().forEach(k -> shown.add(k.key()));
      var texts = new ArrayList<Object>();
      texts.add(guidelines(version));
      for (AnnotationConsole.Screen s : screens(shown, cases)) {
        texts.add(List.of(s.key(), s.question(), s.context(), s.answer()));
      }
      // JSON quotes every text, so moving words from one field to the next changes the digest.
      var digest = MessageDigest.getInstance("SHA-256");
      digest.update(Json.write(Map.of("texts", texts)).getBytes(StandardCharsets.UTF_8));
      return "v"
          + version
          + " seed "
          + plan.seed()
          + " "
          + String.join(",", plan.labellers())
          + " "
          + HexFormat.of().formatHex(digest.digest());
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  /** The first round's plan and the fresh sample's plan, over the shipped dataset. */
  static List<Plan> rounds(List<LabCase> cases) {
    List<Known> known = knownChecks(cases, SEED);
    var pool = new ArrayList<String>();
    for (LabCase c : cases) {
      if (known.stream().noneMatch(k -> k.key().startsWith(c.id() + "/"))) {
        pool.add(c.id());
      }
    }
    Collections.shuffle(pool, new Random(SEED));
    Plan first = plan(pool.subList(0, FIRST_ROUND_CASES), LABELLERS, OVERLAP, known, SEED);
    var fresh = pool.subList(FIRST_ROUND_CASES, pool.size());
    var byCase = new LinkedHashMap<String, List<String>>();
    fresh.forEach(id -> byCase.put(id, LABELLERS));
    // The fresh sample is small, so everybody scores all of it.
    Plan second = new Plan(LABELLERS, List.copyOf(fresh), byCase, known, SEED + 1);
    return List.of(first, second);
  }

  private static String format(Stats.Bootstrap b) {
    return b.interval().format()
        + (b.valid() > 0 && b.valid() < b.resamples()
            ? " (" + b.valid() + " of " + b.resamples() + " resamples defined)"
            : "");
  }

  private static void report(PrintStream out, String title, Plan plan, AnnotationStore store) {
    Agreement a = agreement(plan, store);
    out.println(title);
    out.println(
        "  answers with two or more scores: "
            + a.paired()
            + " (assigned to two or more: "
            + a.assignedPairs()
            + "); missing or skipped assigned scores: "
            + a.missing());
    out.println(
        "  Krippendorff's alpha "
            + Stats.number(a.alpha())
            + " "
            + format(a.bootstrap())
            + " over "
            + a.paired()
            + " answers; target "
            + Stats.number(TARGET_ALPHA)
            + ": "
            + a.status());
    if (!a.flagged().isEmpty()) {
      out.println(
          "  alpha without the flagged labellers "
              + a.flagged()
              + ": "
              + Stats.number(a.attentiveAlpha())
              + " over "
              + a.attentivePaired()
              + " answers");
    }
    for (Pair p : a.pairs()) {
      out.println(
          "  kappa "
              + p.pair()
              + " "
              + Stats.number(p.kappa())
              + " "
              + format(p.bootstrap())
              + " (n="
              + p.n()
              + " answers from "
              + p.cases()
              + " cases)");
    }
    for (Attention t : attention(plan, store)) {
      out.println(
          "  known answers "
              + t.labeller()
              + " "
              + Stats.rate(t.correct(), t.total())
              + (t.flagged() ? " FLAGGED" : ""));
    }
  }

  private static void scriptedRun(PrintStream out) {
    List<LabCase> cases = LabDataset.load().cases();
    List<Plan> plans = rounds(cases);
    Plan first = plans.get(0);
    AnnotationStore store = scriptedRound(first, cases, 1);
    out.println(
        "Scripted labellers (ana careful, ben lenient, cleo inattentive): not a measurement.");
    for (String labeller : LABELLERS) {
      long own =
          first.cases().stream().filter(id -> first.byCase().get(id).contains(labeller)).count();
      out.println(
          "  "
              + labeller
              + ": "
              + own
              + " cases, "
              + first.queue(labeller).size()
              + " answers including "
              + first.known().size()
              + " known-answer checks");
    }
    report(out, "Round 1, guidelines version 1, " + first.cases().size() + " cases", first, store);
    var disputes = disputes(first, store);
    var rulings = new LinkedHashMap<String, Ruling>();
    var truth = new LinkedHashMap<String, Integer>();
    cases.forEach(c ->
        LabDataset.VERSIONS.forEach(v -> truth.put(c.id() + "/" + v, c.labels(v).adjudicated())));
    for (Dispute d : disputes) {
      adjudicate(
          rulings,
          d,
          new Ruling(
              d.item(),
              ADJUDICATOR,
              truth.get(d.item()),
              "Matches the rubric against the context."));
    }
    out.println("Adjudicated by " + ADJUDICATOR + ": " + rulings.size() + " disputes");
    Export export = export(first, store, rulings, cases, false);
    out.println(
        "Export (two scores needed): "
            + export.cases()
            + " cases, "
            + export.leftOut().size()
            + " left out");
    printLeftOut(out, export);
    if (agreement(first, store).status() != Status.BELOW) {
      return;
    }
    out.println("Most disputed (up to " + MAX_DISPUTED + "):");
    disputes.stream()
        .limit(MAX_DISPUTED)
        .forEach(d -> out.println("  " + d.item() + " " + d.scores()));
    Plan second = plans.get(1);
    report(
        out,
        "Fresh sample, guidelines version 2, " + second.cases().size() + " cases",
        second,
        scriptedRound(second, cases, 2));
  }

  private static void printLeftOut(PrintStream out, Export export) {
    var reasons = new TreeMap<String, Integer>();
    export.leftOut().values().forEach(reason -> reasons.merge(reason, 1, Integer::sum));
    reasons.forEach((reason, count) -> out.println("  left out, " + reason + ": " + count));
  }

  /** Names a dispute with its scores, so a ruling never applies to other scores. */
  private static String ruledKey(Dispute dispute) {
    return dispute.item() + " " + dispute.scores();
  }

  /** Returns the saved rulings on {@code disputes}. */
  private static Map<String, Ruling> rulings(List<Dispute> disputes, AnnotationStore saved) {
    var rulings = new LinkedHashMap<String, Ruling>();
    for (Dispute d : disputes) {
      Label label = saved.label(ADJUDICATOR, ruledKey(d));
      if (label != null) {
        adjudicate(rulings, d, new Ruling(d.item(), ADJUDICATOR, label.score(), label.note()));
      }
    }
    return rulings;
  }

  /** Returns the screens of the disputes: the answer and the scores given, without names. */
  static List<AnnotationConsole.Screen> rulingScreens(
      List<Dispute> disputes, List<LabCase> cases) {
    var screens = screens(disputes.stream().map(Dispute::item).toList(), cases);
    var result = new ArrayList<AnnotationConsole.Screen>();
    for (int i = 0; i < screens.size(); i++) {
      var s = screens.get(i);
      Dispute d = disputes.get(i);
      String heading = "(scores given: " + d.scores().values() + ")";
      result.add(
          new AnnotationConsole.Screen(
              ruledKey(d), s.question(), s.context(), s.answer(), heading));
    }
    return result;
  }

  /** Writes {@code text} to a new file; an existing file is never overwritten. */
  static void writeNew(Path file, String text) {
    try {
      Files.createDirectories(file.toAbsolutePath().getParent());
      Files.writeString(file, text, StandardOpenOption.CREATE_NEW);
    } catch (FileAlreadyExistsException e) {
      throw new IllegalStateException(file + " exists; move it away first", e);
    } catch (IOException e) {
      throw new UncheckedIOException("cannot write " + file, e);
    }
  }

  /**
   * The command line: no arguments for the scripted run; {@code --label NAME} to label as that
   * person; {@code --adjudicate dana} to rule on the disagreements so far, saved next to the label
   * file; {@code --report} for the agreement of the labels saved so far; {@code --export} to write
   * them in the lab dataset format to a new file next to the label file. The export is refused
   * while a disagreement has no ruling: without those cases the file would show an agreement that
   * the labellers did not have.
   */
  static void run(String[] args, Path file, Writer out, InputStreamReader in, PrintStream print) {
    if (args.length == 0) {
      scriptedRun(print);
      return;
    }
    boolean labelling =
        args.length == 2 && args[0].equals("--label") && LABELLERS.contains(args[1]);
    boolean ruling =
        args.length == 2 && args[0].equals("--adjudicate") && args[1].equals(ADJUDICATOR);
    boolean reading =
        args.length == 1 && (args[0].equals("--report") || args[0].equals("--export"));
    if (!labelling && !ruling && !reading) {
      throw new IllegalArgumentException(
          "usage: [--label ana|ben|cleo | --adjudicate dana | --report | --export]");
    }
    List<LabCase> cases = LabDataset.load().cases();
    Plan plan = rounds(cases).get(0);
    String round = round(plan, cases, 1);
    AnnotationStore store = AnnotationStore.open(file, round);
    AnnotationStore saved =
        AnnotationStore.open(file.resolveSibling("rulings.json"), "rulings " + round);
    List<Dispute> disputes = disputes(plan, store);
    if (ruling) {
      new AnnotationConsole(in, out, Clock.systemUTC())
          .adjudicate(ADJUDICATOR, rulingScreens(disputes, cases), saved, guidelines(1));
    } else if (labelling) {
      new AnnotationConsole(in, out, Clock.systemUTC())
          .run(args[1], screens(plan.queue(args[1]), cases), store, guidelines(1));
    } else if (args[0].equals("--export")) {
      Export export = export(plan, store, rulings(disputes, saved), cases, false);
      if (export.leftOut().containsValue(NO_RULING)) {
        throw new IllegalStateException(
            "some disagreements have no ruling; run --adjudicate " + ADJUDICATOR + " first");
      }
      print.println(
          "Export: "
              + export.cases()
              + " cases, "
              + export.leftOut().size()
              + " left out; agreement "
              + agreement(plan, store).status());
      printLeftOut(print, export);
      if (export.json() != null) {
        writeNew(file.resolveSibling("lab-export.json"), export.json());
      }
    } else {
      report(print, "Saved labels", plan, store);
      disputes.forEach(d -> print.println("  dispute " + d.item() + " " + d.scores()));
    }
  }

  /** Runs the sample. */
  public static void main(String[] args) {
    run(
        args,
        Path.of("target", "annotation", "labels.json"),
        new OutputStreamWriter(System.out, StandardCharsets.UTF_8),
        new InputStreamReader(System.in, StandardCharsets.UTF_8),
        System.out);
  }
}
