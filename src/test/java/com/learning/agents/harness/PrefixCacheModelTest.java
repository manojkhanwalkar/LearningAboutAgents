package com.learning.agents.harness;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class PrefixCacheModelTest {

  @Test
  void theSharedPrefixOfEmptyStringsIsZero() {
    assertEquals(0, PrefixCacheModel.sharedPrefixChars("", ""));
    assertEquals(0, PrefixCacheModel.sharedPrefixChars("", "abc"));
    assertEquals(0, PrefixCacheModel.sharedPrefixChars("abc", ""));
  }

  @Test
  void identicalStringsShareTheirWholeLength() {
    assertEquals(5, PrefixCacheModel.sharedPrefixChars("hello", "hello"));
  }

  @Test
  void stringThatStartsTheOtherSharesItsOwnLengthInBothDirections() {
    assertEquals(3, PrefixCacheModel.sharedPrefixChars("abc", "abcdef"));
    assertEquals(3, PrefixCacheModel.sharedPrefixChars("abcdef", "abc"));
  }

  @Test
  void stringsThatDifferAtOnceShareNothingAndOthersShareUpToTheDifference() {
    assertEquals(0, PrefixCacheModel.sharedPrefixChars("xbc", "abc"));
    assertEquals(2, PrefixCacheModel.sharedPrefixChars("abX", "abY"));
    assertEquals(4, PrefixCacheModel.sharedPrefixChars("abcdE", "abcdF"));
  }

  @Test
  void theSharedPrefixNeverEndsInHalfSurrogatePair() {
    String smileA = new String(Character.toChars(0x1F600));
    String smileB = new String(Character.toChars(0x1F601));

    assertEquals(2, PrefixCacheModel.sharedPrefixChars("ab" + smileA, "ab" + smileB));
    assertEquals(2, PrefixCacheModel.sharedPrefixChars("ab" + smileA, "ab" + smileA.charAt(0)));
    assertEquals(4, PrefixCacheModel.sharedPrefixChars("ab" + smileA, "ab" + smileA));
  }

  @Test
  void theFirstTurnReusesNothing() {
    var step = PrefixCacheModel.step(null, "abcdefgh", 2);

    assertEquals(0, step.reusedTokens());
    assertEquals(2 * PrefixCacheModel.INPUT_PRICE, step.cost());
    assertEquals(step.cost(), step.costWithoutCache());
  }

  @Test
  void reusedTokensAreWholeTokensOfTheSharedPrefix() {
    var step = PrefixCacheModel.step("abcdefghij", "abcdefghiX", 3);

    assertEquals(2, step.reusedTokens());
    assertEquals(2 * PrefixCacheModel.CACHED_PRICE + PrefixCacheModel.INPUT_PRICE, step.cost());
    assertEquals(3 * PrefixCacheModel.INPUT_PRICE, step.costWithoutCache());
  }

  @Test
  void reusedTokensNeverExceedThePromptsTokens() {
    var step = PrefixCacheModel.step("x".repeat(100), "x".repeat(100), 5);

    assertEquals(5, step.reusedTokens());
    assertEquals(5 * PrefixCacheModel.CACHED_PRICE, step.cost());
  }

  @Test
  void cachedTokenCostsLessThanAnOrdinaryOne() {
    assertEquals(10 * PrefixCacheModel.CACHED_PRICE, PrefixCacheModel.INPUT_PRICE);
  }

  @Test
  void ratesAndDollarsAreFormattedWithFixedLocale() {
    assertEquals("n/a", PrefixCacheModel.rate(0, 0));
    assertEquals("0/10 (0.0%)", PrefixCacheModel.rate(0, 10));
    assertEquals("1/3 (33.3%)", PrefixCacheModel.rate(1, 3));
    assertEquals("$0.001224", PrefixCacheModel.dollars(12_240));
  }
}
