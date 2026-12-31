package com.learning.agents.human;

import com.learning.agents.fakes.Json;
import com.learning.agents.human.EscalationAgent.Trigger;
import com.learning.agents.llm.PromptText;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The record of what people decided on escalated cases (chapter 108), kept as one JSON file so
 * example 77 can turn the outcomes into evaluation cases. The file is written atomically (temp file
 * and move), loaded with a size cap, and a corrupt or oversized file is reported through {@link
 * #loadProblem()} rather than crashing, and never overwritten: recording into it fails. Recording
 * the same case twice keeps the first outcome.
 *
 * <p>This is the public surface example 77 reads: {@link #outcomes()} (case id, trigger, resolution
 * text, date).
 */
public final class EscalationLog {

  /** The environment variable that names the file. */
  public static final String ENV = "ESCALATION_FILE";

  /** Largest file read, in bytes; a bigger file is reported as a problem and treated as empty. */
  public static final int MAX_FILE_BYTES = 1_000_000;

  /** Most outcomes kept; recording one more is refused. */
  public static final int MAX_OUTCOMES = 1_000;

  /** Longest resolution text kept, in chars. */
  public static final int MAX_RESOLUTION = 1_000;

  /**
   * One recorded outcome.
   *
   * @param caseId the case
   * @param trigger the {@link Trigger} name that handed the case over
   * @param resolution what the person decided or did, as free text (untrusted, flattened, capped)
   * @param date the day it was recorded (UTC)
   */
  public record Outcome(String caseId, String trigger, String resolution, LocalDate date) {}

  private final Path file;
  private final Clock clock;
  private String problem;

  /**
   * Creates a log over {@code file}; nothing is read or written until used.
   *
   * @param file the JSON file
   * @param clock the source of the recording date
   */
  public EscalationLog(Path file, Clock clock) {
    this.file = file.toAbsolutePath();
    this.clock = clock;
  }

  /** The file named by {@value #ENV}, or {@code target/escalations.json}. */
  public static Path defaultFile() {
    String env = System.getenv(ENV);
    return Path.of(env == null || env.isBlank() ? "target/escalations.json" : env);
  }

  /**
   * Records the person's resolution of a case.
   *
   * @return true if it was recorded, false if the case already has an outcome (the first stays)
   * @throws IllegalStateException if the file already holds {@value #MAX_OUTCOMES} outcomes, or
   *     this one would take it over {@value #MAX_FILE_BYTES} bytes
   * @throws IOException if the file cannot be written, or it exists but cannot be read (it is left
   *     as it is, see {@link #loadProblem()})
   */
  public synchronized boolean record(String caseId, Trigger trigger, String resolution)
      throws IOException {
    List<Outcome> all = new ArrayList<>(load());
    if (problem != null) {
      // Writing now would replace every outcome in the unusable file with this one.
      throw new IOException("will not overwrite an unusable escalation log: " + problem);
    }
    if (all.stream().anyMatch(o -> o.caseId().equals(caseId))) {
      return false;
    }
    if (all.size() >= MAX_OUTCOMES) {
      throw new IllegalStateException("escalation log is full: " + MAX_OUTCOMES);
    }
    String text = resolution == null ? "" : PromptText.flatten(resolution).strip();
    text = PromptText.truncate(text, MAX_RESOLUTION);
    all.add(
        new Outcome(
            caseId, trigger.name(), text, LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC)));
    write(all);
    return true;
  }

  /** The recorded outcomes, oldest first; empty when there is no file or it cannot be read. */
  public synchronized List<Outcome> outcomes() {
    return List.copyOf(load());
  }

  /** Why the last load found a file it could not use, or empty when it was fine or absent. */
  public synchronized Optional<String> loadProblem() {
    return Optional.ofNullable(problem);
  }

  private List<Outcome> load() {
    problem = null;
    if (!Files.isRegularFile(file)) {
      return List.of();
    }
    try (InputStream in = Files.newInputStream(file)) {
      byte[] bytes = in.readNBytes(MAX_FILE_BYTES + 1);
      if (bytes.length > MAX_FILE_BYTES) {
        problem = "file is larger than " + MAX_FILE_BYTES + " bytes";
        return List.of();
      }
      Object raw = Json.readObject(new String(bytes, StandardCharsets.UTF_8)).get("outcomes");
      var result = new ArrayList<Outcome>();
      if (!(raw instanceof List<?> items)) {
        throw new IllegalArgumentException("no list of outcomes");
      }
      for (Object item : items) {
        if (!(item instanceof Map<?, ?> m)) {
          throw new IllegalArgumentException("an outcome is not an object");
        }
        if (result.size() < MAX_OUTCOMES) {
          result.add(
              new Outcome(
                  string(m, "caseId"),
                  string(m, "trigger"),
                  string(m, "resolution"),
                  LocalDate.parse(string(m, "date"))));
        }
      }
      return result;
    } catch (IOException | RuntimeException e) {
      problem = "unreadable file: " + e.getClass().getSimpleName();
      return List.of();
    }
  }

  private static String string(Map<?, ?> m, String key) {
    if (m.get(key) instanceof String value) {
      return value;
    }
    throw new IllegalArgumentException("missing " + key);
  }

  private void write(List<Outcome> all) throws IOException {
    var items = new ArrayList<Map<String, Object>>();
    for (Outcome o : all) {
      var m = new LinkedHashMap<String, Object>();
      m.put("caseId", o.caseId());
      m.put("trigger", o.trigger());
      m.put("resolution", o.resolution());
      m.put("date", o.date().toString());
      items.add(m);
    }
    byte[] bytes = Json.write(Map.of("outcomes", items)).getBytes(StandardCharsets.UTF_8);
    if (bytes.length > MAX_FILE_BYTES) {
      // A file over the cap would not load again, and the next record would replace it.
      throw new IllegalStateException("escalation log is full: " + MAX_FILE_BYTES + " bytes");
    }
    Path dir = file.getParent();
    Files.createDirectories(dir);
    Path tmp = Files.createTempFile(dir, "escalations-", ".tmp");
    try {
      Files.write(tmp, bytes);
      Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    } catch (IOException | RuntimeException e) {
      Files.deleteIfExists(tmp);
      throw e;
    }
  }
}
