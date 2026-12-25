package com.learning.agents.harness;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class FeeProgramTest {

  @Test
  void caseWinsOverTheFormula() {
    var p = FeeProgram.parse("# fees\n\ncase 1 => 8\nelse n * 3 + 5\n");
    assertEquals(8, p.evaluate(1));
    assertEquals(35, p.evaluate(10));
    assertEquals(1, p.caseCount());
  }

  @Test
  void negativeNumbersWork() {
    assertEquals(-1, FeeProgram.parse("else n * -2 + 5").evaluate(3));
  }

  @Test
  void badProgramsAreRefusedWithFixedMessages() {
    var e = assertThrows(IllegalArgumentException.class, () -> FeeProgram.parse("case 1 => 2"));
    assertEquals("the else rule is missing", e.getMessage());
    e = assertThrows(IllegalArgumentException.class, () -> FeeProgram.parse("rm -rf /"));
    assertEquals("line 1: not a rule", e.getMessage());
    e =
        assertThrows(
            IllegalArgumentException.class, () -> FeeProgram.parse("else n * 1 + 1\ncase 1 => 2"));
    assertEquals("line 2: nothing may follow the else rule", e.getMessage());
    e =
        assertThrows(
            IllegalArgumentException.class,
            () -> FeeProgram.parse("case 1 => 2\ncase 1 => 3\nelse n * 1 + 1"));
    assertEquals("line 2: too many or repeated cases", e.getMessage());
  }

  @Test
  void limitsAreEnforced() {
    assertThrows(
        IllegalArgumentException.class,
        () -> FeeProgram.parse("#" + "x".repeat(FeeProgram.MAX_CHARS)));
    assertThrows(
        IllegalArgumentException.class,
        () -> FeeProgram.parse("# c\n".repeat(FeeProgram.MAX_LINES + 1)));
    var many = new StringBuilder();
    for (int i = 0; i <= FeeProgram.MAX_CASES; i++) {
      many.append("case ").append(i).append(" => 1\n");
    }
    assertThrows(IllegalArgumentException.class, () -> FeeProgram.parse(many + "else n * 1 + 1"));
    assertThrows(IllegalArgumentException.class, () -> FeeProgram.parse("else n * 1234567 + 1"));
  }
}
