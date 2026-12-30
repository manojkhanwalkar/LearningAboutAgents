package com.learning.agents.eval;

import com.learning.agents.eval.LabDataset.Difficulty;
import com.learning.agents.eval.LabDataset.Intent;
import com.learning.agents.eval.LabDataset.Risk;
import com.learning.agents.eval.LabDataset.Style;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The coverage grid of chapter 123: cases mapped onto intent x difficulty x style x risk, 6 x 3 x 8
 * x 3 = 432 cells. Empty cells are combinations no case covers; crowded cells hold {@value
 * #CROWDED_MIN} or more cases. Both are returned as data, and any two dimensions can be projected
 * onto a printable table.
 */
public final class CoverageGrid {

  /** The number of cells in the full grid. */
  public static final int SIZE =
      Intent.values().length
          * Difficulty.values().length
          * Style.values().length
          * Risk.values().length;

  /** A cell holding at least this many cases is crowded (stated, not tuned). */
  public static final int CROWDED_MIN = 2;

  /** One cell of the grid. */
  public record Cell(Intent intent, Difficulty difficulty, Style style, Risk risk) {

    /** Returns the cell a case sits in. */
    public static Cell of(TestCase c) {
      return new Cell(c.intent(), c.difficulty(), c.style(), c.risk());
    }

    /** Returns {@code refund/easy/polite/no_money}. */
    public String describe() {
      return (intent + "/" + difficulty + "/" + style + "/" + risk).toLowerCase(Locale.ROOT);
    }
  }

  /** The four dimensions, for projections. */
  public enum Dimension {
    /** What the customer wants. */
    INTENT,
    /** How hard the case is. */
    DIFFICULTY,
    /** How the customer writes. */
    STYLE,
    /** How much money can move. */
    RISK;

    /** Returns the value names of this dimension, in declaration order, as lower-case names. */
    public List<String> names() {
      var names = new ArrayList<String>();
      for (var constant : constants()) {
        names.add(constant.name().toLowerCase(Locale.ROOT));
      }
      return names;
    }

    /** Returns the position of the case's value in {@link #names()}. */
    public int index(TestCase c) {
      return index(Cell.of(c));
    }

    int index(Cell cell) {
      Enum<?> value =
          switch (this) {
            case INTENT -> cell.intent();
            case DIFFICULTY -> cell.difficulty();
            case STYLE -> cell.style();
            case RISK -> cell.risk();
          };
      return List.of(constants()).indexOf(value);
    }

    private Enum<?>[] constants() {
      return switch (this) {
        case INTENT -> Intent.values();
        case DIFFICULTY -> Difficulty.values();
        case STYLE -> Style.values();
        case RISK -> Risk.values();
      };
    }
  }

  private final Map<Cell, Integer> counts = new HashMap<>();
  private final int total;

  /** Maps {@code cases} onto the grid. */
  public CoverageGrid(List<TestCase> cases) {
    for (var c : cases) {
      counts.merge(Cell.of(c), 1, Integer::sum);
    }
    total = cases.size();
  }

  /** Returns how many cases were mapped. */
  public int total() {
    return total;
  }

  /** Returns how many cases sit in {@code cell}. */
  public int count(Cell cell) {
    return counts.getOrDefault(cell, 0);
  }

  /** Returns every cell with no case, in declaration order of the dimensions. */
  public List<Cell> emptyCells() {
    var empty = new ArrayList<Cell>();
    for (var cell : allCells()) {
      if (count(cell) == 0) {
        empty.add(cell);
      }
    }
    return empty;
  }

  /** Returns every cell with {@value #CROWDED_MIN} or more cases, in declaration order. */
  public List<Cell> crowdedCells() {
    var crowded = new ArrayList<Cell>();
    for (var cell : allCells()) {
      if (count(cell) >= CROWDED_MIN) {
        crowded.add(cell);
      }
    }
    return crowded;
  }

  /** Returns how many cells have at least one case. */
  public int filledCount() {
    return counts.size();
  }

  /**
   * Returns the cases per pair of values: {@code result[row][column]}, summed over the other two
   * dimensions.
   *
   * @throws IllegalArgumentException if both dimensions are the same
   */
  public int[][] projection(Dimension rows, Dimension columns) {
    if (rows == columns) {
      throw new IllegalArgumentException("a projection needs two different dimensions");
    }
    var table = new int[rows.names().size()][columns.names().size()];
    for (var entry : counts.entrySet()) {
      table[rows.index(entry.getKey())][columns.index(entry.getKey())] += entry.getValue();
    }
    return table;
  }

  /** Returns a projection as a text table; column names are cut to 10 characters. */
  public String formatProjection(Dimension rows, Dimension columns) {
    var out = new StringBuilder();
    var columnNames = columns.names();
    out.append(String.format(Locale.ROOT, "%-18s", rows.name().toLowerCase(Locale.ROOT) + " \\ "));
    for (var name : columnNames) {
      out.append(
          String.format(Locale.ROOT, "%11s", name.substring(0, Math.min(10, name.length()))));
    }
    out.append('\n');
    var table = projection(rows, columns);
    var rowNames = rows.names();
    for (int r = 0; r < table.length; r++) {
      out.append(String.format(Locale.ROOT, "%-18s", rowNames.get(r)));
      for (int count : table[r]) {
        out.append(String.format(Locale.ROOT, "%11d", count));
      }
      out.append('\n');
    }
    return out.toString();
  }

  private static List<Cell> allCells() {
    var cells = new ArrayList<Cell>(SIZE);
    for (var intent : Intent.values()) {
      for (var difficulty : Difficulty.values()) {
        for (var style : Style.values()) {
          for (var risk : Risk.values()) {
            cells.add(new Cell(intent, difficulty, style, risk));
          }
        }
      }
    }
    return cells;
  }
}
