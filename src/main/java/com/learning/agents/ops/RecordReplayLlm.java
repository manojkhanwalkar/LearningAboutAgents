package com.learning.agents.ops;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.learning.agents.OllamaConfig;
import com.learning.agents.graph.RouterGraph;
import com.learning.agents.graph.RouterState;
import com.learning.agents.llm.LlmProvider;
import com.learning.agents.llm.PromptText;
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
import java.util.Locale;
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
 * <p>Thread-safe: state is guarded by {@code this}, and the delegate is called outside the lock.
 * Every recorded reply rewrites the whole cassette file, so give each file to one wrapper only; two
 * wrappers on one file overwrite each other's replies.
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

  /** The cassette format written; a cassette with any other version is refused on load. */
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
   * @throws IllegalStateException in {@code REPLAY} when {@code file} does not exist, or when the
   *     cassette has the wrong version or is malformed
   */
  public RecordReplayLlm(Function<String, String> delegate, Mode mode, Path file, String model) {
    this.delegate = delegate;
    this.mode = mode;
    this.file = file;
    this.model = model;
    if (mode == Mode.REPLAY && !Files.exists(file)) {
      // Fail here, not on the first prompt with a misleading "the prompt changed".
      throw new IllegalStateException(
          "No cassette at " + file.toAbsolutePath() + "; record it first (Mode.RECORD)");
    }
    if (mode != Mode.RECORD && Files.exists(file)) {
      load();
    }
  }

  /** The SHA-256 of the prompt with line endings normalized, as lower-case hex. */
  static String key(String prompt) {
    try {
      byte[] hash =
          MessageDigest.getInstance("SHA-256")
              .digest(normalize(prompt).getBytes(StandardCharsets.UTF_8));
      return HexFormat.of().formatHex(hash);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("every JDK has SHA-256", e);
    }
  }

  /**
   * Returns the next recorded reply for {@code prompt}, or calls the delegate and records its
   * reply, as the {@link Mode} says. Each recorded reply is saved to the cassette file before it is
   * returned.
   *
   * @throws MissingRecordingException in {@code REPLAY} when the prompt has no recorded reply left
   * @throws java.io.UncheckedIOException when the cassette cannot be written; the reply is then not
   *     kept
   */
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
      try {
        save();
      } catch (RuntimeException e) {
        // Keep memory in step with the file: the caller gets the exception, not this reply.
        entry.replies().removeLast();
        if (entry.replies().isEmpty()) {
          entries.remove(key);
        }
        throw e;
      }
      cursors.put(key, entry.replies().size());
    }
    return reply;
  }

  /** Turns CRLF and lone CR line endings into LF. */
  private static String normalize(String prompt) {
    return prompt.replace("\r\n", "\n").replace('\r', '\n');
  }

  private static String preview(String prompt) {
    String flat = normalize(prompt);
    return PromptText.truncate(flat, PREVIEW_CHARS);
  }

  /** How many replies the wrapper holds, counting every reply of a repeated prompt. */
  public synchronized int recordedReplies() {
    return entries.values().stream().mapToInt(e -> e.replies().size()).sum();
  }

  /**
   * Reads the cassette into {@code entries}, refusing another version or a missing entry list, key
   * or reply list.
   */
  private void load() {
    try {
      Cassette cassette = JSON.readValue(file.toFile(), Cassette.class);
      if (cassette.version() != CASSETTE_VERSION) {
        throw new IllegalStateException(
            "Cassette " + file + " has version " + cassette.version() + "; re-record it");
      }
      if (cassette.entries() == null) {
        throw malformed("no entries");
      }
      for (Entry e : cassette.entries()) {
        if (e == null || e.key() == null || e.replies() == null || e.replies().contains(null)) {
          throw malformed("an entry without a key or replies");
        }
        entries.put(e.key(), new Entry(e.key(), e.promptPreview(), new ArrayList<>(e.replies())));
      }
    } catch (IOException e) {
      throw new UncheckedIOException("Could not read cassette " + file, e);
    }
  }

  private IllegalStateException malformed(String what) {
    return new IllegalStateException(
        "Cassette " + file + " is malformed (" + what + "); re-record it");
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
      try {
        JSON.writeValue(
            tmp.toFile(), new Cassette(CASSETTE_VERSION, model, List.copyOf(entries.values())));
        try {
          Files.move(
              tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
          Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        }
      } finally {
        // A no-op after a successful move; removes the partial file after a failed write or move.
        Files.deleteIfExists(tmp);
      }
    } catch (IOException e) {
      throw new UncheckedIOException("Could not write cassette " + file, e);
    }
  }

  /**
   * The model name to write into a cassette for the backend named by {@code backend} (the value of
   * {@link LlmProvider#ENV}): the Ollama model name for {@code ollama}, otherwise {@code
   * placeholder}.
   */
  static String modelName(String backend) {
    return backend != null && "ollama".equals(backend.strip().toLowerCase(Locale.ROOT))
        ? OllamaConfig.modelName()
        : "placeholder";
  }

  /** Where {@code main} writes its cassette. */
  static final Path DEFAULT_CASSETTE = Path.of("target", "cassettes", "router.json");

  /** The queries {@code main} routes when no prompt is given. */
  static final List<String> DEFAULT_QUERIES =
      List.of(
          "I was charged twice this month",
          "The app shows error 500 on login",
          "What are your opening hours?");

  /** Runs {@code queries} through the router built on {@code llm}, returning one line per query. */
  static List<String> runRouter(Function<String, String> llm, List<String> queries)
      throws Exception {
    var router = RouterGraph.build(llm);
    var lines = new ArrayList<String>();
    for (String query : queries) {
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
   * Records chapter 6's router once into {@code target/cassettes/router.json} (real Ollama replies
   * when {@code LLM_BACKEND=ollama}), then replays it with a delegate that throws if called, and
   * prints both runs with their delegate call counts. An optional prompt in {@code args} is routed
   * instead of the three default queries.
   */
  public static void main(String[] args) throws Exception {
    demo(DEFAULT_CASSETTE, args.length > 0 ? List.of(String.join(" ", args)) : DEFAULT_QUERIES);
  }

  /** Records {@code queries} into {@code cassette}, replays them, and prints both runs. */
  static void demo(Path cassette, List<String> queries) throws Exception {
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
            modelName(System.getenv(LlmProvider.ENV)));
    var recorded = runRouter(recorder, queries);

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
    final List<String> replayed = runRouter(replayer, queries);

    System.out.println("RECORD (delegate calls: " + recordCalls.get() + ") -> " + cassette);
    recorded.forEach(line -> System.out.println("  " + line));
    System.out.println("REPLAY (delegate calls: " + replayCalls.get() + ")");
    replayed.forEach(line -> System.out.println("  " + line));
    System.out.println(
        recorded.equals(replayed) ? "Replay matches the recording." : "Replay DIFFERS!");
  }
}
