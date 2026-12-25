package com.learning.agents.harness;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class UnifiedDiffTest {

  private static byte[] bytes(String s) {
    return s.getBytes(StandardCharsets.UTF_8);
  }

  private static String numbered(int n) {
    return IntStream.rangeClosed(1, n)
        .mapToObj(i -> "line" + i + "\n")
        .collect(Collectors.joining());
  }

  private static String diff(String before, String after) {
    return UnifiedDiff.diff("f.txt", bytes(before), bytes(after), 100_000);
  }

  @Test
  void oneChangedLineHasThreeLinesOfContext() {
    String before = numbered(10);
    String after = before.replace("line5\n", "five\n");
    assertEquals(
        """
        --- a/f.txt
        +++ b/f.txt
        @@ -2,7 +2,7 @@
         line2
         line3
         line4
        -line5
        +five
         line6
         line7
         line8
        """,
        diff(before, after));
  }

  @Test
  void changeAtTheStartAndEndHasContextOnOneSideOnly() {
    String before = numbered(8);
    String first = diff(before, before.replace("line1\n", "one\n"));
    assertTrue(first.contains("@@ -1,4 +1,4 @@"), first);
    String last = diff(before, before.replace("line8\n", "eight\n"));
    assertTrue(last.contains("@@ -5,4 +5,4 @@"), last);
  }

  @Test
  void farApartChangesAreTwoHunksAndNearOnesAreOne() {
    String before = numbered(30);
    String far = before.replace("line3\n", "x\n").replace("line20\n", "y\n");
    assertEquals(2, diff(before, far).lines().filter(l -> l.startsWith("@@")).count());
    // Six unchanged lines between two changes: the contexts touch, so one hunk.
    String six = before.replace("line3\n", "x\n").replace("line10\n", "y\n");
    assertEquals(1, diff(before, six).lines().filter(l -> l.startsWith("@@")).count());
    // Seven unchanged lines between: two hunks.
    String seven = before.replace("line3\n", "x\n").replace("line11\n", "y\n");
    assertEquals(2, diff(before, seven).lines().filter(l -> l.startsWith("@@")).count());
  }

  @Test
  void createAndDeleteUseDevNull() {
    String created = UnifiedDiff.diff("n.txt", null, bytes("a\nb\n"), 1000);
    assertEquals("--- /dev/null\n+++ b/n.txt\n@@ -0,0 +1,2 @@\n+a\n+b\n", created);
    String deleted = UnifiedDiff.diff("n.txt", bytes("a\nb\n"), null, 1000);
    assertEquals("--- a/n.txt\n+++ /dev/null\n@@ -1,2 +0,0 @@\n-a\n-b\n", deleted);
  }

  @Test
  void identicalBytesAreNoChange() {
    assertTrue(diff("same\n", "same\n").endsWith("(no change)\n"));
  }

  @Test
  void emptyFileCreatedHasHeaderOnly() {
    assertEquals(
        "--- /dev/null\n+++ b/e.txt\n", UnifiedDiff.diff("e.txt", null, new byte[0], 1000));
  }

  @Test
  void crlfLinesAreKeptAndLineEndingChangeIsChange() {
    String same = diff("a\r\nb\r\n", "a\r\nc\r\n");
    assertTrue(same.contains(" a\r\n-b\r\n+c\r\n"), same);
    String ending = diff("a\nb\n", "a\r\nb\n");
    assertTrue(ending.contains("-a\n+a\r\n b\n"), ending);
  }

  @Test
  void missingFinalNewlineIsMarked() {
    String d = diff("a\nb", "a\nb\n");
    assertTrue(d.contains("-b\n\\ No newline at end of file\n+b\n"), d);
  }

  @Test
  void binaryContentIsNeverDiffed() {
    byte[] bin = {1, 2, 0, 3};
    assertEquals(
        "--- a/f.bin\n+++ b/f.bin\nBinary file changed (4 bytes)\n",
        UnifiedDiff.diff("f.bin", bytes("x\n"), bin, 1000));
    byte[] notUtf8 = {(byte) 0xC3, (byte) 0x28};
    assertTrue(UnifiedDiff.isBinary(notUtf8));
    assertFalse(UnifiedDiff.isBinary(bytes("ok\n")));
    assertTrue(
        UnifiedDiff.diff("f.bin", notUtf8, bytes("x"), 1000).contains("Binary file changed (1"));
  }

  @Test
  void longDiffIsCutAndSaysSo() {
    String before = numbered(1);
    String after = "z".repeat(5_000) + "\n";
    String d = UnifiedDiff.diff("f.txt", bytes(before), bytes(after), 200);
    assertTrue(d.contains("[diff cut: 200 of "), d);
    assertTrue(d.length() < 300);
  }

  @Test
  void cutNeverSplitsSurrogatePair() {
    String after = "a" + new String(Character.toChars(0x1F600)).repeat(100) + "\n";
    String d = UnifiedDiff.diff("f.txt", null, bytes(after), 20);
    assertDoesNotThrow(
        () -> StandardCharsets.UTF_8.newEncoder().encode(java.nio.CharBuffer.wrap(d)));
  }

  @Test
  void megabyteSingleLineIsFastAndCapped() {
    byte[] big = new byte[1_000_000];
    Arrays.fill(big, (byte) 'a');
    byte[] other = big.clone();
    other[500_000] = 'b';
    String d =
        assertTimeoutPreemptively(
            Duration.ofSeconds(5), () -> UnifiedDiff.diff("big.txt", big, other, 4_000));
    assertTrue(d.contains("[diff cut: 4000 of "));
  }

  @Test
  void fiftyThousandLinesWithOneChangeIsMinimalAndFast() {
    String before = numbered(50_000);
    String after = before.replace("line25000\n", "changed\n");
    String d = assertTimeoutPreemptively(Duration.ofSeconds(5), () -> diff(before, after));
    assertTrue(d.contains("@@ -24997,7 +24997,7 @@"), d);
    assertTrue(d.contains("-line25000\n+changed\n"));
  }

  @Test
  void fiftyThousandLinesAllChangedFallsBackToReplace() {
    String before = numbered(50_000);
    String after = before.replace("line", "row");
    String d =
        assertTimeoutPreemptively(
            Duration.ofSeconds(5),
            () -> UnifiedDiff.diff("f.txt", bytes(before), bytes(after), 500));
    assertTrue(d.contains("@@ -1,50000 +1,50000 @@"), d);
    assertTrue(d.contains("-line1\n-line2\n"));
    assertTrue(d.contains("[diff cut: 500 of "));
  }

  @Test
  void fallbackAboveTheLimitStillKeepsCommonEnds() {
    String before = "head\n" + numbered(UnifiedDiff.MAX_MIDDLE_LINES + 5) + "tail\n";
    String after =
        "head\n" + numbered(UnifiedDiff.MAX_MIDDLE_LINES + 5).replace("line", "r") + "tail\n";
    String d = diff(before, after);
    assertTrue(d.contains(" head\n-line1\n"), d);
  }

  @Test
  void middleOfExactlyTheLimitIsStillMinimal() {
    var common = new StringBuilder();
    for (int i = 1; i < UnifiedDiff.MAX_MIDDLE_LINES - 1; i++) {
      common.append("same").append(i).append('\n');
    }
    String before = "first-old\n" + common + "last-old\n";
    String after = "first-new\n" + common + "last-new\n";
    String d = diff(before, after);
    assertEquals(2, d.lines().filter(l -> l.startsWith("@@")).count(), d);
    assertEquals(2, d.lines().filter(l -> l.startsWith("-") && !l.startsWith("---")).count(), d);
  }

  @Test
  void smallRewriteUsesTheMinimalEdit() {
    String d = diff("a\nb\nc\nd\n", "a\nc\nd\ne\n");
    assertTrue(d.contains(" a\n-b\n c\n d\n+e\n"), d);
  }
}
