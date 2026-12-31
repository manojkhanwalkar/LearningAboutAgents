package com.learning.agents.langgraph;

import static org.bsc.langgraph4j.StateGraph.END;
import static org.bsc.langgraph4j.StateGraph.START;
import static org.bsc.langgraph4j.action.AsyncNodeAction.node_async;

import com.learning.agents.llm.LlmProvider;
import com.learning.agents.llm.PromptText;
import com.learning.agents.llm.ScriptedLlm;
import com.learning.agents.ops.ObservedLlm;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Pattern;
import org.bsc.langgraph4j.CompileConfig;
import org.bsc.langgraph4j.CompiledGraph;
import org.bsc.langgraph4j.GraphInput;
import org.bsc.langgraph4j.GraphStateException;
import org.bsc.langgraph4j.RunnableConfig;
import org.bsc.langgraph4j.StateGraph;
import org.bsc.langgraph4j.action.AsyncNodeAction;
import org.bsc.langgraph4j.action.NodeAction;
import org.bsc.langgraph4j.checkpoint.FileSystemSaver;
import org.bsc.langgraph4j.serializer.std.ObjectStreamStateSerializer;

/**
 * Durable resume. A checkpoint is saved to disk after every node, so a run that crashes halfway
 * resumes in a new process from the last finished step instead of starting over. The catch: a node
 * interrupted mid-way runs again, so its side effects must be safe to repeat, which is why the
 * final {@code publish} write carries an idempotency key.
 *
 * <pre>
 *   START -> extract -> summarize -> translate -> review -> publish -> END
 *            (each arrow: a checkpoint written to target/durable/ by FileSystemSaver)
 * </pre>
 */
public class DurableResumeGraph {

  static final String THREAD_ID = "announcement-1";
  static final Path DEFAULT_DIR = Path.of("target", "durable");
  static final List<String> STEPS = List.of("extract", "summarize", "translate", "review");

  static final String ANNOUNCEMENT =
      "Today we launch Ledger Sync: invoices now sync to your accounting tool every 5 minutes,"
          + " free on all paid plans, starting 1 March.";

  /** The failure injected to imitate a crashed process. */
  static final class SimulatedCrash extends RuntimeException {
    SimulatedCrash(String where) {
      super("simulated crash " + where);
    }
  }

  private DurableResumeGraph() {}

  /**
   * Builds the pipeline with its checkpoints in {@code saver}.
   *
   * @param llm the model; called once each by extract, summarize, translate and review
   * @param saver where a checkpoint is written after every node, under the thread id of the run
   * @param output the file {@code publish} appends to
   * @param crashAfter the step after which the process "dies": the next node throws before doing
   *     anything; for {@code publish}, the crash comes after the file write but before the node
   *     finishes. Null for no crash.
   * @return the compiled graph, keeping its checkpoints after a run ({@code releaseThread(false)})
   * @throws IllegalArgumentException if {@code crashAfter} names no step of the pipeline
   * @throws GraphStateException if LangGraph4j rejects the graph
   */
  public static CompiledGraph<PipelineState> build(
      Function<String, String> llm, FileSystemSaver saver, Path output, String crashAfter)
      throws GraphStateException {
    if (crashAfter != null && !STEPS.contains(crashAfter) && !"publish".equals(crashAfter)) {
      throw new IllegalArgumentException("unknown crash point: " + crashAfter);
    }
    var graph = new StateGraph<>(PipelineState.SCHEMA, PipelineState::new);
    graph.addNode(
        "extract",
        node(crashAfter, null, s -> Map.of(PipelineState.FACTS, llm.apply(extractPrompt(s)))));
    graph.addNode(
        "summarize",
        node(
            crashAfter,
            "extract",
            s ->
                Map.of(
                    PipelineState.SUMMARY,
                    llm.apply("Summarize in one sentence:\n" + PromptText.escape(s.facts())))));
    graph.addNode(
        "translate",
        node(
            crashAfter,
            "summarize",
            s ->
                Map.of(
                    PipelineState.TRANSLATION,
                    llm.apply("Translate into German:\n" + PromptText.escape(s.summary())))));
    graph.addNode(
        "review",
        node(
            crashAfter,
            "translate",
            s ->
                Map.of(
                    PipelineState.REVIEW,
                    llm.apply(
                        "Review this German text and return it corrected:\n"
                            + PromptText.escape(s.translation())))));
    graph.addNode(
        "publish",
        node(
            crashAfter,
            "review",
            s -> {
              String result = publish(output, THREAD_ID, s.review());
              if ("publish".equals(crashAfter)) {
                throw new SimulatedCrash("inside publish, after the write");
              }
              return Map.of(PipelineState.PUBLISHED, result);
            }));
    graph.addEdge(START, "extract");
    graph.addEdge("extract", "summarize");
    graph.addEdge("summarize", "translate");
    graph.addEdge("translate", "review");
    graph.addEdge("review", "publish");
    graph.addEdge("publish", END);
    return graph.compile(
        CompileConfig.builder().checkpointSaver(saver).releaseThread(false).build());
  }

  /** Wraps a node so it throws first if the previous step is the injected crash point. */
  private static AsyncNodeAction<PipelineState> node(
      String crashAfter, String previous, NodeAction<PipelineState> action) {
    return node_async(state -> {
      if (previous != null && previous.equals(crashAfter)) {
        throw new SimulatedCrash("after " + previous);
      }
      return action.apply(state);
    });
  }

  /** The start of a published line, whatever its key. */
  private static final Pattern MARKER = Pattern.compile("\\[[^\\]]++] ");

  /**
   * Appends {@code text} to {@code output} once per {@code key}: a complete line starting with the
   * key means an earlier attempt published, so this one doesn't write again. Line breaks in {@code
   * text} become spaces, so the record stays on one line and can't fake another key's marker.
   *
   * @return {@code "published (key)"} after a write, {@code "already published (key)"} otherwise
   * @throws UncheckedIOException if the file can't be read or written
   */
  static String publish(Path output, String key, String text) {
    String marker = "[" + key + "] ";
    try {
      Files.createDirectories(output.toAbsolutePath().getParent());
      String record = marker + text.replaceAll("\\R", " ");
      String lineBreak = "";
      if (Files.exists(output)) {
        String content = completeLines(output, record);
        if (content.lines().anyMatch(line -> line.startsWith(marker))) {
          return "already published (" + key + ")";
        }
        lineBreak = content.isEmpty() || content.endsWith("\n") ? "" : "\n";
      }
      Files.writeString(
          output,
          lineBreak + record + "\n",
          StandardCharsets.UTF_8,
          StandardOpenOption.CREATE,
          StandardOpenOption.APPEND);
      return "published (" + key + ")";
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /**
   * The file's text, after removing a last line that has no line break and is a piece of {@code
   * record}, or starts with any key's marker: a crash cut it off, and its own resume publishes it
   * again. Any other unfinished line was written by someone else and stays.
   */
  private static String completeLines(Path output, String record) throws IOException {
    byte[] bytes = Files.readAllBytes(output);
    int end = bytes.length;
    while (end > 0 && bytes[end - 1] != '\n') {
      end--;
    }
    // Compared as bytes: the cut may fall inside a character.
    byte[] tail = Arrays.copyOfRange(bytes, end, bytes.length);
    byte[] ours = record.getBytes(StandardCharsets.UTF_8);
    boolean cut =
        tail.length > 0
            && (Arrays.equals(tail, 0, tail.length, ours, 0, Math.min(tail.length, ours.length))
                || MARKER.matcher(new String(tail, StandardCharsets.UTF_8)).lookingAt());
    if (!cut) {
      return new String(bytes, StandardCharsets.UTF_8);
    }
    try (var channel = FileChannel.open(output, StandardOpenOption.WRITE)) {
      channel.truncate(end);
    }
    return new String(bytes, 0, end, StandardCharsets.UTF_8);
  }

  static String extractPrompt(PipelineState state) {
    return "Extract the key facts as a short list:\n" + PromptText.escape(state.announcement());
  }

  /** A saver that stores one checkpoint file per thread in {@code dir}. */
  static FileSystemSaver saver(Path dir) {
    return new FileSystemSaver(dir, new ObjectStreamStateSerializer<>(PipelineState::new));
  }

  static RunnableConfig config() {
    return RunnableConfig.builder().threadId(THREAD_ID).build();
  }

  /** Starts a new run of the pipeline; a crashed node's exception propagates to the caller. */
  static PipelineState start(CompiledGraph<PipelineState> graph) throws Exception {
    return graph
        .invoke(GraphInput.args(Map.of(PipelineState.ANNOUNCEMENT, ANNOUNCEMENT)), config())
        .orElseThrow();
  }

  /**
   * Resumes the thread from its last checkpoint on disk, rerunning the node that was interrupted.
   * Throws if the thread has no checkpoint.
   */
  static PipelineState resume(CompiledGraph<PipelineState> graph) throws Exception {
    return graph.invoke(GraphInput.resume(), config()).orElseThrow();
  }

  /** Canned replies, one per step, keyed on each step's prompt header. */
  static ScriptedLlm placeholder() {
    return ScriptedLlm.create()
        .when(
            "Extract the key facts",
            "- Ledger Sync launches today\n- invoices sync every 5 minutes\n- free on paid plans"
                + " from 1 March")
        .when(
            "Summarize in one sentence",
            "Ledger Sync now syncs invoices every 5 minutes, free on paid plans from 1 March.")
        .when(
            "Translate into German",
            "Ledger Sync synchronisiert Rechnungen jetzt alle 5 Minuten, ab 1. Maerz kostenlos.")
        .when(
            "Review this German text",
            "Ledger Sync synchronisiert Rechnungen jetzt alle 5 Minuten, ab 1. März kostenlos in"
                + " allen bezahlten Tarifen.")
        .otherwise("(placeholder reply)");
  }

  /**
   * Runs phase 1 (crash after translate) and phase 2 (resume from disk with brand-new objects).
   * {@code --phase=crash} or {@code --phase=resume} runs just one, so you can kill a real JVM in
   * between; any other argument is rejected with an {@link IllegalArgumentException}. Files go to
   * {@code target/durable/}, and a crash phase first deletes the previous run's checkpoint and
   * output.
   */
  public static void main(String[] args) throws Exception {
    String phase = args.length > 0 ? args[0] : "--phase=both";
    if (!List.of("--phase=both", "--phase=crash", "--phase=resume").contains(phase)) {
      throw new IllegalArgumentException(
          "unknown argument " + phase + "; use --phase=both, --phase=crash or --phase=resume");
    }
    Path output = DEFAULT_DIR.resolve("published.txt");
    var real = LlmProvider.resolve(placeholder());

    if (!phase.equals("--phase=resume")) {
      // A clean start: forget earlier runs of this thread and their output.
      saver(DEFAULT_DIR).deleteFile(config());
      Files.deleteIfExists(output);
      var llm = new ObservedLlm(real, Integer.MAX_VALUE);
      try {
        start(build(llm, saver(DEFAULT_DIR), output, "translate"));
        System.out.println("Phase 1 finished without crashing?");
      } catch (Exception e) {
        System.out.println("Phase 1: " + rootMessage(e) + " (" + llm.calls() + " model calls)");
      }
    }
    if (!phase.equals("--phase=crash")) {
      // New saver, new graph, new model wrapper: only the files on disk carry over.
      var llm = new ObservedLlm(real, Integer.MAX_VALUE);
      var result = resume(build(llm, saver(DEFAULT_DIR), output, null));
      System.out.println(
          "Phase 2: resumed from disk, "
              + llm.calls()
              + " model call(s); "
              + result.published().orElse("not published"));
      System.out.println(
          "Output file: " + Files.readString(output, StandardCharsets.UTF_8).strip());
    }
  }

  private static String rootMessage(Throwable e) {
    Throwable t = e;
    while (t.getCause() != null) {
      t = t.getCause();
    }
    return t.getMessage();
  }
}
