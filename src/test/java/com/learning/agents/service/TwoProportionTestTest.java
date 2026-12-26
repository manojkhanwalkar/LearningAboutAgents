package com.learning.agents.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.learning.agents.service.TwoProportionTest.Verdict;
import org.junit.jupiter.api.Test;

class TwoProportionTestTest {

  @Test
  void matchesHandComputedValues() {
    // 60/100 against 40/100: pooled 0.5, se = sqrt(0.25 * 0.02), z = 0.2 / se = 2.828427,
    // two-sided p = 0.004678.
    var r = TwoProportionTest.compare(60, 100, 40, 100, 30, 0.05);
    assertEquals(Verdict.FIRST_HIGHER, r.verdict());
    assertEquals(2.8284271, r.z(), 1e-6);
    assertEquals(0.0046777, r.probability(), 1e-6);
  }

  @Test
  void smallDifferenceIsNotSignificantAndSignFollowsTheOrder() {
    // 45/100 against 50/100: z = -0.707992, p = 0.478950.
    var r = TwoProportionTest.compare(45, 100, 50, 100, 30, 0.05);
    assertEquals(Verdict.NO_DIFFERENCE, r.verdict());
    assertEquals(-0.7079923, r.z(), 1e-6);
    assertEquals(0.4789500, r.probability(), 1e-6);
  }

  @Test
  void unequalGroupSizes() {
    // 120/200 against 100/200: z = 2.010076, p = 0.044423: significant at 0.05, not at 0.04.
    assertEquals(
        Verdict.FIRST_HIGHER, TwoProportionTest.compare(120, 200, 100, 200, 30, 0.05).verdict());
    assertEquals(
        Verdict.NO_DIFFERENCE, TwoProportionTest.compare(120, 200, 100, 200, 30, 0.04).verdict());
  }

  @Test
  void secondHigherWhenTheOrderIsSwapped() {
    var r = TwoProportionTest.compare(40, 100, 60, 100, 30, 0.05);
    assertEquals(Verdict.SECOND_HIGHER, r.verdict());
    assertEquals(-2.8284271, r.z(), 1e-6);
    assertTrue(r.describe().startsWith("second is higher"));
  }

  @Test
  void waitsForEnoughDataOnEitherSide() {
    var r = TwoProportionTest.compare(10, 10, 0, 10, 30, 0.05);
    assertEquals(Verdict.NOT_ENOUGH_DATA, r.verdict());
    assertEquals("not enough data yet", r.describe());
    assertEquals(
        Verdict.NOT_ENOUGH_DATA, TwoProportionTest.compare(50, 100, 5, 29, 30, 0.05).verdict());
    assertEquals(
        Verdict.NOT_ENOUGH_DATA, TwoProportionTest.compare(5, 29, 50, 100, 30, 0.05).verdict());
    assertEquals(
        Verdict.FIRST_HIGHER, TwoProportionTest.compare(30, 30, 0, 30, 30, 0.05).verdict());
  }

  @Test
  void identicalOrDegenerateRatesGiveNoDifference() {
    var all = TwoProportionTest.compare(50, 50, 50, 50, 30, 0.05);
    assertEquals(Verdict.NO_DIFFERENCE, all.verdict());
    assertEquals(1.0, all.probability());
    assertEquals(
        Verdict.NO_DIFFERENCE, TwoProportionTest.compare(0, 50, 0, 50, 30, 0.05).verdict());
    assertTrue(TwoProportionTest.compare(25, 50, 25, 50, 30, 0.05).describe().contains("p=1.000"));
  }

  @Test
  void rejectsInconsistentInput() {
    assertThrows(
        IllegalArgumentException.class, () -> TwoProportionTest.compare(11, 10, 0, 10, 1, 0.05));
    assertThrows(
        IllegalArgumentException.class, () -> TwoProportionTest.compare(-1, 10, 0, 10, 1, 0.05));
    assertThrows(
        IllegalArgumentException.class, () -> TwoProportionTest.compare(1, 10, 11, 10, 1, 0.05));
    assertThrows(
        IllegalArgumentException.class, () -> TwoProportionTest.compare(1, 10, 1, 10, 0, 0.05));
    assertThrows(
        IllegalArgumentException.class, () -> TwoProportionTest.compare(1, 10, 1, 10, 1, 0.0));
    assertThrows(
        IllegalArgumentException.class, () -> TwoProportionTest.compare(1, 10, 1, 10, 1, 1.0));
  }

  @Test
  void erfcMatchesKnownValues() {
    assertEquals(1.0, TwoProportionTest.erfc(0), 1e-7);
    assertEquals(0.1572992, TwoProportionTest.erfc(1), 1e-6);
    assertEquals(1.8427008, TwoProportionTest.erfc(-1), 1e-6);
  }
}
