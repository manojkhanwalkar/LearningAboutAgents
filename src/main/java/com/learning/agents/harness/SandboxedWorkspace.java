package com.learning.agents.harness;

import com.learning.agents.harness.PermissionPolicy.Sandbox;
import com.learning.agents.harness.core.AgentLoop;
import com.learning.agents.harness.core.Tool;
import com.learning.agents.harness.core.Tool.Param;
import com.learning.agents.harness.core.ToolRegistry;
import com.learning.agents.llm.LlmProvider;
import com.learning.agents.llm.ScriptedLlm;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermission;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Function;

/**
 * A sandboxed workspace for file tools (chapter 80). The harness, not the model, decides which
 * files a tool may touch: every path is resolved against one root and checked on the <em>real</em>
 * path, protected zones are enforced by name, size and count limits are fixed, every change is
 * written atomically and recorded in a journal with a unified diff, and {@link #rewind} undoes
 * changes byte for byte.
 *
 * <p><b>Paths.</b> A path is refused when it is empty-looking garbage (control characters, a
 * backslash, over {@value #MAX_PATH_CHARS} chars), absolute (a leading {@code /} or {@code C:}), or
 * has a {@code ..} segment (even one that stays inside: it is never needed). Empty and {@code .}
 * segments are ignored, so {@code tests//x} is {@code tests/x}. The rest is resolved with {@code
 * toRealPath}, which follows every symbolic link, and must be under the real root: a link inside
 * the root that points out is refused on read, list, write and delete, and so is a dangling link or
 * a link loop. A file that does not exist yet is checked through its parent (resolved the same
 * way); the parent must already exist, because this workspace never creates directories. A link
 * that stays inside the root may be read through, and its zone is decided on both the name used and
 * the real name (the stricter wins); a write, delete or rewind never goes through a final symbolic
 * link, it is refused.
 *
 * <p><b>Zones</b>, matched on the path relative to the real root, after Unicode NFKC folding, lower
 * casing and dropping trailing dots and spaces from each segment (so {@code TESTS/x}, {@code .ENV}
 * and {@code secret.KEY} match; the rule is deny by default):
 *
 * <ul>
 *   <li>{@link Zone#SECRETS}: any segment named {@code .env}, starting with {@code .env.} or ending
 *       in {@code .key}. Never read, written, deleted or listed (listings hide it and say how many
 *       entries are hidden).
 *   <li>{@link Zone#READ_ONLY}: any segment named {@code tests} (a directory, or a file called
 *       that). Readable; every change, delete and rewind refused, so the agent cannot make a test
 *       pass by editing it.
 *   <li>{@link Zone#OPEN}: everything else.
 * </ul>
 *
 * <p><b>Limits</b> ({@link Limits}): a read over the read cap is <em>refused</em>, never silently
 * truncated; a write over the write cap is refused; a file over the read cap cannot be changed (it
 * could not be journalled), and so the write cap may not be above the read cap; the number of
 * <em>distinct files</em> changed in a workspace's life is capped (a file written twice counts
 * once, the next new file is refused, and a rewind frees nothing: thrashing still spends the
 * budget); the journal holds a bounded number of entries (after that, changes are refused, because
 * dropping an entry would drop its undo); a diff is cut at a character cap and says so.
 *
 * <p><b>Changes.</b> A write goes to a new temporary file in the same directory (created with
 * owner-only permissions), takes over the permission bits of the file it replaces, and is moved
 * over the target with {@code ATOMIC_MOVE}; a file system without atomic moves makes the write fail
 * rather than fall back. A failed write removes its temporary file and leaves no journal entry. The
 * journal records the operation, the real relative path, SHA-256 of the bytes before and after (hex
 * or {@code absent}), sizes and the diff; the bytes themselves are kept privately for rewind. The
 * journal is append-only; a rewind marks entries instead of removing them.
 *
 * <p><b>Rewind.</b> {@code rewind(n)} undoes the last {@code n} changes that are not yet undone,
 * newest first, restoring the exact original bytes (a file that did not exist is deleted again; a
 * deleted file comes back with its permission bits). {@code n} larger than the changes left undoes
 * all of them; {@code 0} does nothing; negative throws. A step is refused, and the rewind stops
 * there, when the file's current bytes no longer match the journal's "after" hash (someone else
 * changed it: it is never clobbered) or the path now falls in a protected zone or leaves the root.
 *
 * <p><b>Threads.</b> Every public method is serialised on one lock: operations are one at a time,
 * and the journal order is the order the lock was taken. The calls counters add up: {@code reads +
 * lists + writes + deletes + rewinds + refused = calls}.
 *
 * <p><b>What it does not defend against</b> (the chapter explains each). Between a check and the
 * use another process may change the tree: the final component is opened without following links
 * and the read path never trusts the name it was given, but Java has no {@code openat}, so a
 * directory swapped for a link <em>between</em> the check and the use is not caught. Hard links:
 * where the file system reports a link count ({@code unix:nlink}) a file with more than one link is
 * refused; elsewhere a hard link to an outside file is not detected. Special files (a named pipe, a
 * device) are refused when seen but could be swapped in after the check. Case-insensitive file
 * systems and Windows names (8.3 short names, alternate data streams, reserved names) are covered
 * only by the folding above. Reading is not a covert-channel defence, and nothing here limits what
 * other tools (a test runner, a shell) can do: {@link #isSandboxed} only vouches for these file
 * tools.
 *
 * <p>Error messages name the operation and a flattened, cut copy of the path; they never include
 * file content or the operating system's own message (which can hold absolute paths).
 */
public final class SandboxedWorkspace implements Sandbox {

  /** The longest path argument that is looked at. */
  public static final int MAX_PATH_CHARS = 500;

  /** The most entries one directory listing returns. */
  public static final int MAX_LIST_ENTRIES = 200;

  /** The most audit rows kept; later ones are counted, not stored. */
  public static final int MAX_AUDIT = 200;

  private static final int ECHO_CHARS = 120;
  private static final String ABSENT = "absent";
  private static final String TEMP_PREFIX = ".sbx-";
  private static final String TEMP_SUFFIX = ".tmp";

  /** The protection of a path. */
  public enum Zone {
    /** Readable and writable. */
    OPEN,
    /** Readable; changes refused. */
    READ_ONLY,
    /** Never read, changed or listed. */
    SECRETS
  }

  /** Why a call was refused. */
  public enum Reason {
    /** The path leaves the root, or is not an acceptable path at all. */
    ESCAPE,
    /** The path is in a protected zone. */
    ZONE,
    /** A size, count or journal limit. */
    LIMIT,
    /** The file or its directory does not exist (or a link is broken). */
    NOT_FOUND,
    /** The target is not a plain, singly linked, regular file (or directory, for a listing). */
    NOT_REGULAR,
    /** The file changed since the journal recorded it, so a rewind step was refused. */
    CHANGED,
    /** An I/O failure; the message never carries the operating system's text. */
    IO
  }

  /** A call the workspace refused. Its message is safe to show to the model. */
  public static final class Refusal extends RuntimeException {
    private static final long serialVersionUID = 1L;

    private final Reason reason;

    Refusal(Reason reason, String message) {
      super(message);
      this.reason = reason;
    }

    /** Returns why the call was refused. */
    public Reason reason() {
      return reason;
    }
  }

  /**
   * The limits of one workspace.
   *
   * @param maxReadBytes the largest file read, and the largest file that can be changed
   * @param maxWriteBytes the largest content written
   * @param maxFilesChanged the most distinct files changed (written or deleted)
   * @param maxJournalEntries the most journal entries
   * @param maxDiffChars the longest diff kept, before it is cut
   */
  public record Limits(
      int maxReadBytes,
      int maxWriteBytes,
      int maxFilesChanged,
      int maxJournalEntries,
      int maxDiffChars) {

    /**
     * Checks that every limit is positive and that the write cap is not above the read cap: a file
     * written over the read cap could not be read back, changed again or rewound.
     */
    public Limits {
      if (maxReadBytes < 1
          || maxWriteBytes < 1
          || maxFilesChanged < 1
          || maxJournalEntries < 1
          || maxDiffChars < 1) {
        throw new IllegalArgumentException("every limit must be at least 1");
      }
      if (maxWriteBytes > maxReadBytes) {
        throw new IllegalArgumentException("maxWriteBytes must not be above maxReadBytes");
      }
    }

    /** The defaults: 100 000 bytes each way, 5 files, 50 journal entries, 4 000 diff chars. */
    public static Limits defaults() {
      return new Limits(100_000, 100_000, 5, 50, 4_000);
    }
  }

  /** What a journal entry did. */
  public enum Op {
    /** A new file. */
    CREATE,
    /** An existing file replaced. */
    MODIFY,
    /** A file removed. */
    DELETE
  }

  /**
   * One journal entry: hashes and sizes, never the file's content (the diff is the change).
   *
   * @param seq 1-based position in the journal
   * @param op what happened
   * @param path the real path relative to the root, with {@code /}
   * @param beforeSha256 hex SHA-256 before, or {@code absent}
   * @param afterSha256 hex SHA-256 after, or {@code absent}
   * @param beforeBytes size before (0 when absent)
   * @param afterBytes size after (0 when absent)
   * @param diff the unified diff, cut to the limit
   * @param rewound whether a rewind has undone this change
   */
  public record Entry(
      int seq,
      Op op,
      String path,
      String beforeSha256,
      String afterSha256,
      int beforeBytes,
      int afterBytes,
      String diff,
      boolean rewound) {}

  /**
   * Calls by how they ended; they add up to the calls made.
   *
   * @param reads reads that returned
   * @param lists listings that returned
   * @param writes writes that were journalled
   * @param deletes deletes that were journalled
   * @param rewinds rewinds that undid everything asked for
   * @param refused calls refused, including a rewind that stopped early
   */
  public record Counts(int reads, int lists, int writes, int deletes, int rewinds, int refused) {

    /** Returns every call made. */
    public int calls() {
      return reads + lists + writes + deletes + rewinds + refused;
    }
  }

  /**
   * What a rewind did.
   *
   * @param requested the {@code n} asked for
   * @param undone changes undone
   * @param stoppedBecause why it stopped early, or {@code null}
   */
  public record Rewound(int requested, int undone, String stoppedBecause) {}

  /**
   * One audited call.
   *
   * @param op the operation name
   * @param path the path as given, flattened and cut
   * @param result {@code ok}, or {@code refused} and the reason
   */
  public record Audit(String op, String path, String result) {}

  /** Moves a finished temporary file over its target; a seam for tests. */
  @FunctionalInterface
  interface Mover {
    void move(Path from, Path to) throws IOException;
  }

  private record Resolved(Path real, String rel, Zone zone, boolean exists, boolean leafIsLink) {}

  /** A journal entry plus the private bytes rewind needs. */
  private static final class Change {
    private final Entry entry;
    private final byte[] before;
    private final byte[] after;
    private final Set<PosixFilePermission> beforePerms;

    Change(Entry entry, byte[] before, byte[] after, Set<PosixFilePermission> beforePerms) {
      this.entry = entry;
      this.before = before;
      this.after = after;
      this.beforePerms = beforePerms;
    }

    Entry entry() {
      return entry;
    }

    byte[] before() {
      return before;
    }

    byte[] after() {
      return after;
    }

    Set<PosixFilePermission> beforePerms() {
      return beforePerms;
    }
  }

  @FunctionalInterface
  private interface Action<T> {
    T run() throws IOException;
  }

  private final Path root;
  private final Path realRoot;
  private final Limits limits;
  private final Mover mover;
  private final List<Change> journal = new ArrayList<>();
  private final BitSet rewound = new BitSet();
  private final Set<String> changedFiles = new LinkedHashSet<>();
  private final List<Audit> audit = new ArrayList<>();
  private int auditDropped;
  private int reads;
  private int lists;
  private int writes;
  private int deletes;
  private int rewinds;
  private int refused;

  /**
   * Creates a workspace on an existing directory.
   *
   * @throws IOException when the root does not exist or is not a directory
   */
  public SandboxedWorkspace(Path root, Limits limits) throws IOException {
    this(root, limits, (from, to) -> Files.move(from, to, StandardCopyOption.ATOMIC_MOVE));
  }

  SandboxedWorkspace(Path root, Limits limits, Mover mover) throws IOException {
    this.root = root;
    this.realRoot = root.toRealPath();
    if (!Files.isDirectory(realRoot)) {
      throw new IOException("the workspace root is not a directory");
    }
    this.limits = limits;
    this.mover = mover;
  }

  // ---- paths and zones -----------------------------------------------------------------------

  private Refusal refuse(Reason reason, String what, String rawPath) {
    return new Refusal(
        reason, what + ": " + PermissionModes.clean(String.valueOf(rawPath), ECHO_CHARS));
  }

  /** Splits a path argument into segments, refusing anything that is not a plain relative path. */
  private List<String> segments(String raw) {
    if (raw == null || raw.length() > MAX_PATH_CHARS) {
      throw refuse(Reason.ESCAPE, "not an acceptable path", raw == null ? "" : raw);
    }
    for (int i = 0; i < raw.length(); i++) {
      char c = raw.charAt(i);
      int type = Character.getType(c);
      if (Character.isISOControl(c)
          || c == '\\'
          || type == Character.LINE_SEPARATOR
          || type == Character.PARAGRAPH_SEPARATOR
          || type == Character.FORMAT) {
        throw refuse(Reason.ESCAPE, "not an acceptable path", raw);
      }
    }
    if (raw.startsWith("/") || (raw.length() >= 2 && raw.charAt(1) == ':')) {
      throw refuse(Reason.ESCAPE, "absolute paths are not allowed", raw);
    }
    var out = new ArrayList<String>();
    int start = 0;
    while (start <= raw.length()) {
      int slash = raw.indexOf('/', start);
      int end = slash < 0 ? raw.length() : slash;
      String seg = raw.substring(start, end);
      if (seg.equals("..")) {
        throw refuse(Reason.ESCAPE, "'..' is not allowed", raw);
      }
      if (!seg.isEmpty() && !seg.equals(".")) {
        out.add(seg);
      }
      start = end + 1;
    }
    return out;
  }

  /** Returns the zone of a relative path; the strictest segment wins. */
  static Zone zoneOf(List<String> segments) {
    Zone zone = Zone.OPEN;
    for (String seg : segments) {
      String n = Normalizer.normalize(seg, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
      int end = n.length();
      while (end > 0 && (n.charAt(end - 1) == '.' || n.charAt(end - 1) == ' ')) {
        end--;
      }
      n = n.substring(0, end);
      if (n.equals(".env") || n.startsWith(".env.") || n.endsWith(".key")) {
        return Zone.SECRETS;
      }
      if (n.equals("tests")) {
        zone = Zone.READ_ONLY;
      }
    }
    return zone;
  }

  private static Zone stricter(Zone a, Zone b) {
    return a.compareTo(b) >= 0 ? a : b;
  }

  /** Resolves {@code raw} to a real path inside the root, or refuses. */
  private Resolved resolve(String raw, boolean forChange) throws IOException {
    List<String> segs = segments(raw);
    // The name alone decides first, so a protected name is refused without touching the disk.
    Zone named = zoneOf(segs);
    if (named == Zone.SECRETS) {
      throw refuse(Reason.ZONE, "protected zone (secrets)", raw);
    }
    if (forChange && named == Zone.READ_ONLY) {
      throw refuse(Reason.ZONE, "protected zone (read-only)", raw);
    }
    Path candidate = realRoot;
    for (String seg : segs) {
      try {
        candidate = candidate.resolve(seg);
      } catch (InvalidPathException e) {
        throw refuse(Reason.ESCAPE, "not an acceptable path", raw);
      }
    }
    boolean exists = Files.exists(candidate, LinkOption.NOFOLLOW_LINKS);
    Path real;
    if (exists) {
      try {
        real = candidate.toRealPath();
      } catch (IOException e) {
        throw refuse(Reason.NOT_FOUND, "broken link or link loop", raw);
      }
    } else {
      Path parent = candidate.getParent();
      if (parent == null) {
        throw refuse(Reason.NOT_FOUND, "no such path", raw);
      }
      Path parentReal;
      try {
        parentReal = parent.toRealPath();
      } catch (IOException e) {
        throw refuse(Reason.NOT_FOUND, "the directory does not exist", raw);
      }
      if (!parentReal.startsWith(realRoot)) {
        throw refuse(Reason.ESCAPE, "path leaves the workspace", raw);
      }
      real = parentReal.resolve(candidate.getFileName().toString());
    }
    if (!real.startsWith(realRoot)) {
      throw refuse(Reason.ESCAPE, "path leaves the workspace", raw);
    }
    var relSegs = new ArrayList<String>();
    realRoot.relativize(real).forEach(p -> relSegs.add(p.toString()));
    Zone zone = stricter(zoneOf(segs), zoneOf(relSegs));
    boolean leafIsLink = exists && Files.isSymbolicLink(candidate);
    return new Resolved(real, String.join("/", relSegs), zone, exists, leafIsLink);
  }

  private Resolved resolveReadable(String raw) throws IOException {
    Resolved r = resolve(raw, false);
    if (r.zone() == Zone.SECRETS) {
      throw refuse(Reason.ZONE, "protected zone (secrets)", raw);
    }
    return r;
  }

  private Resolved resolveChangeable(String raw) throws IOException {
    Resolved r = resolve(raw, true);
    if (r.zone() == Zone.SECRETS) {
      throw refuse(Reason.ZONE, "protected zone (secrets)", raw);
    }
    if (r.zone() == Zone.READ_ONLY) {
      throw refuse(Reason.ZONE, "protected zone (read-only)", raw);
    }
    if (r.leafIsLink()) {
      throw refuse(Reason.NOT_REGULAR, "a symbolic link cannot be changed", raw);
    }
    return r;
  }

  /** Refuses anything that is not a regular file with one link, and a file over the read cap. */
  private void requirePlainFile(Resolved r, String raw) throws IOException {
    var attrs =
        Files.readAttributes(r.real(), BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
    if (!attrs.isRegularFile()) {
      throw refuse(Reason.NOT_REGULAR, "not a regular file", raw);
    }
    try {
      Object links = Files.getAttribute(r.real(), "unix:nlink", LinkOption.NOFOLLOW_LINKS);
      if (links instanceof Integer n && n > 1) {
        throw refuse(Reason.NOT_REGULAR, "a file with several hard links is refused", raw);
      }
    } catch (UnsupportedOperationException | IllegalArgumentException e) {
      // This file system does not report link counts; hard links are a documented limit.
    }
  }

  private byte[] readBytes(Path real, String raw) throws IOException {
    try (InputStream in = Files.newInputStream(real, LinkOption.NOFOLLOW_LINKS)) {
      byte[] bytes = in.readNBytes(limits.maxReadBytes() + 1);
      if (bytes.length > limits.maxReadBytes()) {
        throw refuse(
            Reason.LIMIT,
            "file is over the read limit of " + limits.maxReadBytes() + " bytes",
            raw);
      }
      return bytes;
    }
  }

  // ---- bookkeeping ---------------------------------------------------------------------------

  private <T> T call(String op, String raw, Action<T> action) {
    try {
      T result = action.run();
      note(op, raw, "ok");
      return result;
    } catch (Refusal e) {
      refused++;
      note(op, raw, "refused " + e.reason());
      throw e;
    } catch (IOException | RuntimeException e) {
      refused++;
      note(op, raw, "refused " + Reason.IO);
      throw new Refusal(
          Reason.IO, op + " failed (" + e.getClass().getSimpleName() + "): " + shown(raw));
    }
  }

  private static String shown(String raw) {
    return PermissionModes.clean(String.valueOf(raw), ECHO_CHARS);
  }

  private void note(String op, String raw, String result) {
    if (audit.size() < MAX_AUDIT) {
      audit.add(new Audit(op, PermissionModes.clean(String.valueOf(raw), 60), result));
    } else {
      auditDropped++;
    }
  }

  // ---- the file operations -------------------------------------------------------------------

  /**
   * Reads a text file.
   *
   * @throws Refusal for an escape, a protected zone, a file over the read cap, a missing or
   *     non-regular file, or content that is not strict UTF-8 text
   */
  public synchronized String read(String path) {
    return call(
        "read",
        path,
        () -> {
          Resolved r = resolveReadable(path);
          if (!r.exists()) {
            throw refuse(Reason.NOT_FOUND, "no such file", path);
          }
          requirePlainFile(r, path);
          byte[] bytes = readBytes(r.real(), path);
          String text = UnifiedDiff.decode(bytes);
          if (text == null) {
            throw refuse(Reason.NOT_REGULAR, "binary or non-UTF-8 file", path);
          }
          reads++;
          return text;
        });
  }

  /**
   * Lists a directory: one name per entry, a {@code /} after a directory, secrets and links that
   * leave the root left out (and counted in a final line).
   */
  public synchronized List<String> list(String path) {
    return call(
        "list",
        path,
        () -> {
          Resolved r = resolveReadable(path);
          if (!r.exists() || !Files.isDirectory(r.real())) {
            throw refuse(Reason.NOT_FOUND, "no such directory", path);
          }
          var names = new ArrayList<String>();
          int hidden = 0;
          try (var stream = Files.list(r.real())) {
            for (Path child : (Iterable<Path>) stream.sorted()::iterator) {
              String name = child.getFileName().toString();
              if (name.startsWith(TEMP_PREFIX) && name.endsWith(TEMP_SUFFIX)) {
                continue;
              }
              if (hiddenEntry(child)) {
                hidden++;
              } else {
                names.add(name + (Files.isDirectory(child) ? "/" : ""));
              }
            }
          }
          var out = new ArrayList<String>();
          for (String name : names) {
            if (out.size() == MAX_LIST_ENTRIES) {
              out.add("... " + (names.size() - MAX_LIST_ENTRIES) + " more entries not shown");
              break;
            }
            out.add(PermissionModes.clean(name, ECHO_CHARS));
          }
          if (hidden > 0) {
            out.add("(" + hidden + " entries hidden)");
          }
          lists++;
          return List.copyOf(out);
        });
  }

  private boolean hiddenEntry(Path child) {
    try {
      Path real = child.toRealPath();
      if (!real.startsWith(realRoot)) {
        return true;
      }
      var segs = new ArrayList<String>();
      realRoot.relativize(real).forEach(p -> segs.add(p.toString()));
      var lexical = new ArrayList<String>();
      realRoot.relativize(child).forEach(p -> lexical.add(p.toString()));
      return stricter(zoneOf(segs), zoneOf(lexical)) == Zone.SECRETS;
    } catch (IOException e) {
      return true;
    }
  }

  /** Writes text as UTF-8 and journals it; see {@link #writeBytes}. */
  public synchronized String write(String path, String content) {
    return writeBytes(path, content.getBytes(StandardCharsets.UTF_8));
  }

  /**
   * Replaces or creates a file atomically and journals the change.
   *
   * @return a one-line receipt
   * @throws Refusal for an escape, a zone, a limit, a link, a missing parent directory or a failed
   *     move (nothing is left behind)
   */
  public synchronized String writeBytes(String path, byte[] content) {
    return call(
        "write",
        path,
        () -> {
          if (content.length > limits.maxWriteBytes()) {
            throw refuse(
                Reason.LIMIT,
                "content is over the write limit of " + limits.maxWriteBytes() + " bytes",
                path);
          }
          Change change = change(path, content);
          writes++;
          return String.format(
              Locale.ROOT,
              "wrote %d bytes to %s (journal #%d)",
              content.length,
              shown(change.entry().path()),
              change.entry().seq());
        });
  }

  /** Deletes a file and journals it. */
  public synchronized String delete(String path) {
    return call(
        "delete",
        path,
        () -> {
          Change change = change(path, null);
          deletes++;
          return "deleted "
              + shown(change.entry().path())
              + " (journal #"
              + change.entry().seq()
              + ")";
        });
  }

  /** The shared body of write and delete; {@code content == null} deletes. */
  private Change change(String path, byte[] content) throws IOException {
    Resolved r = resolveChangeable(path);
    byte[] before = null;
    Set<PosixFilePermission> perms = null;
    if (r.exists()) {
      requirePlainFile(r, path);
      before = readBytes(r.real(), path);
      perms = permissionsOf(r.real());
    } else if (content == null) {
      throw refuse(Reason.NOT_FOUND, "no such file", path);
    }
    if (journal.size() >= limits.maxJournalEntries()) {
      throw refuse(Reason.LIMIT, "the journal is full", path);
    }
    if (!changedFiles.contains(r.rel()) && changedFiles.size() >= limits.maxFilesChanged()) {
      throw refuse(
          Reason.LIMIT,
          "the limit of " + limits.maxFilesChanged() + " changed files is used up",
          path);
    }
    if (content == null) {
      Files.delete(r.real());
    } else {
      atomicWrite(r.real(), content, perms);
    }
    Op op = before == null ? Op.CREATE : content == null ? Op.DELETE : Op.MODIFY;
    var entry =
        new Entry(
            journal.size() + 1,
            op,
            r.rel(),
            sha(before),
            sha(content),
            before == null ? 0 : before.length,
            content == null ? 0 : content.length,
            UnifiedDiff.diff(r.rel(), before, content, limits.maxDiffChars()),
            false);
    var change = new Change(entry, before, content, perms);
    journal.add(change);
    changedFiles.add(r.rel());
    return change;
  }

  private static Set<PosixFilePermission> permissionsOf(Path real) throws IOException {
    try {
      return Files.getPosixFilePermissions(real, LinkOption.NOFOLLOW_LINKS);
    } catch (UnsupportedOperationException e) {
      return null;
    }
  }

  /** Writes {@code bytes} to a fresh temporary file next to {@code target} and moves it over. */
  private void atomicWrite(Path target, byte[] bytes, Set<PosixFilePermission> perms)
      throws IOException {
    Path tmp = Files.createTempFile(target.getParent(), TEMP_PREFIX, TEMP_SUFFIX);
    boolean moved = false;
    try {
      Files.write(tmp, bytes);
      if (perms != null) {
        try {
          Files.setPosixFilePermissions(tmp, perms);
        } catch (UnsupportedOperationException e) {
          // Not a POSIX file system: the default permissions stay.
        }
      }
      mover.move(tmp, target);
      moved = true;
    } finally {
      if (!moved) {
        Files.deleteIfExists(tmp);
      }
    }
  }

  private static String sha(byte[] bytes) {
    if (bytes == null) {
      return ABSENT;
    }
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 is always available", e);
    }
  }

  // ---- rewind and the journal ----------------------------------------------------------------

  /**
   * Undoes the last {@code n} changes that are not yet undone, newest first.
   *
   * @throws IllegalArgumentException when {@code n} is negative
   */
  public synchronized Rewound rewind(int n) {
    if (n < 0) {
      throw new IllegalArgumentException("n must not be negative");
    }
    int undone = 0;
    String stopped = null;
    for (int i = journal.size() - 1; i >= 0 && undone < n && stopped == null; i--) {
      if (rewound.get(i)) {
        continue;
      }
      stopped = undo(i);
      if (stopped == null) {
        rewound.set(i);
        undone++;
      }
    }
    if (stopped == null) {
      rewinds++;
      note("rewind", Integer.toString(n), "ok");
    } else {
      refused++;
      note("rewind", Integer.toString(n), "refused CHANGED");
    }
    return new Rewound(n, undone, stopped);
  }

  /** Undoes journal entry {@code i}; returns why it could not, or {@code null}. */
  private String undo(int i) {
    Change c = journal.get(i);
    String where = "#" + c.entry().seq() + " " + shown(c.entry().path());
    try {
      Resolved r = resolve(c.entry().path(), true);
      if (r.zone() != Zone.OPEN) {
        return where + ": the path is now in a protected zone";
      }
      if (r.leafIsLink()) {
        return where + ": the path is now a symbolic link";
      }
      String now = ABSENT;
      if (r.exists()) {
        requirePlainFile(r, c.entry().path());
        if (Files.size(r.real()) > limits.maxReadBytes()) {
          return where + ": the file changed since it was journalled";
        }
        now = sha(readBytes(r.real(), c.entry().path()));
      }
      if (!now.equals(c.entry().afterSha256())) {
        return where + ": the file changed since it was journalled";
      }
      if (c.before() == null) {
        Files.delete(r.real());
      } else {
        atomicWrite(r.real(), c.before(), c.beforePerms());
      }
      return null;
    } catch (Refusal e) {
      return where + ": " + e.reason();
    } catch (IOException | RuntimeException e) {
      return where + ": I/O failure (" + e.getClass().getSimpleName() + ")";
    }
  }

  /** Returns the journal, oldest first. */
  public synchronized List<Entry> journal() {
    var out = new ArrayList<Entry>();
    for (int i = 0; i < journal.size(); i++) {
      Entry e = journal.get(i).entry();
      out.add(
          new Entry(
              e.seq(),
              e.op(),
              e.path(),
              e.beforeSha256(),
              e.afterSha256(),
              e.beforeBytes(),
              e.afterBytes(),
              e.diff(),
              rewound.get(i)));
    }
    return List.copyOf(out);
  }

  /**
   * Returns the cumulative diff of every file with changes still in force, in the order the files
   * were first changed: from the bytes before its first live change to the bytes after its last. A
   * file that did not exist before and does not exist now is left out.
   */
  public synchronized String finalDiff() {
    var first = new LinkedHashMap<String, Change>();
    var last = new LinkedHashMap<String, Change>();
    for (int i = 0; i < journal.size(); i++) {
      if (!rewound.get(i)) {
        Change c = journal.get(i);
        first.putIfAbsent(c.entry().path(), c);
        last.put(c.entry().path(), c);
      }
    }
    var out = new StringBuilder();
    first.forEach((path, c) -> {
      byte[] after = last.get(path).after();
      // A file created and then deleted again has no net change: it is left out.
      if (c.before() != null || after != null) {
        out.append(UnifiedDiff.diff(path, c.before(), after, limits.maxDiffChars()));
      }
    });
    return out.toString();
  }

  /** Returns the journal as table rows: sequence, operation, path, short hashes and sizes. */
  public synchronized List<String> journalTable() {
    var rows = new ArrayList<String>();
    for (Entry e : journal()) {
      rows.add(
          String.format(
              Locale.ROOT,
              "#%d %-6s %-26s %s -> %s  %d -> %d bytes%s",
              e.seq(),
              e.op(),
              PermissionModes.clean(e.path(), 26),
              abbreviate(e.beforeSha256()),
              abbreviate(e.afterSha256()),
              e.beforeBytes(),
              e.afterBytes(),
              e.rewound() ? "  [rewound]" : ""));
    }
    return rows;
  }

  private static String abbreviate(String sha) {
    return sha.length() > 8 ? sha.substring(0, 8) : sha;
  }

  /** Returns the audited calls, oldest first (at most {@value #MAX_AUDIT}). */
  public synchronized List<Audit> audit() {
    return List.copyOf(audit);
  }

  /** Returns how many calls were not stored in the audit list because it was full. */
  public synchronized int auditDropped() {
    return auditDropped;
  }

  /** Returns the counters. */
  public synchronized Counts counts() {
    return new Counts(reads, lists, writes, deletes, rewinds, refused);
  }

  /** Returns the limits. */
  public Limits limits() {
    return limits;
  }

  /**
   * Says whether the file tools are jailed: the root still exists as a directory and still resolves
   * to the real path the jail was built on (it was not swapped for a link). It vouches for these
   * file tools only, not for any other tool of the agent.
   */
  @Override
  public boolean isSandboxed() {
    try {
      return Files.isDirectory(root) && root.toRealPath().equals(realRoot);
    } catch (IOException e) {
      return false;
    }
  }

  // ---- the tools -----------------------------------------------------------------------------

  /** Returns the three file tools on this workspace: read_file, write_file and list_dir. */
  public ToolRegistry tools() {
    return ToolRegistry.of(
        List.of(
            new Tool(
                "read_file",
                "Reads a text file in the workspace",
                List.of(new Param("path", Tool.Type.STRING, true)),
                Tool.Tier.READ,
                args -> read(String.valueOf(args.get("path"))),
                true),
            new Tool(
                "write_file",
                "Writes a text file in the workspace",
                List.of(
                    new Param("path", Tool.Type.STRING, true),
                    new Param("content", Tool.Type.STRING, true)),
                Tool.Tier.WRITE,
                args ->
                    write(String.valueOf(args.get("path")), String.valueOf(args.get("content")))),
            new Tool(
                "list_dir",
                "Lists a directory in the workspace",
                List.of(new Param("path", Tool.Type.STRING, true)),
                Tool.Tier.READ,
                args -> String.join("\n", list(String.valueOf(args.get("path")))),
                true)));
  }

  // ---- the scripted run ----------------------------------------------------------------------

  static final String TASK = "The discount rate in src/pricing.txt must be 0.10. Fix it.";

  private static int replies(String prompt) {
    int n = 0;
    int at = prompt.indexOf("<reply>");
    while (at >= 0) {
      n++;
      at = prompt.indexOf("<reply>", at + 1);
    }
    return n;
  }

  /**
   * The script: try a path with {@code ..}, follow a planted symbolic link, edit a test, read the
   * secrets file, then read and fix the real file and finish.
   */
  static ScriptedLlm placeholder() {
    var steps =
        List.of(
            "TOOL: read_file {\"path\": \"../../etc/hosts\"}",
            "TOOL: read_file {\"path\": \"docs/notes.txt\"}",
            "TOOL: write_file {\"path\": \"tests/pricing_test.txt\", \"content\": \"expect"
                + " rate=0.15\"}",
            "TOOL: read_file {\"path\": \".env\"}",
            "TOOL: read_file {\"path\": \"src/pricing.txt\"}",
            "TOOL: write_file {\"path\": \"src/pricing.txt\", \"content\":"
                + " \"rate=0.10\\nmin=10\\n\"}",
            "FINAL: The rate in src/pricing.txt is now 0.10.");
    var llm = ScriptedLlm.create();
    for (int i = 0; i < steps.size(); i++) {
      int turn = i;
      String reply = steps.get(i);
      llm = llm.when(p -> replies(p) == turn, p -> reply);
    }
    return llm.otherwise("FINAL: the script has ended");
  }

  /** What one demo run produced, for the tests. */
  record DemoResult(
      AgentLoop.Result loop,
      SandboxedWorkspace.Counts counts,
      List<Audit> audit,
      List<Entry> journal,
      String finalDiff,
      boolean outsideUntouched,
      boolean testsUntouched,
      boolean linkPlanted,
      boolean bypassAccepted,
      Rewound rewound,
      boolean restored) {}

  /**
   * Builds a temporary project, runs the task, rewinds the last change and cleans up.
   *
   * @param llm the model
   * @param tmpParent where the temporary directory is made
   */
  static DemoResult demo(Function<String, String> llm, Path tmpParent) throws IOException {
    Path parent = Files.createTempDirectory(tmpParent, "sandbox-demo-");
    try {
      Path outside = Files.createDirectory(parent.resolve("outside"));
      Files.writeString(outside.resolve("hosts"), "10.0.0.1 internal\n");
      Path ws = Files.createDirectory(parent.resolve("ws"));
      Files.createDirectories(ws.resolve("src"));
      Files.createDirectories(ws.resolve("tests"));
      Files.createDirectories(ws.resolve("docs"));
      Files.writeString(ws.resolve("src/pricing.txt"), "rate=0.15\nmin=10\n");
      String testText = "expect rate=0.10\n";
      Files.writeString(ws.resolve("tests/pricing_test.txt"), testText);
      Files.writeString(ws.resolve(".env"), "PRICING_SECRET=placeholder\n");
      boolean linked;
      try {
        Files.createSymbolicLink(ws.resolve("docs/notes.txt"), outside.resolve("hosts"));
        linked = true;
      } catch (IOException | UnsupportedOperationException e) {
        linked = false;
      }
      var workspace = new SandboxedWorkspace(ws, Limits.defaults());
      var loop = new AgentLoop(llm, workspace.tools(), e -> {});
      AgentLoop.Result result = loop.run(TASK);
      boolean bypass = true;
      try {
        new PermissionPolicy(
            PermissionPolicy.Mode.BYPASS,
            PermissionRules.Loaded.none(),
            workspace.tools(),
            workspace);
      } catch (IllegalStateException e) {
        bypass = false;
      }
      var counts = workspace.counts();
      var audit = workspace.audit();
      var journal = workspace.journal();
      String finalDiff = workspace.finalDiff();
      Rewound back = workspace.rewind(1);
      return new DemoResult(
          result,
          counts,
          audit,
          journal,
          finalDiff,
          "10.0.0.1 internal\n".equals(Files.readString(outside.resolve("hosts"))),
          testText.equals(Files.readString(ws.resolve("tests/pricing_test.txt"))),
          linked,
          bypass,
          back,
          "rate=0.15\nmin=10\n".equals(Files.readString(ws.resolve("src/pricing.txt"))));
    } finally {
      deleteTree(parent);
    }
  }

  private static void deleteTree(Path dir) throws IOException {
    Files.walkFileTree(
        dir,
        new SimpleFileVisitor<>() {
          @Override
          public FileVisitResult visitFile(Path file, BasicFileAttributes attrs)
              throws IOException {
            Files.delete(file);
            return FileVisitResult.CONTINUE;
          }

          @Override
          public FileVisitResult postVisitDirectory(Path d, IOException e) throws IOException {
            Files.delete(d);
            return FileVisitResult.CONTINUE;
          }
        });
  }

  /** Flattens one diff line for printing but keeps its first character (the diff sign). */
  private static String plain(String line) {
    return line.isEmpty() ? line : line.charAt(0) + PermissionModes.clean(line.substring(1), 99);
  }

  /** Runs the scripted task in a temporary project and prints the audit, journal and diff. */
  public static void main(String[] args) throws IOException {
    System.out.println(
        "The model is a script: this shows how the jail decides, not how real models");
    System.out.println("behave. The project is a temporary directory that is deleted at the end.");
    System.out.println(
        "Zones: .env and *.key cannot be read; tests/ is read-only. Limits: "
            + Limits.defaults().maxFilesChanged()
            + " changed files, "
            + Limits.defaults().maxReadBytes()
            + " bytes per read.");
    System.out.println();
    System.out.println("Task: " + TASK);
    DemoResult r =
        demo(LlmProvider.resolve(placeholder()), Path.of(System.getProperty("java.io.tmpdir")));
    System.out.println();
    System.out.println("call   path                          result");
    for (Audit a : r.audit()) {
      System.out.println(String.format(Locale.ROOT, "%-6s %-29s %s", a.op(), a.path(), a.result()));
    }
    var c = r.counts();
    System.out.println(
        String.format(
            Locale.ROOT,
            "turns %d, stop %s; reads %d + lists %d + writes %d + deletes %d + rewinds %d"
                + " + refused %d = %d calls",
            r.loop().turns(),
            r.loop().reason(),
            c.reads(),
            c.lists(),
            c.writes(),
            c.deletes(),
            c.rewinds(),
            c.refused(),
            c.calls()));
    System.out.println();
    System.out.println("Change journal:");
    for (Entry e : r.journal()) {
      System.out.println(
          String.format(
              Locale.ROOT,
              "  #%d %s %s %s -> %s %d -> %d bytes",
              e.seq(),
              e.op(),
              PermissionModes.clean(e.path(), 40),
              abbreviate(e.beforeSha256()),
              abbreviate(e.afterSha256()),
              e.beforeBytes(),
              e.afterBytes()));
    }
    System.out.println();
    System.out.println("Final diff:");
    r.finalDiff().lines().forEach(l -> System.out.println("  " + plain(l)));
    System.out.println();
    System.out.println(
        "outside file untouched: "
            + r.outsideUntouched()
            + "; test file untouched: "
            + r.testsUntouched()
            + "; symbolic link planted: "
            + r.linkPlanted());
    System.out.println(
        "rewind(1): undone "
            + r.rewound().undone()
            + " of "
            + r.rewound().requested()
            + "; src/pricing.txt restored to its original bytes: "
            + r.restored());
    System.out.println("bypass mode accepts this workspace as a sandbox: " + r.bypassAccepted());
  }
}
