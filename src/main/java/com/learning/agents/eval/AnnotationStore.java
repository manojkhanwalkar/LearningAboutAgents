package com.learning.agents.eval;

import com.learning.agents.fakes.Json;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The labels of one annotation round, saved after every change. A file is written through a
 * temporary file and, where the file system supports it, an atomic move, so a stop does not leave
 * half a file. A file that cannot be read, is too large or belongs to another round (dataset,
 * guidelines version or seed) is refused and never overwritten, and so is a file that someone else
 * changed since this store last read it. One writer at a time is assumed. Not thread-safe.
 */
public final class AnnotationStore {

  /** The score of a skipped answer. */
  public static final int SKIPPED = -1;

  /** The size cap of a label file, in bytes. */
  public static final int MAX_BYTES = 1024 * 1024;

  /** The most characters of a note or a skip reason. */
  public static final int MAX_NOTE = 300;

  private static final String FORMAT = "annotation-labels/1";
  private static final Set<String> ROOT_FIELDS = Set.of("format", "round", "labels");
  private static final Set<String> LABEL_FIELDS =
      Set.of("labeller", "item", "score", "note", "millis");

  /**
   * One label.
   *
   * @param labeller who gave it
   * @param item the answer, such as {@code lab-01/v2}
   * @param score 0 to 2, or {@link #SKIPPED}
   * @param note the note, or for a skipped answer the reason (required)
   * @param millis the time from showing the answer to the score
   */
  public record Label(String labeller, String item, int score, String note, long millis) {

    /** Checks the score, the reason of a skip, and the lengths. */
    public Label {
      if (score < SKIPPED || score > LabDataset.MAX_SCORE) {
        throw new IllegalArgumentException("score must be -1 to " + LabDataset.MAX_SCORE);
      }
      if (note.length() > MAX_NOTE) {
        throw new IllegalArgumentException("note is longer than " + MAX_NOTE);
      }
      if (score == SKIPPED && note.isBlank()) {
        throw new IllegalArgumentException("a skip needs a reason");
      }
      if (labeller.isBlank() || item.isBlank() || millis < 0) {
        throw new IllegalArgumentException("labeller, item and a non-negative time are needed");
      }
    }
  }

  private final Path file;
  private final String round;
  private final Map<String, Label> labels = new LinkedHashMap<>();
  private byte[] onDisk;

  private AnnotationStore(Path file, String round) {
    this.file = file;
    this.round = round;
  }

  /** Returns a store that keeps nothing on disk. */
  public static AnnotationStore inMemory(String round) {
    return new AnnotationStore(null, round);
  }

  /**
   * Opens {@code file} for the round {@code round}; a file that does not exist yet starts empty.
   *
   * @throws IllegalArgumentException if the file is corrupted, too large, not a plain file or
   *     belongs to another round
   */
  public static AnnotationStore open(Path file, String round) {
    var store = new AnnotationStore(file, round);
    store.onDisk = read(file);
    if (store.onDisk != null) {
      store.parse(new String(store.onDisk, StandardCharsets.UTF_8));
    }
    return store;
  }

  private static byte[] read(Path file) {
    if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
      return null;
    }
    if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
      throw new IllegalArgumentException(file + " is not a plain file");
    }
    try (InputStream in = Files.newInputStream(file)) {
      byte[] bytes = in.readNBytes(MAX_BYTES + 1);
      if (bytes.length > MAX_BYTES) {
        throw new IllegalArgumentException(file + " is larger than " + MAX_BYTES + " bytes");
      }
      return bytes;
    } catch (IOException e) {
      throw new UncheckedIOException("cannot read " + file, e);
    }
  }

  private void parse(String text) {
    Map<String, Object> root = Json.readObject(text);
    if (!root.keySet().equals(ROOT_FIELDS)
        || !FORMAT.equals(root.get("format"))
        || !(root.get("labels") instanceof List<?> list)) {
      throw new IllegalArgumentException(file + " is not a label file");
    }
    if (!round.equals(root.get("round"))) {
      throw new IllegalArgumentException(file + " belongs to another round");
    }
    for (Object node : list) {
      if (!(node instanceof Map<?, ?> m)
          || !m.keySet().equals(LABEL_FIELDS)
          || !(m.get("labeller") instanceof String labeller)
          || !(m.get("item") instanceof String item)
          || !(m.get("score") instanceof Integer score)
          || !(m.get("note") instanceof String note)
          || !(m.get("millis") instanceof Number millis)) {
        throw new IllegalArgumentException(file + " holds a malformed label");
      }
      var label = new Label(labeller, item, score, note, millis.longValue());
      if (labels.put(key(labeller, item), label) != null) {
        throw new IllegalArgumentException(file + " labels an answer twice");
      }
    }
  }

  private static String key(String labeller, String item) {
    return labeller + " " + item;
  }

  /** Returns the label {@code labeller} gave {@code item}, or null. */
  public Label label(String labeller, String item) {
    return labels.get(key(labeller, item));
  }

  /** Returns all labels in the order they were added. */
  public List<Label> all() {
    return new ArrayList<>(labels.values());
  }

  /**
   * Adds one label and saves at once. A labeller labels an answer only once.
   *
   * @throws IllegalStateException if it is already labelled, or the file changed underneath
   */
  public void add(Label label) {
    String key = key(label.labeller(), label.item());
    if (labels.containsKey(key)) {
      throw new IllegalStateException(label.item() + " is already labelled");
    }
    labels.put(key, label);
    try {
      save();
    } catch (RuntimeException e) {
      labels.remove(key);
      throw e;
    }
  }

  private void save() {
    if (file == null) {
      return;
    }
    var rows = new ArrayList<Map<String, Object>>();
    for (Label l : labels.values()) {
      var row = new LinkedHashMap<String, Object>();
      row.put("labeller", l.labeller());
      row.put("item", l.item());
      row.put("score", l.score());
      row.put("note", l.note());
      row.put("millis", l.millis());
      rows.add(row);
    }
    var root = new LinkedHashMap<String, Object>();
    root.put("format", FORMAT);
    root.put("round", round);
    root.put("labels", rows);
    byte[] bytes = Json.write(root).getBytes(StandardCharsets.UTF_8);
    if (bytes.length > MAX_BYTES) {
      throw new IllegalStateException("the label file would exceed " + MAX_BYTES + " bytes");
    }
    if (!Arrays.equals(onDisk, read(file))) {
      throw new IllegalStateException(file + " changed since it was read; nothing was written");
    }
    writeAtomically(file, bytes);
    onDisk = bytes;
  }

  /**
   * Replaces {@code file} with {@code bytes} through a temporary file in the same folder, creating
   * missing folders; the move is not atomic where the file system cannot do that.
   */
  static void writeAtomically(Path file, byte[] bytes) {
    try {
      Path parent = file.toAbsolutePath().getParent();
      Files.createDirectories(parent);
      Path temp = Files.createTempFile(parent, "labels", ".tmp");
      try {
        Files.write(temp, bytes);
        try {
          Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
          Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
        }
      } finally {
        Files.deleteIfExists(temp);
      }
    } catch (IOException e) {
      throw new UncheckedIOException("cannot write " + file, e);
    }
  }
}
