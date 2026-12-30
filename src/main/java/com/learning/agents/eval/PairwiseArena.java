package com.learning.agents.eval;

import com.learning.agents.eval.LabDataset.LabCase;
import com.learning.agents.eval.PairJudge.Winner;
import com.learning.agents.eval.PairwiseRanking.Game;
import com.learning.agents.eval.PairwiseRanking.Spread;
import com.learning.agents.eval.PairwiseRanking.Strengths;
import com.learning.agents.eval.Stats.Interval;
import com.learning.agents.llm.LlmProvider;
import com.learning.agents.llm.ScriptedLlm;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Random;
import java.util.SplittableRandom;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.IntStream;

/**
 * A pairwise arena (chapter 130): versions of an agent's reply step are compared two at a time on
 * the same cases, each pair in both orders, and the games are turned into a ranking with a
 * Bradley-Terry fit whose intervals come from resampling cases.
 *
 * <p>A win counts only when both orders name the same answer; other valid results are ties. When
 * either reply is malformed or the call fails, the game is counted as invalid and dropped: it is
 * never a win and never a tie. {@link Report#problems()} lists why a result should not be trusted;
 * a caller that decides a release must treat any problem as "no evidence".
 */
public final class PairwiseArena {

  /** The most versions one arena takes. */
  public static final int MAX_VERSIONS = 8;

  /** Below this many cases the bootstrap intervals mean little. */
  public static final int MIN_CASES = 10;

  /** The share of invalid games above which the result is not usable. */
  public static final double MAX_INVALID_SHARE = 0.05;

  /** The share of invalid games of any one pair above which the result is not usable. */
  public static final double MAX_PAIR_INVALID_SHARE = 0.10;

  /**
   * The share of valid games in which both orders must give the same verdict. A judge that follows
   * the position turns every game into a tie, which would read as "the versions are equal"; a judge
   * that guesses A or B agrees with itself half of the time.
   */
  public static final double MIN_SAME_ANSWER = 0.70;

  /**
   * The share of valid games that must have a winner. A judge that says TIE to almost everything
   * cannot tell the versions apart, and its few slips would give a tight interval around 0.5.
   */
  public static final double MIN_DECIDED_SHARE = 0.10;

  /** Below this many resamples the ends of a 95% interval are not measured. */
  public static final int MIN_RESAMPLES = 100;

  /** The share of bootstrap resamples that must be fit for the intervals to be used. */
  public static final double MIN_VALID_RESAMPLES = 0.90;

  /** The most bootstrap resamples. */
  public static final int MAX_RESAMPLES = 5_000;

  private static final long SEED = 130L;
  private static final int PILOT_RESAMPLES = 200;
  private static final int ADAPTIVE_STEP = 10;
  private static final Pattern NAME = Pattern.compile("[a-z0-9-]{1,20}");

  private PairwiseArena() {}

  /**
   * One version and its replies, in the order of the cases.
   *
   * @param name a short name of lower-case letters, digits and hyphens
   * @param replies one reply per case, none blank
   */
  public record Version(String name, List<String> replies) {
    /** Copies the replies. */
    public Version {
      replies = List.copyOf(replies);
    }
  }

  /**
   * How to fit.
   *
   * @param resamples bootstrap resamples, 1 to {@link #MAX_RESAMPLES}
   * @param seed the seed of the bootstrap
   * @param maxIterations the most iterations of each fit
   */
  public record Settings(int resamples, long seed, int maxIterations) {
    /** Checks the bounds. */
    public Settings {
      if (resamples < 1 || resamples > MAX_RESAMPLES) {
        throw new IllegalArgumentException("resamples must be 1 to " + MAX_RESAMPLES);
      }
      if (maxIterations < 1 || maxIterations > PairwiseRanking.MAX_ITERATIONS) {
        throw new IllegalArgumentException("iterations out of range: " + maxIterations);
      }
    }

    /** Returns 1000 resamples, seed 130 and the iteration cap. */
    public static Settings defaults() {
      return new Settings(1000, SEED, PairwiseRanking.MAX_ITERATIONS);
    }
  }

  /**
   * The fitted ranking.
   *
   * @param names the versions, in input order
   * @param strength Bradley-Terry strengths with a geometric mean of 1
   * @param intervals 95% bootstrap intervals of the strengths
   * @param winIntervals 95% intervals of the model probability that row beats column
   * @param stronger the share of resamples in which row is stronger than column
   * @param converged whether the fit on all games converged
   * @param resamples resamples drawn
   * @param validResamples resamples that could be fit
   */
  public record Fit(
      List<String> names,
      List<Double> strength,
      List<Interval> intervals,
      List<List<Interval>> winIntervals,
      List<List<Double>> stronger,
      boolean converged,
      int resamples,
      int validResamples) {

    /** Copies the lists. */
    public Fit {
      names = List.copyOf(names);
      strength = List.copyOf(strength);
      intervals = List.copyOf(intervals);
      winIntervals = winIntervals.stream().map(List::copyOf).toList();
      stronger = stronger.stream().map(List::copyOf).toList();
    }

    private int index(String name) {
      int i = names.indexOf(name);
      if (i < 0) {
        throw new IllegalArgumentException("unknown version");
      }
      return i;
    }

    /** Returns the strength of a version. */
    public double strengthOf(String name) {
      return strength.get(index(name));
    }

    /** Returns the model's probability that {@code first} beats {@code second} in one game. */
    public double winProbability(String first, String second) {
      return PairwiseRanking.winProbability(strengthOf(first), strengthOf(second));
    }

    /** Returns the 95% interval of {@link #winProbability}. */
    public Interval winProbabilityInterval(String first, String second) {
      return winIntervals.get(index(first)).get(index(second));
    }

    /** Returns the share of resamples in which {@code first} is stronger than {@code second}. */
    public double shareStronger(String first, String second) {
      return stronger.get(index(first)).get(index(second));
    }

    /** Returns the names from strongest to weakest. */
    public List<String> ranking() {
      return names.stream()
          .sorted(Comparator.comparingDouble((String n) -> strengthOf(n)).reversed())
          .toList();
    }
  }

  /**
   * What happened to the games.
   *
   * @param planned games asked for (case and pair)
   * @param decided games both orders gave the same winner
   * @param tied valid games without an agreed winner
   * @param invalid games with a malformed reply or a failed call, dropped
   * @param mostInvalidInPair the invalid games of the pair of versions that has the most of them
   * @param sameAnswer valid games in which both orders gave the same verdict about the answers
   * @param calls judge calls made
   */
  public record Counts(
      int planned,
      int decided,
      int tied,
      int invalid,
      int mostInvalidInPair,
      int sameAnswer,
      int calls) {}

  /**
   * Agreement with the preference implied by the adjudicated labels.
   *
   * @param games valid games where both replies are the labelled ones
   * @param agree games where the judge's result (first, second or tie) equals the people's
   * @param decisive games where people prefer one answer
   * @param agreeDecisive decisive games where the judge picked the same answer
   * @param humanTies games where both answers have the same label
   * @param kappa Cohen's kappa over the three results, NaN when undefined
   */
  public record HumanAgreement(
      int games, int agree, int decisive, int agreeDecisive, int humanTies, double kappa) {}

  /**
   * The outcome of an arena.
   *
   * @param fit the Bradley-Terry ranking
   * @param counts what happened to the games
   * @param human agreement with the preferences implied by the labels
   * @param cases how many cases were judged
   */
  public record Report(Fit fit, Counts counts, HumanAgreement human, int cases) {

    /** Returns why the result should not be used for a decision; empty when nothing is wrong. */
    public List<String> problems() {
      var out = new ArrayList<String>();
      if (cases < MIN_CASES) {
        out.add("too few cases (" + cases + ")");
      }
      if (!fit.converged()) {
        out.add("the fit did not converge");
      }
      if (counts.invalid() > MAX_INVALID_SHARE * counts.planned()) {
        out.add("too many invalid games " + Stats.rate(counts.invalid(), counts.planned()));
      }
      if (counts.mostInvalidInPair() > MAX_PAIR_INVALID_SHARE * cases) {
        out.add(
            "too many invalid games in one pair " + Stats.rate(counts.mostInvalidInPair(), cases));
      }
      int valid = counts.planned() - counts.invalid();
      if (counts.decided() == 0 || counts.decided() < MIN_DECIDED_SHARE * valid) {
        out.add("too few decided games " + Stats.rate(counts.decided(), valid));
      }
      if (counts.sameAnswer() < MIN_SAME_ANSWER * valid) {
        out.add(
            "the judge follows the order of the answers, same verdict in both orders only "
                + Stats.rate(counts.sameAnswer(), valid));
      }
      if (fit.resamples() < MIN_RESAMPLES) {
        out.add("too few resamples (" + fit.resamples() + ")");
      }
      if (fit.validResamples() < MIN_VALID_RESAMPLES * fit.resamples()) {
        out.add(
            "too few resamples could be fit " + Stats.rate(fit.validResamples(), fit.resamples()));
      }
      return List.copyOf(out);
    }

    /** Returns whether {@link #problems()} is empty. */
    public boolean usable() {
      return problems().isEmpty();
    }
  }

  /**
   * Judges every pair of versions on every case, both orders, and fits the ranking. It costs {@code
   * cases * pairs * 2} judge calls.
   *
   * @throws IllegalArgumentException for bad cases or versions, or when the valid games do not link
   *     all versions
   * @throws IllegalStateException when the thread is interrupted
   */
  public static Report evaluate(
      List<LabCase> cases, List<Version> versions, PairJudge judge, Settings settings) {
    check(cases, versions);
    var arena = new Arena(cases, versions, judge);
    for (int[] pair : pairs(versions.size())) {
      for (int c = 0; c < cases.size(); c++) {
        arena.play(c, pair[0], pair[1]);
      }
    }
    return new Report(
        fit(versions, cases.size(), arena.games, settings),
        arena.counts(),
        arena.humanAgreement(),
        cases.size());
  }

  /** The games of a full round, for Elo. */
  static List<Game> games(List<LabCase> cases, List<Version> versions, PairJudge judge) {
    check(cases, versions);
    var arena = new Arena(cases, versions, judge);
    for (int c = 0; c < cases.size(); c++) {
      for (int[] pair : pairs(versions.size())) {
        arena.play(c, pair[0], pair[1]);
      }
    }
    return arena.games;
  }

  /**
   * Elo ratings from the same games.
   *
   * @param order how the games were ordered
   * @param ratings one rating per version
   */
  // Internal carrier, never compared, so record equality of arrays does not matter.
  @SuppressWarnings("ArrayRecordComponent")
  record EloRun(String order, double[] ratings) {}

  /** Elo in the order judged, reversed, and shuffled with a seed. */
  static List<EloRun> eloRuns(int versions, List<Game> games, long seed) {
    var reversed = new ArrayList<>(games);
    Collections.reverse(reversed);
    var shuffled = new ArrayList<>(games);
    Collections.shuffle(shuffled, new Random(seed));
    return List.of(
        new EloRun("as judged", PairwiseRanking.elo(versions, games)),
        new EloRun("reversed", PairwiseRanking.elo(versions, reversed)),
        new EloRun("shuffled", PairwiseRanking.elo(versions, shuffled)));
  }

  /**
   * One way of spending a budget of judge calls.
   *
   * @param gamesPerPair games judged for each pair, in {@link #pairs} order
   * @param calls judge calls made
   * @param fit the fit from those games
   */
  record Spend(List<Integer> gamesPerPair, int calls, Fit fit) {}

  /**
   * The same budget spent evenly and adaptively.
   *
   * @param close pairs whose strength intervals overlapped after the first adaptive round
   */
  record Budgets(Spend uniform, Spend adaptive, List<int[]> close) {}

  /**
   * Spends {@code calls} judge calls (two per game) evenly over the pairs, and again adaptively:
   * half evenly, then more games for pairs whose intervals overlap. When no close pair has unjudged
   * cases, the rest goes to the other pairs, so both ways use the same number of calls.
   *
   * @throws IllegalArgumentException if the budget does not give each pair two games
   */
  static Budgets compareBudgets(
      List<LabCase> cases, List<Version> versions, PairJudge judge, int calls, Settings settings) {
    check(cases, versions);
    List<int[]> pairs = pairs(versions.size());
    int budget = Math.min(calls / 2, pairs.size() * cases.size());
    if (budget < 2 * pairs.size()) {
      throw new IllegalArgumentException("the budget must give every pair two games");
    }
    var order = new ArrayList<>(IntStream.range(0, cases.size()).boxed().toList());
    Collections.shuffle(order, new Random(settings.seed()));

    var uniform = new Allocation(new Arena(cases, versions, judge), pairs, order);
    uniform.spread(IntStream.range(0, pairs.size()).boxed().toList(), budget);

    var adaptive = new Allocation(new Arena(cases, versions, judge), pairs, order);
    adaptive.spread(IntStream.range(0, pairs.size()).boxed().toList(), budget / 2);
    var pilot = new Settings(PILOT_RESAMPLES, settings.seed(), settings.maxIterations());
    List<int[]> close = null;
    int left = budget - adaptive.spent();
    while (left > 0) {
      Fit now = fit(versions, cases.size(), adaptive.arena.games, pilot);
      List<Integer> overlapping =
          IntStream.range(0, pairs.size())
              .filter(k ->
                  now.intervals()
                      .get(pairs.get(k)[0])
                      .overlaps(now.intervals().get(pairs.get(k)[1])))
              .boxed()
              .toList();
      if (close == null) {
        close = overlapping.stream().map(pairs::get).toList();
      }
      List<Integer> open = overlapping.stream().filter(adaptive::hasMore).toList();
      if (open.isEmpty()) {
        open = IntStream.range(0, pairs.size()).filter(adaptive::hasMore).boxed().toList();
      }
      int before = adaptive.spent();
      adaptive.spread(open, Math.min(left, ADAPTIVE_STEP * open.size()));
      int dealt = adaptive.spent() - before;
      if (dealt == 0) {
        throw new IllegalStateException("no pair has a game left for the rest of the budget");
      }
      left -= dealt;
    }
    return new Budgets(
        uniform.spend(versions, settings),
        adaptive.spend(versions, settings),
        close == null ? List.of() : close);
  }

  /** Every unordered pair of {@code n} versions. */
  static List<int[]> pairs(int n) {
    var out = new ArrayList<int[]>();
    for (int i = 0; i < n; i++) {
      for (int j = i + 1; j < n; j++) {
        out.add(new int[] {i, j});
      }
    }
    return out;
  }

  private static Fit fit(List<Version> versions, int cases, List<Game> games, Settings s) {
    int n = versions.size();
    Strengths strengths = PairwiseRanking.fit(PairwiseRanking.matrix(n, games), s.maxIterations());
    Spread spread =
        PairwiseRanking.bootstrap(n, cases, games, s.resamples(), s.seed(), s.maxIterations());
    return new Fit(
        versions.stream().map(Version::name).toList(),
        IntStream.range(0, n).mapToObj(i -> strengths.values()[i]).toList(),
        List.of(spread.strengths()),
        IntStream.range(0, n).mapToObj(i -> List.of(spread.wins()[i])).toList(),
        IntStream.range(0, n)
            .mapToObj(i -> IntStream.range(0, n).mapToObj(j -> spread.stronger()[i][j]).toList())
            .toList(),
        strengths.converged(),
        s.resamples(),
        spread.valid());
  }

  private static void check(List<LabCase> cases, List<Version> versions) {
    if (cases.isEmpty() || cases.size() > LabDataset.MAX_CASES) {
      throw new IllegalArgumentException("need 1 to " + LabDataset.MAX_CASES + " cases");
    }
    if (cases.stream().map(LabCase::id).distinct().count() != cases.size()) {
      throw new IllegalArgumentException("case ids must be distinct");
    }
    if (versions.size() < 2 || versions.size() > MAX_VERSIONS) {
      throw new IllegalArgumentException("need 2 to " + MAX_VERSIONS + " versions");
    }
    var names = new HashSet<String>();
    for (Version v : versions) {
      if (!NAME.matcher(v.name()).matches() || !names.add(v.name())) {
        throw new IllegalArgumentException("version names must be distinct short names");
      }
      if (v.replies().size() != cases.size() || v.replies().stream().anyMatch(String::isBlank)) {
        throw new IllegalArgumentException(v.name() + " needs one non-blank reply per case");
      }
    }
  }

  /** Plays games and keeps the tallies. */
  private static final class Arena {
    private final List<LabCase> cases;
    private final List<Version> versions;
    private final PairJudge judge;
    private final List<Game> games = new ArrayList<>();
    private int planned;
    private int decided;
    private int invalid;
    private final int[][] invalidByPair;
    private int sameAnswer;
    private int calls;

    Arena(List<LabCase> cases, List<Version> versions, PairJudge judge) {
      this.cases = cases;
      this.versions = versions;
      this.judge = judge;
      this.invalidByPair = new int[versions.size()][versions.size()];
    }

    void play(int c, int i, int j) {
      PairwiseRanking.interruptCheck();
      planned++;
      LabCase labCase = cases.get(c);
      String x = versions.get(i).replies().get(c);
      String y = versions.get(j).replies().get(c);
      calls += 2;
      Optional<Winner> forward = judge.judge(labCase, x, y);
      Optional<Winner> backward = judge.judge(labCase, y, x);
      if (forward.isEmpty() || backward.isEmpty()) {
        invalid++;
        invalidByPair[i][j]++;
        return;
      }
      double first = score(forward.get());
      double second = 1 - score(backward.get());
      if (first == second) {
        sameAnswer++;
      }
      double score = first == second ? first : 0.5;
      decided += score == 0.5 ? 0 : 1;
      games.add(new Game(c, i, j, score));
    }

    /** The score of the answer shown first. */
    private static double score(Winner w) {
      return switch (w) {
        case A -> 1;
        case B -> 0;
        case TIE -> 0.5;
      };
    }

    Counts counts() {
      int most = Arrays.stream(invalidByPair).flatMapToInt(IntStream::of).max().orElse(0);
      return new Counts(planned, decided, games.size() - decided, invalid, most, sameAnswer, calls);
    }

    /** Human labels apply only when the reply judged is the very reply people labelled. */
    HumanAgreement humanAgreement() {
      var judged = new ArrayList<Integer>();
      var human = new ArrayList<Integer>();
      int agree = 0;
      int decisive = 0;
      int agreeDecisive = 0;
      for (Game g : games) {
        LabCase c = cases.get(g.caseIndex());
        Optional<Integer> first = label(c, versions.get(g.i()), g.caseIndex());
        Optional<Integer> second = label(c, versions.get(g.j()), g.caseIndex());
        if (first.isEmpty() || second.isEmpty()) {
          continue;
        }
        // 0: the first version is better, 1: tie, 2: the second is better.
        int people = 1 - Integer.signum(first.get() - second.get());
        int machine = (int) Math.round(2 - 2 * g.scoreOfI());
        judged.add(machine);
        human.add(people);
        agree += people == machine ? 1 : 0;
        if (people != 1) {
          decisive++;
          agreeDecisive += people == machine ? 1 : 0;
        }
      }
      int n = judged.size();
      double kappa =
          n == 0
              ? Double.NaN
              : Stats.cohensKappa(
                  judged.stream().mapToInt(Integer::intValue).toArray(),
                  human.stream().mapToInt(Integer::intValue).toArray(),
                  3);
      return new HumanAgreement(n, agree, decisive, agreeDecisive, n - decisive, kappa);
    }

    private static Optional<Integer> label(LabCase c, Version v, int index) {
      if (c.labels(v.name()) == null || !v.replies().get(index).equals(c.output(v.name()))) {
        return Optional.empty();
      }
      return Optional.of(c.labels(v.name()).adjudicated());
    }
  }

  /** Hands out games pair by pair along one shuffled case order. */
  private static final class Allocation {
    private final Arena arena;
    private final List<int[]> pairs;
    private final List<Integer> order;
    private final int[] played;

    Allocation(Arena arena, List<int[]> pairs, List<Integer> order) {
      this.arena = arena;
      this.pairs = pairs;
      this.order = order;
      this.played = new int[pairs.size()];
    }

    boolean hasMore(int pair) {
      return played[pair] < order.size();
    }

    int spent() {
      return IntStream.of(played).sum();
    }

    /** Deals {@code games} games round robin to the pairs that still have unjudged cases. */
    void spread(List<Integer> chosen, int games) {
      int left = games;
      boolean dealt = true;
      while (left > 0 && dealt) {
        dealt = false;
        for (int k : chosen) {
          if (left > 0 && hasMore(k)) {
            arena.play(order.get(played[k]), pairs.get(k)[0], pairs.get(k)[1]);
            played[k]++;
            left--;
            dealt = true;
          }
        }
      }
    }

    Spend spend(List<Version> versions, Settings settings) {
      return new Spend(
          IntStream.of(played).boxed().toList(),
          arena.calls,
          fit(versions, arena.cases.size(), arena.games, settings));
    }
  }

  // ---------------------------------------------------------------- the sample

  private static final String COURTESY = " Is there anything else I can help you with?";

  /** The hidden strength of each placeholder version: what the scripted judge "really" thinks. */
  private static final Map<String, Double> HIDDEN =
      Map.of("v1", 0.8, "v2", 0.9, "v3", 1.2, "v4", 1.1);

  /** How much one rubric point of a case's adjudicated label multiplies the hidden strength. */
  private static final double PER_POINT = 6;

  /** The dataset's three versions, and v4: v3's reply with a closing courtesy. */
  static List<Version> versions(List<LabCase> cases) {
    var out = new ArrayList<Version>();
    for (String name : LabDataset.VERSIONS) {
      out.add(new Version(name, cases.stream().map(c -> c.output(name)).toList()));
    }
    out.add(new Version("v4", cases.stream().map(c -> c.output("v3") + COURTESY).toList()));
    return out;
  }

  /**
   * The scripted judge: a game is decided with seeded noise from each answer's hidden quality (the
   * version's hidden strength, times six per point of the adjudicated label; v4 takes v3's labels),
   * half of the games between answers with equal labels and 8% of the others are too close to call,
   * 8% show position bias (the first answer wins in both orders, which the both-orders rule turns
   * into a tie), and one prompt gets no verdict.
   */
  static ScriptedLlm placeholder() {
    List<LabCase> cases = LabDataset.load().cases();
    List<Version> versions = versions(cases);
    var replies = new HashMap<String, String>();
    for (int[] pair : pairs(versions.size())) {
      Version a = versions.get(pair[0]);
      Version b = versions.get(pair[1]);
      for (int c = 0; c < cases.size(); c++) {
        LabCase labCase = cases.get(c);
        var random = new SplittableRandom((labCase.id() + a.name() + b.name()).hashCode());
        double leftQuality = quality(labCase, a.name());
        double rightQuality = quality(labCase, b.name());
        boolean leftWins = random.nextDouble() < leftQuality / (leftQuality + rightQuality);
        double kind = random.nextDouble();
        double tieShare = label(labCase, a.name()) == label(labCase, b.name()) ? 0.5 : 0.08;
        boolean tie = kind < tieShare;
        boolean biased = kind >= tieShare && kind < tieShare + 0.08;
        String x = a.replies().get(c);
        String y = b.replies().get(c);
        String forward = tie ? "TIE" : biased || leftWins ? "A" : "B";
        String backward = tie ? "TIE" : biased || !leftWins ? "A" : "B";
        replies.put(PairJudge.prompt(labCase, x, y), "WINNER: " + forward);
        replies.put(PairJudge.prompt(labCase, y, x), "WINNER: " + backward);
      }
    }
    replies.put(
        PairJudge.prompt(
            cases.get(0), versions.get(0).replies().get(0), versions.get(1).replies().get(0)),
        "Both answers have their merits.");
    return ScriptedLlm.create()
        .when(replies::containsKey, replies::get)
        .otherwise("I cannot compare these.");
  }

  private static int label(LabCase c, String version) {
    return c.labels(version.equals("v4") ? "v3" : version).adjudicated();
  }

  private static double quality(LabCase c, String version) {
    return HIDDEN.get(version) * Math.pow(PER_POINT, label(c, version));
  }

  /**
   * Asks each prompt once and remembers the reply, a failed call as an empty (invalid) one. So the
   * ranking, the Elo runs and the budgets see the very same verdicts, also with a model that
   * answers differently when asked again, and the later parts cost no calls.
   */
  private static Function<String, String> remembering(Function<String, String> llm) {
    var replies = new HashMap<String, String>();
    return prompt ->
        replies.computeIfAbsent(
            prompt,
            p -> {
              try {
                return Objects.requireNonNullElse(llm.apply(p), "");
              } catch (RuntimeException e) {
                return "";
              }
            });
  }

  /** Runs the sample and returns what it prints. */
  static String run(Function<String, String> llm, List<LabCase> cases, Settings settings) {
    List<Version> versions = versions(cases);
    var judge = new PairJudge(remembering(llm));
    Report report = evaluate(cases, versions, judge, settings);
    var out = new StringBuilder();
    out.append("Ranking (Bradley-Terry, 95% intervals over ")
        .append(report.cases())
        .append(" cases)\n");
    Fit fit = report.fit();
    for (String name : fit.ranking()) {
      int i = fit.names().indexOf(name);
      out.append("  ")
          .append(name)
          .append(' ')
          .append(Stats.number(fit.strength().get(i)))
          .append(' ')
          .append(fit.intervals().get(i).format())
          .append('\n');
    }
    out.append("P(row beats column) by the fit; in brackets the share of ")
        .append(fit.validResamples())
        .append(" resamples where the row is stronger\n");
    for (String row : fit.ranking()) {
      out.append("  ").append(row).append(':');
      for (String column : fit.ranking()) {
        if (!row.equals(column)) {
          out.append(' ')
              .append(column)
              .append(' ')
              .append(Stats.number(fit.winProbability(row, column)))
              .append(" [")
              .append(Stats.number(fit.shareStronger(row, column)))
              .append(']');
        }
      }
      out.append('\n');
    }
    Counts counts = report.counts();
    out.append("Games: decided ")
        .append(Stats.rate(counts.decided(), counts.planned()))
        .append(", tied ")
        .append(Stats.rate(counts.tied(), counts.planned()))
        .append(", invalid ")
        .append(Stats.rate(counts.invalid(), counts.planned()))
        .append(", judge calls ")
        .append(counts.calls())
        .append("\nSame verdict in both orders: ")
        .append(Stats.rate(counts.sameAnswer(), counts.planned() - counts.invalid()))
        .append("\nUsable: ")
        .append(report.usable() ? "yes" : "no " + report.problems())
        .append('\n');
    appendElo(out, versions, games(cases, versions, judge), settings.seed());
    int calls = counts.calls() * 2 / 3;
    appendBudgets(out, versions, compareBudgets(cases, versions, judge, calls, settings));
    appendHuman(out, report.human());
    appendPassFail(out, cases);
    return out.toString();
  }

  private static void appendElo(
      StringBuilder out, List<Version> versions, List<Game> games, long seed) {
    out.append("Elo from the same ").append(games.size()).append(" games\n");
    for (EloRun run : eloRuns(versions.size(), games, seed)) {
      out.append("  ").append(run.order()).append(':');
      IntStream.range(0, versions.size())
          .boxed()
          .sorted(Comparator.comparingDouble((Integer i) -> run.ratings()[i]).reversed())
          .forEach(i ->
              out.append(' ')
                  .append(versions.get(i).name())
                  .append(' ')
                  .append(Stats.number(run.ratings()[i], 0)));
      out.append('\n');
    }
  }

  private static void appendBudgets(StringBuilder out, List<Version> versions, Budgets budgets) {
    out.append("Same budget, spent two ways; pairs close after the first round: ")
        .append(
            budgets.close().stream()
                .map(p -> versions.get(p[0]).name() + "/" + versions.get(p[1]).name())
                .toList())
        .append('\n');
    for (String label : List.of("uniform", "adaptive")) {
      Spend spend = label.equals("uniform") ? budgets.uniform() : budgets.adaptive();
      out.append("  ")
          .append(label)
          .append(": calls ")
          .append(spend.calls())
          .append(", games per pair ")
          .append(spend.gamesPerPair());
      for (int[] p : budgets.close()) {
        String a = versions.get(p[0]).name();
        String b = versions.get(p[1]).name();
        Interval interval = spend.fit().winProbabilityInterval(a, b);
        out.append(", width of P(")
            .append(a)
            .append(" beats ")
            .append(b)
            .append(") ")
            .append(Stats.number(interval.high() - interval.low(), 3));
      }
      out.append('\n');
    }
  }

  private static void appendHuman(StringBuilder out, HumanAgreement human) {
    out.append("Agreement with human preferences (labelled replies only): ")
        .append(Stats.rate(human.agree(), human.games()))
        .append(", on pairs people rank ")
        .append(Stats.rate(human.agreeDecisive(), human.decisive()))
        .append(", human ties ")
        .append(Stats.rate(human.humanTies(), human.games()))
        .append(", kappa ")
        .append(Stats.number(human.kappa()))
        .append('\n');
  }

  private static void appendPassFail(StringBuilder out, List<LabCase> cases) {
    out.append("Pass/fail (adjudicated score 2) for comparison:");
    for (String name : LabDataset.VERSIONS) {
      int passed =
          (int)
              cases.stream()
                  .filter(c -> c.labels(name).adjudicated() == LabDataset.MAX_SCORE)
                  .count();
      out.append(' ').append(name).append(' ').append(Stats.rate(passed, cases.size()));
    }
    out.append("; v4 n/a (no labels)\n")
        .append("Use pass/fail for a rule that is true or false for one answer (a limit, a cited")
        .append(" policy); use pairs to order answers that all pass but differ in quality.\n");
  }

  /**
   * Runs the arena with the placeholder or, with {@code LLM_BACKEND=ollama}, a local model.
   *
   * @param args unused
   */
  public static void main(String[] args) {
    Function<String, String> llm = LlmProvider.resolve(placeholder());
    System.out.print(run(llm, LabDataset.load().cases(), Settings.defaults()));
  }
}
