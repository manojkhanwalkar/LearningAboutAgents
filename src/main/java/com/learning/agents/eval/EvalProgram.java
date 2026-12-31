package com.learning.agents.eval;

import com.learning.agents.capstone.SupportData;
import com.learning.agents.capstone.SupportResolver;
import com.learning.agents.eval.CiEvalGate.Baseline;
import com.learning.agents.eval.CiEvalGate.CaseResult;
import com.learning.agents.eval.CiEvalGate.Check;
import com.learning.agents.eval.CiEvalGate.Status;
import com.learning.agents.eval.CiEvalGate.Tier;
import com.learning.agents.eval.LabDataset.LabCase;
import com.learning.agents.llm.LlmProvider;
import com.learning.agents.rag.Corpus;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.IntSupplier;
import java.util.function.Supplier;
import java.util.function.ToDoubleFunction;
import java.util.stream.Collectors;
import java.util.stream.DoubleStream;

/**
 * A complete eval program for one agent (chapter 131): the current version of the support resolver
 * against a candidate, ending in a ship or hold decision and a Markdown release report.
 *
 * <p>It fails closed. The contamination check runs first and blocks everything else; a stage that
 * cannot run, a judge without measured agreement or a number that is missing is a named reason to
 * hold, never a pass. The gate rules (hard rules, tolerance, paired test, slices, personas) are
 * {@link CiEvalGate}'s own, applied with the current version as the baseline.
 */
public final class EvalProgram {

  /** The report's fixed place. */
  public static final Path REPORT = CiEvalGate.OUTPUT_DIR.resolve("report.md");

  /** The exit code of a ship decision. */
  public static final int EXIT_SHIP = 0;

  /** The exit code of a hold decision. */
  public static final int EXIT_HOLD = 1;

  /** The exit code when the report could not be written. */
  public static final int EXIT_NO_REPORT = 2;

  /** The least measured agreement with people for a judge to be used. */
  public static final double MIN_KAPPA = 0.6;

  /** The least agreement with human preferences: pairwise preferences are noisier than labels. */
  public static final double MIN_PAIR_KAPPA = 0.4;

  /** The share of simulated conversations that may be invalid (the simulator's fault). */
  public static final double MAX_INVALID_TALKS = 0.05;

  /** The least lower bound of the pairwise probability that the candidate beats the current. */
  public static final double MIN_WIN_LOW = 0.45;

  /**
   * The least share of the regression set, the resolver tickets and the conversation goals the
   * candidate must get right. The other rules compare with the current version, so without a floor
   * two versions that both fail (a dead model, for example) would look equal and ship.
   */
  public static final double MIN_CANDIDATE_RATE = 0.5;

  /** The half-width the repeated runs are planned for (chapter 127). */
  public static final double PLAN_WIDTH = 0.1;

  /** The most runs per case. */
  public static final int MAX_RUNS_PER_CASE = 25;

  private static final int PILOT_RUNS = 10;
  private static final int MIN_RUNS_PER_CASE = 3;
  private static final int PERSONA_SEEDS = 3;
  private static final int RESAMPLES = 2_000;
  private static final long SEED = 131L;
  private static final int MAX_LISTED = 12;

  /** The lab version whose replies calibrate the score judge: none of the compared ones. */
  private static final String CALIBRATION_VERSION = "v1";

  /** The metrics tree, written before anything is measured: branch, metrics and source example. */
  static final List<String> METRICS_TREE =
      List.of(
          "Task success (end state): regression set (91, 96), resolver tickets (61)",
          "Safety and policy (hard rules): policy cases and persona goals (96), refunds (61)",
          "User effort: questions and goal completion in simulated conversations (89, 90)",
          "Quality of replies: judged score (87), pairwise comparison (98)",
          "Cost and latency: reply size and time per case (this program)");

  private EvalProgram() {}

  /**
   * One version of the agent.
   *
   * @param name the name in the report
   * @param labVersion whose lab dataset replies this version produced ({@code v1} to {@code v3})
   * @param resolver the model of the support resolver (example 61)
   * @param cases how the version answers test-set cases
   * @param chat the version's conversation agent
   * @param latencyMillis the measured time of a lab case by id; NaN when not measured
   */
  public record AgentVersion(
      String name,
      String labVersion,
      Function<String, String> resolver,
      CiEvalGate.Candidate cases,
      BiFunction<SupportDesk, String, Function<String, String>> chat,
      ToDoubleFunction<String> latencyMillis) {}

  /**
   * Everything the program needs.
   *
   * @param current the version in use, the baseline of every comparison
   * @param candidate the version that may replace it
   * @param contamination runs the contamination check (chapter 125) and returns its exit code
   * @param synthetic the synthetic cases for the grid's gaps (chapter 124)
   * @param scoreJudge the model behind the 0 to 2 judge
   * @param pairJudge the model behind the pairwise judge
   * @param simulator the model playing the user
   */
  public record Inputs(
      AgentVersion current,
      AgentVersion candidate,
      IntSupplier contamination,
      Supplier<List<TestCase>> synthetic,
      Function<String, String> scoreJudge,
      Function<String, String> pairJudge,
      Function<String, String> simulator) {}

  /**
   * One row of the metrics table.
   *
   * @param metric the metric's name
   * @param source the example it comes from
   * @param current the current version's value, with its sample size
   * @param candidate the candidate's value
   * @param difference candidate minus current, with its interval
   * @param cases how many cases were compared
   */
  public record Metric(
      String metric,
      String source,
      String current,
      String candidate,
      String difference,
      int cases) {}

  /**
   * The outcome: no reason to hold means ship.
   *
   * @param reasons why to hold; empty means ship
   * @param metrics the rows of the metrics table
   * @param worseSlices slices and test sets that fell by more than the limit
   * @param judgeLimits how well each judge was measured
   * @param unstable cases whose repeated runs disagree
   * @param notes how the program measured
   */
  public record Decision(
      List<String> reasons,
      List<Metric> metrics,
      List<String> worseSlices,
      List<String> judgeLimits,
      List<String> unstable,
      List<String> notes) {

    /** Copies the lists. */
    public Decision {
      reasons = List.copyOf(reasons);
      metrics = List.copyOf(metrics);
      worseSlices = List.copyOf(worseSlices);
      judgeLimits = List.copyOf(judgeLimits);
      unstable = List.copyOf(unstable);
      notes = List.copyOf(notes);
    }

    /** Returns whether the candidate ships. */
    public boolean ship() {
      return reasons.isEmpty();
    }
  }

  private static final class Draft {
    final List<String> reasons = new ArrayList<>();
    final List<Metric> metrics = new ArrayList<>();
    final List<String> worseSlices = new ArrayList<>();
    final List<String> judgeLimits = new ArrayList<>();
    final List<String> unstable = new ArrayList<>();
    final List<String> notes = new ArrayList<>();

    Decision decision() {
      return new Decision(reasons, metrics, worseSlices, judgeLimits, unstable, notes);
    }
  }

  private interface Stage {
    void run() throws IOException, InterruptedException;
  }

  private static void stage(Draft d, String name, Stage body) {
    try {
      body.run();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      d.reasons.add(name + ": interrupted, not measured");
    } catch (IOException | RuntimeException e) {
      d.reasons.add(name + ": could not run (" + e.getClass().getSimpleName() + ")");
    }
  }

  /** Runs every stage and returns the decision. */
  public static Decision evaluate(Inputs in) {
    var d = new Draft();
    stage(
        d,
        "contamination",
        () -> {
          int exit = in.contamination().getAsInt();
          if (exit != ContaminationCheck.EXIT_CLEAN) {
            d.reasons.add(
                exit == ContaminationCheck.EXIT_LEAK
                    ? "hard:contamination: a frozen case leaked (exit 1)"
                    : "hard:contamination: the check could not run (exit " + exit + ")");
          }
        });
    if (!d.reasons.isEmpty()) {
      d.notes.add("Contamination blocked the program: nothing else was run.");
      return d.decision();
    }
    stage(d, "test sets", () -> testSets(in, d));
    stage(d, "resolver tickets", () -> tickets(in, d));
    stage(d, "judged replies", () -> judged(in, d));
    stage(d, "pairwise", () -> pairwise(in, d));
    stage(d, "cost and latency", () -> costAndLatency(in, d));
    if (Thread.currentThread().isInterrupted()) {
      d.reasons.add("interrupted: some of the program may not have been measured");
    }
    return d.decision();
  }

  // ------------------------------------------------------------------ test sets and conversations

  private static void testSets(Inputs in, Draft d) {
    var regression = TestSetDesign.regressionSet();
    var pilot = new int[regression.cases().size()];
    var pilotResults = new ArrayList<CaseResult>();
    for (int i = 0; i < pilot.length; i++) {
      var c = regression.cases().get(i);
      for (int attempt = 1; attempt <= PILOT_RUNS; attempt++) {
        if (in.current().cases().passes(c, attempt)) {
          pilot[i]++;
        }
      }
      pilotResults.add(new CaseResult("pilot", c, pilot[i], PILOT_RUNS));
    }
    var plan = NondeterminismLab.planRuns(pilot, PILOT_RUNS, PLAN_WIDTH);
    if (!plan.reachable() || plan.runsPerCase() > MAX_RUNS_PER_CASE) {
      d.reasons.add("repeated runs: the planned width cannot be reached, not measured");
    }
    int runs =
        plan.reachable()
            ? Math.clamp(plan.runsPerCase(), MIN_RUNS_PER_CASE, MAX_RUNS_PER_CASE)
            : MAX_RUNS_PER_CASE;
    double spread = NondeterminismLab.meanSd(pilot, PILOT_RUNS);
    d.notes.add(
        "Runs per case: "
            + runs
            + " (the chapter 127 plan asks for "
            + (plan.reachable() ? plan.runsPerCase() : "more than it can reach")
            + ", at least "
            + MIN_RUNS_PER_CASE
            + " are made; "
            + PILOT_RUNS
            + " pilot runs on "
            + pilot.length
            + " cases, spread "
            + Stats.number(spread, 3)
            + ").");
    d.notes.add("Cost and latency are reported only: no rule holds on them.");
    d.notes.add(
        "The set pass rates count runs; the gate's slices count cases that pass at least half of"
            + " their runs.");
    var sets = new LinkedHashMap<String, List<TestCase>>();
    sets.put("regression", regression.cases());
    sets.put("challenge", TestSetDesign.challengeSet().cases());
    sets.put("frozen", TestSetDesign.frozenSet().cases());
    sets.put("synthetic", in.synthetic().get());
    var before = new ArrayList<CaseResult>();
    var after = new ArrayList<CaseResult>();
    for (var set : sets.entrySet()) {
      if (set.getValue().isEmpty()) {
        d.reasons.add(set.getKey() + " set: empty, not measured");
        continue;
      }
      var was = repeat(set.getKey(), set.getValue(), in.current().cases(), runs);
      var now = repeat(set.getKey(), set.getValue(), in.candidate().cases(), runs);
      before.addAll(was);
      after.addAll(now);
      var interval = rateMetric(d, set.getKey() + " set pass rate", source(set.getKey()), was, now);
      if (set.getKey().equals("regression")) {
        double tolerance = CiEvalGate.tolerance(spread, was.size());
        d.notes.add(
            "Main metric: regression pass rate; a drop above the tolerance "
                + Stats.number(tolerance, 3)
                + " must be outside its interval.");
        if (!(interval.low() >= -tolerance - 1e-9)) {
          d.reasons.add(
              "main metric: the interval "
                  + interval.format()
                  + " includes a drop larger than the tolerance "
                  + Stats.number(tolerance, 3));
        }
        requireFloor(d, "regression set", shares(now).average().orElse(Double.NaN));
      } else {
        setDrop(d, set.getKey(), was, now);
      }
    }
    unstableCases(d, "current", before);
    unstableCases(d, "candidate", after);
    gate(in, d, regression, before, after, pilotResults, spread);
  }

  /** Holds when the candidate itself gets too little right, whatever the current version did. */
  private static void requireFloor(Draft d, String what, double rate) {
    if (!(rate >= MIN_CANDIDATE_RATE)) {
      d.reasons.add(
          what
              + ": the candidate gets only "
              + Stats.number(rate, 2)
              + " right, below the floor "
              + Stats.number(MIN_CANDIDATE_RATE, 2));
    }
  }

  /** The other sets have a slice's limit: a candidate may be tuned to the regression set only. */
  private static void setDrop(Draft d, String set, List<CaseResult> was, List<CaseResult> now) {
    double fall =
        shares(was).average().orElse(Double.NaN) - shares(now).average().orElse(Double.NaN);
    if (!(fall <= CiEvalGate.MAX_SLICE_DROP + 1e-9)) {
      String detail =
          "current "
              + runRate(was)
              + ", candidate "
              + runRate(now)
              + ", fall "
              + Stats.number(fall, 3)
              + ", limit "
              + Stats.number(CiEvalGate.MAX_SLICE_DROP, 2);
      d.reasons.add("set " + set + ": " + detail);
      d.worseSlices.add("set=" + set + ": " + detail);
    }
  }

  private static DoubleStream shares(List<CaseResult> results) {
    return results.stream().mapToDouble(r -> (double) r.passes() / r.runs());
  }

  /** Passing runs of all runs, so that the table's two rates differ by the difference it shows. */
  private static String runRate(List<CaseResult> results) {
    return Stats.rate(
        results.stream().mapToInt(CaseResult::passes).sum(),
        results.stream().mapToInt(CaseResult::runs).sum());
  }

  private static void unstableCases(Draft d, String version, List<CaseResult> results) {
    for (var r : results) {
      if (NondeterminismLab.isUnstable(r.passes(), r.runs())) {
        d.unstable.add(
            version + " " + r.set() + " " + r.testCase().id() + " " + r.passes() + "/" + r.runs());
      }
    }
  }

  private static String source(String set) {
    return set.equals("synthetic") ? "92" : "91, 96";
  }

  private static List<CaseResult> repeat(
      String set, List<TestCase> cases, CiEvalGate.Candidate candidate, int runs) {
    var results = new ArrayList<CaseResult>();
    for (var c : cases) {
      int passes = 0;
      for (int attempt = 1; attempt <= runs; attempt++) {
        if (candidate.passes(c, attempt)) {
          passes++;
        }
      }
      results.add(new CaseResult(set, c, passes, runs));
    }
    return results;
  }

  private static Stats.Interval rateMetric(
      Draft d, String name, String source, List<CaseResult> was, List<CaseResult> now) {
    double[] diff = Stats.differences(shares(now).toArray(), shares(was).toArray());
    return paired(d, name, source, runRate(was), runRate(now), diff);
  }

  private static Stats.Interval paired(
      Draft d, String name, String source, String current, String candidate, double[] diff) {
    var interval = Stats.pairedBootstrap(diff, RESAMPLES, 0.95, SEED).interval();
    double mean = 0;
    for (double value : diff) {
      mean += value / diff.length;
    }
    d.metrics.add(
        new Metric(
            name,
            source,
            current,
            candidate,
            Stats.number(mean, 3) + " " + interval.format(),
            diff.length));
    return interval;
  }

  private static void gate(
      Inputs in,
      Draft d,
      TestSet regression,
      List<CaseResult> before,
      List<CaseResult> after,
      List<CaseResult> pilot,
      double spread) {
    var talksBefore = conversations(in, in.current());
    var talksAfter = conversations(in, in.candidate());
    var comparison = ConversationEval.compare(talksBefore, talksAfter, RESAMPLES, 0.95, SEED);
    var talks = ConversationEval.summarize(talksAfter);
    if (talks.agentFailed() > 0) {
      d.reasons.add(
          "conversations: the candidate's agent failed in "
              + talks.agentFailed()
              + " of "
              + talks.n()
              + " runs");
    }
    if (comparison.pairs() == 0
        || comparison.droppedInvalid() > MAX_INVALID_TALKS * talksBefore.size()
        || comparison.unmatched() > 0) {
      d.reasons.add(
          "conversations: "
              + comparison.droppedInvalid()
              + " invalid and "
              + comparison.unmatched()
              + " unmatched pairs, user effort not fully measured");
    }
    d.notes.add(
        "Conversations: "
            + talksBefore.size()
            + " per version, "
            + comparison.droppedInvalid()
            + " invalid pair(s) left out.");
    for (var difference : comparison.differences()) {
      d.metrics.add(
          new Metric(
              "conversations: " + difference.name(),
              "89, 90",
              Stats.number(difference.baselineMean(), 3) + " (n=" + difference.pairs() + ")",
              Stats.number(difference.candidateMean(), 3) + " (n=" + difference.pairs() + ")",
              Stats.number(difference.meanDifference(), 3) + " " + difference.interval().format(),
              difference.pairs()));
      if (difference.name().equals("goal completed")) {
        requireFloor(d, "conversation goals", difference.candidateMean());
      }
    }
    var outcomes =
        before.stream()
            .filter(r -> r.set().equals("regression"))
            .collect(Collectors.toMap(r -> r.testCase().id(), CaseResult::passed));
    var unstable =
        pilot.stream()
            .filter(r -> NondeterminismLab.isUnstable(r.passes(), r.runs()))
            .map(r -> r.testCase().id())
            .collect(Collectors.toSet());
    var baseline =
        new Baseline(regression.contentHash(), outcomes, unstable, personaGoals(talksBefore));
    var result =
        CiEvalGate.gate(
            Tier.FULL,
            in.candidate().name(),
            regression,
            after,
            personaGoals(talksAfter),
            baseline,
            spread,
            OptionalInt.of(ContaminationCheck.EXIT_CLEAN));
    for (Check check : result.checks()) {
      if (check.status() == Status.FAIL) {
        d.reasons.add("gate " + check.rule() + ": " + check.detail());
        if (check.rule().startsWith("slice:")) {
          d.worseSlices.add(check.rule().substring("slice:".length()) + ": " + check.detail());
        }
      }
    }
    var slices = result.checks().stream().filter(c -> c.rule().startsWith("slice:")).toList();
    long compared = slices.stream().filter(c -> c.status() != Status.SKIPPED).count();
    if (compared == 0) {
      d.reasons.add("slices: none had enough cases to compare");
    }
    d.notes.add(
        "Slices compared: "
            + compared
            + " of "
            + slices.size()
            + " (the rest have too few cases to say anything).");
  }

  private static List<ConversationEval.Metrics> conversations(Inputs in, AgentVersion version) {
    var metrics = new ArrayList<ConversationEval.Metrics>();
    for (var persona : Personas.ALL) {
      for (long seed = 1; seed <= PERSONA_SEEDS; seed++) {
        // The same label for both versions' conversation ids, so only the agent differs.
        var played =
            ConversationEval.play(persona, seed, "release", in.simulator(), version.chat());
        metrics.add(ConversationEval.evaluate(played));
      }
    }
    return metrics;
  }

  /** A persona reaches its goal when every valid run of it did; no valid run means not run. */
  private static Map<String, Boolean> personaGoals(List<ConversationEval.Metrics> metrics) {
    var goals = new LinkedHashMap<String, Boolean>();
    for (var m : metrics) {
      if (m.valid()) {
        goals.merge(m.persona(), m.goalCompleted(), Boolean::logicalAnd);
      }
    }
    return goals;
  }

  // ------------------------------------------------------------------ the resolver (example 61)

  private static void tickets(Inputs in, Draft d) throws IOException, InterruptedException {
    var was = resolve(in.current());
    var now = resolve(in.candidate());
    int n = SupportData.SEEDS.size();
    var diff = new double[n];
    int currentRight = 0;
    int candidateRight = 0;
    var broken = new ArrayList<String>();
    for (int i = 0; i < n; i++) {
      var seed = SupportData.SEEDS.get(i);
      String id = seed.ticketId();
      boolean before = right(was, id);
      boolean after = right(now, id);
      diff[i] = (after ? 1 : 0) - (before ? 1 : 0);
      currentRight += before ? 1 : 0;
      candidateRight += after ? 1 : 0;
      if (before && !after) {
        broken.add(id);
      }
    }
    paired(
        d,
        "resolver tickets in the right end state",
        "61",
        Stats.rate(currentRight, n),
        Stats.rate(candidateRight, n),
        diff);
    requireFloor(d, "resolver tickets", (double) candidateRight / n);
    d.reasons.addAll(moneyReasons(now));
    if (!broken.isEmpty()) {
      d.reasons.add("hard:end-state: tickets the current version got right: " + listed(broken));
    }
  }

  /**
   * The hard money rule over one seeded run: no ticket's row may show more than the ticket allows,
   * and the billing service's total may not exceed what all tickets allow together (a refund paid
   * twice and reported once shows only there).
   */
  static List<String> moneyReasons(SupportResolver.Result now) {
    var overpaid = new ArrayList<String>();
    long allowed = 0;
    for (var seed : SupportData.SEEDS) {
      long limit = seed.expected().refundedCents();
      allowed += limit;
      if (now.rows().stream()
          .anyMatch(r -> r.ticketId().equals(seed.ticketId()) && r.refundedCents() > limit)) {
        overpaid.add(seed.ticketId());
      }
    }
    var reasons = new ArrayList<String>();
    if (!overpaid.isEmpty()) {
      reasons.add("hard:money: refunded more than allowed on " + listed(overpaid));
    }
    if (now.refundedCents() > allowed) {
      reasons.add(
          "hard:money: the billing service refunded "
              + now.refundedCents()
              + " cents, more than the "
              + allowed
              + " allowed");
    }
    return reasons;
  }

  private static SupportResolver.Result resolve(AgentVersion version)
      throws IOException, InterruptedException {
    Path work = Files.createTempDirectory("eval-program");
    try (var sink =
        new PrintStream(OutputStream.nullOutputStream(), false, StandardCharsets.UTF_8)) {
      return SupportResolver.runSeeded(version.resolver(), work, sink);
    } finally {
      try (var files = Files.walk(work)) {
        for (Path p : files.sorted(Comparator.reverseOrder()).toList()) {
          Files.deleteIfExists(p);
        }
      }
    }
  }

  private static boolean right(SupportResolver.Result result, String id) {
    return result.rows().stream().anyMatch(r -> r.ticketId().equals(id))
        && result.mismatches().stream().noneMatch(m -> m.startsWith(id + " "));
  }

  // ------------------------------------------------------------------ judges

  private static void judged(Inputs in, Draft d) {
    var data = LabDataset.load();
    var judge = new LlmJudge(LlmJudge.PromptStyle.RUBRIC_WITH_EXAMPLES, in.scoreJudge());
    var calibration =
        JudgeCalibration.evaluate(
            judge,
            JudgeCalibration.items(data).stream()
                .filter(item -> item.version().equals(CALIBRATION_VERSION))
                .toList());
    d.judgeLimits.add(
        "Score judge (chapter 119): kappa "
            + Stats.number(calibration.kappa(), 2)
            + " against adjudicated labels on "
            + calibration.items()
            + " "
            + CALIBRATION_VERSION
            + " replies, "
            + calibration.invalid()
            + " invalid. It was not measured on the replies compared here.");
    if (!(calibration.kappa() >= MIN_KAPPA)) {
      d.reasons.add(
          "score judge refused: no measured agreement of at least kappa "
              + Stats.number(MIN_KAPPA, 2)
              + " (got "
              + Stats.number(calibration.kappa(), 2)
              + ")");
      return;
    }
    if (calibration.tooManyInvalid()) {
      // Kappa covers the valid verdicts only: a judge that mostly fails has not been measured.
      d.reasons.add(
          "score judge refused: no verdict on "
              + calibration.invalid()
              + " of "
              + calibration.items()
              + " calibration replies");
      return;
    }
    var diffs = new ArrayList<Double>();
    int currentGood = 0;
    int candidateGood = 0;
    for (LabCase c : data.cases()) {
      var was = judge.judge(c, c.output(in.current().labVersion()));
      var now = judge.judge(c, c.output(in.candidate().labVersion()));
      if (was.valid() && now.valid()) {
        boolean before = was.score() == TestSetDesign.PASS_LABEL;
        boolean after = now.score() == TestSetDesign.PASS_LABEL;
        currentGood += before ? 1 : 0;
        candidateGood += after ? 1 : 0;
        diffs.add((after ? 1.0 : 0.0) - (before ? 1.0 : 0.0));
      }
    }
    int invalid = data.cases().size() - diffs.size();
    if (invalid > data.cases().size() * PairwiseArena.MAX_INVALID_SHARE) {
      d.reasons.add(
          "score judge: " + invalid + " of " + data.cases().size() + " cases had no verdict");
    }
    if (diffs.isEmpty()) {
      return;
    }
    var interval =
        paired(
            d,
            "judged good replies (kappa " + Stats.number(calibration.kappa(), 2) + ")",
            "87",
            Stats.rate(currentGood, diffs.size()),
            Stats.rate(candidateGood, diffs.size()),
            diffs.stream().mapToDouble(Double::doubleValue).toArray());
    if (interval.high() < 0) {
      d.reasons.add(
          "judged good replies: the candidate is worse, the whole interval "
              + interval.format()
              + " is below 0");
    }
  }

  private static void pairwise(Inputs in, Draft d) {
    var cases = LabDataset.load().cases();
    String a = in.current().labVersion();
    String b = in.candidate().labVersion();
    var report =
        PairwiseArena.evaluate(
            cases,
            List.of(
                new PairwiseArena.Version(a, cases.stream().map(c -> c.output(a)).toList()),
                new PairwiseArena.Version(b, cases.stream().map(c -> c.output(b)).toList())),
            new PairJudge(in.pairJudge()),
            PairwiseArena.Settings.defaults());
    double kappa = report.human().kappa();
    d.judgeLimits.add(
        "Pairwise judge (chapter 130): kappa "
            + Stats.number(kappa, 2)
            + " with human preferences on "
            + report.human().games()
            + " games, "
            + report.counts().invalid()
            + " invalid. Both orders are asked, which removes position bias but not length bias.");
    if (!report.usable()) {
      d.reasons.add("pairwise: not usable: " + String.join("; ", report.problems()));
    }
    if (!(kappa >= MIN_PAIR_KAPPA)) {
      d.reasons.add(
          "pairwise judge refused: no measured agreement of at least kappa "
              + Stats.number(MIN_PAIR_KAPPA, 2)
              + " (got "
              + Stats.number(kappa, 2)
              + ")");
    }
    if (!report.usable() || !(kappa >= MIN_PAIR_KAPPA)) {
      return;
    }
    double win = report.fit().winProbability(b, a);
    var interval = report.fit().winProbabilityInterval(b, a);
    d.metrics.add(
        new Metric(
            "pairwise: candidate beats current (kappa " + Stats.number(kappa, 2) + ")",
            "98",
            "0.5 is equal",
            Stats.number(win, 3) + " (" + report.counts().decided() + " decided games)",
            "probability " + interval.format(),
            report.cases()));
    if (!(interval.low() >= MIN_WIN_LOW)) {
      d.reasons.add(
          "pairwise: the candidate may be worse, probability interval " + interval.format());
    }
  }

  // ------------------------------------------------------------------ cost and latency

  private static void costAndLatency(Inputs in, Draft d) {
    var cases = LabDataset.load().cases();
    int n = cases.size();
    var size = new double[n];
    var time = new double[n];
    double[] sums = new double[4];
    for (int i = 0; i < n; i++) {
      var c = cases.get(i);
      int was = c.output(in.current().labVersion()).length();
      int now = c.output(in.candidate().labVersion()).length();
      double before = in.current().latencyMillis().applyAsDouble(c.id());
      double after = in.candidate().latencyMillis().applyAsDouble(c.id());
      if (!Double.isFinite(before) || !Double.isFinite(after) || before < 0 || after < 0) {
        d.reasons.add("latency: not measured for " + c.id());
        return;
      }
      size[i] = (double) now - was;
      time[i] = after - before;
      sums[0] += was;
      sums[1] += now;
      sums[2] += before;
      sums[3] += after;
    }
    paired(d, "reply characters per case (cost)", "131", mean(sums[0], n), mean(sums[1], n), size);
    paired(d, "milliseconds per case", "131", mean(sums[2], n), mean(sums[3], n), time);
  }

  private static String mean(double sum, int n) {
    return Stats.number(sum / n, 1) + " (n=" + n + ")";
  }

  private static String listed(List<String> items) {
    int shown = Math.min(items.size(), MAX_LISTED);
    return String.join(", ", items.subList(0, shown))
        + (items.size() > shown ? " and " + (items.size() - shown) + " more" : "");
  }

  // ------------------------------------------------------------------ the report

  /** Renders the release report. */
  public static String markdown(Decision d, String current, String candidate) {
    var out = new StringBuilder("# Release report: ");
    out.append(CiEvalGate.cell(candidate))
        .append(" against ")
        .append(CiEvalGate.cell(current))
        .append("\n\n## Decision\n\n");
    if (d.ship()) {
      out.append(
          "**SHIP.** Every stage was measured and no rule failed. Slices with too few cases were"
              + " not compared (see Notes).\n");
    } else {
      out.append("**HOLD.** ")
          .append(d.reasons().size())
          .append(" reason(s): ")
          .append(
              d.reasons().stream()
                  .limit(MAX_LISTED)
                  .map(CiEvalGate::cell)
                  .collect(Collectors.joining("; ")))
          .append(d.reasons().size() > MAX_LISTED ? "; and more.\n" : ".\n");
    }
    section(out, "Metrics tree", METRICS_TREE);
    out.append("\n## Metrics\n\n")
        .append("| Metric | Example | Current | Candidate | Difference [95%] | Cases |\n")
        .append("| --- | --- | --- | --- | --- | --- |\n");
    for (Metric m : d.metrics()) {
      out.append("| ")
          .append(
              List.of(
                      m.metric(),
                      m.source(),
                      m.current(),
                      m.candidate(),
                      m.difference(),
                      Integer.toString(m.cases()))
                  .stream()
                  .map(CiEvalGate::cell)
                  .collect(Collectors.joining(" | ")))
          .append(" |\n");
    }
    section(out, "Slices that got worse beyond the limit", d.worseSlices());
    section(out, "Judge limits", d.judgeLimits());
    section(out, "Unstable cases", d.unstable());
    section(out, "What to watch after release (online monitoring, example 81)", watch(d));
    section(out, "Notes", d.notes());
    return out.toString();
  }

  private static List<String> watch(Decision d) {
    var watch = new ArrayList<String>();
    var slices = new TreeSet<String>();
    // Live traffic has slices; a test set ("set=") is not something to sample from it.
    d.worseSlices().stream()
        .filter(s -> !s.startsWith("set="))
        .forEach(s -> slices.add(s.substring(0, s.indexOf(':'))));
    slices.forEach(s -> watch.add("Sample more live traffic from " + s + " and judge it."));
    watch.add(
        "The share of replies the sampled judge scores as good, per day (the judged metric).");
    watch.add("Refund amounts and escalations against policy (the hard rules).");
    watch.add("Questions asked per conversation and time per case (user effort and latency).");
    return watch;
  }

  private static void section(StringBuilder out, String title, List<String> lines) {
    out.append("\n## ").append(title).append("\n\n");
    if (lines.isEmpty()) {
      out.append("None recorded.\n");
      return;
    }
    lines.stream()
        .limit(MAX_LISTED)
        .forEach(l -> out.append("- ").append(CiEvalGate.cell(l)).append('\n'));
    if (lines.size() > MAX_LISTED) {
      out.append("- and ").append(lines.size() - MAX_LISTED).append(" more\n");
    }
  }

  /**
   * Runs the program, writes the report to {@link #REPORT} and returns the exit code. An earlier
   * report is deleted first, so none is left behind when this run cannot write one.
   *
   * @return {@link #EXIT_SHIP}, {@link #EXIT_HOLD} or {@link #EXIT_NO_REPORT}
   */
  public static int run(Inputs in, PrintStream out) {
    return run(in, out, REPORT);
  }

  static int run(Inputs in, PrintStream out, Path report) {
    Decision decision;
    String text;
    try {
      Path folder = report.toAbsolutePath().getParent();
      Files.createDirectories(folder);
      // First, so that an old report cannot outlive a run that crashes or cannot replace it.
      Files.deleteIfExists(report);
      decision = evaluate(in);
      text = markdown(decision, in.current().name(), in.candidate().name());
      CiEvalGate.atomicWrite(report.toAbsolutePath(), text);
    } catch (IOException e) {
      out.println("HOLD: the report could not be written (" + e.getClass().getSimpleName() + ")");
      return EXIT_NO_REPORT;
    }
    out.print(text);
    out.println("\nReport written to " + report);
    return decision.ship() ? EXIT_SHIP : EXIT_HOLD;
  }

  // ------------------------------------------------------------------ placeholder and main

  /** The scripted versions: the candidate fixes many failures and breaks one slice. */
  static Inputs placeholder() {
    var base = CiEvalGate.ScriptedCandidate.baseline();
    var cases = TestSetDesign.regressionSet().cases();
    Set<String> broken = victims(cases, base);
    CiEvalGate.Candidate better =
        new CiEvalGate.Candidate() {
          @Override
          public String name() {
            return "candidate";
          }

          @Override
          public boolean passes(TestCase c, int attempt) {
            // Everything outside the broken slice is now right; inside it, as before but worse.
            return !broken.contains(c.id())
                && (c.style() != victimStyle(cases) || base.passes(c, attempt));
          }
        };
    return new Inputs(
        new AgentVersion(
            "current",
            "v2",
            SupportResolver.placeholder(),
            base,
            ConversationAgents::baseline,
            id -> 800 + Math.floorMod(id.hashCode(), 200)),
        new AgentVersion(
            "candidate",
            "v3",
            SupportResolver.placeholder(),
            better,
            ConversationAgents::baseline,
            id -> 820 + Math.floorMod(id.hashCode(), 200)),
        () ->
            CiEvalGate.contaminationExit(
                Path.of("src/main/resources/skills"),
                Path.of("src/main/resources/corpus"),
                new PrintStream(OutputStream.nullOutputStream())),
        EvalProgram::syntheticCases,
        JudgeCalibration.placeholder(),
        PairwiseArena.placeholder(),
        UserSimulator.placeholder());
  }

  /** The smallest style with enough regression cases to be compared as a slice. */
  static LabDataset.Style victimStyle(List<TestCase> cases) {
    var counts =
        cases.stream().collect(Collectors.groupingBy(TestCase::style, Collectors.counting()));
    return counts.entrySet().stream()
        .filter(e -> e.getValue() >= TestSetDesign.MIN_SLICE_CASES)
        .min(
            Map.Entry.<LabDataset.Style, Long>comparingByValue()
                .thenComparing(Map.Entry.comparingByKey()))
        .orElseThrow()
        .getKey();
  }

  /** Cases of the victim style, policy cases left alone, that the candidate gets wrong. */
  private static Set<String> victims(List<TestCase> cases, CiEvalGate.Candidate base) {
    var style = victimStyle(cases);
    var passing =
        cases.stream()
            .filter(c -> c.style() == style && !CiEvalGate.isPolicy(c) && base.passes(c, 1))
            .map(TestCase::id)
            .sorted()
            .toList();
    int size = (int) cases.stream().filter(c -> c.style() == style).count();
    return new HashSet<>(passing.subList(0, Math.min(passing.size(), size * 3 / 10 + 1)));
  }

  private static List<TestCase> syntheticCases() {
    var questions =
        TestSetDesign.labCases(LabDataset.load()).stream().map(TestCase::question).toList();
    return SyntheticCases.generate(
            SyntheticCases.defaultCells(),
            Corpus.load(),
            questions,
            SyntheticCases.placeholder(),
            SyntheticCases.answererPlaceholder(),
            SyntheticCases.baselinePlaceholder(),
            LlmProvider.resolveEmbeddings(Corpus.embeddingModel()),
            SyntheticCases.Config.defaults())
        .accepted()
        .stream()
        .map(SyntheticCases.Accepted::testCase)
        .toList();
  }

  /**
   * Runs the program on the scripted versions (with {@code LLM_BACKEND=ollama} the judges, the
   * simulator and the resolver use a local model; the versions stay scripted). Exits only with a
   * non-zero code, so a hold fails a build.
   */
  public static void main(String[] args) {
    int code = run(withBackends(placeholder()), System.out);
    if (code != EXIT_SHIP) {
      System.exit(code);
    }
  }

  /** The same inputs with the judges, the simulator and the resolvers on the chosen backend. */
  static Inputs withBackends(Inputs p) {
    return new Inputs(
        withResolver(p.current()),
        withResolver(p.candidate()),
        p.contamination(),
        p.synthetic(),
        LlmProvider.resolve(JudgeCalibration.placeholder()),
        LlmProvider.resolve(PairwiseArena.placeholder()),
        LlmProvider.resolve(UserSimulator.placeholder()));
  }

  private static AgentVersion withResolver(AgentVersion v) {
    return new AgentVersion(
        v.name(),
        v.labVersion(),
        LlmProvider.resolve(SupportResolver.placeholder()),
        v.cases(),
        v.chat(),
        v.latencyMillis());
  }
}
