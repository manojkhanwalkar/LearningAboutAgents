package com.learning.agents.harness.core;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.List;

/**
 * A fresh, private copy of the sample workspace (a tiny Java project kept as resources under {@code
 * harness/workspace/}), so a run can change files without touching the originals or another run.
 * Close it to delete the copy; it is deleted even when copying fails half way.
 *
 * <p>Only the resources named in {@link #FILES} are copied, each by its fixed relative path and
 * each at most {@value #MAX_FILE_BYTES} bytes, into a directory this class just created. The source
 * is the class path, not a directory tree, so there is nothing to follow out of the root. Deleting
 * never follows a symbolic link: a link inside the copy (an agent can create one) is removed as a
 * link and its target is left alone.
 *
 * <p>The copy is a plain directory, not a sandbox: it protects the originals, not the rest of the
 * disk.
 */
public final class SampleWorkspace implements AutoCloseable {

  /** The files of the workspace, relative to its root: 3 sources, a task list and a test file. */
  public static final List<String> FILES =
      List.of(
          "tasks.md",
          "src/MathUtil.java",
          "src/TextUtil.java",
          "src/Inventory.java",
          "tests/Tests.java");

  /** The largest file that is copied. */
  public static final int MAX_FILE_BYTES = 20_000;

  private static final String RESOURCE_ROOT = "harness/workspace/";

  private final Path root;

  private SampleWorkspace(Path root) {
    this.root = root;
  }

  /**
   * Creates a temporary directory and copies the sample workspace into it.
   *
   * @throws UncheckedIOException if a file is missing or too large, or on any I/O error (the
   *     directory is deleted first)
   */
  public static SampleWorkspace copy() {
    return copy("harness-workspace-", FILES);
  }

  /** The copy with a chosen directory name prefix and file list, so tests can aim at failures. */
  static SampleWorkspace copy(String prefix, List<String> files) {
    Path dir;
    try {
      dir = Files.createTempDirectory(prefix);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    try {
      for (String file : files) {
        copyOne(dir, file);
      }
    } catch (IOException | RuntimeException e) {
      deleteTree(dir);
      throw e instanceof IOException io ? new UncheckedIOException(io) : (RuntimeException) e;
    }
    return new SampleWorkspace(dir);
  }

  private static void copyOne(Path dir, String file) throws IOException {
    Path target = dir.resolve(file).normalize();
    if (!target.startsWith(dir)) {
      throw new IOException("path leaves the workspace");
    }
    try (InputStream in =
        SampleWorkspace.class.getClassLoader().getResourceAsStream(RESOURCE_ROOT + file)) {
      if (in == null) {
        throw new IOException("missing workspace resource " + file);
      }
      byte[] bytes = in.readNBytes(MAX_FILE_BYTES + 1);
      if (bytes.length > MAX_FILE_BYTES) {
        throw new IOException("workspace resource over " + MAX_FILE_BYTES + " bytes: " + file);
      }
      Files.createDirectories(target.getParent());
      Files.write(target, bytes);
    }
  }

  /** Returns the root of the copy. */
  public Path root() {
    return root;
  }

  /** Deletes the copy. Safe to call twice. Never follows a symbolic link. */
  @Override
  public void close() {
    deleteTree(root);
  }

  /** Best-effort delete: a failure to delete one entry does not stop the others. */
  static void deleteTree(Path dir) {
    if (!Files.exists(dir, LinkOption.NOFOLLOW_LINKS)) {
      return;
    }
    try {
      Files.walkFileTree(
          dir,
          new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
              deleteQuietly(file);
              return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException e) {
              deleteQuietly(file);
              return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path d, IOException e) {
              deleteQuietly(d);
              return FileVisitResult.CONTINUE;
            }
          });
    } catch (IOException e) {
      // Nothing more can be done; the temp directory is left for the operating system.
    }
  }

  private static void deleteQuietly(Path path) {
    try {
      Files.deleteIfExists(path);
    } catch (IOException e) {
      // Left behind; the next entries are still deleted.
    }
  }
}
