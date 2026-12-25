package com.learning.agents.ingest;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/** Duplicate detection: a hash of the normalized text, and word shingles for near-duplicates. */
final class Similarity {

  /** Two documents with at least this share of shingles in common are near-duplicates. */
  static final double NEAR_DUPLICATE = 0.8;

  /** Words per shingle. */
  static final int SHINGLE_WORDS = 3;

  private static final Pattern NOT_WORD = Pattern.compile("[^\\p{L}\\p{N}]+");

  private static final Pattern SPACE = Pattern.compile(" ");

  private Similarity() {}

  /** Lower case, punctuation and white space folded to single spaces. */
  static String normalize(String text) {
    return NOT_WORD.matcher(text.toLowerCase(Locale.ROOT)).replaceAll(" ").strip();
  }

  /** SHA-256 of the normalized text, in hex. */
  static String hash(String normalized) {
    try {
      byte[] digest =
          MessageDigest.getInstance("SHA-256").digest(normalized.getBytes(StandardCharsets.UTF_8));
      return HexFormat.of().formatHex(digest);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 is always available", e);
    }
  }

  /** The set of {@link #SHINGLE_WORDS}-word windows of the normalized text. */
  static Set<String> shingles(String normalized) {
    var words = normalized.isEmpty() ? new String[0] : SPACE.split(normalized);
    var out = new HashSet<String>();
    if (words.length < SHINGLE_WORDS) {
      if (words.length > 0) {
        out.add(normalized);
      }
      return out;
    }
    for (int i = 0; i + SHINGLE_WORDS <= words.length; i++) {
      out.add(String.join(" ", Arrays.copyOfRange(words, i, i + SHINGLE_WORDS)));
    }
    return out;
  }

  /** The share of shingles two sets have in common (Jaccard), 0 when both are empty. */
  static double jaccard(Set<String> a, Set<String> b) {
    if (a.isEmpty() && b.isEmpty()) {
      return 0;
    }
    int common = 0;
    for (String s : a) {
      if (b.contains(s)) {
        common++;
      }
    }
    return (double) common / (a.size() + b.size() - common);
  }
}
