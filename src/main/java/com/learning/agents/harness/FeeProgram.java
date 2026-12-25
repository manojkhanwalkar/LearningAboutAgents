package com.learning.agents.harness;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * The program under test of chapter 83: a tiny fee rule file that code parses and evaluates. It is
 * a safe stand-in for "the code the agent edits": the model's text is read as data by a fixed
 * grammar and never compiled, loaded or run in the JVM, so a run needs no sandbox for execution and
 * always gives the same answer.
 *
 * <p>The grammar, one rule per line, {@code #} lines and blank lines ignored:
 *
 * <pre>
 * case 2 =&gt; 11
 * else n * 3 + 5
 * </pre>
 *
 * <p>A {@code case} rule maps one input to one output (this is where a fix can cheat: it lists the
 * inputs the visible tests use). Exactly one {@code else n * K + C} rule is required and must be
 * last; it is the general formula. Numbers are at most six digits, a file is at most {@value
 * #MAX_CHARS} chars, {@value #MAX_LINES} lines and {@value #MAX_CASES} cases, and a duplicate case
 * is an error. Every error message is fixed text with a line number, never the file's content.
 */
final class FeeProgram {

  static final int MAX_CHARS = 2_000;
  static final int MAX_LINES = 20;
  static final int MAX_CASES = 16;

  private static final Pattern CASE = Pattern.compile("case (-?[0-9]{1,6}) => (-?[0-9]{1,6})");
  private static final Pattern ELSE =
      Pattern.compile("else n \\* (-?[0-9]{1,6}) \\+ (-?[0-9]{1,6})");

  private final Map<Long, Long> cases;
  private final long perItem;
  private final long flat;

  private FeeProgram(Map<Long, Long> cases, long perItem, long flat) {
    this.cases = cases;
    this.perItem = perItem;
    this.flat = flat;
  }

  /**
   * Parses a program.
   *
   * @throws IllegalArgumentException with a fixed message when the text is not a valid program
   */
  static FeeProgram parse(String text) {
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
        throw new IllegalArgumentException("line " + number + ": nothing may follow the else rule");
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
    return new FeeProgram(cases, formula[0], formula[1]);
  }

  /** Returns the fee for {@code n} items: the matching case, or the formula. */
  long evaluate(long n) {
    Long hit = cases.get(n);
    return hit != null ? hit : n * perItem + flat;
  }

  /** Returns how many {@code case} rules the program has. */
  int caseCount() {
    return cases.size();
  }
}
