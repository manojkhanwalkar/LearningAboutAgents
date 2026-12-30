package com.learning.agents.llm;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * SHA-256 of a text's UTF-8 bytes, for content keys, version names and stable sampling. Not for
 * passwords, and not a signature: anyone can compute it.
 */
public final class Sha256 {

  private Sha256() {}

  /** Returns the 32 digest bytes. */
  public static byte[] digest(String text) {
    try {
      return MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("every JDK has SHA-256", e);
    }
  }

  /** Returns the digest as 64 lower-case hex digits. */
  public static String hex(String text) {
    return HexFormat.of().formatHex(digest(text));
  }

  /**
   * Returns the first eight digest bytes, big-endian, as an unsigned long: a value that is the same
   * on every machine and run, spread evenly enough to sample by.
   */
  public static long firstLong(String text) {
    return ByteBuffer.wrap(digest(text)).getLong();
  }
}
