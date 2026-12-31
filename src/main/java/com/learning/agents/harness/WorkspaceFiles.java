package com.learning.agents.harness;

import com.learning.agents.llm.PromptText;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermission;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * The only door both tool sets use to reach files. It is the safety boundary of {@link
 * ToolDesignLab}: every path a model supplies is resolved here, against one root, and refused
 * unless it stays inside it.
 *
 * <p><b>What it refuses.</b> A path that, after lexical normalisation, is not under the root
 * ({@code ..}, an absolute path elsewhere); a path with a symbolic link at any step from the root
 * down (links are never followed, for reading or writing); anything that is not a regular file (or,
 * for a directory argument, a directory); a file over {@value #MAX_FILE_BYTES} bytes; a file that
 * is not strict UTF-8 or that holds a NUL character. Reads open with {@code NOFOLLOW_LINKS}. A
 * write goes to a temporary file in the same directory and is then moved over the original in one
 * atomic step, so a reader never sees half a file; renaming never follows a link at the target.
 *
 * <p><b>What it does not defend against.</b> Another process that changes the directory tree while
 * a call runs (no tool here can create a link, so only code outside the lab could), and a hard link
 * made by such a process. No tool in this example starts a process, opens a network connection or
 * evaluates model text as code.
 */
final class WorkspaceFiles {

  /** The largest file a tool reads or writes, the same cap {@code SampleWorkspace} copies by. */
  static final int MAX_FILE_BYTES = 20_000;

  /** The most files one recursive walk collects. */
  static final int MAX_FILES = 500;

  /** The deepest directory level a walk descends to. */
  static final int MAX_DEPTH = 8;

  /** The longest path argument that is looked at. */
  static final int MAX_PATH_CHARS = 500;

  private static final int ECHO_CHARS = 60;

  private final Path root;

  /**
   * Creates the boundary around {@code dir}. The root is resolved to its real path once, so a
   * temporary directory that is itself reached through a link (such as {@code /tmp}) still works.
   *
   * @throws IOException if the directory cannot be resolved
   */
  WorkspaceFiles(Path dir) throws IOException {
    this.root = dir.toRealPath();
  }

  /** The real path of the root, the text a model must start its absolute paths with. */
  Path root() {
    return root;
  }

  /** A tool's refusal: the message goes to the model, the class name shows in the trace. */
  static final class ToolFailure extends Exception {
    private static final long serialVersionUID = 1L;

    ToolFailure(String message) {
      super(message);
    }
  }

  /** What a path must be. */
  enum Kind {
    FILE,
    DIRECTORY,
    EITHER
  }

  /** What a tool appends when a walk did not reach everything. */
  static final String INCOMPLETE =
      "[incomplete: the walk stops at "
          + MAX_FILES
          + " files and "
          + MAX_DEPTH
          + " levels; use a narrower path]";

  /**
   * The files of a walk.
   *
   * @param files the regular files, sorted
   * @param complete false when the file cap or the depth stopped the walk, so some were not listed
   */
  record Listing(List<Path> files, boolean complete) {}

  /** The text of a file, decoded strictly. */
  record Text(String text) {}

  /**
   * Returns {@code text} as safe to echo into a message: control and line-separator characters
   * become spaces and it is cut to a short length, so an argument cannot forge lines in an error.
   */
  static String echo(String text) {
    String clean = clean(text);
    return clean.length() <= ECHO_CHARS ? clean : PromptText.truncate(clean, ECHO_CHARS) + "...";
  }

  /** Replaces control characters and Unicode line separators with a space. */
  static String clean(String text) {
    return clean(text, false);
  }

  /** Like {@link #clean(String)}; with {@code keepNewlines} a line feed is kept as it is. */
  static String clean(String text, boolean keepNewlines) {
    var sb = new StringBuilder(text.length());
    text.codePoints()
        .forEach(cp -> {
          boolean bad =
              (Character.isISOControl(cp) && cp != '\t' && !(keepNewlines && cp == '\n'))
                  || cp == 0x2028
                  || cp == 0x2029
                  || cp == 0x85;
          sb.appendCodePoint(bad ? ' ' : cp);
        });
    return sb.toString();
  }

  /**
   * Resolves an <b>absolute</b> path inside the root (tool set B). A relative path is refused with
   * a message that shows the path to use.
   */
  Path resolveAbsolute(String text, Kind kind) throws ToolFailure {
    Path p = parse(text, false);
    if (!p.isAbsolute()) {
      Path hint = root.resolve(p).normalize();
      throw new ToolFailure(
          "path '"
              + echo(text)
              + "' is relative; this tool needs an absolute path that starts with "
              + root
              + (hint.startsWith(root) ? ". Try " + hint : "."));
    }
    return check(p.normalize(), text, kind, false);
  }

  /**
   * Resolves a path relative to the root (tool set A). An absolute path is refused with the bad
   * tool's terse error.
   */
  Path resolveRelative(String text, Kind kind) throws ToolFailure {
    Path p = parse(text, true);
    if (p.isAbsolute()) {
      throw new ToolFailure("ERR 13");
    }
    return check(root.resolve(p).normalize(), text, kind, true);
  }

  private static Path parse(String text, boolean terse) throws ToolFailure {
    if (terse && (text.isEmpty() || text.length() > MAX_PATH_CHARS)) {
      throw new ToolFailure("ERR 2");
    }
    if (text.isEmpty() || text.length() > MAX_PATH_CHARS) {
      throw new ToolFailure(
          "path must be 1 to " + MAX_PATH_CHARS + " characters; got " + text.length());
    }
    try {
      return Path.of(text);
    } catch (InvalidPathException e) {
      throw new ToolFailure(terse ? "ERR 2" : "path '" + echo(text) + "' is not a valid file name");
    }
  }

  private Path check(Path normalized, String text, Kind kind, boolean terse) throws ToolFailure {
    if (!normalized.startsWith(root)) {
      throw new ToolFailure(
          terse
              ? "ERR 13"
              : "path '"
                  + echo(text)
                  + "' is outside the workspace; only paths under "
                  + root
                  + " are allowed.");
    }
    Path walk = root;
    for (Path part : root.relativize(normalized)) {
      if (part.toString().isEmpty()) {
        continue;
      }
      walk = walk.resolve(part);
      if (!Files.exists(walk, LinkOption.NOFOLLOW_LINKS)) {
        throw new ToolFailure(
            terse
                ? "ERR 2"
                : "path '"
                    + echo(text)
                    + "' does not exist. Use search_files on a directory to see what is there.");
      }
      if (Files.isSymbolicLink(walk)) {
        throw new ToolFailure(
            terse
                ? "ERR 13"
                : "path '"
                    + echo(text)
                    + "' goes through a symbolic link; links are never followed.");
      }
    }
    boolean isFile = Files.isRegularFile(normalized, LinkOption.NOFOLLOW_LINKS);
    boolean isDir = Files.isDirectory(normalized, LinkOption.NOFOLLOW_LINKS);
    boolean right =
        switch (kind) {
          case FILE -> isFile;
          case DIRECTORY -> isDir;
          case EITHER -> isFile || isDir;
        };
    if (!right) {
      throw new ToolFailure(
          terse
              ? "ERR 20"
              : "path '"
                  + echo(text)
                  + "' is not a "
                  + describe(kind)
                  + "; links and special files are not used."
                  + (kind == Kind.FILE ? " To look inside a directory use search_files." : ""));
    }
    try {
      if (!normalized.toRealPath().equals(normalized)) {
        throw new ToolFailure(terse ? "ERR 13" : "path '" + echo(text) + "' is not a plain path.");
      }
    } catch (IOException e) {
      throw new ToolFailure(terse ? "ERR 5" : "path '" + echo(text) + "' could not be resolved.");
    }
    return normalized;
  }

  private static String describe(Kind kind) {
    return switch (kind) {
      case FILE -> "regular file";
      case DIRECTORY -> "directory";
      case EITHER -> "file or directory";
    };
  }

  /**
   * Reads a regular file whole and decodes it as strict UTF-8.
   *
   * @throws ToolFailure if the file is over the size cap, not UTF-8, or holds a NUL; {@code terse}
   *     picks the bad tool's error numbers
   */
  Text read(Path file, boolean terse) throws ToolFailure {
    byte[] bytes;
    try (InputStream in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
      bytes = in.readNBytes(MAX_FILE_BYTES + 1);
    } catch (IOException e) {
      throw new ToolFailure(terse ? "ERR 5" : "the file could not be read.");
    }
    if (bytes.length > MAX_FILE_BYTES) {
      throw new ToolFailure(
          terse
              ? "ERR 27"
              : "the file is over "
                  + MAX_FILE_BYTES
                  + " bytes, more than this tool reads, searches or edits.");
    }
    try {
      String text =
          StandardCharsets.UTF_8
              .newDecoder()
              .onMalformedInput(CodingErrorAction.REPORT)
              .onUnmappableCharacter(CodingErrorAction.REPORT)
              .decode(ByteBuffer.wrap(bytes))
              .toString();
      if (text.indexOf('\0') >= 0) {
        throw new CharacterCodingException();
      }
      return new Text(text);
    } catch (CharacterCodingException e) {
      throw new ToolFailure(
          terse
              ? "ERR 65"
              : "the file is binary or not UTF-8 text; this tool only handles UTF-8 text files.");
    }
  }

  /**
   * Lists the regular files at or under {@code start}, sorted, never following links. At most
   * {@value #MAX_FILES} files and {@value #MAX_DEPTH} levels are visited; {@link
   * Listing#complete()} is false when that cut the walk short.
   */
  Listing files(Path start) throws ToolFailure {
    if (Files.isRegularFile(start, LinkOption.NOFOLLOW_LINKS)) {
      return new Listing(List.of(start), true);
    }
    var found = new ArrayList<Path>();
    boolean[] complete = {true};
    try {
      Files.walkFileTree(
          start,
          EnumSet.noneOf(java.nio.file.FileVisitOption.class),
          MAX_DEPTH,
          new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
              if (attrs.isDirectory()) { // a directory at the depth limit: not entered
                complete[0] = false;
              } else if (attrs.isRegularFile()) {
                if (found.size() >= MAX_FILES) {
                  complete[0] = false;
                  return FileVisitResult.TERMINATE;
                }
                found.add(file);
              }
              return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException e) {
              return FileVisitResult.CONTINUE;
            }
          });
    } catch (IOException e) {
      throw new ToolFailure("the directory could not be listed.");
    }
    Collections.sort(found);
    return new Listing(found, complete[0]);
  }

  /**
   * Replaces the file's content atomically: writes a temporary file in the same directory, copies
   * the permissions, and moves it over the original. The temporary file is deleted on any failure.
   */
  void writeAtomically(Path file, String content) throws IOException {
    byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
    Path tmp = Files.createTempFile(file.getParent(), ".edit-", ".tmp");
    try {
      Files.write(tmp, bytes);
      try {
        Set<PosixFilePermission> perms =
            Files.getPosixFilePermissions(file, LinkOption.NOFOLLOW_LINKS);
        Files.setPosixFilePermissions(tmp, perms);
      } catch (UnsupportedOperationException e) {
        // Not a POSIX file system: keep the temporary file's default permissions.
      }
      try {
        Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE);
      } catch (AtomicMoveNotSupportedException e) {
        throw new IOException("this file system cannot replace a file atomically", e);
      }
    } finally {
      Files.deleteIfExists(tmp);
    }
  }

  /** Returns the number of bytes {@code text} takes as UTF-8. */
  static int utf8Size(String text) {
    return text.getBytes(StandardCharsets.UTF_8).length;
  }
}
