package com.learning.agents.harness.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;
import org.junit.jupiter.api.Test;

class ToolCallReplyTest {

  @Test
  void oneCallLineIsCall() {
    assertEquals(
        Optional.of(new ToolCallReply.Call("lookup_order", "{\"order_id\": \"A-1\"}")),
        ToolCallReply.parse("Let me check.\nTOOL: lookup_order {\"order_id\": \"A-1\"}"));
  }

  @Test
  void finalInvalidNullAndOverlongRepliesAreNotCalls() {
    assertTrue(ToolCallReply.parse("FINAL: done").isEmpty());
    assertTrue(ToolCallReply.parse("TOOL: a {}\nTOOL: b {}").isEmpty());
    assertTrue(ToolCallReply.parse("TOOL: a {}\nFINAL: x").isEmpty());
    assertTrue(ToolCallReply.parse("no label").isEmpty());
    assertTrue(ToolCallReply.parse(null).isEmpty());
    String pad = "x".repeat(ToolCallReply.MAX_REPLY_CHARS - "TOOL: a {}\n".length());
    assertTrue(ToolCallReply.parse("TOOL: a {}\n" + pad).isPresent());
    assertTrue(ToolCallReply.parse("TOOL: a {}\n" + pad + "x").isEmpty());
  }
}
