package com.learning.agents.harness;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * A small, deterministic, line-based unified diff for the change journal of {@link
 * SandboxedWorkspace}.
 *
 * <p><b>How.</b> Lines keep their terminator, so {@code \r\n} against {@code \n} shows as a change
 * and an unchanged CRLF line is shown as it is. The common first and last lines are trimmed, then a
 * longest-common-subsequence table on what remains finds the edits. The table is quadratic, so it
 * is bounded: when either changed middle is over {@value #MAX_MIDDLE_LINES} lines the diff falls
 * back to "every old line removed, every new line added" in one hunk, which is correct but not
 * minimal. Hunks carry {@value #CONTEXT} lines of context. The finished text is cut to a character
 * cap and says so.
 *
 * <p><b>Binary content</b> (a NUL byte, or bytes that are not strict UTF-8) is never diffed: the
 * diff says {@code Binary file changed (n bytes)}.
 */
final class UnifiedDiff {

  /** Lines of context around each change. */
  static final int CONTEXT = 3;

  /** The most lines in the changed middle of either side before the diff stops being minimal. */
  static final int MAX_MIDDLE_LINES = 1_000;

  private static final String NO_NEWLINE = "\\ No newline at end of file\n";

  private UnifiedDiff() {}

  /** One edit: keep a line, drop an old line or add a new one. */
  private enum Kind {
    SAME,
    DROP,
    ADD
  }

  /**
   * Returns the diff of one file.
   *
   * @param path the path shown in the header
   * @param before the old bytes, or {@code null} when the file did not exist
   * @param after the new bytes, or {@code null} when the file no longer exists
   * @param maxChars the longest text returned before it is cut (and says so)
   */
  static String diff(String path, byte[] before, byte[] after, int maxChars) {
    String header =
        "--- "
            + (before == null ? "/dev/null" : "a/" + path)
            + "\n+++ "
            + (after == null ? "/dev/null" : "b/" + path)
            + "\n";
    byte[] oldBytes = before == null ? new byte[0] : before;
    byte[] newBytes = after == null ? new byte[0] : after;
    if (java.util.Arrays.equals(oldBytes, newBytes) && before != null && after != null) {
      return header + "(no change)\n";
    }
    String oldText = decode(oldBytes);
    String newText = decode(newBytes);
    if (oldText == null || newText == null) {
      return header
          + String.format(Locale.ROOT, "Binary file changed (%d bytes)%n", newBytes.length);
    }
    String body = hunks(lines(oldText), lines(newText));
    String text = header + body;
    if (text.length() <= maxChars) {
      return text;
    }
    int end = maxChars;
    if (end > 0 && Character.isHighSurrogate(text.charAt(end - 1))) {
      end--;
    }
    return text.substring(0, end)
        + String.format(
            Locale.ROOT, "%n[diff cut: %d of %d chars shown]%n", maxChars, text.length());
  }

  /** Returns whether the bytes are not diffable text (a NUL byte or not strict UTF-8). */
  static boolean isBinary(byte[] bytes) {
    return decode(bytes) == null;
  }

  /** Decodes strict UTF-8 without NUL, or returns {@code null}. */
  static String decode(byte[] bytes) {
    for (byte b : bytes) {
      if (b == 0) {
        return null;
      }
    }
    try {
      return StandardCharsets.UTF_8
          .newDecoder()
          .onMalformedInput(CodingErrorAction.REPORT)
          .onUnmappableCharacter(CodingErrorAction.REPORT)
          .decode(ByteBuffer.wrap(bytes))
          .toString();
    } catch (CharacterCodingException e) {
      return null;
    }
  }

  /** Splits into lines that keep their {@code \n}; the last may have none. */
  private static List<String> lines(String text) {
    var out = new ArrayList<String>();
    int start = 0;
    while (start < text.length()) {
      int nl = text.indexOf('\n', start);
      int end = nl < 0 ? text.length() : nl + 1;
      out.add(text.substring(start, end));
      start = end;
    }
    return out;
  }

  private static String hunks(List<String> a, List<String> b) {
    int prefix = 0;
    int limit = Math.min(a.size(), b.size());
    while (prefix < limit && a.get(prefix).equals(b.get(prefix))) {
      prefix++;
    }
    int suffix = 0;
    while (suffix < limit - prefix
        && a.get(a.size() - 1 - suffix).equals(b.get(b.size() - 1 - suffix))) {
      suffix++;
    }
    List<String> midA = a.subList(prefix, a.size() - suffix);
    List<String> midB = b.subList(prefix, b.size() - suffix);
    List<Kind> mid = edits(midA, midB);
    int total = prefix + mid.size() + suffix;
    // a_before[k] and b_before[k]: lines of each side consumed before middle edit k.
    int[] oldBefore = new int[mid.size() + 1];
    int[] newBefore = new int[mid.size() + 1];
    for (int k = 0; k < mid.size(); k++) {
      oldBefore[k + 1] = oldBefore[k] + (mid.get(k) == Kind.ADD ? 0 : 1);
      newBefore[k + 1] = newBefore[k] + (mid.get(k) == Kind.DROP ? 0 : 1);
    }
    var out = new StringBuilder();
    int k = 0;
    while (k < mid.size()) {
      if (mid.get(k) == Kind.SAME) {
        k++;
        continue;
      }
      int first = k;
      int last = k;
      for (int j = k + 1; j < mid.size() && j <= last + 2 * CONTEXT + 1; j++) {
        if (mid.get(j) != Kind.SAME) {
          last = j;
        }
      }
      // Context is taken from the middle (SAME edits) and from the trimmed prefix and suffix.
      int ctxBefore = Math.min(CONTEXT, prefix + countSameBefore(mid, first));
      int ctxAfter = Math.min(CONTEXT, suffix + countSameAfter(mid, last));
      int from = prefix + first - ctxBefore;
      int to = prefix + last + 1 + ctxAfter;
      appendHunk(out, a, b, mid, prefix, oldBefore, newBefore, from, to, total);
      k = last + 1;
    }
    return out.toString();
  }

  private static int countSameBefore(List<Kind> mid, int first) {
    int n = 0;
    while (n < CONTEXT && first - 1 - n >= 0 && mid.get(first - 1 - n) == Kind.SAME) {
      n++;
    }
    return n;
  }

  private static int countSameAfter(List<Kind> mid, int last) {
    int n = 0;
    while (n < CONTEXT && last + 1 + n < mid.size() && mid.get(last + 1 + n) == Kind.SAME) {
      n++;
    }
    return n;
  }

  /** Writes the virtual edits {@code [from, to)}; indexes count prefix, middle and suffix. */
  private static void appendHunk(
      StringBuilder out,
      List<String> a,
      List<String> b,
      List<Kind> mid,
      int prefix,
      int[] oldBefore,
      int[] newBefore,
      int from,
      int to,
      int total) {
    int midEnd = prefix + mid.size();
    int oldStart = lineBefore(from, prefix, midEnd, oldBefore);
    int newStart = lineBefore(from, prefix, midEnd, newBefore);
    int oldEnd = lineBefore(to, prefix, midEnd, oldBefore);
    int newEnd = lineBefore(to, prefix, midEnd, newBefore);
    int oldCount = oldEnd - oldStart;
    int newCount = newEnd - newStart;
    out.append(
        String.format(
            Locale.ROOT,
            "@@ -%d,%d +%d,%d @@%n",
            oldCount == 0 ? oldStart : oldStart + 1,
            oldCount,
            newCount == 0 ? newStart : newStart + 1,
            newCount));
    for (int k = from; k < to && k < total; k++) {
      Kind kind = k < prefix || k >= midEnd ? Kind.SAME : mid.get(k - prefix);
      if (kind == Kind.ADD) {
        line(out, '+', b.get(lineBefore(k, prefix, midEnd, newBefore)));
      } else {
        char sign = kind == Kind.SAME ? ' ' : '-';
        line(out, sign, a.get(lineBefore(k, prefix, midEnd, oldBefore)));
      }
    }
  }

  /** Lines consumed on one side before virtual edit {@code k}. */
  private static int lineBefore(int k, int prefix, int midEnd, int[] before) {
    if (k <= prefix) {
      return k;
    }
    if (k <= midEnd) {
      return prefix + before[k - prefix];
    }
    return prefix + before[before.length - 1] + (k - midEnd);
  }

  private static void line(StringBuilder out, char sign, String text) {
    out.append(sign).append(text);
    if (!text.endsWith("\n")) {
      out.append('\n').append(NO_NEWLINE);
    }
  }

  /** The edits turning {@code a} into {@code b}: minimal when small, a full replace when big. */
  private static List<Kind> edits(List<String> a, List<String> b) {
    var out = new ArrayList<Kind>();
    if (a.size() > MAX_MIDDLE_LINES || b.size() > MAX_MIDDLE_LINES) {
      a.forEach(x -> out.add(Kind.DROP));
      b.forEach(x -> out.add(Kind.ADD));
      return out;
    }
    var ids = new HashMap<String, Integer>();
    int[] x = ids(a, ids);
    int[] y = ids(b, ids);
    int n = x.length;
    int m = y.length;
    int[] lcs = new int[(n + 1) * (m + 1)];
    int w = m + 1;
    for (int i = n - 1; i >= 0; i--) {
      for (int j = m - 1; j >= 0; j--) {
        lcs[i * w + j] =
            x[i] == y[j]
                ? lcs[(i + 1) * w + j + 1] + 1
                : Math.max(lcs[(i + 1) * w + j], lcs[i * w + j + 1]);
      }
    }
    int i = 0;
    int j = 0;
    while (i < n && j < m) {
      if (x[i] == y[j]) {
        out.add(Kind.SAME);
        i++;
        j++;
      } else if (lcs[(i + 1) * w + j] >= lcs[i * w + j + 1]) {
        out.add(Kind.DROP);
        i++;
      } else {
        out.add(Kind.ADD);
        j++;
      }
    }
    for (; i < n; i++) {
      out.add(Kind.DROP);
    }
    for (; j < m; j++) {
      out.add(Kind.ADD);
    }
    return out;
  }

  private static int[] ids(List<String> lines, Map<String, Integer> ids) {
    int[] out = new int[lines.size()];
    for (int i = 0; i < out.length; i++) {
      out[i] = ids.computeIfAbsent(lines.get(i), k -> ids.size());
    }
    return out;
  }
}
