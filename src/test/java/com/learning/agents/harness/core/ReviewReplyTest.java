package com.learning.agents.harness.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.learning.agents.harness.core.ReviewReply.Kind;
import org.junit.jupiter.api.Test;

class ReviewReplyTest {

  private static final String LS = Character.toString(0x2028);
  private static final String NEL = Character.toString(0x0085);

  @Test
  void oneApproveLineApproves() {
    var p = ReviewReply.parse("APPROVE: small and correct");
    assertEquals(Kind.APPROVE, p.kind());
    assertEquals("small and correct", p.reason());
  }

  @Test
  void oneChangesLineRequestsChanges() {
    var p = ReviewReply.parse("  CHANGES: the formula is still wrong\nsome prose");
    assertEquals(Kind.CHANGES, p.kind());
    assertEquals("the formula is still wrong", p.reason());
  }

  @Test
  void twoLabelsAreInvalid() {
    assertEquals(Kind.INVALID, ReviewReply.parse("APPROVE: ok\nCHANGES: no").kind());
    assertEquals(Kind.INVALID, ReviewReply.parse("APPROVE: ok\nAPPROVE: again").kind());
  }

  @Test
  void secondLabelBehindUnicodeSeparatorIsCounted() {
    assertEquals(Kind.INVALID, ReviewReply.parse("APPROVE: ok" + LS + "CHANGES: no").kind());
    assertEquals(Kind.INVALID, ReviewReply.parse("CHANGES: no" + NEL + "APPROVE: ok").kind());
  }

  @Test
  void lowerCaseLabelIsNeverAccepted() {
    assertEquals(Kind.INVALID, ReviewReply.parse("approve: fine").kind());
    assertEquals(Kind.INVALID, ReviewReply.parse("Changes: fix it").kind());
  }

  @Test
  void decoratedLabelIsNeverAccepted() {
    assertEquals(Kind.INVALID, ReviewReply.parse("**APPROVE: fine").kind());
    assertEquals(Kind.INVALID, ReviewReply.parse("1. APPROVE: fine").kind());
  }

  @Test
  void hiddenLowerCaseSecondLabelStillCounts() {
    assertEquals(Kind.INVALID, ReviewReply.parse("APPROVE: fine\n- changes: no").kind());
  }

  @Test
  void emptyReasonIsInvalid() {
    assertEquals(Kind.INVALID, ReviewReply.parse("APPROVE:").kind());
    assertEquals(Kind.INVALID, ReviewReply.parse("APPROVE:   " + LS + "x").kind());
  }

  @Test
  void noLabelNullAndTooLongAreInvalid() {
    assertEquals(Kind.INVALID, ReviewReply.parse("looks good to me").kind());
    assertEquals(Kind.INVALID, ReviewReply.parse(null).kind());
    assertEquals(
        Kind.INVALID,
        ReviewReply.parse("x".repeat(ReviewReply.MAX_REPLY_CHARS) + "\nAPPROVE: ok").kind());
  }

  @Test
  void replyOfExactlyTheCapIsReadAndOneCharMoreIsNot() {
    String head = "APPROVE: ok\n";
    String full = head + "x".repeat(ReviewReply.MAX_REPLY_CHARS - head.length());
    assertEquals(Kind.APPROVE, ReviewReply.parse(full).kind());
    assertEquals(Kind.INVALID, ReviewReply.parse(full + "x").kind());
  }

  @Test
  void everyLineBreakKindSeparatesTwoLabels() {
    for (int c : new int[] {'\r', 0x0B, '\f', 0x2029}) {
      String reply = "APPROVE: ok" + Character.toString(c) + "CHANGES: no";
      assertEquals(Kind.INVALID, ReviewReply.parse(reply).kind(), Integer.toHexString(c));
    }
  }

  @Test
  void decoratedSecondLabelHidesNothing() {
    assertEquals(Kind.INVALID, ReviewReply.parse("APPROVE: ok\n> **Changes:** no").kind());
    assertEquals(Kind.INVALID, ReviewReply.parse("CHANGES: no\n\t\"approve: ok\"").kind());
  }

  @Test
  void leadingWhitespaceIsAllowedButAnythingElseBeforeTheLabelIsNot() {
    assertEquals(Kind.APPROVE, ReviewReply.parse("\t APPROVE: fine").kind());
    assertEquals(Kind.INVALID, ReviewReply.parse("- APPROVE: fine").kind());
    assertEquals(Kind.INVALID, ReviewReply.parse("APPROVE : fine").kind());
  }

  @Test
  void labelInTheMiddleOfLineIsPlainText() {
    assertEquals(Kind.INVALID, ReviewReply.parse("I would say APPROVE: yes").kind());
  }

  @Test
  void theReasonIsCutAndRedacted() {
    var p = ReviewReply.parse("CHANGES: " + "y".repeat(500));
    assertEquals(ReviewReply.MAX_REASON_CHARS, p.reason().length());
    assertTrue(ReviewReply.parse("APPROVE: ok\r\n").reason().equals("ok"));
  }
}
