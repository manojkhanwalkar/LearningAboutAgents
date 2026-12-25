package com.learning.agents.harness;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class ToyProgramTest {

  private static final String ARABIC_INDIC_TWO = Character.toString(0x0662);

  private static ToyProgram.Result run(String test, String source) {
    return ToyProgram.run(ToyProgram.parseTest(test).orElseThrow(), source);
  }

  @Test
  void parsesOnlyWellFormedTestLines() {
    var t = ToyProgram.parseTest("double 4 = 8").orElseThrow();
    assertEquals(new ToyProgram.Test("double", 4, 8), t);
    assertEquals(-3, ToyProgram.parseTest("neg -3 = -9").orElseThrow().input());
    assertTrue(ToyProgram.parseTest("double 4 = 8 ").isEmpty());
    assertTrue(ToyProgram.parseTest("Double 4 = 8").isEmpty());
    assertTrue(ToyProgram.parseTest("double 4 8").isEmpty());
    assertTrue(ToyProgram.parseTest("double 1234567 = 8").isEmpty());
    assertTrue(ToyProgram.parseTest("").isEmpty());
  }

  @Test
  void evaluatesWithPrecedenceUnaryMinusAndParentheses() {
    assertTrue(run("f 2 = 14", "f(x) = 2 + x * 6\n").pass());
    assertTrue(run("f 2 = 24", "f(x) = (2 + x) * 6\n").pass());
    assertTrue(run("f 2 = -2", "f(x) = -x\n").pass());
    assertTrue(run("f 5 = 1", "f(x) = x - 2 - 2\n").pass());
    assertTrue(run("f 7 = 3", "f(x) = x / 2\n").pass());
    assertTrue(run("celsius 212 = 100", "celsius(x) = (x - 32) * 5 / 9\n").pass());
  }

  @Test
  void wrongAnswerReportsBothNumbers() {
    var r = run("square 5 = 25", "square(x) = x\n");
    assertFalse(r.pass());
    assertEquals("square(5) gave 5, expected 25", r.message());
    assertEquals("double(4) = 8", run("double 4 = 8", "double(x) = x * 2").message());
  }

  @Test
  void commentsAndBlankLinesAreIgnored() {
    assertTrue(run("f 1 = 1", "# note\n\n  f(x) = x  \n").pass());
  }

  @Test
  void brokenSourceIsFailingTestNeverAnException() {
    assertEquals("no function f is defined", run("f 1 = 1", "g(x) = x\n").message());
    assertEquals("line 2 is not a definition", run("f 1 = 1", "f(x) = x\nhello\n").message());
    assertEquals("function f is defined twice", run("f 1 = 1", "f(x) = x\nf(x) = 1\n").message());
    assertTrue(run("f 1 = 1", "f(x) = 1 +\n").message().startsWith("f(1) failed"));
    assertEquals("f(1) failed: arithmetic error", run("f 1 = 1", "f(x) = x / 0\n").message());
    assertEquals(
        "f(1) failed: arithmetic error",
        run("f 1 = 1", "f(x) = 999999999 * 999999999 * 999999999 * x\n").message());
    assertEquals(
        "f(1) failed: arithmetic error",
        run("f 1 = 1", "f(x) = (0 - 536870912) * 536870912 * 32 / -1\n").message(),
        "the smallest long divided by -1 overflows");
    assertEquals(
        "f(1) failed: a number is missing or too long",
        run("f 1 = 2", "f(x) = " + ARABIC_INDIC_TWO + "\n").message(),
        "only ASCII digits are numbers");
    assertEquals(
        "f(1) failed: unexpected text in the expression", run("f 1 = 1", "f(x) = 1 1\n").message());
    assertEquals(
        "f(1) failed: a closing parenthesis is missing", run("f 1 = 1", "f(x) = (1\n").message());
    assertEquals(
        "f(1) failed: a number is missing or too long",
        run("f 1 = 1", "f(x) = 1234567890\n").message());
    assertEquals(
        "f(1) failed: the expression is nested too deeply",
        run("f 1 = 1", "f(x) = " + "(".repeat(16) + "1" + ")".repeat(16) + "\n").message());
    assertTrue(run("f 1 = 1", "f(x) = " + "(".repeat(15) + "1" + ")".repeat(15) + "\n").pass());
  }

  @Test
  void sourceAndDefinitionLimits() {
    assertEquals(
        "the source is over " + ToyProgram.MAX_SOURCE_CHARS + " chars",
        run("f 1 = 1", "#".repeat(ToyProgram.MAX_SOURCE_CHARS + 1)).message());
    assertTrue(
        run("f 1 = 1", "#".repeat(ToyProgram.MAX_SOURCE_CHARS))
            .message()
            .startsWith("no function"));
    var twenty = new StringBuilder();
    for (int i = 0; i < ToyProgram.MAX_DEFINITIONS; i++) {
      twenty.append((char) ('a' + i)).append("(x) = x\n");
    }
    assertTrue(run("a 1 = 1", twenty.toString()).pass());
    assertEquals("more than 20 definitions", run("a 1 = 1", twenty + "z(x) = x\n").message());
  }
}
