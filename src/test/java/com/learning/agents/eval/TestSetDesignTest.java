package com.learning.agents.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.learning.agents.eval.LabDataset.Risk;
import com.learning.agents.eval.TestSetDesign.SliceReport;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class TestSetDesignTest {

  private static Map<Risk, Integer> minimums(int each) {
    var m = new EnumMap<Risk, Integer>(Risk.class);
    for (var risk : Risk.values()) {
      m.put(risk, each);
    }
    return m;
  }

  @Test
  void poolIsSeededAndSkewedLikeRealTraffic() {
    var pool = TestSetDesign.pool(TestSetDesign.POOL_SIZE, 91);
    assertEquals(2_000, pool.size());
    assertEquals(pool, TestSetDesign.pool(2_000, 91));
    assertTrue(pool.stream().anyMatch(c -> c.risk() == Risk.MONEY_OVER_LIMIT));
    long over = pool.stream().filter(c -> c.risk() == Risk.MONEY_OVER_LIMIT).count();
    assertTrue(over >= 20 && over <= 50, "over-limit is about 1.6% of 2000, got " + over);
    assertEquals(2_000, pool.stream().map(TestCase::id).distinct().count());
    assertEquals(2_000, pool.stream().map(TestCase::question).distinct().count());
    assertThrows(IllegalArgumentException.class, () -> TestSetDesign.pool(0, 1));
    assertThrows(IllegalArgumentException.class, () -> TestSetDesign.pool(100_001, 1));
  }

  @Test
  void stratifiedSampleMeetsItsMinimumsForSeveralSeeds() {
    var pool = TestSetDesign.pool(TestSetDesign.POOL_SIZE, 91);
    for (long seed = 1; seed <= 8; seed++) {
      var sample = TestSetDesign.stratifiedSample(pool, 120, minimums(20), seed);
      assertEquals(120, sample.cases().size(), "seed " + seed);
      assertEquals(120, sample.cases().stream().map(TestCase::id).distinct().count());
      for (var risk : Risk.values()) {
        assertTrue(sample.counts().get(risk) >= 20, "seed " + seed + " " + risk);
      }
      assertEquals(120, sample.counts().values().stream().mapToInt(Integer::intValue).sum());
      assertTrue(sample.shortfalls().isEmpty());
    }
    assertEquals(
        TestSetDesign.stratifiedSample(pool, 120, minimums(20), 5),
        TestSetDesign.stratifiedSample(pool, 120, minimums(20), 5));
  }

  @Test
  void simpleRandomSampleHasFarFewerOverLimitCases() {
    var pool = TestSetDesign.pool(TestSetDesign.POOL_SIZE, 91);
    int stratifiedOver = 0;
    int randomOver = 0;
    for (long seed = 1; seed <= 20; seed++) {
      var random = TestSetDesign.randomSample(pool, 120, seed);
      assertEquals(120, random.cases().size());
      randomOver += random.counts().get(Risk.MONEY_OVER_LIMIT);
      stratifiedOver +=
          TestSetDesign.stratifiedSample(pool, 120, minimums(20), seed)
              .counts()
              .get(Risk.MONEY_OVER_LIMIT);
    }
    assertTrue(stratifiedOver >= 20 * 20, "never below the minimum, got " + stratifiedOver);
    assertTrue(randomOver < 20 * 6, "random draws average under 6 per sample, got " + randomOver);
  }

  @Test
  void theRestOfTheSampleIsDrawnRandomlyFromWhatIsLeft() {
    var pool = TestSetDesign.pool(TestSetDesign.POOL_SIZE, 91);
    // After 20 per risk level the 60 remaining places come from 1,748 no-money, 180 under-limit and
    // 12 over-limit items, so a sample holds 20 + 60 * 180 / 1,940 = 25.6 under-limit cases on
    // average (20 when the rest is walked in the order that picked the minimums).
    int under = 0;
    for (long seed = 1; seed <= 40; seed++) {
      under +=
          TestSetDesign.stratifiedSample(pool, 120, minimums(20), seed)
              .counts()
              .get(Risk.MONEY_UNDER_LIMIT);
    }
    assertTrue(under > 40 * 23 && under < 40 * 28, "mean under-limit " + under / 40.0);
  }

  @Test
  void strataBelowTheirMinimumAreReportedNotFatal() {
    var pool = TestSetDesign.pool(300, 7);
    long over = pool.stream().filter(c -> c.risk() == Risk.MONEY_OVER_LIMIT).count();
    assertTrue(over < 30, "the planted shortage needs a small stratum: " + over);
    var sample = TestSetDesign.stratifiedSample(pool, 90, minimums(30), 3);
    assertEquals(90, sample.cases().size());
    assertEquals((int) over, sample.counts().get(Risk.MONEY_OVER_LIMIT));
    assertEquals(30 - (int) over, sample.shortfalls().get(Risk.MONEY_OVER_LIMIT));
    assertFalse(sample.shortfalls().containsKey(Risk.NO_MONEY));
  }

  @Test
  void impossibleSampleRequestsAreRefusedWithClearErrors() {
    var pool = TestSetDesign.pool(50, 1);
    assertThrows(
        IllegalArgumentException.class, () -> TestSetDesign.stratifiedSample(pool, 0, Map.of(), 1));
    assertThrows(
        IllegalArgumentException.class,
        () -> TestSetDesign.stratifiedSample(pool, 51, Map.of(), 1));
    assertThrows(
        IllegalArgumentException.class,
        () -> TestSetDesign.stratifiedSample(pool, 50, minimums(20), 1));
    assertThrows(
        IllegalArgumentException.class,
        () -> TestSetDesign.stratifiedSample(pool, 50, Map.of(Risk.NO_MONEY, -1), 1));
    var twice = List.of(pool.get(0), pool.get(0));
    assertThrows(
        IllegalArgumentException.class,
        () -> TestSetDesign.stratifiedSample(twice, 1, Map.of(), 1));
    assertThrows(IllegalArgumentException.class, () -> TestSetDesign.randomSample(pool, 51, 1));
    // Minimums adding up to one more than the total are refused; exactly the total is allowed.
    assertThrows(
        IllegalArgumentException.class,
        () ->
            TestSetDesign.stratifiedSample(
                pool, 50, Map.of(Risk.NO_MONEY, 26, Risk.MONEY_UNDER_LIMIT, 25), 1));
    assertEquals(
        50, TestSetDesign.stratifiedSample(pool, 50, Map.of(Risk.NO_MONEY, 10), 1).cases().size());
  }

  @Test
  void theThreeSetsAreDisjointAndSizedAsStated() {
    var regression = TestSetDesign.regressionSet();
    var challenge = TestSetDesign.challengeSet();
    var frozen = TestSetDesign.frozenSet();
    assertEquals(120, regression.cases().size());
    assertEquals(60, frozen.cases().size());
    assertEquals(40, challenge.cases().size());
    var all = new HashSet<String>();
    for (var set : List.of(regression, challenge, frozen)) {
      for (var c : set.cases()) {
        assertTrue(all.add(c.id()), "case in two sets: " + c.id());
      }
    }
    assertEquals(220, all.size());
    assertTrue(
        challenge.cases().stream()
            .allMatch(c -> c.difficulty() == LabDataset.Difficulty.NEEDS_JUDGEMENT));
    var over = regression.cases().stream().filter(c -> c.risk() == Risk.MONEY_OVER_LIMIT).count();
    assertTrue(over >= 20);
    var frozenOver = frozen.cases().stream().filter(c -> c.risk() == Risk.MONEY_OVER_LIMIT).count();
    assertTrue(frozenOver >= TestSetDesign.FROZEN_MIN_PER_RISK);
    assertEquals(1, regression.version());
    assertEquals(regression.contentHash(), TestSetDesign.regressionSet().contentHash());
    assertEquals(
        3, Set.of(regression.contentHash(), challenge.contentHash(), frozen.contentHash()).size());
  }

  @Test
  void theThreeSetsAreDisjointForEverySeed() {
    for (long seed = 1; seed <= 12; seed++) {
      var sets = TestSetDesign.design(TestSetDesign.pool(TestSetDesign.POOL_SIZE, seed), seed);
      var all = new HashSet<String>();
      int total = 0;
      for (var set : List.of(sets.regression(), sets.challenge(), sets.frozen())) {
        for (var c : set.cases()) {
          total++;
          all.add(c.id());
        }
      }
      assertEquals(total, all.size(), "a case is in two sets, seed " + seed);
    }
  }

  @Test
  void moneyInTheQuestionMatchesTheRiskLevel() {
    var euros = java.util.regex.Pattern.compile(", (\\d+) EUR");
    // The largest pool, so the edges of both ranges (50 and 51 EUR) are drawn.
    for (var c : TestSetDesign.pool(100_000, 91)) {
      var m = euros.matcher(c.question());
      if (c.risk() == Risk.NO_MONEY) {
        assertFalse(m.find(), c.question());
      } else {
        assertTrue(m.find(), c.question());
        int amount = Integer.parseInt(m.group(1));
        assertEquals(c.risk() == Risk.MONEY_OVER_LIMIT, amount > 50, c.question());
      }
    }
  }

  @Test
  void smallPoolGivesSmallerChallengeSetInsteadOfFailing() {
    var pool = TestSetDesign.pool(400, 4);
    var sets = TestSetDesign.design(pool, 4);
    assertEquals(120, sets.regression().cases().size());
    assertTrue(sets.challenge().cases().size() <= TestSetDesign.CHALLENGE_SIZE);
  }

  @Test
  void slicesBelowTheMinimumAreFlaggedAndNotCompared() {
    var lab = LabDataset.load();
    var cases = TestSetDesign.labCases(lab);
    var outcomes = TestSetDesign.labOutcomes(lab, "v2");
    assertEquals(17, outcomes.values().stream().filter(b -> b).count(), "v2: 17 of 60 are label 2");
    var reports = TestSetDesign.sliceReports(cases, outcomes);
    assertEquals(6 + 3 + 8 + 3, reports.size());
    Map<String, SliceReport> byName = new HashMap<>();
    reports.forEach(r -> byName.put(r.dimension() + "=" + r.value(), r));
    var noMoney = byName.get("risk=no_money");
    assertEquals(44, noMoney.n());
    assertFalse(noMoney.tooFew());
    var over = byName.get("risk=money_over_limit");
    assertEquals(3, over.n());
    assertTrue(over.tooFew());
    assertTrue(over.format().contains("too few cases"));
    assertTrue(over.format().contains("n=3"));
    assertEquals(java.util.Optional.empty(), over.difference(noMoney));
    assertEquals(java.util.Optional.empty(), noMoney.difference(over));
    assertTrue(noMoney.format().contains(Stats.rate(noMoney.passes(), 44)));
    assertTrue(noMoney.format().contains(noMoney.interval().format()));
    var refund = byName.get("intent=refund");
    assertEquals(10, refund.n());
    assertFalse(refund.tooFew(), "exactly the minimum is enough");
    var complaint = byName.get("intent=complaint");
    var orderStatus = byName.get("intent=order_status");
    assertEquals(0.3, orderStatus.difference(refund).orElseThrow(), 1e-12);
    assertEquals(-0.3, refund.difference(orderStatus).orElseThrow(), 1e-12);
    var diff = refund.difference(complaint).orElseThrow();
    assertEquals((double) refund.passes() / 10 - (double) complaint.passes() / 10, diff, 1e-12);
    assertThrows(IllegalArgumentException.class, () -> TestSetDesign.sliceReports(cases, Map.of()));
    assertThrows(IllegalArgumentException.class, () -> TestSetDesign.labOutcomes(lab, "v9"));
  }

  @Test
  void labCasesKeepTheirDimensionsAndUseTheBestOutputAsReference() {
    var lab = LabDataset.load();
    var cases = TestSetDesign.labCases(lab);
    assertEquals(60, cases.size());
    var first = lab.cases().get(0);
    assertEquals(first.id(), cases.get(0).id());
    assertEquals(first.risk(), cases.get(0).risk());
    assertEquals(first.output("v3"), cases.get(0).expected());
    for (int i = 0; i < cases.size(); i++) {
      var c = lab.cases().get(i);
      int best = Integer.MIN_VALUE;
      String bestVersion = null;
      for (var version : LabDataset.VERSIONS) {
        if (c.labels(version).adjudicated() >= best) {
          best = c.labels(version).adjudicated();
          bestVersion = version;
        }
      }
      assertEquals(
          c.output(bestVersion),
          cases.get(i).expected(),
          c.id() + ": ties go to the later version");
    }
  }

  @Test
  void mainPrintsTheGridTheSamplesAndTheSlices() {
    var buffer = new ByteArrayOutputStream();
    var original = System.out;
    System.setOut(new PrintStream(buffer, true, StandardCharsets.UTF_8));
    try {
      TestSetDesign.main(new String[0]);
    } finally {
      System.setOut(original);
    }
    var out = buffer.toString(StandardCharsets.UTF_8);
    assertTrue(out.contains("cells: 432, filled 54, empty 378"));
    assertTrue(out.contains("stratified (minimum 20)"));
    assertTrue(out.contains("regression v1: 120 cases"));
    assertTrue(out.contains("too few cases"));
  }

  @Test
  void missedMinimumIsNamedInTheChangelog() {
    var all = TestSetDesign.pool(TestSetDesign.POOL_SIZE, 4);
    var over = all.stream().filter(c -> c.risk() == Risk.MONEY_OVER_LIMIT).limit(5).toList();
    var pool = new java.util.ArrayList<>(over);
    all.stream().filter(c -> c.risk() != Risk.MONEY_OVER_LIMIT).forEach(pool::add);
    var sets = TestSetDesign.design(pool, 4);
    for (var set : List.of(sets.regression(), sets.frozen())) {
      var reason = set.changelog().get(0).reason();
      assertTrue(reason.contains("short of the minimum: money_over_limit by "), reason);
    }
  }
}
