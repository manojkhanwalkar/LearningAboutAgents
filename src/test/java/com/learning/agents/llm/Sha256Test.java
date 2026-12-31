package com.learning.agents.llm;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class Sha256Test {

  /** The published test vector for "abc" (FIPS 180-4). */
  private static final String ABC =
      "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";

  @Test
  void hexMatchesThePublishedVector() {
    assertEquals(ABC, Sha256.hex("abc"));
    assertEquals(32, Sha256.digest("abc").length);
  }

  @Test
  void firstLongIsTheLeadingEightBytesBigEndian() {
    assertEquals(Long.parseUnsignedLong(ABC.substring(0, 16), 16), Sha256.firstLong("abc"));
  }
}
