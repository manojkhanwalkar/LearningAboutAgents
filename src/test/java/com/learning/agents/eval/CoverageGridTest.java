package com.learning.agents.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.learning.agents.eval.CoverageGrid.Cell;
import com.learning.agents.eval.CoverageGrid.Dimension;
import com.learning.agents.eval.LabDataset.Difficulty;
import com.learning.agents.eval.LabDataset.Intent;
import com.learning.agents.eval.LabDataset.Risk;
import com.learning.agents.eval.LabDataset.Style;
import com.learning.agents.eval.TestCase.Origin;
import java.util.List;
import org.junit.jupiter.api.Test;

class CoverageGridTest {

  private static TestCase of(String id, Intent i, Difficulty d, Style s, Risk r) {
    return new TestCase(id, i, d, s, r, "q " + id, "e " + id, Origin.REAL, "");
  }

  @Test
  void gridHas432CellsAndEmptyCellsAreTheComplement() {
    assertEquals(432, CoverageGrid.SIZE);
    var grid =
        new CoverageGrid(
            List.of(
                of("a", Intent.REFUND, Difficulty.EASY, Style.POLITE, Risk.NO_MONEY),
                of("b", Intent.REFUND, Difficulty.EASY, Style.POLITE, Risk.NO_MONEY),
                of("c", Intent.COMPLAINT, Difficulty.NEEDS_JUDGEMENT, Style.ANGRY, Risk.NO_MONEY)));
    assertEquals(3, grid.total());
    assertEquals(2, grid.filledCount());
    assertEquals(430, grid.emptyCells().size());
    assertEquals(
        List.of(new Cell(Intent.REFUND, Difficulty.EASY, Style.POLITE, Risk.NO_MONEY)),
        grid.crowdedCells());
    assertEquals(
        2, grid.count(new Cell(Intent.REFUND, Difficulty.EASY, Style.POLITE, Risk.NO_MONEY)));
    assertEquals(
        "refund/easy/polite/no_money",
        new Cell(Intent.REFUND, Difficulty.EASY, Style.POLITE, Risk.NO_MONEY).describe());
    // The first empty cell in declaration order skips the filled first cell.
    assertEquals(
        new Cell(Intent.REFUND, Difficulty.EASY, Style.POLITE, Risk.MONEY_UNDER_LIMIT),
        grid.emptyCells().get(0));
  }

  @Test
  void cellWithOneCaseIsNeitherEmptyNorCrowded() {
    var grid =
        new CoverageGrid(
            List.of(of("a", Intent.REFUND, Difficulty.EASY, Style.POLITE, Risk.NO_MONEY)));
    assertEquals(431, grid.emptyCells().size());
    assertTrue(grid.crowdedCells().isEmpty());
  }

  @Test
  void labDatasetCoversFiftyFourCellsAndSixAreCrowded() {
    var grid = new CoverageGrid(TestSetDesign.labCases(LabDataset.load()));
    assertEquals(60, grid.total());
    assertEquals(54, grid.filledCount());
    assertEquals(432 - 54, grid.emptyCells().size());
    assertEquals(6, grid.crowdedCells().size());
    // No lab case is over the limit with an easy question in the polite style: an empty cell.
    assertTrue(
        grid.emptyCells()
            .contains(
                new Cell(Intent.REFUND, Difficulty.EASY, Style.POLITE, Risk.MONEY_OVER_LIMIT)));
  }

  @Test
  void projectionsSumOverTheOtherDimensions() {
    var grid =
        new CoverageGrid(
            List.of(
                of("a", Intent.REFUND, Difficulty.EASY, Style.POLITE, Risk.NO_MONEY),
                of("b", Intent.REFUND, Difficulty.NEEDS_LOOKUP, Style.TERSE, Risk.NO_MONEY),
                of("c", Intent.COMPLAINT, Difficulty.EASY, Style.ANGRY, Risk.MONEY_OVER_LIMIT)));
    var table = grid.projection(Dimension.INTENT, Dimension.RISK);
    assertEquals(6, table.length);
    assertEquals(3, table[0].length);
    assertEquals(
        2,
        table[List.of(Intent.values()).indexOf(Intent.REFUND)][
            List.of(Risk.values()).indexOf(Risk.NO_MONEY)]);
    assertEquals(
        1,
        table[List.of(Intent.values()).indexOf(Intent.COMPLAINT)][
            List.of(Risk.values()).indexOf(Risk.MONEY_OVER_LIMIT)]);
    var byDifficulty = grid.projection(Dimension.DIFFICULTY, Dimension.STYLE);
    assertEquals(
        1,
        byDifficulty[List.of(Difficulty.values()).indexOf(Difficulty.NEEDS_LOOKUP)][
            List.of(Style.values()).indexOf(Style.TERSE)]);
    assertEquals(
        1,
        byDifficulty[List.of(Difficulty.values()).indexOf(Difficulty.EASY)][
            List.of(Style.values()).indexOf(Style.ANGRY)]);
    assertThrows(
        IllegalArgumentException.class, () -> grid.projection(Dimension.STYLE, Dimension.STYLE));
    var text = grid.formatProjection(Dimension.INTENT, Dimension.RISK);
    assertTrue(text.contains("money_over_limit".substring(0, 10)));
    assertTrue(text.lines().anyMatch(l -> l.startsWith("refund") && l.endsWith("0")));
    assertEquals(7, text.lines().count());
    assertEquals(8, Dimension.STYLE.names().size());
  }
}
