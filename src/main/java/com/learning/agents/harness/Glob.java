package com.learning.agents.harness;

import java.util.ArrayList;
import java.util.Arrays;

/**
 * A small glob matcher for permission rules (chapter 79). Four things are special:
 *
 * <ul>
 *   <li>{@code *} matches any run of characters (including none) except {@code /};
 *   <li>{@code **} (two or more stars) matches any run of characters including {@code /}, so it
 *       reaches any depth;
 *   <li>{@code ?} matches exactly one character that is not {@code /};
 *   <li>every other character matches itself.
 * </ul>
 *
 * <p>Two conveniences make a rule on a directory hard to miss: {@code **}{@code /} at the start of
 * the pattern or after a {@code /} also matches "nothing", so {@code **}{@code /x.txt} matches
 * {@code x.txt} at the root (but never part of a name such as {@code ax.txt}), and a trailing {@code
 * /**} also matches the directory itself, so {@code .agent/**} matches {@code .agent}. There is no
 * escape for the special characters and no character classes or braces: brackets and braces are
 * literal.
 *
 * <p><b>Cost.</b> The matcher simulates the pattern as a set of states and reads the text once, so
 * a match costs {@code O(text length x pattern length)} with no backtracking, whatever the pattern.
 * A pattern such as {@code a*a*a*a*a*b} against a million {@code a}s takes about as long as a
 * million steps of five states, where a backtracking matcher or a regular expression built from the
 * glob can take exponential or quadratic time. The pattern length is bounded by the rule file
 * ({@value PermissionRules#MAX_LINE_CHARS} chars a line). Matching is on UTF-16 code points and
 * case-sensitive; fold case before calling when that is wanted.
 */
public final class Glob {

  private enum Kind {
    CHAR,
    ONE,
    STAR,
    GLOBSTAR,
    /** Reads nothing: the entry of a {@code **}{@code /} that starts a path segment. */
    ENTER
  }

  private final Kind[] kinds;
  private final int[] chars;
  private final String source;

  private Glob(Kind[] kinds, int[] chars, String source) {
    this.kinds = kinds;
    this.chars = chars;
    this.source = source;
  }

  /** Compiles {@code pattern}; every string is a valid pattern. */
  public static Glob compile(String pattern) {
    var kinds = new ArrayList<Kind>();
    var chars = new ArrayList<Integer>();
    int i = 0;
    while (i < pattern.length()) {
      int cp = pattern.codePointAt(i);
      if (cp == '*') {
        int run = 0;
        while (i < pattern.length() && pattern.charAt(i) == '*') {
          run++;
          i++;
        }
        int last = kinds.size() - 1;
        boolean segmentStart = last < 0 || (kinds.get(last) == Kind.CHAR && chars.get(last) == '/');
        if (run > 1 && segmentStart && pattern.startsWith("/", i)) {
          kinds.add(Kind.ENTER);
          chars.add(0);
        }
        kinds.add(run == 1 ? Kind.STAR : Kind.GLOBSTAR);
        chars.add(0);
      } else {
        kinds.add(cp == '?' ? Kind.ONE : Kind.CHAR);
        chars.add(cp);
        i += Character.charCount(cp);
      }
    }
    return new Glob(
        kinds.toArray(new Kind[0]), chars.stream().mapToInt(Integer::intValue).toArray(), pattern);
  }

  /** Returns the pattern this matcher was compiled from. */
  public String pattern() {
    return source;
  }

  /** Returns whether the whole of {@code text} matches the pattern. */
  public boolean matches(String text) {
    int m = kinds.length;
    boolean[] current = new boolean[m + 1];
    boolean[] next = new boolean[m + 1];
    current[0] = true;
    close(current);
    int i = 0;
    while (i < text.length()) {
      int cp = text.codePointAt(i);
      i += Character.charCount(cp);
      Arrays.fill(next, false);
      boolean alive = false;
      for (int s = 0; s < m; s++) {
        if (!current[s]) {
          continue;
        }
        switch (kinds[s]) {
          case CHAR -> {
            if (chars[s] == cp) {
              next[s + 1] = true;
              alive = true;
            }
          }
          case ONE -> {
            if (cp != '/') {
              next[s + 1] = true;
              alive = true;
            }
          }
          case STAR -> {
            if (cp != '/') {
              next[s] = true;
              alive = true;
            }
          }
          case ENTER -> {
            // reads nothing; close() moved past it
          }
          default -> {
            next[s] = true;
            alive = true;
          }
        }
      }
      if (!alive) {
        return false;
      }
      close(next);
      boolean[] swap = current;
      current = next;
      next = swap;
    }
    return current[m];
  }

  /** Adds the states reachable without reading a character; every such move goes forward. */
  private void close(boolean[] states) {
    int m = kinds.length;
    for (int s = 0; s < m; s++) {
      if (!states[s]) {
        continue;
      }
      if (kinds[s] == Kind.STAR || kinds[s] == Kind.GLOBSTAR) {
        states[s + 1] = true;
      }
      if (kinds[s] == Kind.ENTER) {
        states[s + 1] = true; // into the globstar
        states[s + 3] = true; // or past "**/", which matched nothing
      }
      boolean trailingDirectory =
          kinds[s] == Kind.CHAR && chars[s] == '/' && s + 2 == m && kinds[s + 1] == Kind.GLOBSTAR;
      if (trailingDirectory) {
        states[m] = true;
      }
    }
  }
}
