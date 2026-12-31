package com.learning.agents.harness.eval;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.learning.agents.harness.core.AgentEvent;
import com.learning.agents.harness.core.AgentEvent.Kind;
import com.learning.agents.harness.core.AgentLoop;
import com.learning.agents.harness.core.Outcome;
import com.learning.agents.harness.core.StopReason;
import com.learning.agents.harness.core.Tool;
import com.learning.agents.harness.core.ToolRegistry;
import com.learning.agents.llm.LlmProvider;
import com.learning.agents.llm.PromptText;
import com.learning.agents.llm.ScriptedLlm;
import com.learning.agents.llm.Sha256;
import com.learning.agents.ops.RecordReplayLlm;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.regex.Pattern;

/**
 * A trace debugger (chapter 89): read a recorded run like a debugger. Step through it, find the
 * first bad step, fork the run from a step with one tool result changed, and diff two runs.
 *
 * <p><b>The trace format.</b> The harness's {@link AgentEvent}s (chapter 73) are the shared trace.
 * A saved trace is those events as JSON lines, one event per line, UTF-8, in order. The fields of a
 * line are {@code seq} (1, 2, 3, ... with no gaps or repeats), {@code kind} (an {@link
 * AgentEvent.Kind} name), {@code turn}, {@code argChars}, {@code resultChars}, {@code elapsedMs}
 * and, when they apply, {@code tool}, {@code outcome} and {@code reason}. A run recorded <em>with
 * content</em> adds {@code task} (on line 1), {@code reply} and {@code promptSha} (on the turn's
 * {@code TURN_STARTED} line), {@code args} and {@code argsHash} (on {@code TOOL_CALLED}), {@code
 * result} (on {@code TOOL_RETURNED}) and {@code answer} (on {@code STOPPED}). A run recorded with
 * sizes only has {@code promptSha} and {@code argsHash} (hashes, never text) and none of the
 * others. The debugger works on both; only {@link #fork} needs content.
 *
 * <p><b>The loader is strict and bounded.</b> A file over {@value #MAX_FILE_BYTES} bytes, a trace
 * of more than {@value #MAX_LINES} lines, or a line over {@value #MAX_LINE_BYTES} bytes is refused.
 * A bad line in the middle is a {@link TraceFormatException} naming the line number with a fixed
 * message that never repeats the line. Unknown event kinds and unknown fields are rejected, not
 * ignored; a repeated or skipped {@code seq} is rejected. The one tolerated damage is a <em>last
 * line with no newline that is not valid JSON</em> (a run killed while writing): it is dropped and
 * {@link Trace#truncated()} is set, and the report says so.
 *
 * <p><b>Untrusted text.</b> Recorded text is data. It is shown only when the run recorded it, and
 * then flattened to one line, cut to {@value #SHOWN_CHARS} chars, escaped with {@link
 * PromptText#escape} and fenced in {@code <recorded>} tags, so a recorded {@code FINAL:} line or a
 * closing tag never acts as anything. Nothing here parses a recorded reply for labels, and nothing
 * is logged.
 *
 * <p><b>First bad step.</b> Three rules, checked in this order. {@link Rule#TOOL_ERROR}: a tool ran
 * and threw (a rejected reply, such as an unknown tool, is shown in the list but is not a tool
 * error). {@link Rule#REPEATED_CALL}: a tool ran with the same arguments hash as an earlier step,
 * or the loop stopped a third identical call. {@link Rule#OFF_GOLDEN}: the tools that ran, in
 * order, stop matching a golden list of tool names, or the run stops before the list ends; this is the exact-order mode of {@code
 * ops.TrajectoryEval} on tool names (that class's matcher is package-private and compares inputs
 * too, so this is a small matcher of the same idea). When several fire, the earliest step wins, and
 * a tie goes to the earlier rule.
 *
 * <p><b>Fork.</b> {@link #fork} runs the loop again with the recorded model replies of steps 1 to N
 * served by {@link RecordReplayLlm} in replay mode from a cassette built from the trace, the
 * recorded tool results of steps before N, one changed result at step N, and the live model and
 * live tools after it. A model call 1 to N whose prompt differs from the recorded one, or that has
 * no recorded reply, fails with a {@link ForkException}; it never falls through to the live model.
 * The original {@link Trace} is immutable and is never changed. Honest limits: a replayed tool
 * error comes back as the recorded text from a tool that did not fail, so its outcome in the fork
 * reads {@code TOOL_OK} (the prompt is the same); only one tool result can be changed; and the live
 * model after N is not deterministic with a real model.
 */
public final class TraceDebugger {

  /** The largest trace file read, in bytes. */
  public static final int MAX_FILE_BYTES = 1_048_576;

  /** The most lines (events) a trace may have. */
  public static final int MAX_LINES = 500;

  /** The longest line, in bytes. */
  public static final int MAX_LINE_BYTES = 64_000;

  /** The longest recorded text field, in chars; a longer result is not recorded. */
  public static final int MAX_CONTENT_CHARS = 4_000;

  private static final String OVER_LONG_MARK = Character.toString(0x1F4CF);

  /** A recorded reply may be this long: {@link #MAX_CONTENT_CHARS} and the mark of a cut one. */
  private static final int MAX_RECORDED_REPLY_CHARS = MAX_CONTENT_CHARS + 2;

  /** The most chars of recorded text printed. */
  public static final int SHOWN_CHARS = 60;

  private static final String TRUNCATED_NOTE = "the last line was cut off and ignored";
  private static final Pattern TOOL_NAME = Pattern.compile("[a-z][a-z0-9_]{0,31}");
  private static final Pattern SHA = Pattern.compile("[0-9a-f]{64}");
  private static final Pattern SHORT_HASH = Pattern.compile("[0-9a-f]{16}");
  private static final ObjectMapper JSON =
      new ObjectMapper(
              JsonFactory.builder()
                  .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
                  .streamReadConstraints(
                      StreamReadConstraints.builder()
                          .maxNestingDepth(2)
                          .maxStringLength(MAX_RECORDED_REPLY_CHARS)
                          .build())
                  .build())
          .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
  private static final Set<String> FIELDS =
      Set.of(
          "seq",
          "kind",
          "turn",
          "tool",
          "argChars",
          "resultChars",
          "elapsedMs",
          "outcome",
          "reason",
          "task",
          "promptSha",
          "reply",
          "argsHash",
          "args",
          "result",
          "answer");

  private TraceDebugger() {}

  // ---------------------------------------------------------------- model

  /** One line of a saved trace: an {@link AgentEvent} plus the content the run recorded. */
  public record Event(
      int seq,
      Kind kind,
      int turn,
      String tool,
      int argChars,
      int resultChars,
      long elapsedMs,
      Outcome outcome,
      StopReason reason,
      String task,
      String promptSha,
      String reply,
      String argsHash,
      String args,
      String result,
      String answer) {}

  /**
   * A loaded run.
   *
   * @param events the events in order
   * @param truncated whether a cut-off last line was dropped
   */
  public record Trace(List<Event> events, boolean truncated) {

    /** Copies the list, so a trace cannot change after it is built. */
    public Trace {
      events = List.copyOf(events);
    }

    /** Why the run ended, or empty for a trace cut off before its last event. */
    public Optional<StopReason> stopReason() {
      return events.stream().filter(e -> e.kind() == Kind.STOPPED).map(Event::reason).findFirst();
    }

    /** The final answer, when the run recorded content. */
    public Optional<String> answer() {
      return events.stream().map(Event::answer).filter(a -> a != null).findFirst();
    }

    /** The task, when the run recorded content. */
    public Optional<String> task() {
      return events.stream().map(Event::task).filter(a -> a != null).findFirst();
    }

    /** One {@link Step} per turn, in order. */
    public List<Step> steps() {
      var byTurn = new LinkedHashMap<Integer, StepBuilder>();
      for (Event e : events) {
        if (e.turn() >= 1) {
          byTurn.computeIfAbsent(e.turn(), StepBuilder::new).add(e);
        }
      }
      return byTurn.values().stream().map(StepBuilder::build).toList();
    }

    /** The trace as JSON lines, the format {@link #parse} reads. */
    public String toLines() {
      var sb = new StringBuilder();
      for (Event e : events) {
        ObjectNode n = JSON.createObjectNode();
        n.put("seq", e.seq());
        n.put("kind", e.kind().name());
        n.put("turn", e.turn());
        putIf(n, "tool", e.tool());
        n.put("argChars", e.argChars());
        n.put("resultChars", e.resultChars());
        n.put("elapsedMs", e.elapsedMs());
        putIf(n, "outcome", e.outcome() == null ? null : e.outcome().name());
        putIf(n, "reason", e.reason() == null ? null : e.reason().name());
        putIf(n, "task", e.task());
        putIf(n, "promptSha", e.promptSha());
        putIf(n, "reply", e.reply());
        putIf(n, "argsHash", e.argsHash());
        putIf(n, "args", e.args());
        putIf(n, "result", e.result());
        putIf(n, "answer", e.answer());
        sb.append(n).append('\n');
      }
      return sb.toString();
    }

    private static void putIf(ObjectNode n, String key, String value) {
      if (value != null) {
        n.put(key, value);
      }
    }
  }

  /**
   * One turn of a run, as the step list shows it.
   *
   * @param turn the step number (the turn, from 1)
   * @param tool the tool named, or {@code null}
   * @param outcome how the turn ended; {@code FINAL} and {@code BUDGET} are taken from the stop
   * @param argChars size of the arguments
   * @param resultChars size of the result or the error report
   * @param elapsedMs milliseconds since the run started, at the turn's last event
   * @param ran whether a tool handler was called
   * @param returned whether a tool result was produced (the step has a result to change)
   * @param promptSha hash of the turn's prompt, or {@code null}
   * @param reply the recorded model reply, or {@code null} when not recorded
   * @param argsHash hash of the canonical call, or {@code null}
   * @param args the recorded canonical call, or {@code null}
   * @param result the recorded raw result, or {@code null}
   */
  public record Step(
      int turn,
      String tool,
      Outcome outcome,
      int argChars,
      int resultChars,
      long elapsedMs,
      boolean ran,
      boolean returned,
      String promptSha,
      String reply,
      String argsHash,
      String args,
      String result) {

    /** Whether the step is a tool error (the tool ran and threw). */
    public boolean isError() {
      return outcome == Outcome.TOOL_ERROR;
    }
  }

  private static final class StepBuilder {
    private final int turn;
    private String tool;
    private Outcome outcome;
    private int argChars;
    private int resultChars;
    private long elapsedMs;
    private boolean ran;
    private boolean returned;
    private String promptSha;
    private String reply;
    private String argsHash;
    private String args;
    private String result;

    StepBuilder(int turn) {
      this.turn = turn;
    }

    void add(Event e) {
      elapsedMs = Math.max(elapsedMs, e.elapsedMs());
      if (e.tool() != null) {
        tool = e.tool();
      }
      argChars = Math.max(argChars, e.argChars());
      switch (e.kind()) {
        case TURN_STARTED -> {
          promptSha = e.promptSha();
          reply = e.reply();
        }
        case TOOL_CALLED -> {
          ran = true;
          argsHash = e.argsHash();
          args = e.args();
        }
        case TOOL_RETURNED -> {
          returned = true;
          resultChars = e.resultChars();
          outcome = e.outcome();
          result = e.result();
        }
        case REPLY_REJECTED -> {
          resultChars = e.resultChars();
          outcome = e.outcome();
        }
        case STOPPED -> {
          if (outcome == null && e.reason() == StopReason.FINAL_ANSWER) {
            outcome = Outcome.FINAL;
          } else if (outcome == null && e.reason() == StopReason.TOKEN_BUDGET) {
            outcome = Outcome.BUDGET;
          }
        }
        default -> {}
      }
    }

    Step build() {
      return new Step(
          turn,
          tool,
          outcome,
          argChars,
          resultChars,
          elapsedMs,
          ran,
          returned,
          promptSha,
          reply,
          argsHash,
          args,
          result);
    }
  }

  /** A trace that cannot be loaded; the message is fixed text and a line number, never the line. */
  public static final class TraceFormatException extends IllegalArgumentException {
    private static final long serialVersionUID = 1L;

    TraceFormatException(String message) {
      super(message);
    }
  }

  /** A fork that cannot continue; the message is fixed text, never prompt or reply text. */
  public static final class ForkException extends IllegalStateException {
    private static final long serialVersionUID = 1L;

    ForkException(String message) {
      super(message);
    }
  }

  // ---------------------------------------------------------------- recording

  /** A run and its trace. */
  public record RecordedRun(AgentLoop.Result result, Trace trace) {}

  private static final class TurnData {
    String promptSha;
    String reply;
    String argsHash;
    String args;
    String result;
  }

  /** The SHA-256 key {@link RecordReplayLlm} gives a prompt (line endings normalized). */
  static String promptKey(String prompt) {
    return sha256(prompt.replace("\r\n", "\n").replace('\r', '\n'));
  }

  private static String sha256(String text) {
    return Sha256.hex(text);
  }

  /**
   * Runs {@code task} through {@link AgentLoop} and captures its trace.
   *
   * @param content whether to record the task, replies, calls, results and answer (sizes, tools,
   *     hashes and errors are always recorded)
   * @param clock nanosecond clock for the loop, so tests never sleep
   */
  public static RecordedRun record(
      String task,
      Function<String, String> llm,
      ToolRegistry tools,
      boolean content,
      LongSupplier clock) {
    var events = new ArrayList<AgentEvent>();
    var turns = new ArrayList<TurnData>();
    Function<String, String> recordingLlm =
        prompt -> {
          var data = new TurnData();
          data.promptSha = promptKey(prompt);
          turns.add(data);
          String reply = llm.apply(prompt);
          data.reply = recordedReply(reply == null ? "" : reply);
          return reply;
        };
    var wrapped = new ArrayList<Tool>();
    for (String name : tools.names()) {
      Tool t = tools.find(name).orElseThrow();
      wrapped.add(
          new Tool(
              t.name(),
              t.description(),
              t.params(),
              t.tier(),
              args -> runRecorded(t, args, turns.getLast()),
              t.idempotent()));
    }
    var loop = new AgentLoop(recordingLlm, ToolRegistry.of(wrapped), clock, events::add);
    AgentLoop.Result result = loop.run(task);
    var out = new ArrayList<Event>();
    for (AgentEvent e : events) {
      TurnData d = e.turn() >= 1 && e.turn() <= turns.size() ? turns.get(e.turn() - 1) : null;
      out.add(toEvent(e, d, task, result, content));
    }
    return new RecordedRun(result, new Trace(out, false));
  }

  /**
   * The copy of a reply a trace keeps. One the loop refused as too long stays over the loop's
   * limit, so a replay refuses it too. The mark is a surrogate pair: the loop's cut for the
   * transcript then gives the same text in the replay as in the recording.
   */
  private static String recordedReply(String reply) {
    String cut = PromptText.truncate(reply, AgentLoop.MAX_REPLY_CHARS);
    return reply.length() > AgentLoop.MAX_REPLY_CHARS ? cut + OVER_LONG_MARK : cut;
  }

  private static String runRecorded(Tool tool, Map<String, Object> args, TurnData data)
      throws Exception {
    String canonical = Tool.canonical(tool.name(), args);
    data.argsHash = sha256(canonical).substring(0, 16);
    data.args = canonical;
    try {
      String out = String.valueOf(tool.handler().run(args));
      data.result = out;
      return out;
    } catch (InterruptedException e) {
      data.result = "the tool was interrupted";
      throw e;
    } catch (Exception e) {
      data.result = "the tool failed with " + e.getClass().getSimpleName() + ": " + e.getMessage();
      throw e;
    }
  }

  private static Event toEvent(
      AgentEvent e, TurnData d, String task, AgentLoop.Result result, boolean content) {
    boolean turnStart = d != null && e.kind() == Kind.TURN_STARTED;
    boolean called = d != null && e.kind() == Kind.TOOL_CALLED;
    boolean returned =
        content
            && d != null
            && e.kind() == Kind.TOOL_RETURNED
            && d.result != null
            && d.result.length() <= MAX_CONTENT_CHARS;
    boolean finished = content && e.kind() == Kind.STOPPED && e.reason() == StopReason.FINAL_ANSWER;
    return new Event(
        e.seq(),
        e.kind(),
        e.turn(),
        e.tool(),
        e.argChars(),
        e.resultChars(),
        e.elapsedMs(),
        e.outcome(),
        e.reason(),
        content && e.seq() == 1 ? PromptText.truncate(task, AgentLoop.MAX_TASK_CHARS) : null,
        turnStart ? d.promptSha : null,
        turnStart && content ? d.reply : null,
        called ? d.argsHash : null,
        called && content ? d.args : null,
        returned ? d.result : null,
        finished ? PromptText.truncate(result.answer(), MAX_CONTENT_CHARS) : null);
  }

  // ---------------------------------------------------------------- loading

  /** Loads a trace file; see the class comment for the limits and the one tolerated damage. */
  public static Trace load(Path file) throws IOException {
    if (Files.size(file) > MAX_FILE_BYTES) {
      throw new TraceFormatException("the trace file is larger than " + MAX_FILE_BYTES + " bytes");
    }
    try (InputStream in = Files.newInputStream(file)) {
      return load(in);
    }
  }

  /** Loads a trace from a stream, reading at most {@value #MAX_FILE_BYTES} bytes. */
  public static Trace load(InputStream in) throws IOException {
    byte[] bytes = in.readNBytes(MAX_FILE_BYTES + 1);
    if (bytes.length > MAX_FILE_BYTES) {
      throw new TraceFormatException("the trace is larger than " + MAX_FILE_BYTES + " bytes");
    }
    return parse(bytes);
  }

  /** Parses trace bytes (JSON lines). */
  public static Trace parse(byte[] bytes) {
    var events = new ArrayList<Event>();
    boolean truncated = false;
    int start = 0;
    int lineNo = 0;
    while (start < bytes.length) {
      int end = start;
      while (end < bytes.length && bytes[end] != '\n') {
        end++;
      }
      lineNo++;
      if (lineNo > MAX_LINES) {
        throw new TraceFormatException("the trace has more than " + MAX_LINES + " lines");
      }
      if (end - start > MAX_LINE_BYTES) {
        throw new TraceFormatException(
            "trace line " + lineNo + ": longer than " + MAX_LINE_BYTES + " bytes");
      }
      Optional<Event> event =
          parseLine(bytes, start, end, lineNo, events.size() + 1, end < bytes.length);
      if (event.isPresent()) {
        events.add(event.get());
      } else {
        truncated = true;
      }
      start = end + 1;
    }
    if (events.isEmpty()) {
      throw new TraceFormatException("the trace has no events");
    }
    return new Trace(events, truncated);
  }

  /** Returns the event, or empty for an unterminated last line that is not valid JSON. */
  private static Optional<Event> parseLine(
      byte[] bytes, int start, int end, int lineNo, int expectedSeq, boolean terminated) {
    String text;
    JsonNode root;
    try {
      text =
          StandardCharsets.UTF_8
              .newDecoder()
              .onMalformedInput(CodingErrorAction.REPORT)
              .onUnmappableCharacter(CodingErrorAction.REPORT)
              .decode(ByteBuffer.wrap(bytes, start, end - start))
              .toString();
      root = JSON.readTree(text);
    } catch (CharacterCodingException | JsonProcessingException e) {
      if (!terminated) {
        return Optional.empty();
      }
      throw fail(lineNo, e instanceof JsonProcessingException ? "not valid JSON" : "not UTF-8");
    }
    if (root == null || !root.isObject()) {
      throw fail(lineNo, "not one JSON object");
    }
    return Optional.of(eventFromJson(root, lineNo, expectedSeq));
  }

  private static TraceFormatException fail(int lineNo, String why) {
    return new TraceFormatException("trace line " + lineNo + ": " + why);
  }

  private static Event eventFromJson(JsonNode n, int lineNo, int expectedSeq) {
    for (var it = n.fieldNames(); it.hasNext(); ) {
      if (!FIELDS.contains(it.next())) {
        throw fail(lineNo, "unknown field");
      }
    }
    int seq = intField(n, "seq", lineNo);
    if (seq != expectedSeq) {
      throw fail(lineNo, "seq is repeated or out of order");
    }
    Kind kind = enumField(n, "kind", Kind.class, lineNo);
    if (kind == null) {
      throw fail(lineNo, "kind is missing");
    }
    String tool = stringField(n, "tool", lineNo);
    if (tool != null && !TOOL_NAME.matcher(tool).matches()) {
      throw fail(lineNo, "tool is not a tool name");
    }
    return new Event(
        seq,
        kind,
        intField(n, "turn", lineNo),
        tool,
        intField(n, "argChars", lineNo),
        intField(n, "resultChars", lineNo),
        longField(n, "elapsedMs", lineNo),
        enumField(n, "outcome", Outcome.class, lineNo),
        enumField(n, "reason", StopReason.class, lineNo),
        stringField(n, "task", lineNo),
        hashField(n, "promptSha", SHA, lineNo),
        replyField(n, lineNo),
        hashField(n, "argsHash", SHORT_HASH, lineNo),
        stringField(n, "args", lineNo),
        stringField(n, "result", lineNo),
        stringField(n, "answer", lineNo));
  }

  private static int intField(JsonNode n, String name, int lineNo) {
    JsonNode v = n.get(name);
    if (v == null || !v.isIntegralNumber() || !v.canConvertToInt() || v.intValue() < 0) {
      throw fail(lineNo, name + " is missing or not a count");
    }
    return v.intValue();
  }

  private static long longField(JsonNode n, String name, int lineNo) {
    JsonNode v = n.get(name);
    if (v == null || !v.isIntegralNumber() || !v.canConvertToLong() || v.longValue() < 0) {
      throw fail(lineNo, name + " is missing or not a count");
    }
    return v.longValue();
  }

  /** A reply: a short string, or one the loop refused as too long, which ends in the mark. */
  private static String replyField(JsonNode n, int lineNo) {
    JsonNode v = n.get("reply");
    if (v != null && v.isTextual() && v.textValue().endsWith(OVER_LONG_MARK)) {
      return v.textValue().length() <= MAX_RECORDED_REPLY_CHARS
          ? v.textValue()
          : stringField(n, "reply", lineNo);
    }
    return stringField(n, "reply", lineNo);
  }

  private static String stringField(JsonNode n, String name, int lineNo) {
    JsonNode v = n.get(name);
    if (v == null) {
      return null;
    }
    if (!v.isTextual() || v.textValue().length() > MAX_CONTENT_CHARS) {
      throw fail(lineNo, name + " is not a short string");
    }
    return v.textValue();
  }

  private static String hashField(JsonNode n, String name, Pattern shape, int lineNo) {
    String s = stringField(n, name, lineNo);
    if (s != null && !shape.matcher(s).matches()) {
      throw fail(lineNo, name + " is not a hash");
    }
    return s;
  }

  private static <E extends Enum<E>> E enumField(
      JsonNode n, String name, Class<E> type, int lineNo) {
    String s = stringField(n, name, lineNo);
    if (s == null) {
      return null;
    }
    try {
      return Enum.valueOf(type, s);
    } catch (IllegalArgumentException e) {
      throw fail(lineNo, "unknown " + name);
    }
  }

  // ---------------------------------------------------------------- printing

  /** Flattens, cuts, escapes and fences recorded text so it can only be read, never acted on. */
  static String fenced(String text) {
    String flat = text.replaceAll("[\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}\\s]+", " ").strip();
    return "<recorded>" + PromptText.escape(PromptText.truncate(flat, SHOWN_CHARS)) + "</recorded>";
  }

  /**
   * The step list: turn, tool, outcome, result size, error flag and elapsed time per step, then
   * recorded text (fenced) under a step when the run recorded it.
   */
  public static List<String> renderSteps(Trace trace) {
    var lines = new ArrayList<String>();
    lines.add(
        String.format(
            Locale.ROOT,
            "%4s  %-14s %-13s %7s  %-5s %8s",
            "turn",
            "tool",
            "outcome",
            "result",
            "error",
            "elapsed"));
    for (Step s : trace.steps()) {
      lines.add(
          String.format(
              Locale.ROOT,
              "%4d  %-14s %-13s %7d  %-5s %5d ms",
              s.turn(),
              s.tool() == null ? "-" : s.tool(),
              s.outcome() == null ? "-" : s.outcome().name(),
              s.resultChars(),
              s.isError() ? "yes" : "no",
              s.elapsedMs()));
      if (s.reply() != null) {
        lines.add("        reply:  " + fenced(s.reply()));
      }
      if (s.args() != null) {
        lines.add("        call:   " + fenced(s.args()));
      }
      if (s.result() != null) {
        lines.add("        result: " + fenced(s.result()));
      }
    }
    String stop = trace.stopReason().map(Enum::name).orElse("none (the trace ends early)");
    lines.add("stopped: " + stop + (trace.truncated() ? " (" + TRUNCATED_NOTE + ")" : ""));
    return lines;
  }

  // ---------------------------------------------------------------- first bad step

  /** The rules that name a likely first bad step, in the order that breaks ties. */
  public enum Rule {
    /** A tool ran and threw. */
    TOOL_ERROR,
    /** A call repeated an earlier call's tool and arguments. */
    REPEATED_CALL,
    /** The tools that ran stopped matching the golden list. */
    OFF_GOLDEN
  }

  /**
   * A likely first bad step.
   *
   * @param turn the step
   * @param rule the rule that fired
   * @param why fixed text saying why
   */
  public record Finding(int turn, Rule rule, String why) {}

  /**
   * Every rule's earliest finding, ordered by step and then rule. The first is the winner. A clean
   * trace gives an empty list.
   *
   * @param golden the tool names a good run calls, in order; empty to skip that rule
   */
  public static List<Finding> findings(Trace trace, List<String> golden) {
    var found = new ArrayList<Finding>();
    List<Step> steps = trace.steps();
    steps.stream()
        .filter(Step::isError)
        .findFirst()
        .ifPresent(s ->
            found.add(
                new Finding(
                    s.turn(),
                    Rule.TOOL_ERROR,
                    "the tool " + s.tool() + " ran and failed; nothing before it did")));
    var seen = new LinkedHashMap<String, Integer>();
    for (Step s : steps) {
      if (s.outcome() == Outcome.NO_PROGRESS) {
        found.add(
            new Finding(
                s.turn(),
                Rule.REPEATED_CALL,
                "the loop stopped a third identical call to " + s.tool()));
        break;
      }
      if (s.ran() && s.argsHash() != null) {
        String key = s.tool() + "/" + s.argsHash();
        Integer first = seen.putIfAbsent(key, s.turn());
        if (first != null) {
          found.add(
              new Finding(
                  s.turn(),
                  Rule.REPEATED_CALL,
                  "the same call to " + s.tool() + " as step " + first));
          break;
        }
      }
    }
    int next = 0;
    for (Step s : steps) {
      if (golden.isEmpty() || !s.ran()) {
        continue;
      }
      if (next >= golden.size() || !golden.get(next).equals(s.tool())) {
        found.add(
            new Finding(
                s.turn(),
                Rule.OFF_GOLDEN,
                next >= golden.size()
                    ? "a call to " + s.tool() + " after the golden trajectory ended"
                    : "called "
                        + s.tool()
                        + " where the golden trajectory has "
                        + golden.get(next)));
        break;
      }
      next++;
    }
    boolean offAlready = found.stream().anyMatch(f -> f.rule() == Rule.OFF_GOLDEN);
    int missingFrom = next;
    if (!offAlready && missingFrom < golden.size()) {
      // A trace with no STOPPED line was cut off: the missing calls may simply not be in it.
      trace.events().stream()
          .filter(e -> e.kind() == Kind.STOPPED)
          .findFirst()
          .ifPresent(
              stop ->
                  found.add(
                      new Finding(
                          stop.turn(),
                          Rule.OFF_GOLDEN,
                          "the run stopped where the golden trajectory has "
                              + golden.get(missingFrom))));
    }
    found.sort(Comparator.comparingInt(Finding::turn).thenComparing(Finding::rule));
    return List.copyOf(found);
  }

  // ---------------------------------------------------------------- fork

  /**
   * What a fork produced.
   *
   * @param run the new run and its trace (recorded with content)
   * @param recordedModelCalls model calls served from the recording
   * @param liveModelCalls model calls served by the live model; the two add up to the run's model
   *     calls
   * @param replayedToolRuns tool runs served from recorded results, the changed one included
   * @param liveToolRuns tool runs by the live tools
   */
  public record ForkResult(
      RecordedRun run,
      int recordedModelCalls,
      int liveModelCalls,
      int replayedToolRuns,
      int liveToolRuns) {}

  /**
   * Replays {@code trace} up to step {@code step}, replaces that step's tool result with {@code
   * replacement}, and continues with {@code liveLlm} and {@code liveTools}.
   *
   * @throws IllegalArgumentException when {@code step} is out of range or has no tool result
   * @throws ForkException when the trace lacks content or the replay does not match
   */
  public static ForkResult fork(
      Trace trace,
      int step,
      String replacement,
      Function<String, String> liveLlm,
      ToolRegistry liveTools,
      LongSupplier clock) {
    List<Step> steps = trace.steps();
    if (step < 1 || step > steps.size()) {
      throw new IllegalArgumentException("step must be from 1 to " + steps.size());
    }
    if (replacement == null || replacement.length() > MAX_CONTENT_CHARS) {
      throw new IllegalArgumentException(
          "the replacement must be 0 to " + MAX_CONTENT_CHARS + " chars");
    }
    if (!steps.get(step - 1).returned()) {
      throw new IllegalArgumentException("step " + step + " has no tool result to replace");
    }
    String task =
        trace
            .task()
            .orElseThrow(
                () -> new ForkException("the trace has no recorded task; it cannot be forked"));
    var recordedResults = new ArrayList<Step>();
    var replies = new LinkedHashMap<String, List<String>>();
    for (Step s : steps.subList(0, step)) {
      if (s.promptSha() == null || s.reply() == null) {
        throw new ForkException(
            "the trace has no recorded reply for step " + s.turn() + "; it cannot be forked");
      }
      replies.computeIfAbsent(s.promptSha(), k -> new ArrayList<>()).add(s.reply());
      if (s.returned()) {
        if (s.result() == null && s.turn() < step) {
          throw new ForkException(
              "the trace has no recorded result for step " + s.turn() + "; it cannot be forked");
        }
        recordedResults.add(s);
      }
    }
    Path cassette = writeCassette(replies);
    try {
      return runFork(task, step, replacement, liveLlm, liveTools, clock, cassette, recordedResults);
    } finally {
      deleteQuietly(cassette);
    }
  }

  private static void deleteQuietly(Path file) {
    try {
      Files.deleteIfExists(file);
    } catch (IOException e) {
      // Best effort: the file is an empty-named temp file holding only replies already in the
      // trace.
      file.toFile().deleteOnExit();
    }
  }

  private static ForkResult runFork(
      String task,
      int step,
      String replacement,
      Function<String, String> liveLlm,
      ToolRegistry liveTools,
      LongSupplier clock,
      Path cassette,
      List<Step> recordedResults) {
    var replay =
        new RecordReplayLlm(
            prompt -> {
              throw new ForkException("replay reached the model");
            },
            RecordReplayLlm.Mode.REPLAY,
            cassette,
            "trace");
    int[] counts = new int[4]; // recorded model, live model, replayed tool, live tool
    ForkException[] failure = new ForkException[1];
    Function<String, String> llm =
        prompt -> {
          if (failure[0] != null) {
            // The loop turns a tool handler's exception into a tool error, so a mismatch found
            // there stops the run here, at the next model call, before anything goes live.
            throw failure[0];
          }
          int call = counts[0] + counts[1] + 1;
          if (call > step) {
            String reply = liveLlm.apply(prompt);
            counts[1]++;
            return reply;
          }
          try {
            String reply = replay.apply(prompt);
            counts[0]++;
            return reply;
          } catch (RecordReplayLlm.MissingRecordingException e) {
            throw new ForkException(
                "replay mismatch at model call "
                    + call
                    + ": the prompt differs from the recorded one; the fork stopped and nothing"
                    + " went to the live model");
          }
        };
    var tools = new ArrayList<Tool>();
    for (String name : liveTools.names()) {
      Tool t = liveTools.find(name).orElseThrow();
      tools.add(
          new Tool(
              t.name(),
              t.description(),
              t.params(),
              t.tier(),
              args -> {
                int run = counts[2] + 1;
                if (run > recordedResults.size()) {
                  counts[3]++;
                  return t.handler().run(args);
                }
                Step recorded = recordedResults.get(run - 1);
                if (!t.name().equals(recorded.tool())) {
                  failure[0] =
                      new ForkException(
                          "replay mismatch at tool run " + run + ": a different tool was called");
                  throw failure[0];
                }
                counts[2]++;
                return run == recordedResults.size() ? replacement : recorded.result();
              },
              t.idempotent()));
    }
    RecordedRun run = record(task, llm, ToolRegistry.of(tools), true, clock);
    if (failure[0] != null) {
      throw failure[0];
    }
    if (counts[0] < step) {
      throw new ForkException("the fork ended before step " + step + " was replayed");
    }
    return new ForkResult(run, counts[0], counts[1], counts[2], counts[3]);
  }

  private static Path writeCassette(Map<String, List<String>> replies) {
    var entries = new ArrayList<Map<String, Object>>();
    replies.forEach((key, list) ->
        entries.add(Map.of("key", key, "promptPreview", "", "replies", List.copyOf(list))));
    try {
      Path file = Files.createTempFile("trace-fork", ".json");
      JSON.writeValue(
          file.toFile(), Map.of("version", 1, "model", "trace", "entries", List.copyOf(entries)));
      return file;
    } catch (IOException e) {
      throw new UncheckedIOException("could not write the temporary cassette", e);
    }
  }

  // ---------------------------------------------------------------- diff

  /** How a step compares between two runs. */
  public enum Status {
    /** The same tool, outcome, call, result size and recorded text. */
    SAME,
    /** Both runs have the step and something differs. */
    CHANGED,
    /** Only the left run has the step. */
    ONLY_LEFT,
    /** Only the right run has the step. */
    ONLY_RIGHT
  }

  /**
   * One aligned row.
   *
   * @param turn the step
   * @param status how the sides compare
   * @param left the left step, or {@code null}
   * @param right the right step, or {@code null}
   * @param differences names of what differs, for {@link Status#CHANGED}
   */
  public record DiffRow(int turn, Status status, Step left, Step right, List<String> differences) {}

  /** Aligns the steps of two runs by step number. */
  public static List<DiffRow> diff(Trace left, Trace right) {
    List<Step> l = left.steps();
    List<Step> r = right.steps();
    var rows = new ArrayList<DiffRow>();
    for (int i = 0; i < Math.max(l.size(), r.size()); i++) {
      Step a = i < l.size() ? l.get(i) : null;
      Step b = i < r.size() ? r.get(i) : null;
      if (b == null) {
        rows.add(new DiffRow(i + 1, Status.ONLY_LEFT, a, null, List.of()));
      } else if (a == null) {
        rows.add(new DiffRow(i + 1, Status.ONLY_RIGHT, null, b, List.of()));
      } else {
        var why = differences(a, b);
        rows.add(
            new DiffRow(
                i + 1, why.isEmpty() ? Status.SAME : Status.CHANGED, a, b, List.copyOf(why)));
      }
    }
    return List.copyOf(rows);
  }

  private static List<String> differences(Step a, Step b) {
    var why = new ArrayList<String>();
    if (!java.util.Objects.equals(a.tool(), b.tool())) {
      why.add("tool");
    }
    if (a.outcome() != b.outcome()) {
      why.add("outcome");
    }
    if (a.argChars() != b.argChars() || !java.util.Objects.equals(a.argsHash(), b.argsHash())) {
      why.add("call");
    }
    if (a.resultChars() != b.resultChars()) {
      why.add("result size");
    }
    if (a.result() != null && b.result() != null && !a.result().equals(b.result())) {
      why.add("result text");
    }
    if (a.reply() != null && b.reply() != null && !a.reply().equals(b.reply())) {
      why.add("reply text");
    }
    return why;
  }

  private static String cell(Step s) {
    if (s == null) {
      return "-";
    }
    return String.format(
        Locale.ROOT,
        "%s %s %dc",
        s.tool() == null ? "-" : s.tool(),
        s.outcome() == null ? "-" : s.outcome().name(),
        s.resultChars());
  }

  /** The diff as side-by-side lines; recorded text is shown only when both sides recorded it. */
  public static List<String> renderDiff(Trace left, Trace right) {
    var lines = new ArrayList<String>();
    lines.add(
        String.format(Locale.ROOT, "%4s  %-10s %-34s %-34s", "turn", "status", "left", "right")
            .stripTrailing());
    for (DiffRow row : diff(left, right)) {
      lines.add(
          String.format(
                  Locale.ROOT,
                  "%4d  %-10s %-34s %-34s%s",
                  row.turn(),
                  row.status(),
                  cell(row.left()),
                  cell(row.right()),
                  row.differences().isEmpty()
                      ? ""
                      : "  differs: " + String.join(", ", row.differences()))
              .stripTrailing());
      if (row.status() == Status.CHANGED
          && row.left().result() != null
          && row.right().result() != null
          && !row.left().result().equals(row.right().result())) {
        lines.add("        left result:  " + fenced(row.left().result()));
        lines.add("        right result: " + fenced(row.right().result()));
      }
    }
    return lines;
  }

  // ---------------------------------------------------------------- placeholder

  /** The task of the placeholder run. */
  static final String TASK = "What do 3 widgets cost in total?";

  /** The tools a good run of the placeholder task calls, in order. */
  static final List<String> GOLDEN = List.of("price_of", "multiply");

  /** The misleading error the stale price list reports for an item that is on the list. */
  static final String STALE_ERROR = "the price list has no item 'widget'";

  /** The corrected result that replaces it in the fork. */
  static final String CORRECTED = "widget: 5 dollars";

  /** The tools of the task; {@code stale} makes {@code price_of} report the misleading error. */
  static ToolRegistry tools(boolean stale) {
    return ToolRegistry.of(
        List.of(
            new Tool(
                "price_of",
                "Returns the price of one item",
                List.of(new Tool.Param("item", Tool.Type.STRING, true)),
                Tool.Tier.READ,
                args -> {
                  if (stale) {
                    throw new IllegalStateException(STALE_ERROR);
                  }
                  return args.get("item") + ": 5 dollars";
                }),
            new Tool(
                "multiply",
                "Multiplies two numbers",
                List.of(
                    new Tool.Param("a", Tool.Type.NUMBER, true),
                    new Tool.Param("b", Tool.Type.NUMBER, true)),
                Tool.Tier.READ,
                args -> Double.toString((Double) args.get("a") * (Double) args.get("b")))));
  }

  /**
   * The scripted model: asks for the price, multiplies when it gets one, retries once with a plural
   * when the price call fails, and gives up after a second failure.
   */
  static ScriptedLlm placeholder() {
    return ScriptedLlm.create()
        .when(prompt -> results(prompt) == 0, prompt -> "TOOL: price_of {\"item\": \"widget\"}")
        .when(
            prompt -> results(prompt) == 1 && lastResult(prompt).contains("failed"),
            prompt -> "TOOL: price_of {\"item\": \"widgets\"}")
        .when(
            prompt -> results(prompt) == 1 && lastResult(prompt).contains("5 dollars"),
            prompt -> "TOOL: multiply {\"a\": 5, \"b\": 3}")
        .when(
            prompt -> lastResult(prompt).contains("failed"),
            prompt -> "FINAL: I could not find a price for widget.")
        .otherwise("FINAL: The total is 15 dollars.");
  }

  private static int results(String prompt) {
    int n = 0;
    for (int i = prompt.indexOf("<result>"); i >= 0; i = prompt.indexOf("<result>", i + 1)) {
      n++;
    }
    return n;
  }

  private static String lastResult(String prompt) {
    int i = prompt.lastIndexOf("<result>");
    return i < 0 ? "" : prompt.substring(i);
  }

  /** The pass or fail verdict of the placeholder task: the answer must say 15 dollars. */
  static boolean passes(String answer) {
    return answer != null && answer.contains("is 15 dollars");
  }

  /** A deterministic clock that moves 5 ms per reading, so recordings are reproducible. */
  static LongSupplier steadyClock() {
    long[] now = {0};
    return () -> now[0] += 5_000_000L;
  }

  /** The failing run shipped as {@code /traces/failing-run.jsonl}, recorded with content. */
  static RecordedRun failingRun() {
    return record(TASK, placeholder(), tools(true), true, steadyClock());
  }

  private static String verdict(Trace t) {
    return t.answer().map(a -> passes(a) ? "PASS" : "FAIL").orElse("FAIL (no recorded answer)");
  }

  /** Loads the failing trace, finds its first bad step, forks it, and diffs the two runs. */
  public static void main(String[] args) throws IOException {
    System.out.println("Scripted run (placeholder model), not a measurement.");
    Trace failing;
    try (InputStream in = TraceDebugger.class.getResourceAsStream("/traces/failing-run.jsonl")) {
      if (in == null) {
        throw new IOException("the trace resource is missing; run with -Dexec.classpathScope=test");
      }
      failing = load(in);
    }
    System.out.println("Run 1: the recorded failing run");
    renderSteps(failing).forEach(l -> System.out.println("  " + l));
    System.out.println("  verdict: " + verdict(failing));
    System.out.println();
    List<Finding> found = findings(failing, GOLDEN);
    if (found.isEmpty()) {
      System.out.println("No bad step found.");
      return;
    }
    Finding first = found.get(0);
    System.out.println(
        "First bad step: " + first.turn() + " by rule " + first.rule() + " (" + first.why() + ")");
    found.stream()
        .skip(1)
        .forEach(f ->
            System.out.println(
                "  also fired: step " + f.turn() + " by rule " + f.rule() + " (" + f.why() + ")"));
    System.out.println();
    System.out.println(
        "Fork at step " + first.turn() + ": replace its result with " + fenced(CORRECTED));
    ForkResult fork =
        fork(
            failing,
            first.turn(),
            CORRECTED,
            LlmProvider.resolve(placeholder()),
            tools(false),
            steadyClock());
    renderSteps(fork.run().trace()).forEach(l -> System.out.println("  " + l));
    System.out.println(
        String.format(
            Locale.ROOT,
            "  model calls: %d recorded + %d live = %d; tool runs: %d replayed + %d live",
            fork.recordedModelCalls(),
            fork.liveModelCalls(),
            fork.run().result().modelCalls(),
            fork.replayedToolRuns(),
            fork.liveToolRuns()));
    System.out.println("  verdict: " + verdict(fork.run().trace()));
    System.out.println();
    System.out.println("Diff, recorded run (left) against fork (right)");
    renderDiff(failing, fork.run().trace()).forEach(l -> System.out.println("  " + l));
  }
}
