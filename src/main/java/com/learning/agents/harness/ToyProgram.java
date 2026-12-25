package com.learning.agents.harness;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * The program under test in chapter 84: a tiny, safe stand-in that code evaluates. The "program" is
 * a rules file, one definition per line, {@code name(x) = expression}, and an expression uses whole
 * numbers, {@code x}, {@code + - * /}, unary minus and parentheses. A test is one line, {@code name
 * input = expected}, for example {@code double 4 = 8}.
 *
 * <p>Nothing the model writes is ever compiled or run as Java: the text is parsed by a small
 * recursive-descent evaluator with fixed limits (source size, number of definitions, expression
 * length, nesting depth), arithmetic that fails on overflow and on division by zero, and messages
 * that are fixed text. A test that cannot run is a failing test with a reason, never an exception.
 */
final class ToyProgram {

  /** The longest source file that is looked at. */
  static final int MAX_SOURCE_CHARS = 2_000;

  /** The most definitions in one source file. */
  static final int MAX_DEFINITIONS = 20;

  private static final int MAX_NESTING = 16;
  private static final int MAX_NUMBER_DIGITS = 9;
  private static final Pattern TEST =
      Pattern.compile("([a-z]{1,16}) (-?[0-9]{1,6}) = (-?[0-9]{1,9})");
  private static final Pattern DEFINITION = Pattern.compile("([a-z]{1,16})\\(x\\) = ([^=]{1,100})");

  private ToyProgram() {}

  /**
   * One test.
   *
   * @param function the function to call
   * @param input the value of {@code x}
   * @param expected the result the function must return
   */
  record Test(String function, long input, long expected) {}

  /**
   * What a test run said.
   *
   * @param pass whether the test passed
   * @param message a short fixed-format report, safe to show to the model
   */
  record Result(boolean pass, String message) {}

  /** Parses a test line, or returns empty when it does not have the form {@code name 4 = 8}. */
  static Optional<Test> parseTest(String text) {
    var m = TEST.matcher(text);
    if (!m.matches()) {
      return Optional.empty();
    }
    return Optional.of(
        new Test(m.group(1), Long.parseLong(m.group(2)), Long.parseLong(m.group(3))));
  }

  /** Runs one test against the source text. */
  static Result run(Test test, String source) {
    if (source.length() > MAX_SOURCE_CHARS) {
      return new Result(false, "the source is over " + MAX_SOURCE_CHARS + " chars");
    }
    var definitions = new HashMap<String, String>();
    int lineNumber = 0;
    for (String raw : (Iterable<String>) source.lines()::iterator) {
      lineNumber++;
      String line = raw.strip();
      if (line.isEmpty() || line.startsWith("#")) {
        continue;
      }
      var m = DEFINITION.matcher(line);
      if (!m.matches()) {
        return new Result(false, "line " + lineNumber + " is not a definition");
      }
      if (definitions.size() == MAX_DEFINITIONS) {
        return new Result(false, "more than " + MAX_DEFINITIONS + " definitions");
      }
      if (definitions.putIfAbsent(m.group(1), m.group(2)) != null) {
        return new Result(false, "function " + m.group(1) + " is defined twice");
      }
    }
    return evaluate(test, definitions);
  }

  private static Result evaluate(Test test, Map<String, String> definitions) {
    String expression = definitions.get(test.function());
    String call = test.function() + "(" + test.input() + ")";
    if (expression == null) {
      return new Result(false, "no function " + test.function() + " is defined");
    }
    long value;
    try {
      value = new Evaluator(expression, test.input()).evaluate();
    } catch (ArithmeticException e) {
      return new Result(false, call + " failed: arithmetic error");
    } catch (IllegalArgumentException e) {
      return new Result(false, call + " failed: " + e.getMessage());
    }
    if (value != test.expected()) {
      return new Result(false, call + " gave " + value + ", expected " + test.expected());
    }
    return new Result(true, call + " = " + value);
  }

  /** A recursive-descent evaluator; every error is an exception with a fixed message. */
  private static final class Evaluator {
    private final String text;
    private final long input;
    private int pos;
    private int depth;

    Evaluator(String text, long input) {
      this.text = text;
      this.input = input;
    }

    long evaluate() {
      long value = sum();
      skipSpaces();
      if (pos < text.length()) {
        throw new IllegalArgumentException("unexpected text in the expression");
      }
      return value;
    }

    private long sum() {
      long value = product();
      while (true) {
        skipSpaces();
        if (accept('+')) {
          value = Math.addExact(value, product());
        } else if (accept('-')) {
          value = Math.subtractExact(value, product());
        } else {
          return value;
        }
      }
    }

    private long product() {
      long value = factor();
      while (true) {
        skipSpaces();
        if (accept('*')) {
          value = Math.multiplyExact(value, factor());
        } else if (accept('/')) {
          value = Math.divideExact(value, factor());
        } else {
          return value;
        }
      }
    }

    private long factor() {
      if (++depth > MAX_NESTING) {
        throw new IllegalArgumentException("the expression is nested too deeply");
      }
      skipSpaces();
      long value;
      if (accept('-')) {
        value = Math.negateExact(factor());
      } else if (accept('(')) {
        value = sum();
        skipSpaces();
        if (!accept(')')) {
          throw new IllegalArgumentException("a closing parenthesis is missing");
        }
      } else if (accept('x')) {
        value = input;
      } else {
        value = number();
      }
      depth--;
      return value;
    }

    private long number() {
      int start = pos;
      while (pos < text.length() && Character.isDigit(text.charAt(pos)) && text.charAt(pos) < 128) {
        pos++;
      }
      if (pos == start || pos - start > MAX_NUMBER_DIGITS) {
        throw new IllegalArgumentException("a number is missing or too long");
      }
      return Long.parseLong(text.substring(start, pos));
    }

    private boolean accept(char c) {
      if (pos < text.length() && text.charAt(pos) == c) {
        pos++;
        return true;
      }
      return false;
    }

    private void skipSpaces() {
      while (pos < text.length() && text.charAt(pos) == ' ') {
        pos++;
      }
    }
  }
}
