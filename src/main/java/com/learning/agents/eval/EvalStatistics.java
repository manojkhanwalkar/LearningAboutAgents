package com.learning.agents.eval;

import com.learning.agents.eval.Stats.Holm;
import com.learning.agents.eval.Stats.McNemar;
import com.learning.agents.eval.Stats.PermutationTest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.SplittableRandom;

/**
 * Statistics for evals (chapter 126). Four simulations whose true answer is known, each run over
 * many simulated experiments with seeded random outcomes, print how often each method reaches the
 * right conclusion: paired versus unpaired tests, the number of cases a difference needs, many
 * variants at once with and without the Holm-Bonferroni correction, and repeated runs treated as
 * cases versus resampled as cases. A cost planner then picks the cheapest eval design that reaches
 * the power the question needs.
 *
 * <p>There is no model and no placeholder: the outcomes are drawn from fixed probabilities, so the
 * output is a statistical check of the methods, not a measurement of any agent. The statistics
 * themselves live in {@link Stats}.
 */
public final class EvalStatistics {

  /** The default number of simulated experiments per row. */
  public static final int EXPERIMENTS = 1_000;

  /** The significance level of every test here. */
  public static final double ALPHA = 0.05;

  /** The bootstrap size used inside each simulated experiment. */
  public static final int RESAMPLES = 300;

  /** The default seed; each simulation derives its own from it. */
  public static final long SEED = 94L;

  /** The most experiments one run may ask for, so a typo cannot run for hours. */
  public static final int MAX_EXPERIMENTS = 100_000;

  private static final double CONFIDENCE = 0.95;
  private static final double POWER = 0.80;
  private static final int VARIANTS = 10;
  private static final int PERMUTATIONS = 1_000;

  private EvalStatistics() {}

  /**
   * How many simulated experiments a method got right.
   *
   * @param hits experiments with the right conclusion
   * @param total experiments run
   */
  public record Tally(int hits, int total) {

    /** Returns {@code 0.83 (830/1000)}. */
    public String format() {
      return Stats.rate(hits, total);
    }
  }

  /**
   * The detections of the four methods on one design of paired experiments.
   *
   * @param unpaired two separate pass rates compared with a two-proportion z-test
   * @param mcnemar McNemar's exact test
   * @param permutation the paired permutation test on per-case differences
   * @param bootstrap a paired bootstrap interval for the difference that excludes zero
   */
  public record PairedDetections(
      Tally unpaired, Tally mcnemar, Tally permutation, Tally bootstrap) {}

  /**
   * The sample sizes and simulated power of the sample-size simulation.
   *
   * @param unpaired cases per group for independent groups
   * @param paired cases for the paired design
   * @param powerBySize the simulated power of McNemar's test at each tried size, in order
   */
  public record SizeStudy(
      long unpaired, long paired, List<Integer> sizes, List<Tally> powerBySize) {

    /** Copies the lists so the record stays immutable. */
    public SizeStudy {
      sizes = List.copyOf(sizes);
      powerBySize = List.copyOf(powerBySize);
    }
  }

  /**
   * The outcome of the many-variants simulation.
   *
   * @param uncorrected experiments in which NO variant was declared a winner without correction
   * @param holm the same with the Holm-Bonferroni correction
   */
  public record VariantStudy(Tally uncorrected, Tally holm) {}

  /**
   * The outcome of the repeated-runs simulation.
   *
   * @param caseLevel experiments whose case-level interval held the true rate
   * @param runLevel the same for the naive run-level interval
   * @param caseWidth the mean width of the case-level intervals
   * @param runWidth the mean width of the run-level intervals
   */
  public record ClusterStudy(Tally caseLevel, Tally runLevel, double caseWidth, double runWidth) {}

  /** One eval design: how many cases and how many runs of each. */
  public record Design(int cases, int runsPerCase) {

    /** Checks the sizes. */
    public Design {
      if (cases < 1 || runsPerCase < 1) {
        throw new IllegalArgumentException("a design needs at least one case and one run");
      }
    }
  }

  /**
   * What a run costs. Throughput is configured, or measured on the machine, in tokens per second.
   *
   * @param agentTokensPerRun tokens the agent reads and writes in one run
   * @param judgeCallsPerRun judge calls per run
   * @param tokensPerJudgeCall tokens of one judge call
   * @param tokensPerSecond throughput of the (local) model
   * @param centsPerMillionTokens price per million tokens in cents, 0 for a local model
   */
  public record CostModel(
      long agentTokensPerRun,
      int judgeCallsPerRun,
      long tokensPerJudgeCall,
      long tokensPerSecond,
      long centsPerMillionTokens) {

    /** Checks the numbers. */
    public CostModel {
      if (agentTokensPerRun < 0
          || judgeCallsPerRun < 0
          || tokensPerJudgeCall < 0
          || centsPerMillionTokens < 0
          || tokensPerSecond < 1) {
        throw new IllegalArgumentException(
            "token counts and price cannot be negative, and throughput must be at least 1");
      }
    }
  }

  /**
   * A design with its cost and power.
   *
   * @param design the design
   * @param totalTokens tokens of the whole eval
   * @param seconds time at the configured throughput, rounded up
   * @param costCents price, rounded up to a cent
   * @param power the chance the design detects the difference it was planned for
   */
  public record Evaluated(
      Design design, long totalTokens, long seconds, long costCents, double power) {}

  /**
   * The planner's answer.
   *
   * @param options every design, with its cost and power, in the input order
   * @param cheapest the cheapest option that reaches the required power; empty when none does
   */
  public record Plan(List<Evaluated> options, Optional<Evaluated> cheapest) {

    /** Copies the list so the record stays immutable. */
    public Plan {
      options = List.copyOf(options);
    }
  }

  // ------------------------------------------------------------------ paired versus unpaired

  /**
   * Simulates {@code experiments} experiments of two versions on the same {@code cases} cases. Each
   * case is, independently, one of four kinds: both pass (probability {@code bothPass}), only the
   * candidate passes ({@code fix}), only the baseline passes ({@code regress}), or both fail. The
   * true difference in pass rate is {@code fix - regress}. A method "detects" when it is
   * significant at 5% (or its 95% interval excludes zero) and, when the true difference is
   * positive, the candidate is the better one; with no true difference any significant result
   * counts, and the tally is the false-alarm count.
   *
   * @throws IllegalArgumentException for impossible probabilities or sizes
   */
  public static PairedDetections pairedVersusUnpaired(
      int cases,
      double bothPass,
      double fix,
      double regress,
      int experiments,
      int resamples,
      long seed) {
    requireExperiments(experiments);
    if (cases < 1) {
      throw new IllegalArgumentException("need cases >= 1");
    }
    requireShares(bothPass, fix, regress);
    boolean directional = fix > regress;
    var random = new SplittableRandom(seed);
    int unpaired = 0;
    int mcnemar = 0;
    int permutation = 0;
    int bootstrap = 0;
    for (int e = 0; e < experiments; e++) {
      boolean[][] pair = pairedOutcomes(random, cases, bothPass, fix, regress);
      boolean[] baseline = pair[0];
      boolean[] candidate = pair[1];
      int baselinePasses = count(baseline);
      int candidatePasses = count(candidate);
      boolean better = candidatePasses > baselinePasses;
      if (counts(
          Stats.twoProportionP(candidatePasses, cases, baselinePasses, cases),
          better,
          directional)) {
        unpaired++;
      }
      McNemar mc = Stats.mcnemar(baseline, candidate);
      if (counts(mc.exactP(), mc.candidateOnly() > mc.baselineOnly(), directional)) {
        mcnemar++;
      }
      double[] differences = Stats.differences(Stats.outcomes(candidate), Stats.outcomes(baseline));
      PermutationTest test = Stats.pairedPermutation(differences, PERMUTATIONS, seed + e);
      if (counts(test.probability(), test.meanDifference() > 0, directional)) {
        permutation++;
      }
      var interval = Stats.pairedBootstrap(differences, resamples, CONFIDENCE, seed + e).interval();
      boolean excludesZero = interval.low() > 0.0 || interval.high() < 0.0;
      if (excludesZero && (!directional || interval.low() > 0.0)) {
        bootstrap++;
      }
    }
    return new PairedDetections(
        new Tally(unpaired, experiments),
        new Tally(mcnemar, experiments),
        new Tally(permutation, experiments),
        new Tally(bootstrap, experiments));
  }

  private static boolean[][] pairedOutcomes(
      SplittableRandom random, int cases, double bothPass, double fix, double regress) {
    boolean[] baseline = new boolean[cases];
    boolean[] candidate = new boolean[cases];
    for (int i = 0; i < cases; i++) {
      double u = random.nextDouble();
      if (u < bothPass) {
        baseline[i] = true;
        candidate[i] = true;
      } else if (u < bothPass + fix) {
        candidate[i] = true;
      } else if (u < bothPass + fix + regress) {
        baseline[i] = true;
      }
    }
    return new boolean[][] {baseline, candidate};
  }

  private static void requireShares(double bothPass, double fix, double regress) {
    if (!(bothPass >= 0.0 && fix >= 0.0 && regress >= 0.0 && bothPass + fix + regress <= 1.0)) {
      throw new IllegalArgumentException("need probabilities of at least 0 adding up to at most 1");
    }
  }

  private static int count(boolean[] flags) {
    int total = 0;
    for (boolean flag : flags) {
      total += flag ? 1 : 0;
    }
    return total;
  }

  private static boolean counts(double p, boolean candidateBetter, boolean directional) {
    return p < ALPHA && (!directional || candidateBetter);
  }

  // ----------------------------------------------------------------------------- sample size

  /**
   * Plans the cases for a true difference {@code fix - regress} (the shares of cases only the
   * candidate or only the baseline passes), then simulates McNemar's test at each of {@code sizes}
   * to show the power the plan promises: how often the test finds the difference.
   *
   * @throws IllegalArgumentException for impossible probabilities or sizes
   */
  public static SizeStudy sampleSize(
      double bothPass,
      double fix,
      double regress,
      List<Integer> sizes,
      int experiments,
      long seed) {
    requireExperiments(experiments);
    requireShares(bothPass, fix, regress);
    long paired = Stats.sampleSizePaired(regress, fix, ALPHA, POWER);
    double baselineRate = bothPass + regress;
    long unpaired =
        Stats.sampleSizeTwoProportions(baselineRate, baselineRate + fix - regress, ALPHA, POWER);
    var power = new ArrayList<Tally>();
    var random = new SplittableRandom(seed);
    for (int size : sizes) {
      if (size < 1) {
        throw new IllegalArgumentException("a size must be at least 1");
      }
      int hits = 0;
      for (int e = 0; e < experiments; e++) {
        boolean[][] pair = pairedOutcomes(random, size, bothPass, fix, regress);
        McNemar mc = Stats.mcnemar(pair[0], pair[1]);
        hits += counts(mc.exactP(), mc.candidateOnly() > mc.baselineOnly(), true) ? 1 : 0;
      }
      power.add(new Tally(hits, experiments));
    }
    return new SizeStudy(unpaired, paired, sizes, power);
  }

  // --------------------------------------------------------------------------- many variants

  /**
   * Compares {@value #VARIANTS} variants that are all exactly as good as the baseline (every case
   * passes with probability {@code rate} for each, independently) with the baseline on the same
   * {@code cases} cases, by McNemar's exact test. A "false winner" is a variant significant at 5%
   * and better than the baseline. The right conclusion is that there is no winner; the tallies
   * count the experiments that reach it.
   *
   * @throws IllegalArgumentException for a rate outside [0, 1] or sizes below 1
   */
  public static VariantStudy manyVariants(int cases, double rate, int experiments, long seed) {
    requireExperiments(experiments);
    if (cases < 1 || !(rate >= 0.0 && rate <= 1.0)) {
      throw new IllegalArgumentException("need cases >= 1 and a rate in [0, 1]");
    }
    var random = new SplittableRandom(seed);
    int cleanUncorrected = 0;
    int cleanHolm = 0;
    for (int e = 0; e < experiments; e++) {
      boolean[] baseline = draw(random, cases, rate);
      double[] p = new double[VARIANTS];
      boolean[] better = new boolean[VARIANTS];
      boolean anyUncorrected = false;
      for (int v = 0; v < VARIANTS; v++) {
        McNemar mc = Stats.mcnemar(baseline, draw(random, cases, rate));
        p[v] = mc.exactP();
        better[v] = mc.candidateOnly() > mc.baselineOnly();
        anyUncorrected |= counts(p[v], better[v], true);
      }
      Holm holm = Stats.holm(p, ALPHA);
      boolean anyHolm = false;
      for (int v = 0; v < VARIANTS; v++) {
        anyHolm |= holm.rejected().get(v) && better[v];
      }
      cleanUncorrected += anyUncorrected ? 0 : 1;
      cleanHolm += anyHolm ? 0 : 1;
    }
    return new VariantStudy(
        new Tally(cleanUncorrected, experiments), new Tally(cleanHolm, experiments));
  }

  private static boolean[] draw(SplittableRandom random, int n, double rate) {
    boolean[] result = new boolean[n];
    for (int i = 0; i < n; i++) {
      result[i] = random.nextDouble() < rate;
    }
    return result;
  }

  // ------------------------------------------------------------------------ repeated runs

  /**
   * Simulates {@code cases} cases with {@code runs} runs each. Half the cases (drawn at random)
   * pass a run with probability 0.9 and half with probability 0.1, so runs of one case are alike
   * and the true pass rate of the population is 0.5. Each experiment builds a 95% bootstrap
   * interval for the overall pass rate twice, resampling cases and resampling runs as if they were
   * cases; the tallies count the intervals that hold the true 0.5.
   *
   * @throws IllegalArgumentException for sizes below 1
   */
  public static ClusterStudy repeatedRuns(
      int cases, int runs, int experiments, int resamples, long seed) {
    requireExperiments(experiments);
    if (cases < 1 || runs < 1) {
      throw new IllegalArgumentException("need at least one case and one run");
    }
    var random = new SplittableRandom(seed);
    int caseHits = 0;
    int runHits = 0;
    double caseWidth = 0.0;
    double runWidth = 0.0;
    for (int e = 0; e < experiments; e++) {
      double[][] outcomes = new double[cases][runs];
      for (int i = 0; i < cases; i++) {
        double p = random.nextBoolean() ? 0.9 : 0.1;
        for (int r = 0; r < runs; r++) {
          outcomes[i][r] = random.nextDouble() < p ? 1.0 : 0.0;
        }
      }
      var byCase = Stats.clusterBootstrap(outcomes, resamples, CONFIDENCE, seed + e).interval();
      var byRun = Stats.runLevelBootstrap(outcomes, resamples, CONFIDENCE, seed + e).interval();
      caseHits += byCase.low() <= 0.5 && 0.5 <= byCase.high() ? 1 : 0;
      runHits += byRun.low() <= 0.5 && 0.5 <= byRun.high() ? 1 : 0;
      caseWidth += byCase.high() - byCase.low();
      runWidth += byRun.high() - byRun.low();
    }
    return new ClusterStudy(
        new Tally(caseHits, experiments),
        new Tally(runHits, experiments),
        caseWidth / experiments,
        runWidth / experiments);
  }

  // ------------------------------------------------------------------------- cost planner

  /**
   * Costs every design and picks the cheapest that reaches {@code targetPower}. Tokens are {@code
   * cases * runs * (agent tokens + judge calls * tokens per call)}, time is tokens over throughput,
   * all in {@code long} with overflow checked. Power uses the normal approximation: the mean
   * difference over cases has standard error {@code sqrt((sigmaCase^2 + sigmaRun^2 / runs) /
   * cases)}, where {@code sigmaCase} is the spread of the true per-case difference and {@code
   * sigmaRun} the run-to-run noise within a case; so more runs shrink only the second term and more
   * cases shrink both. "Cheapest" is the lowest price, then the shortest time, then the fewest
   * cases. When no design reaches the power, {@code cheapest} is empty: that is an answer, not an
   * error.
   *
   * @throws IllegalArgumentException for no designs or invalid numbers
   * @throws ArithmeticException when a design's token count overflows a long
   */
  public static Plan plan(
      List<Design> designs,
      CostModel cost,
      double difference,
      double sigmaCase,
      double sigmaRun,
      double targetPower) {
    if (designs.isEmpty()) {
      throw new IllegalArgumentException("no designs to plan");
    }
    if (!(difference > 0.0)
        || !(sigmaCase >= 0.0)
        || !(sigmaRun >= 0.0)
        || (sigmaCase == 0.0 && sigmaRun == 0.0)) {
      throw new IllegalArgumentException("need a positive difference and some spread");
    }
    if (!(targetPower > 0.0 && targetPower < 1.0)) {
      throw new IllegalArgumentException("target power must be between 0 and 1 exclusive");
    }
    double alphaQuantile = Stats.normalQuantile(1.0 - ALPHA / 2.0);
    var options = new ArrayList<Evaluated>();
    for (Design design : designs) {
      long perRun =
          Math.addExact(
              cost.agentTokensPerRun(),
              Math.multiplyExact((long) cost.judgeCallsPerRun(), cost.tokensPerJudgeCall()));
      long runs = Math.multiplyExact((long) design.cases(), design.runsPerCase());
      long tokens = Math.multiplyExact(runs, perRun);
      long seconds = Math.ceilDiv(tokens, cost.tokensPerSecond());
      long cents =
          Math.ceilDiv(Math.multiplyExact(tokens, cost.centsPerMillionTokens()), 1_000_000L);
      double se =
          Math.sqrt(
              (sigmaCase * sigmaCase + sigmaRun * sigmaRun / design.runsPerCase())
                  / design.cases());
      double shift = difference / se;
      double power =
          Stats.normalCdf(shift - alphaQuantile) + Stats.normalCdf(-shift - alphaQuantile);
      options.add(new Evaluated(design, tokens, seconds, cents, power));
    }
    Optional<Evaluated> cheapest =
        options.stream()
            .filter(o -> o.power() >= targetPower)
            .min(
                Comparator.comparingLong(Evaluated::costCents)
                    .thenComparingLong(Evaluated::seconds)
                    .thenComparingInt(o -> o.design().cases()));
    return new Plan(options, cheapest);
  }

  // ---------------------------------------------------------------------------------- report

  /** Runs every simulation with {@code experiments} experiments each and returns the report. */
  public static String run(int experiments, long seed) {
    requireExperiments(experiments);
    var out = new StringBuilder();
    out.append("Scripted simulations with known answers, ")
        .append(experiments)
        .append(" experiments each, seed ")
        .append(seed)
        .append(". Not a measurement of any agent.\n");

    out.append(
        "\n1. Paired beats unpaired: 200 cases, candidate fixes 5% of cases and breaks 1%\n");
    out.append("   (true difference +4 points, both pass 62%). Detected at 5%, right direction:\n");
    appendPaired(out, pairedVersusUnpaired(200, 0.62, 0.05, 0.01, experiments, RESAMPLES, seed));
    out.append(
        "   Control, no true difference (fixes 3%, breaks 3%): significant results, which\n");
    out.append("   should be near 5% for a test and near 5% for an interval:\n");
    appendPaired(
        out, pairedVersusUnpaired(200, 0.62, 0.03, 0.03, experiments, RESAMPLES, seed + 1));

    SizeStudy size = sampleSize(0.70, 0.045, 0.015, List.of(60, 200, 600), experiments, seed + 2);
    out.append("\n2. Sample size: detect +3 points (baseline 71.5%), alpha 0.05, power 0.80\n");
    out.append("   cases needed, independent groups: ")
        .append(size.unpaired())
        .append(" per group\n");
    out.append("   cases needed, same cases (discordant 6%): ").append(size.paired()).append("\n");
    out.append("   McNemar power in the simulation (paired design, 4.5% fixed, 1.5% broken):\n");
    for (int i = 0; i < size.sizes().size(); i++) {
      out.append(String.format(Locale.ROOT, "     %4d cases: ", size.sizes().get(i)))
          .append(size.powerBySize().get(i).format())
          .append("\n");
    }

    VariantStudy variants = manyVariants(100, 0.70, experiments, seed + 3);
    out.append("\n3. Many variants: ")
        .append(VARIANTS)
        .append(" identical variants vs a baseline, 100 cases, no true difference.\n");
    out.append("   Right conclusion is \"no winner\"; experiments that reach it:\n");
    out.append("     no correction:      ").append(variants.uncorrected().format()).append("\n");
    out.append("     Holm-Bonferroni:    ").append(variants.holm().format()).append("\n");

    ClusterStudy cluster = repeatedRuns(50, 5, experiments, RESAMPLES, seed + 4);
    out.append("\n4. Repeated runs: 50 cases x 5 runs, runs of a case alike, true rate 0.50.\n");
    out.append("   95% intervals that hold the true rate:\n");
    out.append("     resample runs (naive): ")
        .append(cluster.runLevel().format())
        .append(", mean width ")
        .append(Stats.number(cluster.runWidth(), 3))
        .append("\n");
    out.append("     resample cases:        ")
        .append(cluster.caseLevel().format())
        .append(", mean width ")
        .append(Stats.number(cluster.caseWidth(), 3))
        .append("\n");

    appendPlanner(out);
    return out.toString();
  }

  private static void appendPaired(StringBuilder out, PairedDetections d) {
    out.append("     unpaired two-proportion z-test: ").append(d.unpaired().format()).append("\n");
    out.append("     McNemar, exact:                 ").append(d.mcnemar().format()).append("\n");
    out.append("     paired permutation test:        ")
        .append(d.permutation().format())
        .append("\n");
    out.append("     paired bootstrap interval:      ").append(d.bootstrap().format()).append("\n");
  }

  private static void appendPlanner(StringBuilder out) {
    var designs = new ArrayList<Design>();
    for (int cases : new int[] {60, 200, 600, 1_200}) {
      for (int runs : new int[] {1, 3, 5}) {
        designs.add(new Design(cases, runs));
      }
    }
    var model = new CostModel(400, 2, 600, 150, 0);
    out.append("\n5. Cost planner: detect +3 points; per-case spread 0.25, run noise 0.30;\n");
    out.append(
        "   400 agent tokens + 2 judge calls x 600 tokens per run, 150 tokens/s configured.\n");
    appendPlan(out, plan(designs, model, 0.03, 0.25, 0.30, POWER), POWER);
    out.append("   The same designs for a +0.5 point difference:\n");
    appendPlan(out, plan(designs, model, 0.005, 0.25, 0.30, POWER), POWER);
  }

  private static void appendPlan(StringBuilder out, Plan plan, double target) {
    for (Evaluated o : plan.options()) {
      out.append(
          String.format(
              Locale.ROOT,
              "     %4d cases x %d runs: %9d tokens, %s, power %.2f%n",
              o.design().cases(),
              o.design().runsPerCase(),
              o.totalTokens(),
              duration(o.seconds()),
              o.power()));
    }
    out.append("   Cheapest design with power >= ")
        .append(Stats.number(target))
        .append(": ")
        .append(
            plan.cheapest()
                .map(o ->
                    o.design().cases()
                        + " cases x "
                        + o.design().runsPerCase()
                        + " runs ("
                        + duration(o.seconds())
                        + ")")
                .orElse("none: no design reaches it"))
        .append("\n");
  }

  /** Formats seconds as {@code 6.7 h}, {@code 12.0 min} or {@code 45 s}. */
  static String duration(long seconds) {
    if (seconds >= 3_600) {
      return String.format(Locale.ROOT, "%.1f h", seconds / 3_600.0);
    }
    if (seconds >= 60) {
      return String.format(Locale.ROOT, "%.1f min", seconds / 60.0);
    }
    return seconds + " s";
  }

  private static void requireExperiments(int experiments) {
    if (experiments < 1 || experiments > MAX_EXPERIMENTS) {
      throw new IllegalArgumentException("experiments must be 1 to " + MAX_EXPERIMENTS);
    }
  }

  /**
   * Runs every simulation and prints how often each method reaches the right conclusion.
   *
   * @param args ignored
   */
  public static void main(String[] args) {
    System.out.print(run(EXPERIMENTS, SEED));
  }
}
