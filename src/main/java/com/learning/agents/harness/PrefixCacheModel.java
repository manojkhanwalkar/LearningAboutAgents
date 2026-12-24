package com.learning.agents.harness;

import java.util.Locale;

/**
 * A model of a provider's prefix cache, not a measurement of any provider. It answers one question:
 * if the cache reuses the longest text that two consecutive prompts share at the start, how many
 * tokens would be reused and what would the input cost?
 *
 * <p><b>What it assumes.</b> Only the previous prompt is remembered; a reused token is a whole
 * token (the shared chars divided by 4, rounded down, and never more than the prompt's tokens);
 * there is no minimum cacheable size, no expiry, no cache-write surcharge and no block size. Real
 * providers differ on every one of those, so treat the numbers as a way to compare two prompt
 * orders, never as a bill.
 *
 * <p><b>Prices are illustrative constants</b> ({@link #INPUT_PRICE} and {@link #CACHED_PRICE}),
 * chosen so that a cached token costs a tenth of an ordinary one. They are not any provider's price
 * list.
 */
public final class PrefixCacheModel {

  /** Illustrative price of an uncached input token: 3 dollars per million, in 1e-7 dollars. */
  public static final long INPUT_PRICE = 30;

  /** Illustrative price of a cached input token: 0.30 dollars per million, in 1e-7 dollars. */
  public static final long CACHED_PRICE = 3;

  private PrefixCacheModel() {}

  /**
   * One prompt's cache result.
   *
   * @param promptTokens the prompt's estimated tokens
   * @param reusedTokens the tokens read from the cache
   * @param cost the estimated input cost, in 1e-7 dollars, with the cache
   * @param costWithoutCache the same prompt's cost with no cache
   */
  public record Step(int promptTokens, int reusedTokens, long cost, long costWithoutCache) {}

  /**
   * Returns the length in chars of the longest common start of the two strings, backing off one
   * char when the common part would end in half a surrogate pair. Exact: identical strings give
   * their length, two strings with nothing shared give 0, and a string that is the start of the
   * other gives its own length (one less if it ends in a high surrogate and the other goes on).
   * Neither argument may be null.
   */
  public static int sharedPrefixChars(String a, String b) {
    int max = Math.min(a.length(), b.length());
    int i = 0;
    while (i < max && a.charAt(i) == b.charAt(i)) {
      i++;
    }
    if (i == a.length() && i == b.length()) {
      return i;
    }
    return i > 0 && Character.isHighSurrogate(a.charAt(i - 1)) ? i - 1 : i;
  }

  /**
   * Models one turn.
   *
   * @param previous the previous prompt, or {@code null} for the first turn (nothing is cached)
   * @param current this turn's prompt
   * @param currentTokens the estimated tokens of {@code current}
   */
  public static Step step(String previous, String current, int currentTokens) {
    int shared = previous == null ? 0 : sharedPrefixChars(previous, current);
    int reused = Math.min(currentTokens, shared / 4);
    long cost = reused * CACHED_PRICE + (long) (currentTokens - reused) * INPUT_PRICE;
    return new Step(currentTokens, reused, cost, currentTokens * INPUT_PRICE);
  }

  /** Formats {@code s/n (p%)}, or {@code n/a} when {@code n} is 0. */
  public static String rate(long s, long n) {
    if (n == 0) {
      return "n/a";
    }
    return String.format(Locale.ROOT, "%d/%d (%.1f%%)", s, n, 100.0 * s / n);
  }

  /** Formats a cost in 1e-7 dollars as dollars with six decimals. */
  public static String dollars(long cost) {
    return String.format(Locale.ROOT, "$%.6f", cost / 1e7);
  }
}
