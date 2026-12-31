package com.learning.agents.harness;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.learning.agents.harness.WorkspaceFiles.ToolFailure;
import com.learning.agents.harness.core.Tool;
import com.learning.agents.harness.core.ToolRegistry;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GoodToolsTest {

  private static final String LINE_SEPARATOR = Character.toString(0x2028);

  @TempDir Path base;
  Path outside;
  Path rootDir;
  WorkspaceFiles files;
  ToolRegistry registry;
  String root;

  @BeforeEach
  void setUp() throws IOException {
    rootDir = Files.createDirectory(base.resolve("root"));
    outside = Files.createDirectory(base.resolve("outside"));
    files = new WorkspaceFiles(rootDir);
    registry = GoodTools.registry(files);
    root = files.root().toString();
  }

  private void write(String name, String text) throws IOException {
    Path p = rootDir.resolve(name);
    Files.createDirectories(p.getParent());
    Files.writeString(p, text);
  }

  private String call(String tool, Object... kv) throws Exception {
    var args = new HashMap<String, Object>();
    for (int i = 0; i < kv.length; i += 2) {
      args.put((String) kv[i], kv[i + 1]);
    }
    String out = (String) registry.find(tool).orElseThrow().handler().run(args);
    assertTrue(out.length() <= GoodTools.MAX_OUTPUT_CHARS, "output over the cap: " + out.length());
    return out;
  }

  private String fail(String tool, Object... kv) {
    var e = assertThrows(ToolFailure.class, () -> call(tool, kv));
    assertTrue(e.getMessage().length() <= GoodTools.MAX_OUTPUT_CHARS);
    return e.getMessage();
  }

  @Test
  void readFileKeepsItsFooterWhateverThePathLength() throws Exception {
    String line = "y".repeat(65);
    String text = (line + "\n").repeat(120);
    for (int length = 60; length <= 200; length += 10) {
      String name = "d".repeat(length - 2) + "/f";
      write(name, text);
      int offset = 1;
      int seen = 0;
      while (offset > 0) {
        String out = call("read_file", "path", root + "/" + name, "offset", (long) offset);
        seen += (int) out.lines().filter(l -> l.endsWith(line)).count();
        assertFalse(out.contains("[output cut"), out);
        var footer =
            java.util.regex.Pattern.compile("call again with offset=(\\d+)]$").matcher(out);
        offset = footer.find() ? Integer.parseInt(footer.group(1)) : 0;
      }
      assertEquals(120, seen, "path length " + length);
    }
  }

  @Test
  void searchSaysWhenItDidNotLookEverywhere() throws Exception {
    for (int i = 0; i <= WorkspaceFiles.MAX_FILES; i++) {
      write("many/f" + i, "a");
    }

    String out = call("search_files", "pattern", "zzz", "path", root);

    assertTrue(out.contains(WorkspaceFiles.INCOMPLETE), out);
  }

  @Test
  void cutsNeverSplitTheSurrogatePair() throws Exception {
    String emoji = Character.toString(0x1F600);
    String echoed = WorkspaceFiles.echo("a".repeat(59) + emoji);
    write("e.txt", "b".repeat(99) + emoji + "\n");

    String out = call("read_file", "path", root + "/e.txt");

    for (String s : List.of(echoed, out)) {
      assertTrue(s.codePoints().noneMatch(cp -> cp >= 0xD800 && cp <= 0xDFFF), s);
    }
  }

  @Test
  void theToolsAreNamedAndDescribedForTheModel() {
    assertEquals(List.of("search_files", "read_file", "replace_in_file"), registry.names());
    for (String name : registry.names()) {
      Tool tool = registry.find(name).orElseThrow();
      assertTrue(tool.description().startsWith("Use this"), name);
      assertTrue(tool.description().contains("Example: {"), name);
      assertTrue(tool.description().contains(root), name);
    }
    assertEquals(
        List.of("path", "old", "new"),
        registry.find("replace_in_file").orElseThrow().params().stream()
            .map(Tool.Param::name)
            .toList());
  }

  @Test
  void searchListsMatchesWithAbsolutePathsAndLineNumbers() throws Exception {
    write("a.txt", "x\n  timeout = 30  \ny\n");
    write("sub/b.txt", "timeout = 30\n");
    write("c.txt", "nothing\n");

    String out = call("search_files", "pattern", "timeout = 30", "path", root);

    assertEquals(
        "2 matches under "
            + root
            + " (3 files searched, 0 skipped):\n"
            + root
            + "/a.txt:2: timeout = 30\n"
            + root
            + "/sub/b.txt:1: timeout = 30",
        out);
  }

  @Test
  void searchOneFileAndSingularWording() throws Exception {
    write("a.txt", "one\n");

    String out = call("search_files", "pattern", "one", "path", root + "/a.txt");

    assertTrue(out.startsWith("1 match under " + root + "/a.txt (1 files searched"));
  }

  @Test
  void searchTreatsThePatternAsLiteralTextSoNoRegexCanHang() throws Exception {
    write("a.txt", "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa!\nx.*y\n");

    String evil = call("search_files", "pattern", "(a+)+$", "path", root);
    String dots = call("search_files", "pattern", "x.*y", "path", root);
    String wild = call("search_files", "pattern", "a.a", "path", root);

    assertTrue(evil.startsWith("0 matches"));
    assertTrue(dots.startsWith("1 match"));
    assertTrue(wild.startsWith("0 matches"));
  }

  @Test
  void searchIsCaseSensitiveAndSaysWhatToTryWhenNothingMatches() throws Exception {
    write("a.txt", "Timeout\n");

    String out = call("search_files", "pattern", "timeout", "path", root);

    assertEquals(
        "0 matches for 'timeout' under "
            + root
            + " (1 files searched, 0 skipped). The search is literal and case-sensitive; try a"
            + " shorter pattern.",
        out);
  }

  @Test
  void searchShowsAtMostTenMatchesAndSaysHowManyThereAre() throws Exception {
    write("a.txt", "hit\n".repeat(25));

    String out = call("search_files", "pattern", "hit", "path", root);

    assertTrue(out.startsWith("25 matches under"));
    assertEquals(GoodTools.MAX_MATCHES, out.lines().filter(l -> l.contains("/a.txt:")).count());
    assertTrue(
        out.endsWith(
            "[showing 10 of 25 matches; use a longer pattern or a narrower path"
                + " to see the rest]"));
  }

  @Test
  void searchCutsLongLinesAndStaysUnderTheCapWithLongPaths() throws Exception {
    String longName = "n".repeat(100);
    for (int i = 0; i < 12; i++) {
      write("d/" + longName + i + ".txt", "hit " + "z".repeat(400) + "\n");
    }

    String out = call("search_files", "pattern", "hit", "path", root);

    assertTrue(out.contains("[line cut]"));
    assertTrue(out.contains("[showing "));
    assertFalse(out.contains("z".repeat(GoodTools.MAX_LINE_CHARS + 1)));
  }

  @Test
  void searchSkipsBinaryFilesAndCountsThem() throws Exception {
    write("a.txt", "hit\n");
    Files.write(rootDir.resolve("bin.dat"), new byte[] {'h', 'i', 't', 0});

    String out = call("search_files", "pattern", "hit", "path", root);

    assertTrue(out.contains("(1 files searched, 1 skipped: over 20000 bytes or not UTF-8 text"));
  }

  @Test
  void searchRefusesAnEmptyPatternRelativeAndEscapingPaths() throws Exception {
    write("a.txt", "x\n");

    assertTrue(fail("search_files", "pattern", "", "path", root).contains("pattern is empty"));
    assertTrue(fail("search_files", "pattern", "x", "path", "a.txt").contains("is relative"));
    assertTrue(
        fail("search_files", "pattern", "x", "path", root + "/..")
            .contains("outside the workspace"));
  }

  @Test
  void searchNeverFollowsLinksOutOfTheWorkspace() throws Exception {
    Files.writeString(outside.resolve("secret.txt"), "hit secret\n");
    Files.createSymbolicLink(rootDir.resolve("dirlink"), outside);
    Files.createSymbolicLink(rootDir.resolve("filelink"), outside.resolve("secret.txt"));
    write("a.txt", "hit\n");

    String out = call("search_files", "pattern", "hit", "path", root);

    assertFalse(out.contains("secret"));
    assertTrue(out.startsWith("1 match"));
    assertTrue(
        fail("search_files", "pattern", "hit", "path", root + "/dirlink")
            .contains("symbolic link"));
  }

  @Test
  void readNumbersLinesAndOffersTheNextPage() throws Exception {
    write(
        "f.txt",
        String.join(
                "\n",
                java.util.stream.IntStream.rangeClosed(1, 100).mapToObj(i -> "line " + i).toList())
            + "\n");

    String page = call("read_file", "path", root + "/f.txt");
    String next = call("read_file", "path", root + "/f.txt", "offset", 41L, "limit", 2L);

    assertTrue(page.startsWith(root + "/f.txt lines 1-40 of 100:\n1: line 1\n"));
    assertTrue(page.endsWith("[60 more lines; call again with offset=41]"));
    assertEquals(
        root
            + "/f.txt lines 41-42 of 100:\n41: line 41\n42: line 42\n[58 more lines; call again"
            + " with offset=43]",
        next);
  }

  @Test
  void readTheLastLineHasNoFooter() throws Exception {
    write("f.txt", "a\nb\nc\n");

    String out = call("read_file", "path", root + "/f.txt", "offset", 3L, "limit", 5L);

    assertEquals(root + "/f.txt lines 3-3 of 3:\n3: c", out);
  }

  @Test
  void readEdgeValuesAreRefusedWithHint() throws Exception {
    write("f.txt", "a\nb\n");
    String p = root + "/f.txt";

    assertTrue(fail("read_file", "path", p, "offset", 0L).contains("offset must be 1 or more"));
    assertTrue(fail("read_file", "path", p, "offset", -5L).contains("got -5"));
    assertTrue(fail("read_file", "path", p, "limit", 0L).contains("limit must be 1 or more"));
    assertTrue(fail("read_file", "path", p, "limit", -1L).contains("got -1"));
    assertTrue(fail("read_file", "path", p, "offset", 3L).contains("the file has 2 lines"));
    assertTrue(fail("read_file", "path", p, "offset", Long.MAX_VALUE).contains("is past the end"));
  }

  @Test
  void readHugeLimitIsReducedAndSaidSo() throws Exception {
    write("f.txt", "a\nb\n");

    String out = call("read_file", "path", root + "/f.txt", "limit", Long.MAX_VALUE);

    assertTrue(out.contains("lines 1-2 of 2 (limit reduced to 40):"));
  }

  @Test
  void readLimitAboveTheMaximumShowsAtMostFortyLines() throws Exception {
    write("long.txt", "x\n".repeat(60));

    String out = call("read_file", "path", root + "/long.txt", "limit", 100L);

    assertTrue(out.contains("lines 1-40 of 60 (limit reduced to 40):"), out);
    assertTrue(out.endsWith("[20 more lines; call again with offset=41]"), out);
  }

  @Test
  void readAnEmptyFileSaysSo() throws Exception {
    write("e.txt", "");

    assertEquals(root + "/e.txt is empty (0 lines).", call("read_file", "path", root + "/e.txt"));
  }

  @Test
  void readHandlesCrlfCutsLongLinesAndHidesLineSeparators() throws Exception {
    write("w.txt", "one\r\ntwo" + LINE_SEPARATOR + "x\r\n" + "y".repeat(300) + "\r\n");

    String out = call("read_file", "path", root + "/w.txt");

    assertTrue(out.contains("lines 1-3 of 3"));
    assertTrue(out.contains("1: one\n2: two x\n3: " + "y".repeat(GoodTools.MAX_LINE_CHARS)));
    assertTrue(out.contains("[line cut]"));
    assertFalse(out.contains("\r"));
    assertFalse(out.contains(LINE_SEPARATOR));
  }

  @Test
  void readStopsAtTheOutputCapAndSaysWhereToContinue() throws Exception {
    write("f.txt", ("x".repeat(95) + "\n").repeat(30));

    String out = call("read_file", "path", root + "/f.txt");

    assertTrue(out.contains("more lines; call again with offset="));
    int shown = (int) out.lines().filter(l -> l.matches("\\d+: x+")).count();
    assertTrue(shown < GoodTools.MAX_LINES);
    assertTrue(out.endsWith("offset=" + (shown + 1) + "]"));
  }

  @Test
  void readRefusesBinaryOversizeRelativeAndLinkedFiles() throws Exception {
    Files.write(rootDir.resolve("b.bin"), new byte[] {(byte) 0xC3, 0x28});
    write("big.txt", "x".repeat(WorkspaceFiles.MAX_FILE_BYTES + 1));
    write("a.txt", "x\n");
    Files.createSymbolicLink(rootDir.resolve("l.txt"), rootDir.resolve("a.txt"));

    assertTrue(fail("read_file", "path", root + "/b.bin").contains("binary or not UTF-8"));
    assertTrue(fail("read_file", "path", root + "/big.txt").contains("over 20000 bytes"));
    assertTrue(fail("read_file", "path", "a.txt").contains("is relative"));
    assertTrue(fail("read_file", "path", root + "/l.txt").contains("symbolic link"));
    assertTrue(fail("read_file", "path", root).contains("not a regular file"));
  }

  @Test
  void replaceChangesExactlyOneMatchAndNothingElse() throws Exception {
    write("Config.java", "int retries = 3;\nint timeout = 30;\n");

    String out =
        call(
            "replace_in_file",
            "path",
            root + "/Config.java",
            "old",
            "timeout = 30",
            "new",
            "timeout = 60");

    assertEquals("Replaced 1 match in " + root + "/Config.java.", out);
    assertEquals(
        "int retries = 3;\nint timeout = 60;\n", Files.readString(rootDir.resolve("Config.java")));
    try (Stream<Path> list = Files.list(rootDir)) {
      assertEquals(1, list.count());
    }
  }

  @Test
  void replaceRefusesWhenOldMatchesMoreThanOnceAndCountsThem() throws Exception {
    String text = "timeout = 30\ntimeout = 30\ntimeout = 30\n";
    write("A.java", text);

    String msg =
        fail("replace_in_file", "path", root + "/A.java", "old", "timeout = 30", "new", "x");

    assertTrue(msg.startsWith("old matches 3 times in A.java (counted without overlap)"));
    assertTrue(msg.contains("Make old longer"));
    assertEquals(text, Files.readString(rootDir.resolve("A.java")));
  }

  @Test
  void replaceCountsMatchesWithoutOverlap() throws Exception {
    write("o.txt", "aaa\n");
    write("p.txt", "aaaa\n");

    call("replace_in_file", "path", root + "/o.txt", "old", "aa", "new", "X");
    String msg = fail("replace_in_file", "path", root + "/p.txt", "old", "aa", "new", "X");

    assertEquals("Xa\n", Files.readString(rootDir.resolve("o.txt")));
    assertTrue(msg.startsWith("old matches 2 times"));
    assertEquals(2, GoodTools.countMatches("aaaa", "aa"));
    assertEquals(1, GoodTools.countMatches("aaa", "aa"));
    assertEquals(0, GoodTools.countMatches("", "aa"));
  }

  @Test
  void countingAnEmptyTextIsRefusedRatherThanLoopingForever() {
    assertThrows(IllegalArgumentException.class, () -> GoodTools.countMatches("abc", ""));
    assertEquals(1, GoodTools.countMatches("aaa", "aa"));
    assertEquals(2, GoodTools.countMatches("aaaa", "aa"));
  }

  @Test
  void replaceWithNoMatchPointsAtTheSimilarLine() throws Exception {
    write("Config.java", "class C {\n  int timeout = 30;\n}\n");

    String msg =
        fail("replace_in_file", "path", root + "/Config.java", "old", "timeout=30", "new", "x");
    String none =
        fail("replace_in_file", "path", root + "/Config.java", "old", "missing", "new", "x");

    assertEquals("No match for 'timeout=30' in Config.java; line 2 has: int timeout = 30;", msg);
    assertTrue(none.contains("no line looks similar"));
    assertTrue(none.contains("read_file"));
  }

  @Test
  void replaceRefusesEmptyOldIdenticalTextAndWhitespaceOnlyHint() throws Exception {
    write("a.txt", "x\n");

    assertTrue(
        fail("replace_in_file", "path", root + "/a.txt", "old", "", "new", "y")
            .contains("old is empty"));
    assertTrue(
        fail("replace_in_file", "path", root + "/a.txt", "old", "x", "new", "x")
            .contains("identical"));
    assertTrue(
        fail("replace_in_file", "path", root + "/a.txt", "old", "  ", "new", "y")
            .contains("no line looks similar"));
  }

  @Test
  void replacePreservesCrlfAndBom() throws Exception {
    byte[] original = "﻿a = 1\r\nb = 2\r\n".getBytes(StandardCharsets.UTF_8);
    Files.write(rootDir.resolve("w.txt"), original);

    call("replace_in_file", "path", root + "/w.txt", "old", "b = 2", "new", "b = 3");

    assertEquals(
        "﻿a = 1\r\nb = 3\r\n",
        new String(Files.readAllBytes(rootDir.resolve("w.txt")), StandardCharsets.UTF_8));
  }

  @Test
  void replaceRefusesBigFilesAndEditsThatWouldMakeOneBig() throws Exception {
    write("big.txt", "x".repeat(WorkspaceFiles.MAX_FILE_BYTES + 1));
    write("edge.txt", "a" + "x".repeat(WorkspaceFiles.MAX_FILE_BYTES - 1));

    assertTrue(
        fail("replace_in_file", "path", root + "/big.txt", "old", "xx", "new", "y")
            .contains("over 20000 bytes"));
    assertTrue(
        fail("replace_in_file", "path", root + "/edge.txt", "old", "a", "new", "bb")
            .contains("longer than 20000 bytes"));
    assertEquals(
        WorkspaceFiles.MAX_FILE_BYTES, Files.readString(rootDir.resolve("edge.txt")).length());
    call("replace_in_file", "path", root + "/edge.txt", "old", "a", "new", "b");
  }

  @Test
  void replaceRefusesRelativeEscapingAndLinkedPathsAndTouchesNothingOutside() throws Exception {
    Files.writeString(outside.resolve("secret.txt"), "old\n");
    Files.createSymbolicLink(rootDir.resolve("l.txt"), outside.resolve("secret.txt"));

    assertTrue(
        fail("replace_in_file", "path", "l.txt", "old", "old", "new", "x").contains("is relative"));
    assertTrue(
        fail("replace_in_file", "path", root + "/../outside/secret.txt", "old", "old", "new", "x")
            .contains("outside the workspace"));
    assertTrue(
        fail("replace_in_file", "path", root + "/l.txt", "old", "old", "new", "x")
            .contains("symbolic link"));
    assertEquals("old\n", Files.readString(outside.resolve("secret.txt")));
  }

  @Test
  void writeFailureIsReportedAndNothingChanges() throws Exception {
    write("a.txt", "old\n");
    Path dir = rootDir;
    // Make the directory read-only so the temporary file cannot be created there.
    var perms = java.nio.file.attribute.PosixFilePermissions.fromString("r-xr-xr-x");
    Files.setPosixFilePermissions(dir, perms);
    try {
      if (Files.isWritable(dir)) {
        return; // running as a user that ignores permissions: the case cannot be built
      }
      String msg = fail("replace_in_file", "path", root + "/a.txt", "old", "old", "new", "new");
      assertTrue(msg.contains("could not be written"));
      assertEquals("old\n", Files.readString(rootDir.resolve("a.txt")));
    } finally {
      Files.setPosixFilePermissions(
          dir, java.nio.file.attribute.PosixFilePermissions.fromString("rwxr-xr-x"));
    }
  }

  @Test
  void everyResultAndErrorIsBoundedEvenForHugeEchoedInput() throws Exception {
    assertEquals(GoodTools.MAX_OUTPUT_CHARS, GoodTools.bound("z".repeat(5_000)).length());
    assertTrue(GoodTools.bound("z".repeat(5_000)).endsWith("[output cut at 900 chars]"));
    assertEquals("short", GoodTools.bound("short"));
    String huge = "q".repeat(400);
    assertTrue(fail("search_files", "pattern", huge, "path", huge).length() <= 900);
    assertTrue(
        fail("replace_in_file", "path", root + "/" + huge, "old", huge, "new", "x").length()
            <= 900);
  }
}
