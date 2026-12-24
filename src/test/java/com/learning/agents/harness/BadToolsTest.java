package com.learning.agents.harness;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.learning.agents.harness.WorkspaceFiles.ToolFailure;
import com.learning.agents.harness.core.ToolRegistry;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BadToolsTest {

  @TempDir Path base;
  Path outside;
  Path rootDir;
  ToolRegistry registry;

  @BeforeEach
  void setUp() throws IOException {
    rootDir = Files.createDirectory(base.resolve("root"));
    outside = Files.createDirectory(base.resolve("outside"));
    registry = BadTools.registry(new WorkspaceFiles(rootDir));
  }

  private void write(String name, String text) throws IOException {
    Path p = rootDir.resolve(name);
    Files.createDirectories(p.getParent());
    Files.writeString(p, text);
  }

  private String run(String cmd) throws Exception {
    return (String) registry.find("run").orElseThrow().handler().run(Map.of("cmd", cmd));
  }

  private String err(String cmd) {
    return assertThrows(ToolFailure.class, () -> run(cmd)).getMessage();
  }

  @Test
  void theOneToolIsGenericWithOneLineDescription() {
    var tool = registry.find("run").orElseThrow();

    assertEquals(List.of("run"), registry.names());
    assertEquals("Runs a command.", tool.description());
    assertEquals(1, tool.params().size());
    assertEquals("cmd", tool.params().get(0).name());
  }

  @Test
  void wordsSplitOnWhiteSpaceAndKeepQuotedSpaces() throws Exception {
    assertEquals(List.of("a", "b c", "d"), BadTools.words("a  \"b c\"\td"));
    assertEquals(List.of("a", ""), BadTools.words("a \"\""));
    assertEquals(List.of("ab"), BadTools.words("a\"\"b"));
    assertThrows(ToolFailure.class, () -> BadTools.words("a \"b"));
    assertThrows(ToolFailure.class, () -> BadTools.words("   "));
    assertEquals(BadTools.MAX_WORDS, BadTools.words("a ".repeat(BadTools.MAX_WORDS)).size());
    assertThrows(ToolFailure.class, () -> BadTools.words("a ".repeat(BadTools.MAX_WORDS + 1)));
  }

  @Test
  void everythingButTheFourCommandsIsErrTwo() {
    for (String cmd :
        List.of(
            "rm -rf .",
            "touch x",
            "grep -r timeout .",
            "grep timeout",
            "grep \"\" .",
            "cat",
            "cat a b",
            "ls",
            "sed a b",
            "sed \"\" b a.txt",
            "\"unterminated")) {
      assertEquals("ERR 2", err(cmd), cmd);
    }
  }

  @Test
  void shellSyntaxIsNeverInterpretedAndNothingIsStarted() throws Exception {
    write("a.txt", "x\n");

    assertEquals("ERR 2", err("cat a.txt; touch pwned"));
    assertEquals("ERR 2", err("cat $(touch pwned)"));
    assertEquals("ERR 2", err("cat `touch pwned`"));
    assertEquals("ERR 2", err("cat a.txt > pwned"));
    assertEquals("ERR 2", err("cat a.txt | cat"));
    assertFalse(Files.exists(rootDir.resolve("pwned")));
    assertFalse(Files.exists(Path.of("pwned")));
  }

  @Test
  void grepListsRelativePathsAndIsSilentWhenNothingMatches() throws Exception {
    write("config/app.properties", "timeout = 30\n");
    write("src/C.java", "x\ntimeout = 30\n");

    assertEquals(
        "config/app.properties:1:timeout = 30\nsrc/C.java:2:timeout = 30\n", run("grep timeout ."));
    assertEquals("src/C.java:2:timeout = 30\n", run("grep \"timeout = 30\" src"));
    assertEquals("src/C.java:1:x\n", run("grep x src/C.java"));
    assertEquals("", run("grep nothing ."));
  }

  @Test
  void grepOutputIsHardCappedForMemory() throws Exception {
    write("big.txt", "a\n".repeat(WorkspaceFiles.MAX_FILE_BYTES / 2));

    String out = run("grep a .");

    assertEquals(BadTools.HARD_OUTPUT_CHARS, out.length());
  }

  @Test
  void catShowsTheWholeFileAndLsListsSortedNames() throws Exception {
    write("b.txt", "one\ntwo\n");
    write("a/x.txt", "x");

    assertEquals("one\ntwo\n", run("cat b.txt"));
    assertEquals("a/\nb.txt", run("ls ."));
    assertEquals("x.txt", run("ls a"));
  }

  @Test
  void sedReplacesEveryOccurrenceSilentlyAndIsAtomic() throws Exception {
    write("a.txt", "timeout = 30\ntimeout = 30\n");

    assertEquals("", run("sed \"timeout = 30\" \"timeout = 60\" a.txt"));
    assertEquals("timeout = 60\ntimeout = 60\n", Files.readString(rootDir.resolve("a.txt")));
    assertEquals("", run("sed nothing x a.txt"));
    try (var list = Files.list(rootDir)) {
      assertEquals(1, list.count());
    }
  }

  @Test
  void sedRefusesFileThatWouldGrowOverTheCap() throws Exception {
    write("a.txt", "x".repeat(WorkspaceFiles.MAX_FILE_BYTES));

    assertEquals("ERR 27", err("sed x yy a.txt"));
    assertEquals(
        "x".repeat(WorkspaceFiles.MAX_FILE_BYTES), Files.readString(rootDir.resolve("a.txt")));
  }

  @Test
  void pathsOutsideTheWorkspaceAndLinksAreErrThirteen() throws Exception {
    Files.writeString(outside.resolve("secret.txt"), "old\n");
    Files.createSymbolicLink(rootDir.resolve("l.txt"), outside.resolve("secret.txt"));
    Files.createSymbolicLink(rootDir.resolve("d"), outside);

    for (String cmd :
        List.of(
            "cat /etc/passwd",
            "cat ../outside/secret.txt",
            "cat l.txt",
            "cat d/secret.txt",
            "grep old d",
            "grep old ..",
            "ls /",
            "sed old new l.txt",
            "sed old new ../outside/secret.txt")) {
      assertEquals("ERR 13", err(cmd), cmd);
    }
    assertEquals("old\n", Files.readString(outside.resolve("secret.txt")));
  }

  @Test
  void binaryAndOversizeFilesAreTerseErrorsAndSkippedBySearch() throws Exception {
    Files.write(rootDir.resolve("b.bin"), new byte[] {(byte) 0xC3, 0x28});
    write("big.txt", "x".repeat(WorkspaceFiles.MAX_FILE_BYTES + 1));
    write("ok.txt", "x\n");

    assertEquals("ERR 65", err("cat b.bin"));
    assertEquals("ERR 27", err("cat big.txt"));
    assertEquals("ok.txt:1:x\n", run("grep x ."));
    assertEquals("ERR 20", err("cat ."));
    assertEquals("ERR 20", err("ls ok.txt"));
  }
}
