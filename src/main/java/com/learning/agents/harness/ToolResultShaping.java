package com.learning.agents.harness;

import com.learning.agents.harness.ShapedTools.Data;
import com.learning.agents.harness.ShapedTools.Mode;
import com.learning.agents.harness.core.AgentEvent;
import com.learning.agents.harness.core.AgentLoop;
import com.learning.agents.harness.core.SampleWorkspace;
import com.learning.agents.harness.core.StopReason;
import com.learning.agents.harness.core.ToolRegistry;
import com.learning.agents.llm.LlmProvider;
import com.learning.agents.llm.PromptText;
import com.learning.agents.llm.ScriptedLlm;
import com.learning.agents.ops.ObservedLlm;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Shaping tool results (chapter 76). What a tool returns goes straight into the model's context, so
 * the harness can shape it at the source: {@link ResultShaper} keeps the head and tail of a long
 * text with an exact marker and a true offset hint, pages lists with server-checked tokens,
 * summarises JSON by its structure, collapses repeated lines, describes binary data by type and
 * size, and says "0 files" instead of returning nothing. The task, "find which order's payment was
 * declined in app.log", runs twice on the example 41 {@link AgentLoop}, with raw results and with
 * shaped ones; for each run the sample prints the context tokens of every turn and whether the task
 * succeeded.
 *
 * <p><b>The comparison is scripted and proves nothing about real models.</b> {@link #placeholder()}
 * plays the story out on purpose: it follows an {@code offset=N} hint when a result carries one,
 * reads the line it names, and answers from what it found; when a result has no hint and no
 * declined payment it answers with the first order id it saw. With shaping on, the first result
 * carries the hint, so the script reads on to the failing line and answers correctly; with shaping
 * off the loop's own cap ({@value AgentLoop#MAX_RESULT_CHARS} chars, with a marker that has no
 * offset) cuts the log before that line, no hint appears, and the script answers from the visible
 * start of the log, which is a decoy. {@code LLM_BACKEND=ollama} runs the same two modes against a
 * real model, which is the real comparison; it was not run for this chapter.
 *
 * <p><b>What the numbers do and do not show.</b> The loop already caps every result, so raw results
 * cannot grow the context without bound here; shaping does not make this run cheaper (it takes more
 * turns), it makes the cut result <em>usable</em>: it says what is missing and how to read it. The
 * "tool result chars" column is the size of the result before the loop's cap, which is where
 * shaping saves. Shaping can also hide what the model needed (the middle of a log, a cut line), so
 * the marker is part of the design, not decoration.
 *
 * <p><b>Code is the authority.</b> Success is not the model's claim: code takes the order ids that
 * look like {@code X-123} out of the final answer, and the run succeeded only when the run ended in
 * a final answer and exactly one id is named, the right one.
 *
 * <p><b>Counters.</b> The context tokens of each turn are measured by wrapping the model once, with
 * {@link ObservedLlm#estimateTokens} (chars divided by four, rounded up); the per-turn numbers add
 * up to the run's total, which a test checks.
 *
 * <p><b>Safety and printing.</b> The logs and the API are in memory; the lister reads names under a
 * temporary copy of the sample workspace through {@link WorkspaceFiles}. No process and no network
 * are used. The sample prints numbers, enum names and the shaped output of its own fixed data; it
 * never prints or logs a prompt, a reply or what the model sent, and the model's final answer is
 * cut to {@value #MAX_PRINTED_ANSWER} chars with control characters replaced. The optional
 * command-line arguments are ignored.
 */
public final class ToolResultShaping {

  /** The id the task's answer must name. */
  static final String EXPECTED_ORDER = "B-742";

  /** The log the task is about. */
  static final String LOG = "app.log";

  /** The number of lines in the sample log. */
  static final int LOG_LINES = 400;

  /** The most chars of the final answer that are printed. */
  static final int MAX_PRINTED_ANSWER = 200;

  /** The token budget of one run. */
  static final int TOKEN_BUDGET = 20_000;

  /** The most tokens a reply may use, reserved before each call. */
  static final int MAX_REPLY_TOKENS = 200;

  private static final Pattern ORDER_ID = Pattern.compile("\\b[A-Z]-[0-9]+\\b");
  private static final Pattern DECLINED = Pattern.compile("declined order=([A-Z]-[0-9]+)");
  private static final Pattern HINT = Pattern.compile("call again with offset=([0-9]+)");
  private static final Pattern ORDER_FIELD = Pattern.compile("order=([A-Z]-[0-9]+)");

  private ToolResultShaping() {}

  /** One run's numbers. */
  record Report(
      String name,
      boolean success,
      StopReason reason,
      int turns,
      List<Integer> contextTokens,
      List<Integer> resultChars,
      int cutByLoop,
      String answer) {

    /** The context tokens of all turns together. */
    int totalTokens() {
      return contextTokens.stream().mapToInt(Integer::intValue).sum();
    }

    /** The largest context of one turn. */
    int peakTokens() {
      return contextTokens.stream().mapToInt(Integer::intValue).max().orElse(0);
    }

    /** The largest tool result of the run, before the loop's cap. */
    int largestResultChars() {
      return resultChars.stream().mapToInt(Integer::intValue).max().orElse(0);
    }
  }

  // ---- the data ------------------------------------------------------------------------------

  /** The sample log: {@value #LOG_LINES} lines, a decoy warning on line 3, the failure on 24. */
  static String sampleLog() {
    var lines = new ArrayList<String>();
    for (int i = 1; i <= LOG_LINES; i++) {
      String stamp = String.format(Locale.ROOT, "09:%02d:%02d", i / 60, i % 60);
      String line;
      if (i == 1) {
        line = stamp + " INFO  service starting version=4.2.0 build=2291";
      } else if (i == 2) {
        line = stamp + " INFO  configuration loaded file=app.yaml profile=prod";
      } else if (i == 3) {
        line = stamp + " WARN  payment gateway slow order=A-100 took=2400ms";
      } else if (i == 24) {
        line = stamp + " ERROR payment declined order=B-742 reason=card_expired";
      } else if (i >= 120 && i < 150) {
        line = "09:02:00 DEBUG heartbeat ok";
      } else if (i == LOG_LINES - 2) {
        line = stamp + " INFO  draining connections remaining=0";
      } else if (i == LOG_LINES - 1) {
        line = stamp + " INFO  closing listeners";
      } else if (i == LOG_LINES) {
        line = stamp + " INFO  shutdown complete";
      } else {
        line =
            String.format(
                Locale.ROOT,
                "%s INFO  served GET /items/%d status=200 in %dms",
                stamp,
                i,
                5 + i % 9);
      }
      lines.add(line);
    }
    return String.join("\n", lines) + "\n";
  }

  /** A JSON stub: 60 orders with nested customers and items, and a small status endpoint. */
  static String sampleOrdersJson() {
    var sb = new StringBuilder("{\"status\":\"ok\",\"total\":60,\"orders\":[");
    for (int i = 0; i < 60; i++) {
      sb.append(i == 0 ? "" : ",")
          .append(
              String.format(
                  Locale.ROOT,
                  "{\"id\":\"O-%d\",\"customer\":{\"name\":\"Customer %d\",\"address\":"
                      + "{\"city\":\"Fernhill\",\"zip\":\"%05d\"}},\"items\":[{\"sku\":\"S-%d\","
                      + "\"qty\":%d,\"price\":%d.50},{\"sku\":\"S-%d\",\"qty\":1,\"price\":4.25}],"
                      + "\"note\":\"Leave at the side door and ring twice; the bell is broken.\"}",
                  100 + i,
                  i,
                  10_000 + i,
                  i,
                  1 + i % 4,
                  3 + i % 7,
                  i + 1));
    }
    return sb.append("],\"meta\":{\"generated\":\"2026-03-01\",\"source\":\"stub\"}}").toString();
  }

  /** The data the tools serve: the sample log, a binary dump, an empty log and the stub API. */
  static Data sampleData() {
    var logs = new LinkedHashMap<String, byte[]>();
    logs.put(LOG, sampleLog().getBytes(StandardCharsets.UTF_8));
    logs.put("crash.dump", new byte[] {(byte) 0x7F, 'E', 'L', 'F', 0, 1, 2, 3, 0, 0, 9, 8, 7});
    logs.put("empty.log", new byte[0]);
    var api = new LinkedHashMap<String, String>();
    api.put("/orders", sampleOrdersJson());
    api.put("/status", "{\"ok\":true,\"version\":\"4.2.0\"}");
    return new Data(logs, api);
  }

  /** The task text. */
  static String task() {
    return "Find which order's payment was declined in "
        + LOG
        + ". Answer with the order id only, for example A-100.";
  }

  // ---- the script ----------------------------------------------------------------------------

  private static int results(String prompt) {
    return prompt.split("<result>", -1).length - 1;
  }

  private static String lastResult(String prompt) {
    int at = prompt.lastIndexOf("<result>");
    if (at < 0) {
      return "";
    }
    int end = prompt.indexOf("</result>", at);
    return prompt.substring(at, end < 0 ? prompt.length() : end);
  }

  private static String read(String offset) {
    return "TOOL: read_log {\"name\": \""
        + LOG
        + "\""
        + (offset == null ? "" : ", \"offset\": " + offset)
        + "}";
  }

  /**
   * The scripted model, which plays the story out on purpose; it is not a measurement. It reads the
   * log; if the latest result names a declined order it answers with it; else if the result carries
   * an {@code offset=N} hint it reads from there; else it answers with the first order id it saw (a
   * guess). {@code LLM_BACKEND=ollama} gives the real comparison.
   */
  static ScriptedLlm placeholder() {
    return ScriptedLlm.create()
        .when(p -> results(p) == 0, p -> read(null))
        .when(
            p -> DECLINED.matcher(lastResult(p)).find(),
            p -> {
              Matcher m = DECLINED.matcher(lastResult(p));
              return m.find() ? "FINAL: " + m.group(1) : "FINAL: unknown";
            })
        .when(
            p -> HINT.matcher(lastResult(p)).find(),
            p -> {
              Matcher m = HINT.matcher(lastResult(p));
              return m.find() ? read(m.group(1)) : read(null);
            })
        .when(
            p -> true,
            p -> {
              Matcher m = ORDER_FIELD.matcher(lastResult(p));
              return "FINAL: " + (m.find() ? m.group(1) : "unknown");
            });
  }

  // ---- judging and running -------------------------------------------------------------------

  /**
   * Judges a run from the final answer: it must have ended in a final answer and name exactly one
   * order id, the expected one. The model's own claim of success is never read.
   */
  static boolean judge(StopReason reason, String answer) {
    if (reason != StopReason.FINAL_ANSWER) {
      return false;
    }
    var ids = new HashSet<String>();
    // The whole answer is read (the loop caps a reply at 4,000 chars and the scan is linear), so a
    // second id cannot hide past a cut.
    Matcher m = ORDER_ID.matcher(answer == null ? "" : answer);
    while (m.find()) {
      ids.add(m.group());
    }
    return ids.size() == 1 && ids.contains(EXPECTED_ORDER);
  }

  /** Formats {@code part/whole (p%)}, or {@code n/a} when {@code whole} is zero. */
  static String ratio(long part, long whole) {
    if (whole == 0) {
      return "n/a";
    }
    return String.format(
        Locale.ROOT, "%d/%d (%d%%)", part, whole, Math.round(100.0 * part / whole));
  }

  /** Runs the task once and measures it. */
  static Report runOnce(
      String name, Mode mode, Function<String, String> llm, Consumer<AgentEvent> listener) {
    try (SampleWorkspace workspace = SampleWorkspace.copy()) {
      var files = new WorkspaceFiles(workspace.root());
      ToolRegistry registry =
          ShapedTools.registry(
              mode, sampleData(), files, new ResultShaper(ResultShaper.DEFAULT), new PageTokens());
      var tokens = new ArrayList<Integer>();
      Function<String, String> counting =
          prompt -> {
            tokens.add(ObservedLlm.estimateTokens(prompt));
            return llm.apply(prompt);
          };
      var observed = new ObservedLlm(counting, TOKEN_BUDGET, MAX_REPLY_TOKENS);
      var result = new AgentLoop(observed, registry, listener).run(task());
      var chars = new ArrayList<Integer>();
      for (int turn = 1; turn <= result.turns(); turn++) {
        int t = turn;
        chars.add(
            result.events().stream()
                .filter(e -> e.kind() == AgentEvent.Kind.TOOL_RETURNED && e.turn() == t)
                .mapToInt(AgentEvent::resultChars)
                .sum());
      }
      return new Report(
          name,
          judge(result.reason(), result.answer()),
          result.reason(),
          result.turns(),
          List.copyOf(tokens),
          List.copyOf(chars),
          result.cutResults(),
          result.answer());
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static String printable(String text, int max) {
    return PromptText.truncate(text, max).replaceAll("\\p{Cntrl}", "?");
  }

  private static void print(Report r) {
    System.out.printf(
        Locale.ROOT, "  %4s %16s %22s%n", "turn", "context tokens", "tool result chars");
    for (int i = 0; i < r.turns(); i++) {
      int tokens = i < r.contextTokens().size() ? r.contextTokens().get(i) : 0;
      System.out.printf(Locale.ROOT, "  %4d %16d %22d%n", i + 1, tokens, r.resultChars().get(i));
    }
    System.out.println(
        "  "
            + (r.success() ? "success" : "FAILED")
            + ": judged from the final answer by code, run stopped with "
            + r.reason());
    System.out.println("  answer: " + printable(r.answer(), MAX_PRINTED_ANSWER));
  }

  private static void demo() {
    try (SampleWorkspace workspace = SampleWorkspace.copy()) {
      var files = new WorkspaceFiles(workspace.root());
      var registry =
          ShapedTools.registry(
              Mode.SHAPED,
              sampleData(),
              files,
              new ResultShaper(ResultShaper.DEFAULT),
              new PageTokens(new AtomicLong(0x1000)::incrementAndGet));
      System.out.println(
          "The rules on the sample data (shaped output, as the model would see it):");
      show(registry, "read_log", Map.of("name", LOG));
      show(registry, "read_log", Map.of("name", LOG, "offset", 116L, "limit", 8L));
      show(registry, "api_get", Map.of("endpoint", "/orders"));
      show(registry, "read_log", Map.of("name", "crash.dump"));
      show(registry, "read_log", Map.of("name", "empty.log"));
      String first =
          show(registry, "list_files", Map.of("dir", files.root().toString(), "page_size", 2L));
      Matcher m = Pattern.compile("page_token=(pg-[0-9a-f]+)").matcher(first);
      if (m.find()) {
        show(
            registry,
            "list_files",
            Map.of("dir", files.root().toString(), "page_size", 2L, "page_token", m.group(1)));
      }
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static String show(ToolRegistry registry, String tool, Map<String, Object> args) {
    try {
      String out = registry.find(tool).orElseThrow().handler().run(args);
      // Sorted: Map.of iterates in an order that changes from run to run.
      System.out.println(
          "  " + tool + " " + new TreeSet<>(args.keySet()) + " -> " + out.length() + " chars");
      out.lines().forEach(l -> System.out.println("    | " + l));
      return out;
    } catch (Exception e) {
      System.out.println("  " + tool + " failed: " + e.getClass().getSimpleName());
      return "";
    }
  }

  /** Runs the task with raw results and with shaped ones and prints both. */
  public static void main(String[] args) {
    Function<String, String> llm = LlmProvider.resolve(placeholder());
    System.out.println("Task: " + task());
    System.out.println("The comparison below is scripted and proves nothing about real models.");
    System.out.println(
        "The loop's own cap of " + AgentLoop.MAX_RESULT_CHARS + " chars applies to both runs.");
    System.out.println();
    System.out.println("Raw results");
    Report raw = runOnce("raw", Mode.RAW, llm, e -> {});
    print(raw);
    System.out.println();
    System.out.println("Shaped results");
    Report shaped = runOnce("shaped", Mode.SHAPED, llm, e -> {});
    print(shaped);
    System.out.println();
    System.out.printf(
        Locale.ROOT,
        "  %-8s %-8s %6s %14s %12s %18s %10s%n",
        "",
        "success",
        "turns",
        "total tokens",
        "peak tokens",
        "largest result",
        "cut by loop");
    for (Report r : List.of(raw, shaped)) {
      System.out.printf(
          Locale.ROOT,
          "  %-8s %-8s %6d %14d %12d %18d %10d%n",
          r.name(),
          r.success() ? "yes" : "no",
          r.turns(),
          r.totalTokens(),
          r.peakTokens(),
          r.largestResultChars(),
          r.cutByLoop());
    }
    System.out.println(
        "  shaped/raw: total tokens "
            + ratio(shaped.totalTokens(), raw.totalTokens())
            + ", largest result "
            + ratio(shaped.largestResultChars(), raw.largestResultChars()));
    System.out.println();
    demo();
  }
}
