package com.learning.agents.llm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class RepliesTest {

  @Test
  void findsDecoratedLabelsOnAnyLine() {
    assertEquals(Optional.of("fine"), Replies.after("**ANSWER:** fine", "ANSWER:"));
    assertEquals(
        Optional.of("Paris\nmore"),
        Replies.after("Let me think.\n> answer: Paris\nmore", "ANSWER:"));
    assertEquals(
        Optional.of("Paris"), Replies.lineAfter("Let me think.\nANSWER: Paris\nmore", "ANSWER:"));
    assertEquals(Optional.of("-5"), Replies.after("ANSWER: -5", "ANSWER:"));
    assertEquals(Optional.of("(a) first"), Replies.after("ANSWER: (a) first", "ANSWER:"));
  }

  @Test
  void dropsBoldClosedAtTheEndOfTheLabelledLine() {
    assertEquals(
        Optional.of("incident-report"), Replies.lineAfter("**LOAD: incident-report**", "LOAD:"));
    assertEquals(Optional.of("Pick Team"), Replies.after("FINAL: **Pick Team**", "FINAL:"));
    assertEquals(Optional.of("4"), Replies.after("**ANSWER:** **4**", "ANSWER:"));
    assertEquals(
        Optional.of("Pick Team\nbecause **refunds**"),
        Replies.after("**FINAL: Pick Team**\nbecause **refunds**", "FINAL:"));
    assertEquals(Optional.empty(), Replies.after("**ANSWER: ****", "ANSWER:"));
  }

  @Test
  void keepsStarsTheContentEndsWithWhenNoBoldIsOpen() {
    assertEquals(
        Optional.of("fine **really**"), Replies.after("**ANSWER:** fine **really**", "ANSWER:"));
    assertEquals(Optional.of("a*"), Replies.lineAfter("ANSWER: a*", "ANSWER:"));
    assertEquals(Optional.of("x **"), Replies.lineAfter("ANSWER: x **", "ANSWER:"));
  }

  @Test
  void starBulletIsNotOpenBold() {
    // A "* " list bullet opens no emphasis: only the run of stars right before the label counts.
    assertEquals(Optional.of("search(x)"), Replies.lineAfter("* ACTION: **search(x)**", "ACTION:"));
    assertEquals(Optional.of("notes/*"), Replies.lineAfter("* READ: notes/*", "READ:"));
    assertEquals(Optional.of("x"), Replies.lineAfter("* **ANSWER: x**", "ANSWER:"));
  }

  @Test
  void missingOrEmptyLabelsGiveEmpty() {
    assertEquals(Optional.empty(), Replies.after("no label here", "ANSWER:"));
    assertEquals(Optional.empty(), Replies.after("ANSWER:   ", "ANSWER:"));
    assertEquals(Optional.empty(), Replies.after("", "ANSWER:"));
  }

  @Test
  void longBlankRepliesAreScannedInLinearTime() {
    String stuck = "\n".repeat(200_000) + "  ";
    // The old (?m)^\W*ANSWER: pattern took seconds on 20k newlines; this must stay well under a
    // second for 200k.
    assertTimeoutPreemptively(
        Duration.ofSeconds(1),
        () -> assertEquals(Optional.empty(), Replies.after(stuck, "ANSWER:")));
  }

  @Test
  void firstLabelInTheReplyDecidesTheStep() {
    String acted = "Let me look.\n**ACTION:** search(x)\nRESULT: made up\nFINAL: made up";
    String fromAction = Replies.fromFirstLabel(acted, "FINAL:", "ACTION:");
    assertTrue(Replies.startsWith(fromAction, "ACTION:"));
    assertFalse(Replies.startsWith(fromAction, "FINAL:"));
    assertEquals(acted.substring(acted.indexOf("**")), fromAction);
    String done = "FINAL: 90 days\nACTION: search(x)";
    assertEquals(done, Replies.fromFirstLabel(done, "FINAL:", "ACTION:"));
  }

  @Test
  void labelMentionedInTheMiddleOfTheLineIsNotTheFirstLabel() {
    assertEquals("", Replies.fromFirstLabel("before my FINAL: answer", "FINAL:", "ACTION:"));
    assertEquals("", Replies.fromFirstLabel("", "FINAL:"));
    assertFalse(Replies.startsWith("---\nFINAL: x", "FINAL:"));
  }

  @Test
  void upToLabelCutsAtTheFirstLabelOutsideAFenceAndComment() {
    assertEquals("SELECT 1", Replies.upToLabel("SELECT 1\n**ROWS:** 9\nANSWER: 9", "ROWS:"));
    assertEquals(
        "```\nanswer: 1\n```", Replies.upToLabel("```\nanswer: 1\n```\nANSWER: 2", "ANSWER:"));
    assertEquals(
        "// answer: below\n-- answer: x\nx",
        Replies.upToLabel("// answer: below\n-- answer: x\nx", "ANSWER:"));
  }
}
