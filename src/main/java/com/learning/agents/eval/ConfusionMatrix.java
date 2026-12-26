package com.learning.agents.eval;

/**
 * A square count matrix: rows are the human (truth) label, columns the judge's label, so {@code
 * count(1, 2)} is how often a human said 1 and the judge said 2. Immutable; the counts are copied
 * on the way in and the accessors never expose the array.
 */
public final class ConfusionMatrix {

  private final int[][] counts;

  /**
   * Wraps a copy of the counts.
   *
   * @throws IllegalArgumentException if the matrix is not square, is smaller than 2 x 2, or holds a
   *     negative count
   */
  ConfusionMatrix(int[][] source) {
    int k = source.length;
    if (k < 2) {
      throw new IllegalArgumentException("a confusion matrix needs at least 2 classes");
    }
    counts = new int[k][];
    for (int r = 0; r < k; r++) {
      if (source[r].length != k) {
        throw new IllegalArgumentException("the matrix must be square");
      }
      counts[r] = source[r].clone();
      for (int c : counts[r]) {
        if (c < 0) {
          throw new IllegalArgumentException("negative count");
        }
      }
    }
  }

  /** Returns the number of classes. */
  public int classes() {
    return counts.length;
  }

  /** Returns how many items had the human label {@code row} and the judge label {@code column}. */
  public int count(int row, int column) {
    return counts[row][column];
  }

  /** Returns the number of items with the human label {@code row}. */
  public int rowTotal(int row) {
    int sum = 0;
    for (int c : counts[row]) {
      sum += c;
    }
    return sum;
  }

  /** Returns the number of items the judge gave the label {@code column}. */
  public int columnTotal(int column) {
    int sum = 0;
    for (int[] row : counts) {
      sum += row[column];
    }
    return sum;
  }

  /** Returns the number of items. */
  public int total() {
    int sum = 0;
    for (int r = 0; r < counts.length; r++) {
      sum += rowTotal(r);
    }
    return sum;
  }

  /** Returns the number of items on the diagonal (human and judge agree). */
  public int correct() {
    int sum = 0;
    for (int c = 0; c < counts.length; c++) {
      sum += counts[c][c];
    }
    return sum;
  }

  /** Returns the share of agreeing items, or NaN when there are no items. */
  public double accuracy() {
    int n = total();
    return n == 0 ? Double.NaN : (double) correct() / n;
  }

  /**
   * Returns the precision of {@code label}: of the items the judge gave it, the share the human
   * gave it too; NaN when the judge never gave it (no predictions).
   */
  public double precision(int label) {
    int predicted = columnTotal(label);
    return predicted == 0 ? Double.NaN : (double) counts[label][label] / predicted;
  }

  /**
   * Returns the recall of {@code label}: of the items the human gave it, the share the judge gave
   * it too; NaN when the human never gave it (no true items).
   */
  public double recall(int label) {
    int actual = rowTotal(label);
    return actual == 0 ? Double.NaN : (double) counts[label][label] / actual;
  }
}
