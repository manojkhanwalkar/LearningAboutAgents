package com.learning.agents.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class AgentConfigTest {

  private static AgentConfig sample(List<String> layers, List<String> tools) {
    return new AgentConfig(layers, "llama3.1", tools, 0.2, 512);
  }

  @Test
  void equalConfigsShareHashOfSixtyFourHexCharacters() {
    var a = sample(List.of("p1"), List.of("x", "y"));
    var b = sample(List.of("p1"), List.of("x", "y"));
    assertEquals(a.hash(), b.hash());
    assertTrue(a.hash().matches("[0-9a-f]{64}"));
  }

  @Test
  void everyFieldChangesTheHash() {
    var base = sample(List.of("p1"), List.of("x"));
    assertNotEquals(base.hash(), sample(List.of("p2"), List.of("x")).hash());
    assertNotEquals(base.hash(), sample(List.of("p1"), List.of("z")).hash());
    assertNotEquals(
        base.hash(), new AgentConfig(List.of("p1"), "qwen3", List.of("x"), 0.2, 512).hash());
    assertNotEquals(
        base.hash(), new AgentConfig(List.of("p1"), "llama3.1", List.of("x"), 0.3, 512).hash());
    assertNotEquals(
        base.hash(), new AgentConfig(List.of("p1"), "llama3.1", List.of("x"), 0.2, 513).hash());
  }

  @Test
  void differentLayerSplitsCannotSerialiseAlike() {
    var one = sample(List.of("ab", "c"), List.of());
    var two = sample(List.of("a", "bc"), List.of());
    var joined = sample(List.of("ab\nlayer=1:c"), List.of());
    assertNotEquals(one.canonical(), two.canonical());
    assertNotEquals(one.hash(), two.hash());
    assertNotEquals(one.hash(), joined.hash());
  }

  @Test
  void toolsAreSetsAndLayersAreOrdered() {
    assertEquals(
        sample(List.of("p"), List.of("b", "a", "a")).hash(),
        sample(List.of("p"), List.of("a", "b")).hash());
    assertNotEquals(
        sample(List.of("p", "q"), List.of()).hash(), sample(List.of("q", "p"), List.of()).hash());
  }

  @Test
  void negativeZeroTemperatureHashesAsZero() {
    var zero = new AgentConfig(List.of("p"), "m", List.of(), 0.0, 1);
    var negative = new AgentConfig(List.of("p"), "m", List.of(), -0.0, 1);
    assertEquals(zero.hash(), negative.hash());
    assertTrue(zero.canonical().contains("temperature=3:0.0"));
  }

  @Test
  void copiesTheListsSoLaterChangesDoNotReachTheConfig() {
    var layers = new ArrayList<>(List.of("p"));
    var config = sample(layers, List.of());
    String before = config.hash();
    layers.add("sneaky");
    assertEquals(before, config.hash());
    assertThrows(UnsupportedOperationException.class, () -> config.promptLayers().add("x"));
    assertThrows(UnsupportedOperationException.class, () -> config.tools().add("x"));
  }

  @Test
  void rejectsInvalidFields() {
    assertThrows(IllegalArgumentException.class, () -> sample(List.of(), List.of()));
    assertThrows(IllegalArgumentException.class, () -> sample(null, List.of()));
    assertThrows(
        IllegalArgumentException.class, () -> sample(List.of("a".repeat(4_001)), List.of()));
    assertThrows(
        IllegalArgumentException.class,
        () -> sample(List.of("p", "p", "p", "p", "p", "p", "p", "p", "p"), List.of()));
    assertThrows(
        IllegalArgumentException.class,
        () -> sample(java.util.Arrays.asList("p", null), List.of()));
    assertThrows(IllegalArgumentException.class, () -> sample(List.of("p"), List.of("bad name")));
    assertThrows(IllegalArgumentException.class, () -> sample(List.of("p"), null));
    var many = new ArrayList<String>();
    for (int i = 0; i < 17; i++) {
      many.add("t" + i);
    }
    assertThrows(IllegalArgumentException.class, () -> sample(List.of("p"), many));
    assertThrows(
        IllegalArgumentException.class,
        () -> new AgentConfig(List.of("p"), "../x", List.of(), 0, 1));
    assertThrows(
        IllegalArgumentException.class, () -> new AgentConfig(List.of("p"), null, List.of(), 0, 1));
    assertThrows(
        IllegalArgumentException.class,
        () -> new AgentConfig(List.of("p"), "m", List.of(), Double.NaN, 1));
    assertThrows(
        IllegalArgumentException.class,
        () -> new AgentConfig(List.of("p"), "m", List.of(), 2.1, 1));
    assertThrows(
        IllegalArgumentException.class, () -> new AgentConfig(List.of("p"), "m", List.of(), 0, 0));
    assertThrows(
        IllegalArgumentException.class,
        () -> new AgentConfig(List.of("p"), "m", List.of(), 0, 100_001));
  }

  @Test
  void unpairedSurrogatesAreRefusedBecauseTheyWouldHashLikeQuestionMarks() {
    // UTF-8 encodes a lone surrogate as '?', so these would share the hash of a layer "?".
    String high = String.valueOf((char) 0xD800);
    String low = String.valueOf((char) 0xDC00);
    assertThrows(IllegalArgumentException.class, () -> sample(List.of(high), List.of()));
    assertThrows(IllegalArgumentException.class, () -> sample(List.of("a" + low + "b"), List.of()));
    assertThrows(
        IllegalArgumentException.class, () -> sample(List.of("ok", "x" + high), List.of()));
    var emoji = sample(List.of(new String(Character.toChars(0x1F600))), List.of());
    assertNotEquals(sample(List.of("?"), List.of()).hash(), emoji.hash());
  }
}
