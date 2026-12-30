package com.learning.agents.eval;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.learning.agents.eval.LabDataset.LabCase;
import com.learning.agents.eval.PairwiseArena.Budgets;
import com.learning.agents.eval.PairwiseArena.Settings;
import com.learning.agents.eval.PairwiseArena.Version;
import com.learning.agents.eval.PairwiseRanking.Game;
import com.learning.agents.eval.Stats.Interval;
import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

class PairwiseArenaTest {

  private static final List<LabCase> CASES = LabDataset.load().cases();
  private static final Settings QUICK = new Settings(200, 7, PairwiseRanking.MAX_ITERATIONS);

  /** A judge that prefers the answer with the higher number, "answer N". */
  private static PairJudge numeric() {
    return new PairJudge(PairwiseArenaTest::higherNumber);
  }

  private static String higherNumber(String prompt) {
    int a = number(prompt, "<answer_a>");
    int b = number(prompt, "<answer_b>");
    return "WINNER: " + (a > b ? "A" : a < b ? "B" : "TIE");
  }

  private static int number(String prompt, String tag) {
    int from = prompt.indexOf("answer ", prompt.lastIndexOf(tag)) + "answer ".length();
    int to = from;
    while (Character.isDigit(prompt.charAt(to))) {
      to++;
    }
    return Integer.parseInt(prompt.substring(from, to));
  }

  private static Version version(String name, int quality, int cases) {
    var replies = new ArrayList<String>();
    for (int i = 0; i < cases; i++) {
      replies.add("answer " + quality);
    }
    return new Version(name, replies);
  }

  private static List<LabCase> first(int n) {
    return CASES.subList(0, n);
  }

  @Test
  void fitSolvesTheAnchoredLikelihoodEquation() {
    // i beats j four times, one virtual half win and half loss against the anchor each. By
    // symmetry p_i = x, p_j = 1/x and 4.5 = 4x^2/(x^2+1) + x/(x+1), so x = 3.6205.
    double[][] w = {{0, 4}, {0, 0}};
    var fit = PairwiseRanking.fit(w, PairwiseRanking.MAX_ITERATIONS);
    assertTrue(fit.converged());
    assertEquals(3.6205, fit.values()[0], 1e-3);
    assertEquals(1 / 3.6205, fit.values()[1], 1e-3);
  }

  @Test
  void fitStaysFiniteForVersionsThatWonOrLostEveryGame() {
    double[][] w = {{0, 60, 60}, {0, 0, 60}, {0, 0, 0}};
    var fit = PairwiseRanking.fit(w, PairwiseRanking.MAX_ITERATIONS);
    assertTrue(fit.converged());
    for (double p : fit.values()) {
      assertTrue(p > 0 && Double.isFinite(p));
    }
    assertTrue(fit.values()[0] > fit.values()[1] && fit.values()[1] > fit.values()[2]);
  }

  @Test
  void fitRecoversTheOrderOfSimulatedGamesAndCountsTiesAsHalf() {
    double[] truth = {0.5, 3, 1.2};
    var random = new SplittableRandom(5);
    var games = new ArrayList<Game>();
    for (int c = 0; c < 400; c++) {
      for (int[] p : PairwiseArena.pairs(3)) {
        boolean tie = random.nextInt(5) == 0;
        boolean firstWins = random.nextDouble() < truth[p[0]] / (truth[p[0]] + truth[p[1]]);
        games.add(new Game(c, p[0], p[1], tie ? 0.5 : firstWins ? 1 : 0));
      }
    }
    var fit = PairwiseRanking.fit(PairwiseRanking.matrix(3, games), 10_000);
    assertTrue(fit.values()[1] > fit.values()[2] && fit.values()[2] > fit.values()[0]);
    double[][] tied = PairwiseRanking.matrix(2, List.of(new Game(0, 0, 1, 0.5)));
    assertArrayEquals(new double[] {0, 0.5}, tied[0]);
    assertArrayEquals(new double[] {0.5, 0}, tied[1]);
  }

  @Test
  void disconnectedGraphAndUnfinishedFitAreNeverSilent() {
    double[][] w = {{0, 1, 0, 0}, {1, 0, 0, 0}, {0, 0, 0, 1}, {0, 0, 1, 0}};
    assertThrows(IllegalArgumentException.class, () -> PairwiseRanking.fit(w, 100));
    var one = PairwiseRanking.fit(new double[][] {{0, 9}, {1, 0}}, 1);
    assertFalse(one.converged());
    var report =
        PairwiseArena.evaluate(
            first(20),
            List.of(version("a", 2, 20), version("b", 1, 20)),
            numeric(),
            new Settings(50, 1, 1));
    assertTrue(report.problems().contains("the fit did not converge"));
    assertTrue(report.problems().stream().anyMatch(p -> p.startsWith("too few resamples")));
    assertFalse(report.usable());
  }

  @Test
  void bootstrapResamplesCasesAndCountsOnlyUsableResamples() {
    // Only case 0 links the two versions: about 37% of resamples lack it and are left out.
    var games = List.of(new Game(0, 0, 1, 1));
    var spread = PairwiseRanking.bootstrap(2, 2, games, 400, 3, 10_000);
    assertTrue(spread.valid() > 250 && spread.valid() < 350, "valid " + spread.valid());
    assertEquals(1.0, spread.stronger()[0][1]);
    var again = PairwiseRanking.bootstrap(2, 2, games, 400, 3, 10_000);
    assertEquals(spread.strengths()[0], again.strengths()[0]);
    var none = PairwiseRanking.bootstrap(2, 2, games, 10, 3, 1);
    assertEquals(0, none.valid());
    assertTrue(Double.isNaN(none.strengths()[0].low()));
    assertTrue(Double.isNaN(none.stronger()[0][1]));
  }

  @Test
  void percentileTakesTheCentralNinetyFivePercent() {
    double[] values = new double[41];
    for (int i = 0; i < 40; i++) {
      values[i] = 40 - i;
    }
    values[40] = -1000; // beyond m, ignored
    assertEquals(new Interval(2, 39), PairwiseRanking.percentile(values, 40));
  }

  @Test
  void eloDependsOnTheOrderOfGames() {
    double[] one = PairwiseRanking.elo(2, List.of(new Game(0, 0, 1, 1)));
    assertArrayEquals(new double[] {1516, 1484}, one, 1e-9);
    var games = List.of(new Game(0, 0, 1, 1), new Game(1, 0, 1, 0));
    var runs = PairwiseArena.eloRuns(2, games, 1);
    assertEquals("reversed", runs.get(1).order());
    assertTrue(runs.get(0).ratings()[0] < 1500);
    assertTrue(runs.get(1).ratings()[0] > 1500);
  }

  @Test
  void winNeedsBothOrdersToAgreeAndPositionBiasBecomesTie() {
    var versions = List.of(version("a", 2, 12), version("b", 1, 12));
    var fair = PairwiseArena.evaluate(first(12), versions, numeric(), QUICK);
    assertEquals(12, fair.counts().decided());
    assertEquals(24, fair.counts().calls());
    assertEquals(12, fair.counts().sameAnswer());
    var alwaysFirst =
        PairwiseArena.evaluate(first(12), versions, new PairJudge(p -> "WINNER: A"), QUICK);
    assertEquals(0, alwaysFirst.counts().decided());
    assertEquals(12, alwaysFirst.counts().tied());
    assertEquals(0, alwaysFirst.counts().sameAnswer());
    assertEquals(1.0, alwaysFirst.fit().strengthOf("a"), 1e-9);
    assertEquals(0.5, alwaysFirst.fit().shareStronger("a", "b"), 1e-9);
  }

  @Test
  void malformedRepliesAreCountedAndNeverWinsOrTies() {
    var calls = new int[1];
    Function<String, String> llm =
        p -> ++calls[0] % 2 == 0 && calls[0] <= 4 ? "both fine" : higherNumber(p);
    var versions = List.of(version("a", 2, 20), version("b", 1, 20));
    var report = PairwiseArena.evaluate(first(20), versions, new PairJudge(llm), QUICK);
    assertEquals(2, report.counts().invalid());
    assertEquals(2, report.counts().mostInvalidInPair());
    assertEquals(18, report.counts().decided());
    assertEquals(0, report.counts().tied());
    assertEquals(20, report.counts().planned());
    assertEquals(List.of("too many invalid games 0.10 (2/20)"), report.problems());
    assertThrows(
        IllegalArgumentException.class,
        () -> PairwiseArena.evaluate(first(20), versions, new PairJudge(p -> "no idea"), QUICK));
  }

  @Test
  void invalidShareAtTheLimitIsStillUsableAndFewCasesAreNot() {
    var calls = new int[1];
    Function<String, String> llm = p -> ++calls[0] == 1 ? "?" : higherNumber(p);
    var versions = List.of(version("a", 2, 20), version("b", 1, 20));
    assertTrue(PairwiseArena.evaluate(first(20), versions, new PairJudge(llm), QUICK).usable());
    var small =
        PairwiseArena.evaluate(
            first(9), List.of(version("a", 2, 9), version("b", 1, 9)), numeric(), QUICK);
    assertEquals(List.of("too few cases (9)"), small.problems());
  }

  @Test
  void judgeThatCannotTellTheVersionsApartIsNoEvidenceThatTheyAreEqual() {
    var versions = List.of(version("a", 2, 20), version("b", 1, 20));
    var alwaysFirst =
        PairwiseArena.evaluate(first(20), versions, new PairJudge(p -> "WINNER: A"), QUICK);
    assertEquals(0.5, alwaysFirst.fit().winProbabilityInterval("a", "b").low(), 1e-9);
    assertEquals(
        List.of(
            "too few decided games 0.00 (0/20)",
            "the judge follows the order of the answers, same verdict in both orders only"
                + " 0.00 (0/20)"),
        alwaysFirst.problems());
    var alwaysTie =
        PairwiseArena.evaluate(first(20), versions, new PairJudge(p -> "WINNER: TIE"), QUICK);
    assertEquals(List.of("too few decided games 0.00 (0/20)"), alwaysTie.problems());
  }

  @Test
  void judgeThatAlmostAlwaysTiesIsNoEvidenceOfEqualityEither() {
    var slip = mostlyTied(1);
    assertTrue(slip.fit().winProbabilityInterval("a", "b").low() > 0.45);
    assertEquals(List.of("too few decided games 0.05 (1/20)"), slip.problems());
    assertEquals(List.of(), mostlyTied(2).problems());
  }

  /** Twenty games of which only the first {@code decided} get a winner. */
  private static PairwiseArena.Report mostlyTied(int decided) {
    var calls = new int[1];
    var judge = new PairJudge(p -> calls[0]++ < 2 * decided ? higherNumber(p) : "WINNER: TIE");
    return PairwiseArena.evaluate(
        first(20), List.of(version("a", 2, 20), version("b", 1, 20)), judge, QUICK);
  }

  @Test
  void orderAgreementAtTheLimitIsUsableAndBelowItIsNot() {
    assertEquals(List.of(), positionBiased(6).problems());
    assertEquals(
        List.of(
            "the judge follows the order of the answers, same verdict in both orders only"
                + " 0.65 (13/20)"),
        positionBiased(7).problems());
  }

  /** Twenty games of which the first {@code biased} go to whichever answer is shown first. */
  private static PairwiseArena.Report positionBiased(int biased) {
    var calls = new int[1];
    var judge = new PairJudge(p -> calls[0]++ < 2 * biased ? "WINNER: A" : higherNumber(p));
    return PairwiseArena.evaluate(
        first(20), List.of(version("a", 2, 20), version("b", 1, 20)), judge, QUICK);
  }

  @Test
  void pairThatWasHardlyJudgedIsReportedAlthoughTheTotalIsFine() {
    var versions = new ArrayList<Version>();
    for (int i = 1; i <= 8; i++) {
      versions.add(version("v" + i, i, 20));
    }
    // Every game of v1 against v2 fails: 20 of 560 games, under the 5% limit for all games.
    var judge =
        new PairJudge(
            p -> number(p, "<answer_a>") + number(p, "<answer_b>") == 3 ? "?" : higherNumber(p));
    var report = PairwiseArena.evaluate(first(20), versions, judge, QUICK);
    assertEquals(20, report.counts().invalid());
    assertTrue(
        report.problems().contains("too many invalid games in one pair 1.00 (20/20)"),
        report.problems().toString());
    assertFalse(report.problems().stream().anyMatch(p -> p.startsWith("too many invalid games 0")));
  }

  @Test
  void intervalFromTooFewResamplesIsNotEvidence() {
    var versions = List.of(version("a", 2, 20), version("b", 1, 20));
    var one = PairwiseArena.evaluate(first(20), versions, numeric(), new Settings(99, 1, 10_000));
    assertEquals(List.of("too few resamples (99)"), one.problems());
    var enough =
        PairwiseArena.evaluate(first(20), versions, numeric(), new Settings(100, 1, 10_000));
    assertTrue(enough.usable());
  }

  @Test
  void sampleReusesTheSameVerdictsForEveryPart() {
    var asked = new ArrayList<String>();
    var scripted = PairwiseArena.placeholder();
    String out =
        PairwiseArena.run(
            p -> {
              // A model that answers differently, or fails, when it is asked again.
              boolean again = asked.contains(p);
              asked.add(p);
              if (asked.size() == 5) {
                throw new IllegalStateException("timeout");
              }
              return again ? "WINNER: A" : scripted.apply(p);
            },
            CASES,
            QUICK);
    assertEquals(720, asked.size());
    assertTrue(out.contains("invalid 0.01 (2/360), judge calls 720"), out);
    assertTrue(out.contains("Elo from the same 358 games"), out);
  }

  @Test
  void rankingAndProbabilitiesFollowTheStrengths() {
    var versions = List.of(version("low", 1, 15), version("high", 3, 15), version("mid", 2, 15));
    var fit = PairwiseArena.evaluate(first(15), versions, numeric(), QUICK).fit();
    assertEquals(List.of("high", "mid", "low"), fit.ranking());
    assertTrue(fit.winProbability("high", "low") > 0.9);
    assertEquals(1, fit.winProbability("high", "low") + fit.winProbability("low", "high"), 1e-9);
    assertEquals(1.0, fit.shareStronger("high", "low"));
    assertEquals(0.0, fit.shareStronger("low", "high"));
    assertTrue(fit.winProbabilityInterval("high", "low").low() > 0.9);
    assertThrows(IllegalArgumentException.class, () -> fit.strengthOf("nope"));
  }

  @Test
  void humanAgreementUsesOnlyTheLabelledRepliesAndCountsTies() {
    var cases = first(12);
    var v1 = new Version("v1", cases.stream().map(c -> c.output("v1")).toList());
    var v3 = new Version("v3", cases.stream().map(c -> c.output("v3")).toList());
    var tie = new PairJudge(p -> "WINNER: TIE");
    var human = PairwiseArena.evaluate(cases, List.of(v1, v3), tie, QUICK).human();
    long ties =
        cases.stream()
            .filter(c -> c.labels("v1").adjudicated() == c.labels("v3").adjudicated())
            .count();
    assertEquals(12, human.games());
    assertEquals((int) ties, human.humanTies());
    assertEquals((int) ties, human.agree());
    assertEquals(12 - (int) ties, human.decisive());
    assertEquals(0, human.agreeDecisive());

    // A judge that picks v3 (the second version) whenever people do agrees on every ranked case.
    var changed = new Version("v3", cases.stream().map(c -> c.output("v3") + " x").toList());
    var unlabelled = PairwiseArena.evaluate(cases, List.of(v1, changed), tie, QUICK).human();
    assertEquals(0, unlabelled.games());
    assertTrue(Double.isNaN(unlabelled.kappa()));
    var other = PairwiseArena.evaluate(cases, List.of(v1, version("v9", 1, 12)), tie, QUICK);
    assertEquals(0, other.human().games());
  }

  @Test
  void humanDirectionMatchesTheLabels() {
    var cases = CASES.stream().filter(c -> c.labels("v1").adjudicated() == 0).toList();
    var better = cases.stream().filter(c -> c.labels("v3").adjudicated() == 2).limit(12).toList();
    var v1 = new Version("v1", better.stream().map(c -> c.output("v1")).toList());
    var v3 = new Version("v3", better.stream().map(c -> c.output("v3")).toList());
    var picksV3 =
        new PairJudge(p -> {
          boolean first =
              better.stream()
                  .anyMatch(c -> p.equals(PairJudge.prompt(c, c.output("v3"), c.output("v1"))));
          return first ? "WINNER: A" : "WINNER: B";
        });
    var human = PairwiseArena.evaluate(better, List.of(v1, v3), picksV3, QUICK).human();
    assertEquals(12, human.agree());
    assertEquals(12, human.agreeDecisive());
  }

  @Test
  void adaptiveSpendsTheSameCallsAndMoreOnClosePairs() {
    var cases = CASES;
    var versions = PairwiseArena.versions(cases);
    var budgets =
        PairwiseArena.compareBudgets(
            cases, versions, new PairJudge(PairwiseArena.placeholder()), 480, QUICK);
    assertEquals(480, budgets.uniform().calls());
    assertEquals(480, budgets.adaptive().calls());
    assertEquals(List.of(40, 40, 40, 40, 40, 40), budgets.uniform().gamesPerPair());
    assertFalse(budgets.close().isEmpty());
    var pairs = PairwiseArena.pairs(4);
    var close = budgets.close().stream().map(p -> p[0] + "-" + p[1]).toList();
    for (int k = 0; k < pairs.size(); k++) {
      String pair = pairs.get(k)[0] + "-" + pairs.get(k)[1];
      if (pair.equals("2-3")) {
        assertTrue(close.contains(pair));
        assertTrue(budgets.adaptive().gamesPerPair().get(k) > 40);
      }
      if (pair.equals("0-2")) {
        assertTrue(budgets.adaptive().gamesPerPair().get(k) < 40);
      }
    }
  }

  @Test
  void adaptiveStillSpendsTheBudgetWhenNothingOverlapsAndNeverExceedsTheCases() {
    Budgets far = budgets(20, 80);
    assertTrue(far.close().isEmpty());
    assertEquals(80, far.adaptive().calls());
    Budgets all = budgets(10, 10_000);
    assertEquals(60, all.uniform().calls());
    assertEquals(60, all.adaptive().calls());
    assertEquals(List.of(10, 10, 10), all.adaptive().gamesPerPair());
    assertThrows(IllegalArgumentException.class, () -> budgets(10, 11));
  }

  private static Budgets budgets(int cases, int calls) {
    var versions = List.of(version("a", 1, cases), version("b", 2, cases), version("c", 3, cases));
    return PairwiseArena.compareBudgets(first(cases), versions, numeric(), calls, QUICK);
  }

  @Test
  void badInputIsRefused() {
    var two = List.of(version("a", 1, 2), version("b", 2, 2));
    refused(List.of(), two);
    refused(List.of(CASES.get(0), CASES.get(0)), two);
    refused(first(2), List.of(two.get(0)));
    refused(first(2), List.of(two.get(0), version("a", 2, 2)));
    refused(first(2), List.of(two.get(0), version("B!", 2, 2)));
    refused(first(2), List.of(two.get(0), version("b", 2, 1)));
    refused(first(2), List.of(two.get(0), new Version("b", List.of("x", " "))));
    var nine = new ArrayList<Version>();
    for (int i = 0; i < 9; i++) {
      nine.add(version("v" + i, i, 2));
    }
    refused(first(2), nine);
    assertThrows(IllegalArgumentException.class, () -> new Settings(0, 1, 10));
    assertThrows(IllegalArgumentException.class, () -> new Settings(5001, 1, 10));
    assertThrows(IllegalArgumentException.class, () -> new Settings(10, 1, 0));
    assertThrows(IllegalArgumentException.class, () -> new Settings(10, 1, 10_001));
    assertEquals(1000, Settings.defaults().resamples());
  }

  private static void refused(List<LabCase> cases, List<Version> versions) {
    assertThrows(
        IllegalArgumentException.class,
        () -> PairwiseArena.evaluate(cases, versions, numeric(), QUICK));
  }

  @Test
  void interruptStopsTheRunAndStaysSet() {
    var versions = List.of(version("a", 1, 2), version("b", 2, 2));
    Thread.currentThread().interrupt();
    try {
      assertThrows(
          IllegalStateException.class,
          () -> PairwiseArena.evaluate(first(2), versions, numeric(), QUICK));
    } finally {
      assertTrue(Thread.interrupted());
    }
  }

  @Test
  void sampleRanksTheVersionsAndShowsEveryPart() {
    String out = PairwiseArena.run(PairwiseArena.placeholder(), CASES, Settings.defaults());
    assertTrue(out.indexOf("  v3 ") < out.indexOf("  v4 "));
    assertTrue(out.indexOf("  v4 ") < out.indexOf("  v2 "));
    assertTrue(out.contains("invalid 0.00 (1/360), judge calls 720"), out);
    assertTrue(out.contains("Usable: yes"));
    assertTrue(out.contains("adaptive: calls 480"));
    assertTrue(out.contains("kappa 0."));
    assertTrue(out.contains("v3 0.88 (53/60); v4 n/a (no labels)"));
    assertEquals("I cannot compare these.", PairwiseArena.placeholder().apply("something else"));
    PairwiseArena.main(new String[0]);
  }
}
