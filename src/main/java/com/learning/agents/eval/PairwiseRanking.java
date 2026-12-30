package com.learning.agents.eval;

import com.learning.agents.eval.Stats.Interval;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.SplittableRandom;

/**
 * The maths of chapter 130: the Bradley-Terry fit, its bootstrap over cases, and Elo ratings. A
 * game is one case judged for one pair of versions; a tie is half a win to each side.
 *
 * <p>The fit adds a prior: every version also plays one virtual game, half won and half lost,
 * against an anchor of strength 1. So a version that won or lost every game still gets a finite,
 * positive strength. Strengths are reported with a geometric mean of 1.
 */
final class PairwiseRanking {

  /** The weight of the virtual game against the anchor. */
  static final double PRIOR_GAMES = 1.0;

  /** The most iterations of the fit; a fit that needs more is flagged as not converged. */
  static final int MAX_ITERATIONS = 10_000;

  private static final double TOLERANCE = 1e-10;
  private static final double EDGE = 1e-9;
  private static final double ELO_START = 1500;
  private static final double ELO_K = 32;

  private PairwiseRanking() {}

  /**
   * One judged game.
   *
   * @param caseIndex the case
   * @param i the index of one version
   * @param j the index of the other
   * @param scoreOfI 1 when {@code i} won, 0 when {@code j} won, 0.5 for a tie
   */
  record Game(int caseIndex, int i, int j, double scoreOfI) {}

  /** Fitted strengths and whether the iteration converged. */
  // Internal carrier, never compared, so record equality of arrays does not matter.
  @SuppressWarnings("ArrayRecordComponent")
  record Strengths(double[] values, boolean converged) {}

  /** The bootstrap: intervals of the strengths and of p(i beats j), and P(i stronger than j). */
  // Internal carrier, never compared, so record equality of arrays does not matter.
  @SuppressWarnings("ArrayRecordComponent")
  record Spread(Interval[] strengths, Interval[][] wins, double[][] stronger, int valid) {}

  /** Adds the games of the cases to a matrix: {@code w[i][j]} is the score of i against j. */
  static double[][] matrix(int versions, List<Game> games) {
    double[][] w = new double[versions][versions];
    for (Game g : games) {
      w[g.i()][g.j()] += g.scoreOfI();
      w[g.j()][g.i()] += 1 - g.scoreOfI();
    }
    return w;
  }

  /** Whether every version is linked to every other through pairs that played. */
  static boolean connected(double[][] w) {
    int n = w.length;
    boolean[] seen = new boolean[n];
    seen[0] = true;
    var queue = new ArrayList<Integer>(List.of(0));
    for (int head = 0; head < queue.size(); head++) {
      int i = queue.get(head);
      for (int j = 0; j < n; j++) {
        if (!seen[j] && w[i][j] + w[j][i] > 0) {
          seen[j] = true;
          queue.add(j);
        }
      }
    }
    return queue.size() == n;
  }

  /**
   * The minorisation-maximisation iteration for Bradley-Terry with the anchor prior.
   *
   * @throws IllegalArgumentException if the comparison graph is not connected
   */
  static Strengths fit(double[][] w, int maxIterations) {
    if (!connected(w)) {
      throw new IllegalArgumentException("the comparison graph is not connected");
    }
    int n = w.length;
    double[] p = new double[n];
    Arrays.fill(p, 1.0);
    boolean converged = false;
    for (int round = 0; round < maxIterations && !converged; round++) {
      double[] next = new double[n];
      for (int i = 0; i < n; i++) {
        double wins = PRIOR_GAMES / 2;
        double denominator = PRIOR_GAMES / (p[i] + 1);
        for (int j = 0; j < n; j++) {
          double games = w[i][j] + w[j][i];
          if (j != i && games > 0) {
            wins += w[i][j];
            denominator += games / (p[i] + p[j]);
          }
        }
        next[i] = wins / denominator;
      }
      anchorScale(next);
      double change = 0;
      for (int i = 0; i < n; i++) {
        change = Math.max(change, Math.abs(Math.log(next[i] / p[i])));
      }
      p = next;
      converged = change < TOLERANCE;
    }
    double logMean = 0;
    for (double value : p) {
      logMean += Math.log(value) / n;
    }
    double[] scaled = new double[n];
    for (int i = 0; i < n; i++) {
      scaled[i] = p[i] / Math.exp(logMean);
    }
    return new Strengths(scaled, converged);
  }

  /**
   * Multiplies all strengths by the one factor that best fits the games against the anchor. Games
   * between versions do not depend on a common factor, so plain iteration would creep towards it
   * (tens of thousands of rounds when one version won every game). The factor solves {@code sum of
   * c p / (c p + 1) = n / 2}, found by bisection on its logarithm.
   */
  private static void anchorScale(double[] p) {
    double low = -50;
    double high = 50;
    for (int step = 0; step < 60; step++) {
      double mid = (low + high) / 2;
      double c = Math.exp(mid);
      double sum = 0;
      for (double value : p) {
        sum += c * value / (c * value + 1);
      }
      if (sum > p.length / 2.0) {
        high = mid;
      } else {
        low = mid;
      }
    }
    double c = Math.exp((low + high) / 2);
    for (int i = 0; i < p.length; i++) {
      p[i] *= c;
    }
  }

  /** The probability that the first strength beats the second. */
  static double winProbability(double first, double second) {
    return first / (first + second);
  }

  /**
   * Resamples cases with replacement and refits. A resample whose graph is not connected, or whose
   * fit does not converge, is left out and not counted as valid.
   */
  static Spread bootstrap(
      int versions, int cases, List<Game> games, int resamples, long seed, int maxIterations) {
    List<List<Game>> byCase = new ArrayList<>();
    for (int c = 0; c < cases; c++) {
      byCase.add(new ArrayList<>());
    }
    for (Game g : games) {
      byCase.get(g.caseIndex()).add(g);
    }
    var random = new SplittableRandom(seed);
    double[][] strengths = new double[versions][resamples];
    double[][][] wins = new double[versions][versions][resamples];
    double[][] stronger = new double[versions][versions];
    int valid = 0;
    var drawn = new ArrayList<Game>();
    for (int b = 0; b < resamples; b++) {
      interruptCheck();
      drawn.clear();
      for (int c = 0; c < cases; c++) {
        drawn.addAll(byCase.get(random.nextInt(cases)));
      }
      double[][] w = matrix(versions, drawn);
      if (!connected(w)) {
        continue;
      }
      Strengths s = fit(w, maxIterations);
      if (!s.converged()) {
        continue;
      }
      for (int i = 0; i < versions; i++) {
        strengths[i][valid] = s.values()[i];
        for (int j = 0; j < versions; j++) {
          wins[i][j][valid] = winProbability(s.values()[i], s.values()[j]);
          int order = Double.compare(s.values()[i], s.values()[j]);
          stronger[i][j] += order > 0 ? 1 : order == 0 ? 0.5 : 0;
        }
      }
      valid++;
    }
    Interval[] strengthIntervals = new Interval[versions];
    Interval[][] winIntervals = new Interval[versions][versions];
    for (int i = 0; i < versions; i++) {
      strengthIntervals[i] = percentile(strengths[i], valid);
      for (int j = 0; j < versions; j++) {
        winIntervals[i][j] = percentile(wins[i][j], valid);
        stronger[i][j] = valid == 0 ? Double.NaN : stronger[i][j] / valid;
      }
    }
    return new Spread(strengthIntervals, winIntervals, stronger, valid);
  }

  /** The 95% percentile interval of the first {@code m} values; NaN without any. */
  static Interval percentile(double[] values, int m) {
    if (m == 0) {
      return new Interval(Double.NaN, Double.NaN);
    }
    double[] sorted = Arrays.copyOf(values, m);
    Arrays.sort(sorted);
    int low = (int) Math.floor(0.025 * m + EDGE);
    int high = Math.max(low, (int) Math.ceil(0.975 * m - EDGE) - 1);
    return new Interval(sorted[low], sorted[Math.min(m - 1, high)]);
  }

  /** Elo ratings (start 1500, K 32) after playing the games in the order given. */
  static double[] elo(int versions, List<Game> games) {
    double[] rating = new double[versions];
    Arrays.fill(rating, ELO_START);
    for (Game g : games) {
      double expected = 1 / (1 + Math.pow(10, (rating[g.j()] - rating[g.i()]) / 400));
      double step = ELO_K * (g.scoreOfI() - expected);
      rating[g.i()] += step;
      rating[g.j()] -= step;
    }
    return rating;
  }

  /** Stops long work when the caller's thread was interrupted; the flag stays set. */
  static void interruptCheck() {
    if (Thread.currentThread().isInterrupted()) {
      throw new IllegalStateException("interrupted");
    }
  }
}
