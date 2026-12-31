package com.learning.agents.harness;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.learning.agents.harness.WorkspaceFiles.Kind;
import com.learning.agents.harness.WorkspaceFiles.ToolFailure;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class WorkspaceFilesTest {

  private static final String LINE_SEPARATOR = Character.toString(0x2028);

  @TempDir Path base;
  Path outside;
  Path rootDir;
  WorkspaceFiles files;

  @BeforeEach
  void setUp() throws IOException {
    rootDir = Files.createDirectory(base.resolve("root"));
    outside = Files.createDirectory(base.resolve("outside"));
    Files.writeString(outside.resolve("secret.txt"), "secret");
    Files.writeString(rootDir.resolve("a.txt"), "hello\n");
    Files.createDirectory(rootDir.resolve("sub"));
    files = new WorkspaceFiles(rootDir);
  }

  private String failure(Throwable t) {
    return t.getMessage();
  }

  @Test
  void relativePathIsRefusedWithTheAbsolutePathToUse() {
    var e = assertThrows(ToolFailure.class, () -> files.resolveAbsolute("a.txt", Kind.FILE));

    assertTrue(failure(e).contains("is relative"));
    assertTrue(failure(e).contains("absolute path that starts with " + files.root()));
    assertTrue(failure(e).contains("Try " + files.root().resolve("a.txt")));
  }

  @Test
  void relativePathThatClimbsOutGetsNoHint() {
    var e = assertThrows(ToolFailure.class, () -> files.resolveAbsolute("../x", Kind.FILE));

    assertTrue(failure(e).contains("is relative"));
    assertFalse(failure(e).contains("Try"));
  }

  @Test
  void dotDotAndOtherAbsolutePathsAreOutsideTheWorkspace() {
    for (String p :
        List.of(
            files.root() + "/../outside/secret.txt",
            outside.resolve("secret.txt").toString(),
            "/etc/passwd")) {
      var e = assertThrows(ToolFailure.class, () -> files.resolveAbsolute(p, Kind.FILE));
      assertTrue(failure(e).contains("outside the workspace"), p);
    }
  }

  @Test
  void siblingWhoseNameStartsWithTheRootNameIsOutside() throws Exception {
    Path evil = Files.createDirectory(base.resolve("root-evil"));
    Files.writeString(evil.resolve("x.txt"), "x");

    for (String p : List.of(files.root() + "-evil/x.txt", files.root() + "/../root-evil/x.txt")) {
      var e = assertThrows(ToolFailure.class, () -> files.resolveAbsolute(p, Kind.FILE));
      assertTrue(failure(e).contains("outside the workspace"), p);
    }
    var terse =
        assertThrows(
            ToolFailure.class, () -> files.resolveRelative("../root-evil/x.txt", Kind.FILE));
    assertEquals("ERR 13", failure(terse));
  }

  @Test
  void dotDotThatStaysInsideIsFine() throws Exception {
    Path p = files.resolveAbsolute(files.root() + "/sub/../a.txt", Kind.FILE);

    assertEquals(files.root().resolve("a.txt"), p);
  }

  @Test
  void symbolicLinkIsNeverFollowedEvenToFileInsideTheRoot() throws Exception {
    Files.createSymbolicLink(rootDir.resolve("link.txt"), outside.resolve("secret.txt"));
    Files.createSymbolicLink(rootDir.resolve("inside.txt"), rootDir.resolve("a.txt"));
    Files.createSymbolicLink(rootDir.resolve("dirlink"), outside);

    for (String p : List.of("link.txt", "inside.txt", "dirlink/secret.txt", "dirlink")) {
      String abs = files.root() + "/" + p;
      var e = assertThrows(ToolFailure.class, () -> files.resolveAbsolute(abs, Kind.EITHER));
      assertTrue(failure(e).contains("symbolic link"), p);
      var terse = assertThrows(ToolFailure.class, () -> files.resolveRelative(p, Kind.EITHER));
      assertEquals("ERR 13", failure(terse), p);
    }
  }

  @Test
  void rootReachedThroughLinkIsResolvedOnce() throws Exception {
    Path viaLink = Files.createSymbolicLink(base.resolve("rootlink"), rootDir);

    var through = new WorkspaceFiles(viaLink);

    assertEquals(rootDir.toRealPath(), through.root());
    assertEquals(
        through.root().resolve("a.txt"),
        through.resolveAbsolute(through.root() + "/a.txt", Kind.FILE));
  }

  @Test
  void theWrongKindAndMissingPathsAreExplained() {
    var dir =
        assertThrows(
            ToolFailure.class, () -> files.resolveAbsolute(files.root() + "/sub", Kind.FILE));
    var file =
        assertThrows(
            ToolFailure.class,
            () -> files.resolveAbsolute(files.root() + "/a.txt", Kind.DIRECTORY));

    assertTrue(failure(dir).contains("not a regular file"));
    assertTrue(failure(dir).contains("search_files"));
    assertTrue(failure(file).contains("not a directory"));
    var missing =
        assertThrows(
            ToolFailure.class, () -> files.resolveAbsolute(files.root() + "/nope", Kind.FILE));
    assertTrue(failure(missing).contains("does not exist"));
  }

  @Test
  void theTerseErrorsAreNumbers() {
    assertEquals(
        "ERR 2",
        failure(assertThrows(ToolFailure.class, () -> files.resolveRelative("nope", Kind.FILE))));
    assertEquals(
        "ERR 20",
        failure(assertThrows(ToolFailure.class, () -> files.resolveRelative("sub", Kind.FILE))));
    assertEquals(
        "ERR 13",
        failure(assertThrows(ToolFailure.class, () -> files.resolveRelative("/etc", Kind.FILE))));
    assertEquals(
        "ERR 13",
        failure(
            assertThrows(
                ToolFailure.class, () -> files.resolveRelative("../outside", Kind.EITHER))));
    assertEquals(
        "ERR 2",
        failure(assertThrows(ToolFailure.class, () -> files.resolveRelative("", Kind.FILE))));
    assertEquals(
        "ERR 2",
        failure(assertThrows(ToolFailure.class, () -> files.resolveRelative("a\0b", Kind.FILE))));
  }

  @Test
  void emptyLongAndNulPathsAreRefused() {
    var empty = assertThrows(ToolFailure.class, () -> files.resolveAbsolute("", Kind.FILE));
    var tooLong =
        assertThrows(
            ToolFailure.class,
            () ->
                files.resolveAbsolute("/" + "a".repeat(WorkspaceFiles.MAX_PATH_CHARS), Kind.FILE));
    var nul = assertThrows(ToolFailure.class, () -> files.resolveAbsolute("/a\0b", Kind.FILE));

    assertTrue(failure(empty).contains("1 to 500"));
    assertTrue(failure(tooLong).contains("1 to 500"));
    assertTrue(failure(nul).contains("not a valid file name"));
  }

  @Test
  void textIsReadStrictlyAsUtf8() throws Exception {
    Files.write(rootDir.resolve("bad.txt"), new byte[] {(byte) 0xC3, 0x28});
    Files.write(rootDir.resolve("nul.txt"), new byte[] {'a', 0, 'b'});
    Files.write(rootDir.resolve("ok.txt"), "café".getBytes(StandardCharsets.UTF_8));

    assertEquals("café", files.read(rootDir.resolve("ok.txt"), false).text());
    var bad = assertThrows(ToolFailure.class, () -> files.read(rootDir.resolve("bad.txt"), false));
    var nul = assertThrows(ToolFailure.class, () -> files.read(rootDir.resolve("nul.txt"), false));
    var terse = assertThrows(ToolFailure.class, () -> files.read(rootDir.resolve("bad.txt"), true));
    assertTrue(failure(bad).contains("binary or not UTF-8"));
    assertTrue(failure(nul).contains("binary or not UTF-8"));
    assertEquals("ERR 65", failure(terse));
  }

  @Test
  void fileJustOverTheCapIsRefusedAndOneAtTheCapIsRead() throws Exception {
    fill(rootDir.resolve("at.txt"), WorkspaceFiles.MAX_FILE_BYTES);
    fill(rootDir.resolve("over.txt"), WorkspaceFiles.MAX_FILE_BYTES + 1);

    assertEquals(
        WorkspaceFiles.MAX_FILE_BYTES,
        files.read(rootDir.resolve("at.txt"), false).text().length());
    var over =
        assertThrows(ToolFailure.class, () -> files.read(rootDir.resolve("over.txt"), false));
    var terse =
        assertThrows(ToolFailure.class, () -> files.read(rootDir.resolve("over.txt"), true));
    assertTrue(failure(over).contains("over 20000 bytes"));
    assertEquals("ERR 27", failure(terse));
  }

  private static void fill(Path file, int size) throws IOException {
    Files.writeString(file, "x".repeat(size));
  }

  @Test
  void echoRemovesLineBreaksAndCutsLongText() {
    String echoed = WorkspaceFiles.echo("a\nb\r" + LINE_SEPARATOR + "c\u0085d\te\0");

    assertEquals("a b  c d\te ", echoed);
    assertEquals(63, WorkspaceFiles.echo("x".repeat(500)).length());
    assertTrue(WorkspaceFiles.echo("x".repeat(500)).endsWith("..."));
  }

  @Test
  void walkIsSortedSkipsLinksAndStopsAtTheFileCap() throws Exception {
    Files.writeString(rootDir.resolve("sub/b.txt"), "b");
    Files.createSymbolicLink(rootDir.resolve("sub/link"), outside);
    Files.createSymbolicLink(rootDir.resolve("filelink"), outside.resolve("secret.txt"));

    var listed = files.files(files.root()).files();

    assertEquals(List.of(files.root().resolve("a.txt"), files.root().resolve("sub/b.txt")), listed);
    assertEquals(
        List.of(files.root().resolve("a.txt")), files.files(files.root().resolve("a.txt")).files());

    Path many = Files.createDirectory(rootDir.resolve("many"));
    for (int i = 0; i < WorkspaceFiles.MAX_FILES + 10; i++) {
      Files.writeString(many.resolve("f" + i), "x");
    }
    assertEquals(WorkspaceFiles.MAX_FILES, files.files(many).files().size());
    assertFalse(files.files(many).complete());
  }

  @Test
  void walkStopsAtTheDepthCap() throws Exception {
    Path dir = rootDir;
    for (int i = 0; i < WorkspaceFiles.MAX_DEPTH + 2; i++) {
      dir = Files.createDirectory(dir.resolve("d"));
    }
    Files.writeString(dir.resolve("deep.txt"), "x");

    assertFalse(files.files(files.root()).complete());
    assertFalse(files.files(files.root()).files().stream().anyMatch(p -> p.endsWith("deep.txt")));
  }

  @Test
  void anAtomicWriteReplacesTheContentKeepsPermissionsAndLeavesNoTemporaryFile() throws Exception {
    Path file = rootDir.resolve("a.txt");
    Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-r-----"));

    files.writeAtomically(file, "changed é\n");

    assertEquals("changed é\n", Files.readString(file));
    assertEquals("rw-r-----", PosixFilePermissions.toString(Files.getPosixFilePermissions(file)));
    try (Stream<Path> list = Files.list(rootDir)) {
      assertFalse(list.anyMatch(p -> p.getFileName().toString().startsWith(".edit-")));
    }
  }

  @Test
  void failedWriteLeavesNoTemporaryFile() throws Exception {
    Path file = rootDir.resolve("sub"); // a directory: the move over it fails
    Files.writeString(file.resolve("keep"), "k");

    assertThrows(IOException.class, () -> files.writeAtomically(file, "x"));

    try (Stream<Path> list = Files.list(rootDir)) {
      assertFalse(list.anyMatch(p -> p.getFileName().toString().startsWith(".edit-")));
    }
    assertEquals("k", Files.readString(file.resolve("keep")));
  }

  @Test
  void readNeverFollowsLinkEvenWhenCalledWithoutTheCheck() throws Exception {
    Path link = Files.createSymbolicLink(rootDir.resolve("l.txt"), outside.resolve("secret.txt"));

    assertThrows(ToolFailure.class, () -> files.read(link, false));
  }

  @Test
  void hugeSparseFileIsRefusedWithoutReadingItWhole() throws Exception {
    Path huge = rootDir.resolve("huge.txt");
    try (var raf = new java.io.RandomAccessFile(huge.toFile(), "rw")) {
      raf.setLength(3L * 1024 * 1024 * 1024); // sparse: no disk blocks, but too big for one array
    }

    var e = assertThrows(ToolFailure.class, () -> files.read(huge, false));
    assertTrue(failure(e).contains("is over " + WorkspaceFiles.MAX_FILE_BYTES + " bytes"));
  }

  @Test
  void writeReplacesTheFileInsteadOfWritingThroughHardLink() throws Exception {
    Path file = rootDir.resolve("h.txt");
    Files.createLink(file, outside.resolve("secret.txt"));

    files.writeAtomically(file, "changed\n");

    assertEquals("changed\n", Files.readString(file));
    assertEquals("secret", Files.readString(outside.resolve("secret.txt")));
  }

  @Test
  void utf8SizeCountsBytesNotChars() {
    assertEquals(5, WorkspaceFiles.utf8Size("aéé"));
  }
}
