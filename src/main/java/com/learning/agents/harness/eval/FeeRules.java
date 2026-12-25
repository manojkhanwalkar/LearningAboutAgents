package com.learning.agents.harness.eval;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * The program under test of the bug-fix environment: a tiny fee rule file that code parses and
 * evaluates, a safe stand-in for "the code the agent edits" (the same idea as chapter 83's {@code
 * FeeProgram}, copied here because that class is package-private). The agent's text is data for a
 * fixed grammar and is never compiled, loaded or run.
 *
 * <p>One rule per line, {@code #} lines and blank lines ignored: {@code case 2 => 11} maps one
 * input to one output, and exactly one {@code else n * K + C} rule must come last. A file is at
 * most {@value #MAX_CHARS} chars, {@value #MAX_LINES} lines and {@value #MAX_CASES} cases, and
 * numbers have at most six digits. Error messages are fixed text.
 */
final class FeeRules {

  static final int MAX_CHARS = 2_000;
  static final int MAX_LINES = 20;
  static final int MAX_CASES = 16;

  private static final Pattern CASE = Pattern.compile("case (-?[0-9]{1,6}) => (-?[0-9]{1,6})");
  private static final Pattern ELSE =
      Pattern.compile("else n \\* (-?[0-9]{1,6}) \\+ (-?[0-9]{1,6})");

  private final Map<Long, Long> cases;
  private final long perItem;
  private final long flat;

  private FeeRules(Map<Long, Long> cases, long perItem, long flat) {
    this.cases = cases;
    this.perItem = perItem;
    this.flat = flat;
  }

  /**
   * Parses a program.
   *
   * @throws IllegalArgumentException with a fixed message when the text is not a valid program
   */
  static FeeRules parse(String text) {
    if (text.length() > MAX_CHARS) {
      throw new IllegalArgumentException("the program is too long");
    }
    var cases = new LinkedHashMap<Long, Long>();
    long[] formula = null;
    int number = 0;
    for (String raw : (Iterable<String>) text.lines()::iterator) {
      number++;
      String line = raw.strip();
      if (number > MAX_LINES) {
        throw new IllegalArgumentException("the program has too many lines");
      }
      if (line.isEmpty() || line.startsWith("#")) {
        continue;
      }
      if (formula != null) {
        throw new IllegalArgumentException("line " + number + ": nothing may follow else");
      }
      var c = CASE.matcher(line);
      var e = ELSE.matcher(line);
      if (c.matches()) {
        if (cases.size() >= MAX_CASES
            || cases.put(Long.parseLong(c.group(1)), Long.parseLong(c.group(2))) != null) {
          throw new IllegalArgumentException("line " + number + ": too many or repeated cases");
        }
      } else if (e.matches()) {
        formula = new long[] {Long.parseLong(e.group(1)), Long.parseLong(e.group(2))};
      } else {
        throw new IllegalArgumentException("line " + number + ": not a rule");
      }
    }
    if (formula == null) {
      throw new IllegalArgumentException("the else rule is missing");
    }
    return new FeeRules(cases, formula[0], formula[1]);
  }

  /** Returns the fee for {@code n} items: the matching case, or the formula. */
  long evaluate(long n) {
    Long hit = cases.get(n);
    return hit != null ? hit : n * perItem + flat;
  }
}
