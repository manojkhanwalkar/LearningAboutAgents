package com.learning.agents.harness;

import java.security.SecureRandom;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.LongSupplier;
import java.util.regex.Pattern;

/**
 * The server side of paging: a page token is an opaque handle to a record this object keeps, never
 * a value the model can build or edit. The record says which tool and query the token was issued
 * for, which list (by a fingerprint of its items) and where the next page starts.
 *
 * <p><b>What is checked.</b> A token must have the shape this class issues, be known (a forged or
 * evicted token is not), be used once (a second use is stale), belong to the same tool and query,
 * and match the list as it is now (a list that changed is refused). Every refusal is a {@link
 * PageException} whose message tells the model what to do next and never repeats the token it was
 * given. At most {@value #CAPACITY} tokens are live; issuing one more forgets the oldest, so memory
 * is bounded.
 *
 * <p><b>What it does not do.</b> Tokens are not secret from the model that received them (they are
 * a handle, not a credential), and nothing here ties a token to a user or a session: one instance
 * belongs to one run.
 */
final class PageTokens {

  /** The most live tokens; the oldest is forgotten first. */
  static final int CAPACITY = 32;

  private static final Pattern SHAPE = Pattern.compile("pg-[0-9a-f]{1,16}");

  /** The text a token starts with. */
  static final String PREFIX = "pg-";

  /** Why a page request was refused; the message is written for the model. */
  static final class PageException extends Exception {
    private static final long serialVersionUID = 1L;

    PageException(String message) {
      super(message);
    }
  }

  /** What a live token stands for. */
  private record Entry(String tool, String query, long fingerprint, int next) {}

  /** Where a redeemed token says the next page starts. */
  record Redeemed(int next) {}

  private final Map<String, Entry> live = new LinkedHashMap<>();
  private final LongSupplier nonce;

  /** Creates a store whose tokens come from a cryptographically random source. */
  PageTokens() {
    this(new SecureRandom()::nextLong);
  }

  /** Creates a store with a given source of nonces, so tests are exact. */
  PageTokens(LongSupplier nonce) {
    this.nonce = nonce;
  }

  /**
   * Issues a token for the page that starts at {@code next}.
   *
   * @param fingerprint a hash of the list as it is now
   */
  synchronized String issue(String tool, String query, long fingerprint, int next) {
    long n = nonce.getAsLong();
    String token = PREFIX + Long.toHexString(n);
    while (live.containsKey(token)) {
      token = PREFIX + Long.toHexString(++n);
    }
    live.put(token, new Entry(tool, query, fingerprint, next));
    if (live.size() > CAPACITY) {
      var eldest = live.keySet().iterator();
      eldest.next();
      eldest.remove();
    }
    return token;
  }

  /**
   * Checks a token and uses it up.
   *
   * @throws PageException if the token is malformed, unknown, used, for another tool or query, or
   *     the list changed
   */
  synchronized Redeemed redeem(String token, String tool, String query, long fingerprint)
      throws PageException {
    String restart = " Call again without page_token to start from the first page.";
    if (token.length() > PREFIX.length() + 16 || !SHAPE.matcher(token).matches()) {
      throw new PageException("page_token is not a token this tool issued." + restart);
    }
    Entry entry = live.get(token);
    if (entry == null) {
      throw new PageException(
          "page_token is unknown, already used or expired; tokens work once and only the most"
              + " recent "
              + CAPACITY
              + " are kept."
              + restart);
    }
    if (!entry.tool().equals(tool) || !entry.query().equals(query)) {
      throw new PageException(
          "page_token was issued for a different tool or query; use the token from the last page"
              + " of this same call."
              + restart);
    }
    live.remove(token);
    if (entry.fingerprint() != fingerprint) {
      throw new PageException("the list changed since this page_token was issued." + restart);
    }
    return new Redeemed(entry.next());
  }

  /** Returns how many tokens are live. */
  synchronized int size() {
    return live.size();
  }
}
