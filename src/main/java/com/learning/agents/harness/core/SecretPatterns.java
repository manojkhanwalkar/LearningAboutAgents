package com.learning.agents.harness.core;

import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * A short list of patterns for text that looks like a credential, used by the secret scanner hook
 * and by the hooked loop's own text clean-up so a key never reaches a trace, an audit line or a
 * later prompt.
 *
 * <p><b>Limits.</b> Pattern matching finds well-known shapes, not secrets in general: a key split
 * over two strings, encoded, or in a shape that is not listed passes. A real deployment adds a
 * maintained scanner. Every pattern is linear on its input (bounded repeats, no nested
 * quantifiers).
 */
public final class SecretPatterns {

  private static final String REPLACEMENT = "[redacted]";

  private record Rule(String name, Pattern pattern) {}

  private static final List<Rule> RULES =
      List.of(
          new Rule("api-key-prefix", Pattern.compile("(?<![A-Za-z0-9])sk-[A-Za-z0-9_-]{16,}")),
          new Rule("cloud-access-key-id", Pattern.compile("(?<![A-Za-z0-9])AKIA[0-9A-Z]{16}")),
          new Rule("git-host-token", Pattern.compile("(?<![A-Za-z0-9])gh[pousr]_[A-Za-z0-9]{20,}")),
          new Rule(
              "assigned-secret",
              Pattern.compile(
                  // the optional quotes, maybe escaped, cover the JSON form "password": "..."
                  "(?i)(?:api[_-]?key|secret|token|password)(?:\\\\?[\"'])?\\s{0,8}[:=]\\s{0,8}"
                      + "(?:\\\\?[\"'])?[A-Za-z0-9/+_=.-]{12,}")));

  private SecretPatterns() {}

  /** Returns the name of the first rule {@code text} matches, or empty when it looks clean. */
  public static Optional<String> find(String text) {
    for (Rule rule : RULES) {
      if (rule.pattern().matcher(text).find()) {
        return Optional.of(rule.name());
      }
    }
    return Optional.empty();
  }

  /** Replaces every match of every rule with {@code [redacted]}. */
  public static String redact(String text) {
    String out = text;
    for (Rule rule : RULES) {
      out = rule.pattern().matcher(out).replaceAll(REPLACEMENT);
    }
    return out;
  }
}
