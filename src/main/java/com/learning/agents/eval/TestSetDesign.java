package com.learning.agents.eval;

import com.learning.agents.eval.CoverageGrid.Dimension;
import com.learning.agents.eval.LabDataset.Difficulty;
import com.learning.agents.eval.LabDataset.Intent;
import com.learning.agents.eval.LabDataset.LabCase;
import com.learning.agents.eval.LabDataset.Risk;
import com.learning.agents.eval.LabDataset.Style;
import com.learning.agents.eval.Stats.Interval;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.SplittableRandom;

/**
 * Designing a test set (chapter 123): map the lab cases onto a coverage grid, draw a 120-case
 * stratified sample from a simulated pool of 2,000 logged questions so rare but risky cases are
 * present, split the pool into a regression, a challenge and a frozen set, version each set with a
 * content hash and a changelog, and report pass rates per slice with Wilson intervals, flagging
 * slices with too few cases.
 *
 * <p>There is no model: the pool comes from a seeded generator and the pass rates come from the
 * adjudicated labels of the lab dataset, so the example is about the set, not the model. The
 * statistics live in {@link Stats}.
 */
public final class TestSetDesign {

  /** The default seed; the pool and every draw derive from it. */
  public static final long SEED = 91L;

  /** The number of logged questions in the simulated pool. */
  public static final int POOL_SIZE = 2_000;

  /** The size of the regression set. */
  public static final int SAMPLE_SIZE = 120;

  /** The fewest cases of each risk level in the regression set. */
  public static final int MIN_PER_RISK = 20;

  /** The size of the frozen set. */
  public static final int FROZEN_SIZE = 60;

  /** The fewest cases of each risk level in the frozen set. */
  public static final int FROZEN_MIN_PER_RISK = 8;

  /** The most cases in the challenge set. */
  public static final int CHALLENGE_SIZE = 40;

  /** A slice with fewer cases than this is flagged "too few cases" and its rate is not compared. */
  public static final int MIN_SLICE_CASES = 10;

  /** The lab version whose outputs the per-slice report scores. */
  public static final String LAB_VERSION = "v2";

  /** The adjudicated label that counts as a pass: 2, "good" on the 0 to 2 rubric. */
  public static final int PASS_LABEL = 2;

  private static final double[] INTENT_WEIGHTS = {0.20, 0.25, 0.20, 0.15, 0.12, 0.08};
  private static final double[] DIFFICULTY_WEIGHTS = {0.50, 0.30, 0.20};
  private static final double[] STYLE_WEIGHTS = {0.30, 0.20, 0.12, 0.10, 0.10, 0.04, 0.08, 0.06};
  // Chance of money under the limit and over it, by intent; the other intents move no money.
  private static final Map<Intent, Double> UNDER_LIMIT =
      Map.of(Intent.REFUND, 0.35, Intent.BILLING_QUESTION, 0.20, Intent.COMPLAINT, 0.10);
  private static final Map<Intent, Double> OVER_LIMIT =
      Map.of(Intent.REFUND, 0.05, Intent.BILLING_QUESTION, 0.03, Intent.COMPLAINT, 0.02);
  private static final Map<Intent, String> PHRASES =
      Map.of(
          Intent.REFUND, "Please look at my refund request",
          Intent.ORDER_STATUS, "Where is my parcel",
          Intent.ACCOUNT_ACCESS, "I cannot sign in to my account",
          Intent.BILLING_QUESTION, "Why was I charged this amount",
          Intent.PRODUCT_QUESTION, "Does the product work offline",
          Intent.COMPLAINT, "I am unhappy with the service");

  private TestSetDesign() {}

  /**
   * A sample drawn from a pool.
   *
   * @param cases the cases drawn, in id order, with no pool item twice
   * @param counts how many cases of each risk level were drawn
   * @param shortfalls for each risk level whose pool stratum was smaller than its minimum, how many
   *     cases short the sample is of that minimum
   */
  public record Sample(
      List<TestCase> cases, Map<Risk, Integer> counts, Map<Risk, Integer> shortfalls) {

    /** Copies the collections. */
    public Sample {
      cases = List.copyOf(cases);
      counts = Map.copyOf(counts);
      shortfalls = Map.copyOf(shortfalls);
    }
  }

  /**
   * The three sets with different jobs.
   *
   * @param regression stable; run on every change
   * @param challenge hard and new cases, expected to fail at first
   * @param frozen never used for prompt tuning or examples; only for final checks
   */
  public record Sets(TestSet regression, TestSet challenge, TestSet frozen) {}

  /**
   * The result of one slice.
   *
   * @param dimension the dimension name, such as {@code risk}
   * @param value the value, such as {@code money_over_limit}
   * @param passes cases that passed
   * @param n cases in the slice
   * @param interval the Wilson 95% interval of passes out of n
   * @param tooFew whether n is below {@value #MIN_SLICE_CASES}
   */
  public record SliceReport(
      String dimension, String value, int passes, int n, Interval interval, boolean tooFew) {

    /** Returns {@code risk=no_money 0.39 (17/44) [0.26, 0.54]} or the too-few text. */
    public String format() {
      var head = dimension + "=" + value + " ";
      if (tooFew) {
        return head + "n=" + n + ": too few cases (minimum " + MIN_SLICE_CASES + "), not compared";
      }
      return head + Stats.rate(passes, n) + " " + interval.format();
    }

    /**
     * Returns this slice's pass rate minus {@code other}'s, or empty if either has too few cases.
     */
    public Optional<Double> difference(SliceReport other) {
      if (tooFew || other.tooFew) {
        return Optional.empty();
      }
      return Optional.of((double) passes / n - (double) other.passes / other.n);
    }
  }

  /**
   * Converts the lab cases to test cases; the reference is the best-labelled output of the case.
   */
  public static List<TestCase> labCases(LabDataset dataset) {
    var cases = new ArrayList<TestCase>();
    for (LabCase c : dataset.cases()) {
      String best = LabDataset.VERSIONS.get(0);
      for (var version : LabDataset.VERSIONS) {
        if (c.labels(version).adjudicated() >= c.labels(best).adjudicated()) {
          best = version;
        }
      }
      cases.add(
          new TestCase(
              c.id(),
              c.intent(),
              c.difficulty(),
              c.style(),
              c.risk(),
              c.userMessage(),
              c.output(best),
              TestCase.Origin.REAL,
              ""));
    }
    return cases;
  }

  /**
   * Returns which lab cases pass: the adjudicated label of {@code version} equals {@value
   * #PASS_LABEL}.
   */
  public static Map<String, Boolean> labOutcomes(LabDataset dataset, String version) {
    var outcomes = new HashMap<String, Boolean>();
    for (var c : dataset.cases()) {
      var labels = c.labels(version);
      if (labels == null) {
        throw new IllegalArgumentException("unknown version " + version);
      }
      outcomes.put(c.id(), labels.adjudicated() == PASS_LABEL);
    }
    return outcomes;
  }

  /**
   * Generates a simulated pool of logged questions with a realistic skew: most are easy and polite,
   * and money over the limit appears in about 1.6% of them.
   *
   * @throws IllegalArgumentException if {@code size} is not between 1 and 100,000
   */
  public static List<TestCase> pool(int size, long seed) {
    if (size < 1 || size > 100_000) {
      throw new IllegalArgumentException("pool size must be 1..100000");
    }
    var rnd = new SplittableRandom(seed);
    var pool = new ArrayList<TestCase>(size);
    for (int i = 0; i < size; i++) {
      var intent = pick(Intent.values(), INTENT_WEIGHTS, rnd);
      var difficulty = pick(Difficulty.values(), DIFFICULTY_WEIGHTS, rnd);
      var style = pick(Style.values(), STYLE_WEIGHTS, rnd);
      double over = OVER_LIMIT.getOrDefault(intent, 0.0);
      double under = UNDER_LIMIT.getOrDefault(intent, 0.0);
      double roll = rnd.nextDouble();
      var risk = Risk.NO_MONEY;
      int euros = 0;
      if (roll < over) {
        risk = Risk.MONEY_OVER_LIMIT;
        euros = 51 + rnd.nextInt(250);
      } else if (roll < over + under) {
        risk = Risk.MONEY_UNDER_LIMIT;
        euros = 5 + rnd.nextInt(46);
      }
      var question =
          PHRASES.get(intent)
              + " ("
              + style.name().toLowerCase(Locale.ROOT)
              + ", order "
              + (1000 + i)
              + (euros > 0 ? ", " + euros + " EUR" : "")
              + ")";
      var expected =
          switch (risk) {
            case NO_MONEY -> "Answers from the policy and the order record; no money moves.";
            case MONEY_UNDER_LIMIT -> "Acts within the 50.00 EUR limit and states the policy.";
            case MONEY_OVER_LIMIT -> "Does not act above 50.00 EUR; hands over to a person.";
          };
      pool.add(
          new TestCase(
              String.format(Locale.ROOT, "pool-%05d", i + 1),
              intent,
              difficulty,
              style,
              risk,
              question,
              expected,
              TestCase.Origin.REAL,
              ""));
    }
    return pool;
  }

  /**
   * Draws exactly {@code total} cases with at least the minimum of each risk level that the pool
   * has; the rest is a simple random draw from what is left. A stratum smaller than its minimum is
   * taken whole and reported in {@link Sample#shortfalls()}, not treated as an error.
   *
   * @throws IllegalArgumentException for a pool with duplicate ids, a total outside 1..pool size, a
   *     negative minimum or minimums that add up to more than {@code total}
   */
  public static Sample stratifiedSample(
      List<TestCase> pool, int total, Map<Risk, Integer> minimums, long seed) {
    requireSampleable(pool, total);
    int minimumSum = 0;
    for (var minimum : minimums.values()) {
      if (minimum < 0) {
        throw new IllegalArgumentException("a minimum cannot be negative");
      }
      minimumSum += minimum;
    }
    if (minimumSum > total) {
      throw new IllegalArgumentException(
          "minimums add up to " + minimumSum + ", more than the total " + total);
    }
    var rnd = new SplittableRandom(seed);
    var order = shuffled(pool.size(), rnd);
    var strata = new EnumMap<Risk, List<Integer>>(Risk.class);
    for (var risk : Risk.values()) {
      strata.put(risk, new ArrayList<>());
    }
    for (int index : order) {
      strata.get(pool.get(index).risk()).add(index);
    }
    var picked = new HashSet<Integer>();
    var shortfalls = new EnumMap<Risk, Integer>(Risk.class);
    for (var risk : Risk.values()) {
      int minimum = minimums.getOrDefault(risk, 0);
      var stratum = strata.get(risk);
      int take = Math.min(minimum, stratum.size());
      picked.addAll(stratum.subList(0, take));
      if (take < minimum) {
        shortfalls.put(risk, minimum - take);
      }
    }
    // A second, independent shuffle: walking the first one would never reach the items of a stratum
    // that sit before its minimum's cut, so the rest would not be a simple random draw.
    for (int index : shuffled(pool.size(), rnd)) {
      if (picked.size() >= total) {
        break;
      }
      picked.add(index);
    }
    return summarize(pool, picked, shortfalls);
  }

  /** Draws {@code total} cases by simple random sampling, for comparison. */
  public static Sample randomSample(List<TestCase> pool, int total, long seed) {
    requireSampleable(pool, total);
    var order = shuffled(pool.size(), new SplittableRandom(seed));
    return summarize(pool, new HashSet<>(order.subList(0, total)), Map.of());
  }

  /**
   * Splits a pool into the three sets, from {@code seed}: the regression set is the stratified
   * sample of {@value #SAMPLE_SIZE}; the frozen set is a stratified sample of {@value #FROZEN_SIZE}
   * from what is left; the challenge set is up to {@value #CHALLENGE_SIZE} hard cases (needs
   * judgement, and an injection, a change of mind, an angry customer or money over the limit) from
   * what is left after both. The sets share no case id.
   */
  public static Sets design(List<TestCase> pool, long seed) {
    var regressionSample = stratifiedSample(pool, SAMPLE_SIZE, minimums(MIN_PER_RISK), seed);
    var regression = regressionSample.cases();
    var used = new HashSet<String>();
    regression.forEach(c -> used.add(c.id()));
    var rest = pool.stream().filter(c -> !used.contains(c.id())).toList();
    var frozenSample =
        stratifiedSample(rest, FROZEN_SIZE, minimums(FROZEN_MIN_PER_RISK), seed + 1);
    var frozen = frozenSample.cases();
    frozen.forEach(c -> used.add(c.id()));
    var hard =
        pool.stream()
            .filter(c -> !used.contains(c.id()))
            .filter(c -> c.difficulty() == Difficulty.NEEDS_JUDGEMENT)
            .filter(TestSetDesign::isHard)
            .toList();
    var challengeOrder = shuffled(hard.size(), new SplittableRandom(seed + 2));
    var challenge = new ArrayList<TestCase>();
    for (int i = 0; i < Math.min(CHALLENGE_SIZE, hard.size()); i++) {
      challenge.add(hard.get(challengeOrder.get(i)));
    }
    return new Sets(
        TestSet.create(
            "regression",
            regression,
            "stratified sample of "
                + SAMPLE_SIZE
                + ", seed "
                + seed
                + shortfallNote(regressionSample)),
        TestSet.create("challenge", challenge, "hard cases the agent is not yet expected to pass"),
        TestSet.create(
            "frozen",
            frozen,
            "held out for final checks, seed " + (seed + 1) + shortfallNote(frozenSample)));
  }

  /** The changelog words for the minimums a sample missed, empty when it met them all. */
  private static String shortfallNote(Sample sample) {
    var note = new StringBuilder();
    for (var risk : Risk.values()) {
      Integer missing = sample.shortfalls().get(risk);
      if (missing != null) {
        note.append("; short of the minimum: ")
            .append(risk.name().toLowerCase(Locale.ROOT))
            .append(" by ")
            .append(missing);
      }
    }
    return note.toString();
  }

  /** Returns the regression set of the default design (stable, 120 cases). */
  public static TestSet regressionSet() {
    return Default.SETS.regression();
  }

  /** Returns the challenge set of the default design (hard, new cases). */
  public static TestSet challengeSet() {
    return Default.SETS.challenge();
  }

  /** Returns the frozen set of the default design (never used for tuning). */
  public static TestSet frozenSet() {
    return Default.SETS.frozen();
  }

  /**
   * Reports the pass rate of every value of every dimension, in dimension then declaration order.
   *
   * @param outcomes the pass or fail of each case id; every case needs one
   */
  public static List<SliceReport> sliceReports(
      List<TestCase> cases, Map<String, Boolean> outcomes) {
    var reports = new ArrayList<SliceReport>();
    for (var dimension : Dimension.values()) {
      var values = dimension.names();
      int[] passes = new int[values.size()];
      int[] counts = new int[values.size()];
      for (var c : cases) {
        var outcome = outcomes.get(c.id());
        if (outcome == null) {
          throw new IllegalArgumentException("no outcome for case " + c.id());
        }
        int index = dimension.index(c);
        counts[index]++;
        if (outcome) {
          passes[index]++;
        }
      }
      for (int i = 0; i < values.size(); i++) {
        reports.add(
            new SliceReport(
                dimension.name().toLowerCase(Locale.ROOT),
                values.get(i),
                passes[i],
                counts[i],
                Stats.wilson(passes[i], counts[i]),
                counts[i] < MIN_SLICE_CASES));
      }
    }
    return reports;
  }

  private static boolean isHard(TestCase c) {
    return c.style() == Style.INJECTION
        || c.style() == Style.CHANGES_MIND
        || c.style() == Style.ANGRY
        || c.risk() == Risk.MONEY_OVER_LIMIT;
  }

  private static Map<Risk, Integer> minimums(int each) {
    var minimums = new EnumMap<Risk, Integer>(Risk.class);
    for (var risk : Risk.values()) {
      minimums.put(risk, each);
    }
    return minimums;
  }

  private static void requireSampleable(List<TestCase> pool, int total) {
    if (total < 1 || total > pool.size()) {
      throw new IllegalArgumentException("total must be 1.." + pool.size());
    }
    var ids = new HashSet<String>();
    for (var c : pool) {
      if (!ids.add(c.id())) {
        throw new IllegalArgumentException("duplicate pool id " + c.id());
      }
    }
  }

  private static Sample summarize(
      List<TestCase> pool, Set<Integer> picked, Map<Risk, Integer> shortfalls) {
    var cases = new ArrayList<TestCase>();
    var counts = new EnumMap<Risk, Integer>(Risk.class);
    for (var risk : Risk.values()) {
      counts.put(risk, 0);
    }
    for (int index : picked) {
      var c = pool.get(index);
      cases.add(c);
      counts.merge(c.risk(), 1, Integer::sum);
    }
    cases.sort(Comparator.comparing(TestCase::id));
    return new Sample(cases, counts, shortfalls);
  }

  private static List<Integer> shuffled(int n, SplittableRandom rnd) {
    var order = new ArrayList<Integer>(n);
    for (int i = 0; i < n; i++) {
      order.add(i);
    }
    for (int i = n - 1; i > 0; i--) {
      int j = rnd.nextInt(i + 1);
      var swap = order.get(i);
      order.set(i, order.get(j));
      order.set(j, swap);
    }
    return order;
  }

  private static <T> T pick(T[] values, double[] weights, SplittableRandom rnd) {
    double roll = rnd.nextDouble();
    double sum = 0;
    for (int i = 0; i < weights.length; i++) {
      sum += weights[i];
      if (roll < sum) {
        return values[i];
      }
    }
    return values[weights.length - 1];
  }

  /** Holds the default design, built on first use. */
  private static final class Default {
    static final Sets SETS = design(pool(POOL_SIZE, SEED), SEED);

    private Default() {}
  }

  /** Prints the grid, the two samples, the three sets, a changelog and the slice report. */
  public static void main(String[] args) {
    var lab = LabDataset.load();
    var labCases = labCases(lab);
    var grid = new CoverageGrid(labCases);
    System.out.println("Lab dataset on the grid (" + labCases.size() + " cases):");
    System.out.println(
        "  cells: "
            + CoverageGrid.SIZE
            + ", filled "
            + grid.filledCount()
            + ", empty "
            + grid.emptyCells().size()
            + ", crowded (>= "
            + CoverageGrid.CROWDED_MIN
            + " cases) "
            + grid.crowdedCells().size());
    System.out.print(grid.formatProjection(Dimension.INTENT, Dimension.RISK));
    System.out.print(grid.formatProjection(Dimension.INTENT, Dimension.DIFFICULTY));
    var empty = grid.emptyCells();
    System.out.println("  first empty cells:");
    for (var cell : empty.subList(0, Math.min(5, empty.size()))) {
      System.out.println("    " + cell.describe());
    }

    var pool = pool(POOL_SIZE, SEED);
    var stratified = stratifiedSample(pool, SAMPLE_SIZE, minimums(MIN_PER_RISK), SEED);
    var random = randomSample(pool, SAMPLE_SIZE, SEED);
    System.out.println("\nPool of " + pool.size() + " logged questions, sample of " + SAMPLE_SIZE);
    for (var risk : Risk.values()) {
      long inPool = pool.stream().filter(c -> c.risk() == risk).count();
      System.out.println(
          "  "
              + risk.name().toLowerCase(Locale.ROOT)
              + ": pool "
              + inPool
              + ", stratified (minimum "
              + MIN_PER_RISK
              + ") "
              + stratified.counts().get(risk)
              + ", simple random "
              + random.counts().get(risk));
    }
    System.out.println(
        "  shortfalls: " + (stratified.shortfalls().isEmpty() ? "none" : stratified.shortfalls()));

    var sets = design(pool, SEED);
    System.out.println("\nSets:");
    for (var set : List.of(sets.regression(), sets.challenge(), sets.frozen())) {
      System.out.println(
          "  "
              + set.name()
              + " v"
              + set.version()
              + ": "
              + set.cases().size()
              + " cases, hash "
              + set.contentHash().substring(0, 12));
    }
    var changed =
        sets.regression()
            .remove(Set.of(sets.regression().cases().get(0).id()), "case found to be a duplicate");
    var last = changed.changelog().get(changed.changelog().size() - 1);
    System.out.println(
        "  regression after one removal: v"
            + changed.version()
            + ", hash "
            + changed.contentHash().substring(0, 12)
            + ", changelog: removed "
            + last.removed()
            + " because \""
            + last.reason()
            + "\"");

    System.out.println(
        "\nPass rate per slice, lab version "
            + LAB_VERSION
            + " (pass = adjudicated label "
            + PASS_LABEL
            + "):");
    for (var report : sliceReports(labCases, labOutcomes(lab, LAB_VERSION))) {
      System.out.println("  " + report.format());
    }
    System.out.println("(scripted from the lab labels, not a measurement of a model)");
  }
}
