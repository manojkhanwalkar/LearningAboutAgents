package com.learning.agents.ops;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.learning.agents.graph.RouterGraph;
import com.learning.agents.graph.RouterState;
import com.learning.agents.llm.LlmProvider;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import org.bsc.langgraph4j.GraphInput;
import org.bsc.langgraph4j.RunnableConfig;

/**
 * Record and replay. Record a real model's replies once into a "cassette" file, then replay them in
 * tests: the tests run fast and offline, yet against real model output instead of hand-written
 * replies. A changed prompt has no recording, so replay fails loudly instead of passing silently.
 *
 * <p><b>Privacy:</b> a cassette stores prompts (a 200-character preview each) and full replies.
 * Never record real user data, and review a cassette before committing it.
 */
public final class RecordReplayLlm implements Function<String, String> {

  /** What the wrapper does with each prompt. */
  public enum Mode {
    /** Call the delegate and save every reply. */
    RECORD,
    /** Never call the delegate; a prompt with no recording left throws. */
    REPLAY,
    /** Replay when a recording is left for the prompt, otherwise record. */
    AUTO
  }

  /** Thrown in replay when a prompt has no recorded reply left: re-record the cassette. */
  public static final class MissingRecordingException extends RuntimeException {
    MissingRecordingException(String key, String preview) {
      super(
          "No recorded reply for prompt "
              + key
              + " (\""
              + preview
              + "\"). The prompt changed or was asked more often than recorded; re-record the"
              + " cassette.");
    }
  }

  static final int CASSETTE_VERSION = 1;
  static final int PREVIEW_CHARS = 200;

  /**
   * One cassette entry: a prompt's key, a short preview of the prompt, and its replies in order.
   */
  record Entry(String key, String promptPreview, List<String> replies) {}

  /** The cassette file's shape. */
  record Cassette(int version, String model, List<Entry> entries) {}

  private static final ObjectMapper JSON =
      new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);

  private final Function<String, String> delegate;
  private final Mode mode;
  private final Path file;
  private final String model;

  // Guarded by this.
  private final Map<String, Entry> entries = new LinkedHashMap<>();
  private final Map<String, Integer> cursors = new HashMap<>();

  /**
   * Wraps {@code delegate}. In {@code REPLAY} and {@code AUTO} an existing cassette at {@code file}
   * is loaded; {@code RECORD} starts a new one.
   *
   * @param model the model name written into the cassette, for whoever reads it later
   */
  public RecordReplayLlm(Function<String, String> delegate, Mode mode, Path file, String model) {
    this.delegate = delegate;
    this.mode = mode;
    this.file = file;
    this.model = model;
    if (mode != Mode.RECORD && Files.exists(file)) {
      load();
    }
  }

  /** The SHA-256 of the prompt with line endings normalized, as lower-case hex. */
  static String key(String prompt) {
    try {
      byte[] hash =
          MessageDigest.getInstance("SHA-256")
              .digest(prompt.replace("\r\n", "\n").getBytes(StandardCharsets.UTF_8));
      return HexFormat.of().formatHex(hash);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("every JDK has SHA-256", e);
    }
  }

  @Override
  public String apply(String prompt) {
    String key = key(prompt);
    synchronized (this) {
      var entry = entries.get(key);
      int cursor = cursors.getOrDefault(key, 0);
      boolean recorded = entry != null && cursor < entry.replies().size();
      if (recorded && mode != Mode.RECORD) {
        cursors.put(key, cursor + 1);
        return entry.replies().get(cursor);
      }
      if (mode == Mode.REPLAY) {
        throw new MissingRecordingException(key, preview(prompt));
      }
    }
    // Call the model outside the lock, so a slow call doesn't block other threads.
    String reply = delegate.apply(prompt);
    synchronized (this) {
      var entry =
          entries.computeIfAbsent(key, k -> new Entry(k, preview(prompt), new ArrayList<>()));
      entry.replies().add(reply);
      cursors.put(key, entry.replies().size());
      save();
    }
    return reply;
  }

  private static String preview(String prompt) {
    String flat = prompt.replace("\r\n", "\n");
    return flat.length() <= PREVIEW_CHARS ? flat : flat.substring(0, PREVIEW_CHARS);
  }

  /** How many prompts and replies the cassette holds. */
  public synchronized int recordedReplies() {
    return entries.values().stream().mapToInt(e -> e.replies().size()).sum();
  }

  private void load() {
    try {
      Cassette cassette = JSON.readValue(file.toFile(), Cassette.class);
      if (cassette.version() != CASSETTE_VERSION) {
        throw new IllegalStateException(
            "Cassette " + file + " has version " + cassette.version() + "; re-record it");
      }
      for (Entry e : cassette.entries()) {
        entries.put(e.key(), new Entry(e.key(), e.promptPreview(), new ArrayList<>(e.replies())));
      }
    } catch (IOException e) {
      throw new UncheckedIOException("Could not read cassette " + file, e);
    }
  }

  /**
   * Writes the cassette to a temporary file, then moves it into place, so a crash can't half-write
   * it.
   */
  private void save() {
    try {
      Path dir = file.toAbsolutePath().getParent();
      Files.createDirectories(dir);
      Path tmp = Files.createTempFile(dir, file.getFileName().toString(), ".tmp");
      JSON.writeValue(
          tmp.toFile(), new Cassette(CASSETTE_VERSION, model, List.copyOf(entries.values())));
      try {
        Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
      } catch (AtomicMoveNotSupportedException e) {
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
      }
    } catch (IOException e) {
      throw new UncheckedIOException("Could not write cassette " + file, e);
    }
  }

  /** Runs the router's three default queries through {@code llm}, returning one line per query. */
  static List<String> runRouter(Function<String, String> llm) throws Exception {
    var router = RouterGraph.build(llm);
    var lines = new ArrayList<String>();
    for (String query :
        List.of(
            "I was charged twice this month",
            "The app shows error 500 on login",
            "What are your opening hours?")) {
      RouterState result =
          router
              .invoke(
                  GraphInput.args(Map.of(RouterState.QUERY, query)),
                  RunnableConfig.builder().build())
              .orElseThrow();
      lines.add(query + " -> " + result.route() + " -> " + result.answer().orElse(""));
    }
    return lines;
  }

  /**
   * Records chapter 6's router once (real Ollama replies when {@code LLM_BACKEND=ollama}), then
   * replays it with a delegate that throws if called, and prints both runs with their delegate call
   * counts.
   */
  public static void main(String[] args) throws Exception {
    Path cassette = Path.of(args.length > 0 ? args[0] : "target/cassettes/router.json");
    var real = LlmProvider.resolve(RouterGraph.placeholder());

    var recordCalls = new AtomicInteger();
    var recorder =
        new RecordReplayLlm(
            p -> {
              recordCalls.incrementAndGet();
              return real.apply(p);
            },
            Mode.RECORD,
            cassette,
            System.getenv().getOrDefault(LlmProvider.ENV, "placeholder"));
    var recorded = runRouter(recorder);

    var replayCalls = new AtomicInteger();
    var replayer =
        new RecordReplayLlm(
            p -> {
              replayCalls.incrementAndGet();
              throw new IllegalStateException("replay must not call the model");
            },
            Mode.REPLAY,
            cassette,
            "unused");
    final List<String> replayed = runRouter(replayer);

    System.out.println("RECORD (delegate calls: " + recordCalls.get() + ") -> " + cassette);
    recorded.forEach(line -> System.out.println("  " + line));
    System.out.println("REPLAY (delegate calls: " + replayCalls.get() + ")");
    replayed.forEach(line -> System.out.println("  " + line));
    System.out.println(
        recorded.equals(replayed) ? "Replay matches the recording." : "Replay DIFFERS!");
  }
}
