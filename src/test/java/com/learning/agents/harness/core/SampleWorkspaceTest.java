package com.learning.agents.harness.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SampleWorkspaceTest {

  @Test
  void theCopyHoldsThreeSourcesTheTaskListAndTheTestFile() throws IOException {
    try (var workspace = SampleWorkspace.copy()) {
      for (String file : SampleWorkspace.FILES) {
        assertTrue(Files.isRegularFile(workspace.root().resolve(file)), file);
      }
      try (Stream<Path> sources = Files.list(workspace.root().resolve("src"))) {
        assertEquals(3, sources.count());
      }
      assertTrue(Files.readString(workspace.root().resolve("tasks.md")).contains("countWords"));
    }
  }

  @Test
  void eachCopyIsPrivateAndChangesStayInIt() throws IOException {
    try (var one = SampleWorkspace.copy();
        var two = SampleWorkspace.copy()) {
      assertNotEquals(one.root(), two.root());
      Files.writeString(one.root().resolve("tasks.md"), "changed");

      assertTrue(Files.readString(two.root().resolve("tasks.md")).contains("Tasks"));
    }
    try (var three = SampleWorkspace.copy()) {
      assertTrue(Files.readString(three.root().resolve("tasks.md")).contains("Tasks"));
    }
  }

  @Test
  void closeDeletesTheCopyEvenWithNestedFilesAndIsRepeatable() throws IOException {
    var workspace = SampleWorkspace.copy();
    Files.createDirectories(workspace.root().resolve("deep/er"));
    Files.writeString(workspace.root().resolve("deep/er/note.txt"), "x");

    workspace.close();
    workspace.close();

    assertFalse(Files.exists(workspace.root()));
  }

  @Test
  void closeRemovesTheLinkButNeverItsTarget(@TempDir Path outside) throws IOException {
    Path precious = Files.writeString(outside.resolve("precious.txt"), "keep");
    var workspace = SampleWorkspace.copy();
    try {
      Files.createSymbolicLink(workspace.root().resolve("link-to-file"), precious);
      Files.createSymbolicLink(workspace.root().resolve("link-to-dir"), outside);
    } catch (UnsupportedOperationException | IOException e) {
      workspace.close();
      Assumptions.abort("symbolic links are not available here");
    }

    workspace.close();

    assertFalse(Files.exists(workspace.root()));
    assertEquals("keep", Files.readString(precious));
  }

  @Test
  void failedCopyLeavesNothingBehind() throws IOException {
    String prefix = "harness-test-" + UUID.randomUUID() + "-";
    var files = List.of("tasks.md", "src/DoesNotExist.java");

    assertThrows(UncheckedIOException.class, () -> SampleWorkspace.copy(prefix, files));

    assertEquals(0, leftovers(prefix));
  }

  @Test
  void pathThatLeavesTheRootIsRefusedBeforeAnythingIsWritten() throws IOException {
    String prefix = "harness-test-" + UUID.randomUUID() + "-";
    Path escape = Path.of(System.getProperty("java.io.tmpdir")).resolve("harness-escape-" + prefix);

    var e =
        assertThrows(
            UncheckedIOException.class,
            () -> SampleWorkspace.copy(prefix, List.of("../harness-escape-" + prefix)));

    assertTrue(e.getMessage().contains("leaves the workspace"), e.getMessage());
    assertFalse(Files.exists(escape));
    assertEquals(0, leftovers(prefix));
  }

  @Test
  void deletingTheMissingDirectoryDoesNothing(@TempDir Path dir) {
    SampleWorkspace.deleteTree(dir.resolve("missing"));

    assertTrue(Files.isDirectory(dir));
  }

  private static long leftovers(String prefix) throws IOException {
    try (Stream<Path> entries = Files.list(Path.of(System.getProperty("java.io.tmpdir")))) {
      return entries.filter(p -> p.getFileName().toString().startsWith(prefix)).count();
    }
  }
}
