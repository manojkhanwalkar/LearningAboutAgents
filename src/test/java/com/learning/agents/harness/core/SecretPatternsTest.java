package com.learning.agents.harness.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class SecretPatternsTest {

  private static final String KEY = "sk-" + "ABCD1234".repeat(3);

  @Test
  void eachRuleFindsItsShape() {
    assertEquals("api-key-prefix", SecretPatterns.find("x " + KEY).orElseThrow());
    assertEquals("cloud-access-key-id", SecretPatterns.find("AKIA" + "ABCD1234".repeat(2)).get());
    assertEquals("git-host-token", SecretPatterns.find("ghp_" + "a1".repeat(12)).get());
    assertEquals("assigned-secret", SecretPatterns.find("Password = 'hunter2hunter2'").get());
  }

  @Test
  void ordinaryTextIsClean() {
    assertTrue(SecretPatterns.find("rate=0.10 and a task-list item").isEmpty());
    assertTrue(SecretPatterns.find("the sky is blue, task-abcdefghijklmnopqrstuvwxyz").isEmpty());
    assertTrue(SecretPatterns.find("password: short").isEmpty());
  }

  @Test
  void redactReplacesEveryMatch() {
    String out = SecretPatterns.redact("a " + KEY + " b " + KEY + " api_key=abcdefghijkl1234");

    assertEquals("a [redacted] b [redacted] [redacted]", out);
    assertFalse(out.contains("ABCD"));
  }

  @Test
  void longInputsAreScannedInLinearTime() {
    String hostile = "sk-" + "a".repeat(100_000) + " " + " ".repeat(100_000) + "password";
    long start = System.nanoTime();
    SecretPatterns.find(hostile);
    SecretPatterns.redact(hostile);

    assertTrue((System.nanoTime() - start) / 1_000_000 < 2_000);
  }
}
