package com.learning.agents.harness.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.learning.agents.harness.eval.BenchStats.Interval;
import java.util.List;
import org.junit.jupiter.api.Test;

class BenchStatsTest {

  @Test
  void wilsonMatchesKnownValues() {
    Interval eightOfTen = BenchStats.wilson(8, 10);
    assertEquals(0.490, eightOfTen.low(), 0.001);
    assertEquals(0.943, eightOfTen.high(), 0.001);
    assertEquals("[0.490, 0.943]", eightOfTen.format());

    Interval none = BenchStats.wilson(0, 5);
    assertEquals(0.0, none.low(), 1e-12);
    assertEquals(0.434, none.high(), 0.001);

    Interval all = BenchStats.wilson(5, 5);
    assertEquals(0.566, all.low(), 0.001);
    assertEquals(1.0, all.high(), 1e-12);
  }

  @Test
  void wilsonWithNoDataIsTheWholeRangeNotNan() {
    Interval empty = BenchStats.wilson(0, 0);
    assertEquals(0.0, empty.low());
    assertEquals(1.0, empty.high());
    assertEquals("[0.000, 1.000]", empty.format());
  }

  @Test
  void wilsonRejectsImpossibleCounts() {
    assertThrows(IllegalArgumentException.class, () -> BenchStats.wilson(6, 5));
    assertThrows(IllegalArgumentException.class, () -> BenchStats.wilson(-1, 5));
    assertThrows(IllegalArgumentException.class, () -> BenchStats.wilson(0, -1));
  }

  @Test
  void intervalsOverlapWhenTheySharePointAndNotOtherwise() {
    assertTrue(new Interval(0.2, 0.5).overlaps(new Interval(0.5, 0.9)));
    assertTrue(new Interval(0.5, 0.9).overlaps(new Interval(0.2, 0.5)));
    assertFalse(new Interval(0.2, 0.49).overlaps(new Interval(0.5, 0.9)));
    assertFalse(new Interval(0.5, 0.9).overlaps(new Interval(0.2, 0.49)));
  }

  @Test
  void atLeastOneSuccessPassesTheTaskAndEveryTrialMustWinForReliability() {
    var mixed = List.of(false, true, false, false);
    var allWon = List.of(true, true, true, true);

    assertTrue(BenchStats.passAtK(mixed));
    assertFalse(BenchStats.passPowK(mixed));
    assertTrue(BenchStats.passAtK(allWon));
    assertTrue(BenchStats.passPowK(allWon));
    var allLost = List.of(false, false, false, false);
    assertFalse(BenchStats.passAtK(allLost));
    assertFalse(BenchStats.passPowK(allLost));
    assertFalse(BenchStats.passAtK(List.of()));
    assertFalse(BenchStats.passPowK(List.of()));
  }

  @Test
  void shareFormatsWithoutDividingByZero() {
    assertEquals("8/10 (80%)", BenchStats.share(8, 10));
    assertEquals("0/0 (n/a)", BenchStats.share(0, 0));
  }
}
