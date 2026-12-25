package com.learning.agents.browser;

import com.learning.agents.llm.StrictJson;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Keeps recordings as small JSON files under one fixed folder. A name is 1 to 40 lowercase letters,
 * digits and dashes, so it cannot point outside the folder; a symbolic link in its place is
 * refused; a file larger than {@link #MAX_BYTES} is neither written nor read; a save writes a
 * temporary file and moves it into place in one step; and a file that is missing, too large,
 * damaged or not a valid recording is reported with a short note and never throws.
 */
public final class RecordingStore {

  /** The largest recording file, in bytes. */
  public static final int MAX_BYTES = StrictJson.MAX_CHARS;

  private static final Pattern NAME = Pattern.compile("[a-z0-9-]{1,40}");
  private static final long VERSION = 1;

  private final Path root;

  /**
   * Opens the store, creating its folder if needed.
   *
   * @throws IOException if the folder cannot be made
   */
  public RecordingStore(Path root) throws IOException {
    Files.createDirectories(root);
    this.root = root.toRealPath();
  }

  /**
   * The result of a load.
   *
   * @param recording the recording, or empty
   * @param note why it is empty, or "loaded"
   */
  public record Loaded(Optional<Recording> recording, String note) {}

  /**
   * Saves a recording, replacing an earlier one of the same name.
   *
   * @throws IOException if the file cannot be written
   * @throws IllegalArgumentException for a bad name or a recording that is too large
   */
  public void save(String name, Recording recording) throws IOException {
    Path file = fileFor(name);
    byte[] bytes = toJson(recording).getBytes(StandardCharsets.UTF_8);
    if (bytes.length > MAX_BYTES) {
      throw new IllegalArgumentException("the recording is larger than " + MAX_BYTES + " bytes");
    }
    if (Files.isSymbolicLink(file)) {
      throw new IOException("the recording file is a link");
    }
    Path temp = Files.createTempFile(root, "rec-", ".tmp");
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
  }

  /** Loads a recording; a missing, large, damaged or invalid file gives an empty result. */
  public Loaded load(String name) {
    Path file = fileFor(name);
    if (Files.isSymbolicLink(file)) {
      return new Loaded(Optional.empty(), "the recording file is a link");
    }
    if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
      return new Loaded(Optional.empty(), "no recording yet");
    }
    // opened without following a link, and read to at most one byte past the cap, so a file
    // swapped for a link or grown after the checks above is still refused
    try (InputStream in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
      byte[] bytes = in.readNBytes(MAX_BYTES + 1);
      if (bytes.length > MAX_BYTES) {
        return new Loaded(Optional.empty(), "the recording file is too large");
      }
      String text = new String(bytes, StandardCharsets.UTF_8);
      return new Loaded(Optional.of(fromJson(text)), "loaded");
    } catch (IOException e) {
      return new Loaded(Optional.empty(), "the recording file could not be read");
    } catch (RuntimeException e) {
      return new Loaded(Optional.empty(), "the recording file is damaged");
    }
  }

  private Path fileFor(String name) {
    if (!NAME.matcher(name).matches()) {
      throw new IllegalArgumentException("bad recording name");
    }
    Path file = root.resolve(name + ".json").normalize();
    if (!file.startsWith(root)) {
      throw new IllegalArgumentException("bad recording name");
    }
    return file;
  }

  private static String toJson(Recording r) {
    var out = new StringBuilder("{\"version\":" + VERSION + ",\"task\":" + quote(r.task()));
    out.append(",\"count\":").append(r.steps().size());
    for (int i = 0; i < r.steps().size(); i++) {
      RecordedStep s = r.steps().get(i);
      out.append(",\"s").append(i).append("\":{");
      out.append("\"kind\":").append(quote(s.kind().name()));
      out.append(",\"role\":").append(quote(s.role()));
      out.append(",\"name\":").append(quote(s.name()));
      out.append(",\"arg\":").append(quote(s.arg()));
      out.append(",\"expect\":").append(quote(s.expect().name()));
      out.append(",\"description\":").append(quote(s.description()));
      out.append(",\"healed\":").append(s.healed()).append('}');
    }
    return out.append('}').toString();
  }

  private static String quote(String text) {
    var out = new StringBuilder("\"");
    for (int i = 0; i < text.length(); i++) {
      char c = text.charAt(i);
      if (c == '"' || c == '\\') {
        out.append('\\').append(c);
      } else if (c < 0x20) {
        throw new IllegalArgumentException("control character in a recording");
      } else {
        out.append(c);
      }
    }
    return out.append('"').toString();
  }

  private static Recording fromJson(String text) {
    Map<String, Object> top = asMap(StrictJson.parse(text));
    if (!Long.valueOf(VERSION).equals(top.get("version"))) {
      throw new IllegalArgumentException("unknown version");
    }
    long count = (Long) top.get("count");
    if (count < 1 || count > Recording.MAX_STEPS || top.size() != count + 3) {
      throw new IllegalArgumentException("bad step count");
    }
    List<RecordedStep> steps = new ArrayList<>();
    for (int i = 0; i < count; i++) {
      Map<String, Object> m = asMap(top.get("s" + i));
      steps.add(
          new RecordedStep(
              RecordedStep.Kind.valueOf((String) m.get("kind")),
              (String) m.get("role"),
              (String) m.get("name"),
              (String) m.get("arg"),
              RecordedStep.Expect.valueOf((String) m.get("expect")),
              (String) m.get("description"),
              (Boolean) m.get("healed")));
    }
    return new Recording((String) top.get("task"), steps);
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> asMap(Object value) {
    return new LinkedHashMap<>((Map<String, Object>) value);
  }
}
