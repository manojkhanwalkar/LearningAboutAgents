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
import java.util.Collections;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.SplittableRandom;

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
    /** Alpha reaches the target and every answer that two people should score has both scores. */
    MET,
    /** Alpha is below the target. */
    BELOW,
    /** It cannot be told: alpha is undefined, scores are missing or there are too few. */
    NOT_ESTABLISHED
  }

  /**
   * Cohen's kappa of one pair.
   *
   * @param pair the two labellers, such as {@code ana-ben}
   * @param n the answers both scored
   * @param kappa NaN when undefined
   * @param interval bootstrap interval over the answers
   */
  public record Pair(String pair, int n, double kappa, Stats.Interval interval) {}

  /**
   * The agreement of one round.
   *
   * @param alpha Krippendorff's alpha, NaN when undefined
   * @param interval its bootstrap interval
   * @param paired the answers with at least two scores
   * @param assignedPairs the answers assigned to at least two people
   * @param missing assigned scores that are missing or skipped, checks left out
   * @param pairs kappa per pair
   * @param status the verdict
   */
  public record Agreement(
      double alpha,
      Stats.Interval interval,
      int paired,
      int assignedPairs,
      int missing,
      List<Pair> pairs,
      Status status) {}

  private static int score(AnnotationStore store, String labeller, String item) {
    Label label = store.label(labeller, item);
    return label == null ? Stats.MISSING : label.score();
  }

  private static Stats.Interval interval(int n, java.util.function.ToDoubleFunction<int[]> f) {
    return n == 0
        ? new Stats.Interval(Double.NaN, Double.NaN)
        : Stats.bootstrap(n, RESAMPLES, 0.95, SEED, f).interval();
  }

  /** Measures the agreement on the answers of the round (the known-answer checks left out). */
  public static Agreement agreement(Plan plan, AnnotationStore store) {
    List<String> people = plan.labellers();
    var paired = new ArrayList<int[]>();
    int assignedPairs = 0;
    int missing = 0;
    boolean overlapGap = false;
    for (String item : plan.items()) {
      List<String> assigned = plan.byCase().get(item.substring(0, item.indexOf('/')));
      int[] column = new int[people.size()];
      int rated = 0;
      for (int p = 0; p < people.size(); p++) {
        column[p] = score(store, people.get(p), item);
        if (column[p] != Stats.MISSING) {
          rated++;
        } else if (assigned.contains(people.get(p))) {
          missing++;
          overlapGap |= assigned.size() > 1;
        }
      }
      if (assigned.size() > 1) {
        assignedPairs++;
      }
      if (rated > 1) {
        paired.add(column);
      }
    }
    var pairs = new ArrayList<Pair>();
    for (int a = 0; a < people.size(); a++) {
      for (int b = a + 1; b < people.size(); b++) {
        pairs.add(pair(people, a, b, paired));
      }
    }
    int[] all = new int[paired.size()];
    for (int i = 0; i < all.length; i++) {
      all[i] = i;
    }
    double alpha = alpha(paired, all, people.size());
    Status status;
    if (Double.isNaN(alpha) || overlapGap || paired.size() < MIN_PAIRED) {
      status = Status.NOT_ESTABLISHED;
    } else {
      status = alpha >= TARGET_ALPHA ? Status.MET : Status.BELOW;
    }
    return new Agreement(
        alpha,
        interval(paired.size(), drawn -> alpha(paired, drawn, people.size())),
        paired.size(),
        assignedPairs,
        missing,
        pairs,
        status);
  }

  private static double alpha(List<int[]> units, int[] drawn, int coders) {
    int[][] labels = new int[coders][drawn.length];
    for (int u = 0; u < drawn.length; u++) {
      for (int c = 0; c < coders; c++) {
        labels[c][u] = units.get(drawn[u])[c];
      }
    }
    return Stats.krippendorffAlpha(labels, LabDataset.MAX_SCORE + 1);
  }

  private static Pair pair(List<String> people, int a, int b, List<int[]> units) {
    var both = units.stream().filter(u -> u[a] != Stats.MISSING && u[b] != Stats.MISSING).toList();
    int[] left = both.stream().mapToInt(u -> u[a]).toArray();
    int[] right = both.stream().mapToInt(u -> u[b]).toArray();
    double kappa = Stats.cohensKappa(left, right, LabDataset.MAX_SCORE + 1);
    Stats.Interval interval =
        interval(
            both.size(),
            drawn -> {
              int[] x = new int[drawn.length];
              int[] y = new int[drawn.length];
              for (int i = 0; i < drawn.length; i++) {
                x[i] = left[drawn[i]];
                y[i] = right[drawn[i]];
              }
              return Stats.cohensKappa(x, y, LabDataset.MAX_SCORE + 1);
            });
    return new Pair(people.get(a) + "-" + people.get(b), both.size(), kappa, interval);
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
   * @throws IllegalArgumentException if the adjudicator scored the answer, the reason is blank or
   *     too long, the score is off the rubric, or the answer already has a ruling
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
   * two scores and, where they differ, a ruling that equals one of them (the format allows no third
   * score). With {@code repeatSingle} an answer with one score is written with it as both
   * annotators: the agreement in such a file is then not a measurement.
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
    int repeated = 0;
    for (String id : plan.cases()) {
      var labels = new LinkedHashMap<String, Object>();
      int single = 0;
      for (String version : LabDataset.VERSIONS) {
        String item = id + "/" + version;
        var values = new ArrayList<>(scores(plan, store, item).values());
        if (values.isEmpty() || (values.size() == 1 && !repeatSingle)) {
          leftOut.put(id, "an answer has fewer than two scores");
          break;
        }
        int first = values.get(0);
        int second = values.size() > 1 ? values.get(1) : first;
        int adjudicated = first;
        if (values.stream().distinct().count() > 1) {
          Ruling ruling = rulings.get(item);
          if (ruling == null || (ruling.score() != first && ruling.score() != second)) {
            leftOut.put(id, "a disagreement has no ruling the format can hold");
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

  /** Names a round: its answers, guidelines version, seed, labellers and a digest of the texts. */
  static String round(Plan plan, List<LabCase> cases, int version) {
    try {
      var digest = MessageDigest.getInstance("SHA-256");
      for (AnnotationConsole.Screen s : screens(plan.items(), cases)) {
        digest.update(
            (s.key() + s.question() + s.context() + s.answer()).getBytes(StandardCharsets.UTF_8));
      }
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
            + a.interval().format()
            + " over "
            + a.paired()
            + " answers; target "
            + Stats.number(TARGET_ALPHA)
            + ": "
            + a.status());
    for (Pair p : a.pairs()) {
      out.println(
          "  kappa "
              + p.pair()
              + " "
              + Stats.number(p.kappa())
              + " "
              + p.interval().format()
              + " (n="
              + p.n()
              + ")");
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
   * person; {@code --report} for the agreement of the labels saved so far; {@code --export} to
   * write them in the lab dataset format to a new file next to the label file. The command line
   * records no rulings, so a case with a disagreement is left out of the export.
   */
  static void run(String[] args, Path file, Writer out, InputStreamReader in, PrintStream print) {
    if (args.length == 0) {
      scriptedRun(print);
      return;
    }
    boolean labelling =
        args.length == 2 && args[0].equals("--label") && LABELLERS.contains(args[1]);
    boolean reading =
        args.length == 1 && (args[0].equals("--report") || args[0].equals("--export"));
    if (!labelling && !reading) {
      throw new IllegalArgumentException("usage: [--label ana|ben|cleo | --report | --export]");
    }
    List<LabCase> cases = LabDataset.load().cases();
    Plan plan = rounds(cases).get(0);
    AnnotationStore store = AnnotationStore.open(file, round(plan, cases, 1));
    if (labelling) {
      new AnnotationConsole(in, out, Clock.systemUTC())
          .run(args[1], screens(plan.queue(args[1]), cases), store, guidelines(1));
    } else if (args[0].equals("--export")) {
      Export export = export(plan, store, Map.of(), cases, false);
      print.println(
          "Export: " + export.cases() + " cases, " + export.leftOut().size() + " left out");
      if (export.json() != null) {
        writeNew(file.resolveSibling("lab-export.json"), export.json());
      }
    } else {
      report(print, "Saved labels", plan, store);
      disputes(plan, store).forEach(d -> print.println("  dispute " + d.item() + " " + d.scores()));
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
