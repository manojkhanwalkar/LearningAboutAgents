package com.learning.agents.harness.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import com.learning.agents.harness.core.ReplyParser.Call;
import com.learning.agents.harness.core.ReplyParser.Final;
import com.learning.agents.harness.core.ReplyParser.Invalid;
import java.util.List;
import org.junit.jupiter.api.Test;

class ReplyParserTest {

  private static final String FULLWIDTH_COLON = Character.toString(0xFF1A);

  private static Invalid invalid(String reply) {
    return assertInstanceOf(Invalid.class, ReplyParser.parse(reply), reply);
  }

  @Test
  void finalLineGivesTheAnswer() {
    assertEquals(new Final("14"), ReplyParser.parse("FINAL: 14"));
  }

  @Test
  void finalAnswerKeepsTheFollowingLines() {
    assertEquals(new Final("one\ntwo"), ReplyParser.parse("thinking...\nfinal: one\ntwo\n"));
  }

  @Test
  void toolLineGivesNameAndArgumentText() {
    assertEquals(
        new Call("add", "{\"a\": 1, \"b\": 2}"),
        ReplyParser.parse("I will add.\nTOOL: add {\"a\": 1, \"b\": 2}\nthat is all"));
  }

  @Test
  void spaceBeforeTheBraceIsOptional() {
    assertEquals(new Call("add", "{\"a\":1}"), ReplyParser.parse("TOOL: add{\"a\":1}"));
  }

  @Test
  void replyWithoutTheLabelIsInvalid() {
    invalid("The answer is 14.");
    invalid("");
  }

  @Test
  void labelInTheMiddleOfTheLineIsPlainText() {
    invalid("I would say FINAL: 14");
    invalid("so TOOL: add {}");
  }

  @Test
  void emptyFinalIsInvalid() {
    invalid("FINAL:");
    invalid("FINAL:   \n  ");
  }

  @Test
  void twoProtocolLinesAreInvalid() {
    invalid("FINAL: 1\nFINAL: 2");
    invalid("TOOL: add {}\nTOOL: add {}");
  }

  @Test
  void anEmptyLabelLineCountsAsOne() {
    invalid("FINAL:\nFINAL: 14");
    invalid("TOOL:\nTOOL: add {}");
  }

  @Test
  void toolAndFinalTogetherAreInvalid() {
    invalid("TOOL: add {\"a\":1,\"b\":2}\nFINAL: 3");
    invalid("FINAL: 3\nTOOL: add {}");
  }

  @Test
  void decoratedSecondLineStillCounts() {
    invalid("FINAL: 14\n**TOOL: add {}**");
    invalid("TOOL: add {}\n> FINAL: 14");
  }

  @Test
  void carriageReturnEndsTheLineToo() {
    invalid("TOOL: add {}\rFINAL: 3");
    assertEquals(new Call("add", "{}"), ReplyParser.parse("hello\r\nTOOL: add {}\r\n"));
  }

  @Test
  void unicodeLineSeparatorsEndTheLineToo() {
    for (String sep : List.of("\u2028", "\u2029", "\u0085", "\u000B", "\f")) {
      invalid("thinking" + sep + "FINAL: 3\nTOOL: add {}");
      invalid("TOOL: add {}" + sep + "FINAL: 3");
      assertEquals(new Call("add", "{}"), ReplyParser.parse("hello" + sep + "TOOL: add {}"));
    }
  }

  @Test
  void numberedSecondLineStillCounts() {
    invalid("TOOL: add {}\n2. TOOL: delete {}");
    assertEquals(new Final("3"), ReplyParser.parse("1. FINAL: 3"));
  }

  @Test
  void decorationIsCountedButNotForgiven() {
    assertEquals(new Call("add", "{}**"), ReplyParser.parse("**TOOL: add {}**"));
  }

  @Test
  void badToolNamesAreInvalid() {
    for (String name : List.of("", "Add", "1add", "add-it", "a".repeat(33), "ad.d{")) {
      invalid("TOOL: " + name);
    }
  }

  @Test
  void fullwidthColonIsNotTheLabel() {
    invalid("TOOL" + FULLWIDTH_COLON + " add {}");
    invalid("FINAL" + FULLWIDTH_COLON + " 14");
  }

  @Test
  void secondLabelOnTheSameLineIsPartOfTheArguments() {
    assertEquals(new Call("add", "{} FINAL: 2"), ReplyParser.parse("TOOL: add {} FINAL: 2"));
  }

  @Test
  void longReplyOfBlankLinesIsLinear() {
    assertEquals(new Final("x"), ReplyParser.parse("\n".repeat(200_000) + "FINAL: x"));
  }
}
