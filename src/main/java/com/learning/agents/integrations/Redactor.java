package com.learning.agents.integrations;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.regex.Pattern;

/**
 * Removes secrets from text before it reaches a trace or a log: every value registered (tokens the
 * token store received, secrets a store returned), any {@code Authorization} header value, and
 * anything shaped like a Fernhill token. Thread-safe.
 */
public final class Redactor {

  /** What a removed secret becomes. */
  public static final String MASK = "[redacted]";

  /** Values shorter than this are not registered: masking them would mangle ordinary text. */
  public static final int MIN_SECRET_CHARS = 8;

  /** The most registered values kept; the oldest are dropped first. */
  public static final int MAX_SECRETS = 256;

  private static final Pattern AUTH_HEADER =
      Pattern.compile("(?i)(authorization:\\s*(?:bearer|basic)\\s+)[^\\s,;]+");
  private static final Pattern TOKEN_SHAPE = Pattern.compile("fh_(?:at|rt)_[A-Za-z0-9_-]+");
  private static final Pattern FORM_SECRET =
      Pattern.compile("(?i)((?:client_secret|refresh_token|access_token|device_code)=)[^&\\s]+");

  private final Deque<String> secrets = new ArrayDeque<>();

  /** Registers a value to mask; blank or short values are ignored. */
  public synchronized void register(String secret) {
    if (secret == null || secret.strip().length() < MIN_SECRET_CHARS || secrets.contains(secret)) {
      return;
    }
    if (secrets.size() >= MAX_SECRETS) {
      secrets.removeFirst();
    }
    secrets.addLast(secret);
  }

  /** {@code text} with every secret masked. */
  public String redact(String text) {
    String out = text;
    synchronized (this) {
      for (String s : secrets) {
        out = out.replace(s, MASK);
      }
    }
    out = AUTH_HEADER.matcher(out).replaceAll("$1" + MASK);
    out = FORM_SECRET.matcher(out).replaceAll("$1" + MASK);
    return TOKEN_SHAPE.matcher(out).replaceAll(MASK);
  }
}
