package com.learning.agents.harness.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.learning.agents.harness.core.SpawnReply.Final;
import com.learning.agents.harness.core.SpawnReply.Invalid;
import com.learning.agents.harness.core.SpawnReply.Request;
import com.learning.agents.harness.core.SpawnReply.Spawn;
import com.learning.agents.harness.core.SpawnReply.SpawnAll;
import org.junit.jupiter.api.Test;

class SpawnReplyTest {

  private static final String LS = Character.toString(0x2028);
  private static final String PS = Character.toString(0x2029);
  private static final String NEL = Character.toString(0x85);

  private static void invalid(String reply) {
    assertInstanceOf(Invalid.class, SpawnReply.parse(reply), reply);
  }

  @Test
  void singleSpawnIsRead() {
    var parsed = assertInstanceOf(Spawn.class, SpawnReply.parse("SPAWN: explorer | find it"));
    assertEquals(new Request("explorer", "find it"), parsed.request());
  }

  @Test
  void spawnAllKeepsTheOrderOfTheRequest() {
    var parsed =
        assertInstanceOf(
            SpawnAll.class, SpawnReply.parse("Plan.\nSPAWN_ALL:\nb | two\n\n  a | one\nc | three"));
    assertEquals(
        java.util.List.of(
            new Request("b", "two"), new Request("a", "one"), new Request("c", "three")),
        parsed.requests());
  }

  @Test
  void finalAnswerKeepsLaterLines() {
    var parsed = assertInstanceOf(Final.class, SpawnReply.parse("FINAL: done\nand more"));
    assertEquals("done\nand more", parsed.answer());
  }

  @Test
  void taskThatMentionsSpawnIsData() {
    var parsed = assertInstanceOf(Spawn.class, SpawnReply.parse("SPAWN: explorer | say SPAWN: x"));
    assertEquals("say SPAWN: x", parsed.request().task());
    var all = assertInstanceOf(SpawnAll.class, SpawnReply.parse("SPAWN_ALL:\na | do SPAWN_ALL: b"));
    assertEquals("do SPAWN_ALL: b", all.requests().get(0).task());
  }

  @Test
  void noLabelOrTwoLabelsIsInvalid() {
    invalid("just text");
    invalid("");
    invalid(null);
    invalid("SPAWN: a | b\nSPAWN: c | d");
    invalid("SPAWN: a | b\nFINAL: x");
    invalid("SPAWN_ALL:\na | b\nSPAWN: c | d");
  }

  @Test
  void everyUnicodeLineBreakCountsAsLine() {
    for (String brk : new String[] {LS, PS, NEL, "\r", Character.toString(0x0B), "\f"}) {
      invalid("SPAWN: a | b" + brk + "SPAWN: c | d");
      invalid("FINAL: x" + brk + "2. SPAWN: c | d");
    }
  }

  @Test
  void lowerCaseOrDecoratedLabelIsCountedAndNeverAccepted() {
    invalid("spawn: a | b");
    invalid("**SPAWN: a | b");
    invalid("- SPAWN: a | b");
    invalid("SPAWN: a | b\n- spawn: c | d");
    invalid("final: done");
  }

  @Test
  void badPartsAreInvalid() {
    invalid("SPAWN: a");
    invalid("SPAWN: | task");
    invalid("SPAWN: a |   ");
    invalid("SPAWN: " + "x".repeat(SpawnReply.MAX_NAME_CHARS + 1) + " | t");
    invalid("FINAL:   ");
    invalid("SPAWN_ALL: a | b");
    invalid("SPAWN_ALL:");
    invalid("SPAWN_ALL:\n\n");
    invalid("SPAWN_ALL:\nno bar here");
    invalid("SPAWN_ALL:\na | 1\nb | 2\nc | 3\nd | 4");
  }

  @Test
  void replyOverTheLimitIsInvalid() {
    invalid("SPAWN: a | " + "x".repeat(SpawnReply.MAX_REPLY_CHARS));
    var edge = "SPAWN: a | " + "x".repeat(SpawnReply.MAX_REPLY_CHARS - 11);
    assertInstanceOf(Spawn.class, SpawnReply.parse(edge));
  }

  @Test
  void anInvalidReasonIsFixedText() {
    var parsed = assertInstanceOf(Invalid.class, SpawnReply.parse("SPAWN_ALL: MARKER"));
    assertTrue(!parsed.reason().contains("MARKER"));
  }

  @Test
  void spawnAllWithTextOnItsOwnLineIsInvalid() {
    invalid("SPAWN_ALL: a | b\nc | d");
  }

  @Test
  void spawnTaskEndsAtItsLineBreak() {
    for (String brk : new String[] {"\n", LS, PS, NEL}) {
      var parsed = assertInstanceOf(Spawn.class, SpawnReply.parse("SPAWN: a | b" + brk + "c | d"));
      assertEquals(new Request("a", "b"), parsed.request(), brk);
    }
  }
}
