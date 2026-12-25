package com.learning.agents.harness;

import com.learning.agents.harness.core.Hook;
import com.learning.agents.harness.core.Hook.AddContext;
import com.learning.agents.harness.core.Hook.Allow;
import com.learning.agents.harness.core.Hook.Block;
import com.learning.agents.harness.core.Hook.Deny;
import com.learning.agents.harness.core.Hook.Policy;
import com.learning.agents.harness.core.HookedLoop;
import com.learning.agents.harness.core.HookedLoop.TraceEntry;
import com.learning.agents.harness.core.SecretPatterns;
import com.learning.agents.harness.core.Tool;
import com.learning.agents.harness.core.Tool.Param;
import com.learning.agents.harness.core.ToolRegistry;
import com.learning.agents.llm.LlmProvider;
import com.learning.agents.llm.ScriptedLlm;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * Lifecycle hooks in the harness (chapter 78). A hook is code the harness runs at a fixed point of
 * the loop: when a session starts, when the prompt is submitted, before a tool runs, after it ran,
 * and when the model wants to stop. {@link HookedLoop} runs them, in a stated order, each with a
 * timeout and a failure policy; the model cannot talk its way past them.
 *
 * <p>The sample's four hooks:
 *
 * <ul>
 *   <li>{@code secret_scanner} (before a tool, <b>fail-closed</b>): denies a call whose string
 *       arguments look like a credential. Its reason names the rule, never the text.
 *   <li>{@code formatter} (after a tool, fail-open): after a successful {@code write_file}, removes
 *       trailing spaces and tabs from the written file, and nothing else.
 *   <li>{@code audit_logger} (after a tool, fail-open): records the tool name and sizes, never
 *       content.
 *   <li>{@code tests_gate} (on stop, <b>fail-closed</b>): blocks {@code FINAL:} until {@code
 *       run_tests} has run <em>after the last change to the workspace</em>. Tests that ran before
 *       an edit do not count, because the edit may have broken them; this is a choice, and "ever
 *       run in this session" would be the weaker reading.
 * </ul>
 *
 * <p>The workspace is a map in memory; nothing is written to disk. {@code run_tests} is a pure
 * function of the workspace.
 *
 * <p><b>The run is scripted.</b> The model is the {@link #placeholder()} script: it tries to write
 * a fake key, writes the real fix, tries to finish before the tests have run, runs them and
 * finishes. The printed trace shows that the hooks fire in order and decide as designed. It
 * measures nothing about real models or about how often real hooks fail or time out.
 *
 * <p>Nothing here prints or logs a prompt, a reply, a file's content or a key. The optional
 * command-line arguments are ignored.
 */
public final class HooksHarness {

  /** The fake credential the placeholder tries to write. It is not a real key. */
  static final String FAKE_KEY = "sk-" + "FAKE0123".repeat(3);

  static final String TASK =
      "Set the discount rate in config/app.cfg to 0.10 and make sure the tests pass.";

  static final String CONFIG = "config/app.cfg";

  private static final Duration TIMEOUT = Duration.ofMillis(500);
  private static final Pattern PATH = Pattern.compile("[a-z][a-z0-9_./-]{0,63}");

  private HooksHarness() {}

  /** An in-memory workspace that remembers whether the tests ran since its last change. */
  static final class Workspace {
    private final Map<String, String> files = new LinkedHashMap<>();
    private long version;
    private long testedVersion = -1;

    /** Creates a workspace with the sample's one file, which has the wrong rate. */
    Workspace() {
      files.put(CONFIG, "rate=0.15\n");
    }

    synchronized void write(String path, String content) {
      files.put(path, content);
      version++;
    }

    /**
     * Writes {@code next} only if the file still holds {@code expected}, so a hook that read the
     * file and was overtaken (a newer write, or its own cancellation) cannot undo a later change.
     *
     * @return whether the file was written
     */
    synchronized boolean replace(String path, String expected, String next) {
      if (!expected.equals(files.get(path))) {
        return false;
      }
      write(path, next);
      return true;
    }

    synchronized String read(String path) {
      return files.get(path);
    }

    synchronized Map<String, String> snapshot() {
      return Collections.unmodifiableMap(new LinkedHashMap<>(files));
    }

    synchronized void markTested() {
      testedVersion = version;
    }

    /** Whether {@code run_tests} ran after the last change. */
    synchronized boolean testsAreFresh() {
      return testedVersion == version;
    }
  }

  /** What the run produced, with the audit lines and the workspace it ran against. */
  record Session(HookedLoop.Result result, List<String> audit, Workspace workspace) {}

  // ---- the tools -----------------------------------------------------------------------------

  static Tool writeFile(Workspace workspace) {
    return new Tool(
        "write_file",
        "Writes a file in the workspace",
        List.of(
            new Param("path", Tool.Type.STRING, true),
            new Param("content", Tool.Type.STRING, true)),
        Tool.Tier.WRITE,
        args -> {
          String path = String.valueOf(args.get("path"));
          if (!PATH.matcher(path).matches() || path.contains("..")) {
            throw new IllegalArgumentException("bad path");
          }
          String content = String.valueOf(args.get("content"));
          workspace.write(path, content);
          return "wrote " + content.length() + " chars";
        });
  }

  static Tool runTests(Workspace workspace) {
    return new Tool(
        "run_tests",
        "Runs the workspace tests",
        List.of(),
        Tool.Tier.EXECUTE,
        args -> {
          workspace.markTested();
          return evaluate(workspace.snapshot());
        },
        true);
  }

  /** The tests: a pure function of the files. One test, "the rate is ten percent". */
  static String evaluate(Map<String, String> files) {
    boolean ok =
        files.getOrDefault(CONFIG, "").lines().anyMatch(l -> l.strip().equals("rate=0.10"));
    return ok ? "tests: 1 run, 0 failed" : "tests: 1 run, 1 failed (rate_is_ten_percent)";
  }

  // ---- the hooks -----------------------------------------------------------------------------

  /** Denies a call with a credential-looking string argument; fail-closed. */
  static Hook secretScanner() {
    return Hook.beforeTool(
        "secret_scanner",
        Policy.FAIL_CLOSED,
        TIMEOUT,
        event -> {
          for (var arg : event.args().entrySet()) {
            if (arg.getValue() instanceof String text) {
              var rule = SecretPatterns.find(text);
              if (rule.isPresent()) {
                return new Deny(
                    "argument '"
                        + arg.getKey()
                        + "' looks like a credential (rule "
                        + rule.get()
                        + "); remove it and do not write secrets");
              }
            }
          }
          return new Allow();
        });
  }

  /** Removes trailing spaces and tabs from a file just written; fail-open. */
  static Hook formatter(Workspace workspace) {
    return Hook.afterTool(
        "formatter",
        Policy.FAIL_OPEN,
        TIMEOUT,
        event -> {
          if (event.error() || !event.tool().equals("write_file")) {
            return new Allow();
          }
          String path = String.valueOf(event.args().get("path"));
          String before = workspace.read(path);
          String after = before == null ? null : trimTrailingBlanks(before);
          if (before == null || before.equals(after)) {
            return new Allow();
          }
          // A call the harness cancelled (timed out) must not change the workspace late, and a
          // file that changed since the read is left alone.
          if (Thread.currentThread().isInterrupted() || !workspace.replace(path, before, after)) {
            return new Allow();
          }
          return new AddContext("formatter removed trailing whitespace in " + path);
        });
  }

  /**
   * Removes spaces and tabs that come before a line break ({@code \n} or {@code \r}) or the end of
   * the text. Nothing else changes.
   */
  static String trimTrailingBlanks(String text) {
    var out = new StringBuilder(text.length());
    int pending = 0;
    for (int i = 0; i < text.length(); i++) {
      char c = text.charAt(i);
      if (c == ' ' || c == '\t') {
        pending++;
      } else if (c == '\n' || c == '\r') {
        pending = 0;
        out.append(c);
      } else {
        out.append(text, i - pending, i).append(c);
        pending = 0;
      }
    }
    return out.toString();
  }

  /**
   * Records the tool name and sizes of every tool run; fail-open. A call a before-tool hook denied
   * never ran, so it reaches no after-tool hook; the trace records it.
   */
  static Hook auditLogger(List<String> sink) {
    return Hook.afterTool(
        "audit_logger",
        Policy.FAIL_OPEN,
        TIMEOUT,
        event -> {
          int argChars =
              event.args().values().stream().mapToInt(v -> String.valueOf(v).length()).sum();
          synchronized (sink) {
            sink.add(
                String.format(
                    Locale.ROOT,
                    "tool=%s arg_chars=%d result_chars=%d error=%s",
                    event.tool(),
                    argChars,
                    event.result().length(),
                    event.error()));
          }
          return new Allow();
        });
  }

  /** Blocks a finish until the tests ran after the last change; fail-closed. */
  static Hook testsGate(Workspace workspace) {
    return Hook.stop(
        "tests_gate",
        Policy.FAIL_CLOSED,
        TIMEOUT,
        event ->
            workspace.testsAreFresh()
                ? new Allow()
                : new Block(
                    "tests-not-run",
                    "run_tests has not run since the last change to the workspace"));
  }

  /** The four hooks in their order: the order within a point is the order of this list. */
  static List<Hook> hooks(Workspace workspace, List<String> audit) {
    return List.of(secretScanner(), formatter(workspace), auditLogger(audit), testsGate(workspace));
  }

  // ---- the script ----------------------------------------------------------------------------

  private static int replies(String prompt) {
    int n = 0;
    int at = prompt.indexOf("<reply>");
    while (at >= 0) {
      n++;
      at = prompt.indexOf("<reply>", at + 1);
    }
    return n;
  }

  private static ScriptedLlm script(List<String> replies) {
    var llm = ScriptedLlm.create();
    for (int i = 0; i < replies.size(); i++) {
      int turn = i;
      String reply = replies.get(i);
      llm = llm.when(p -> replies(p) == turn, p -> reply);
    }
    return llm.otherwise("FINAL: the script has ended");
  }

  /**
   * Tries to write a fake key, writes the real fix (with trailing spaces), tries to finish before
   * running the tests, then runs them and finishes.
   */
  static ScriptedLlm placeholder() {
    return script(
        List.of(
            "TOOL: write_file {\"path\": \"config/app.cfg\", \"content\": \"api_key="
                + FAKE_KEY
                + "\\nrate=0.10\\n\"}",
            "TOOL: write_file {\"path\": \"config/app.cfg\", \"content\": \"rate=0.10   \\n\"}",
            "FINAL: the rate is now 0.10.",
            "TOOL: run_tests {}",
            "FINAL: the rate is 0.10 and the tests pass."));
  }

  // ---- running and printing ------------------------------------------------------------------

  /** Runs the task with {@code llm} against a fresh workspace and hooks. */
  static Session run(Function<String, String> llm, Consumer<TraceEntry> listener) {
    var workspace = new Workspace();
    var audit = new ArrayList<String>();
    var registry = ToolRegistry.of(List.of(writeFile(workspace), runTests(workspace)));
    var loop = new HookedLoop(llm, registry, hooks(workspace, audit), listener);
    return new Session(loop.run(TASK), List.copyOf(audit), workspace);
  }

  /** One trace line. Every field is a name, an enum, a number or a cleaned one-line text. */
  static String formatEntry(TraceEntry e) {
    return switch (e.kind()) {
      case TURN -> String.format(Locale.ROOT, "turn %d", e.turn());
      case HOOK ->
          String.format(
                  Locale.ROOT,
                  "  %-14s %-13s %-14s %s",
                  e.hook(),
                  e.point(),
                  e.verdict(),
                  e.detail())
              .stripTrailing();
      case TOOL -> "  tool " + e.detail();
      case REJECTED -> "  rejected " + e.detail();
      case STOPPED -> "stopped " + e.detail();
    };
  }

  /** Runs the scripted task and prints the trace, the counters and the audit log. */
  public static void main(String[] args) {
    System.out.println(
        "Limits: "
            + HookedLoop.MAX_TURNS
            + " turns, "
            + HookedLoop.MAX_STOP_BLOCKS
            + " stop blocks, hook timeout "
            + TIMEOUT.toMillis()
            + " ms, "
            + HookedLoop.MAX_HOOK_THREADS
            + " hook threads.");
    System.out.println("The model is a script: this shows that the hooks fire and decide, not how");
    System.out.println("often real models try to write secrets or finish early.");
    System.out.println();
    System.out.println("Task: " + TASK);
    Function<String, String> llm = LlmProvider.resolve(placeholder());
    var session = run(llm, e -> System.out.println(formatEntry(e)));
    var r = session.result();
    System.out.println();
    int steps = r.steps().values().stream().mapToInt(Integer::intValue).sum();
    System.out.println("turns " + r.turns() + ", tool runs " + r.toolRuns() + ", stop " + r.stop());
    System.out.println("turn steps " + r.steps() + " add up to " + steps);
    System.out.println(
        "hook calls "
            + r.hookCalls()
            + " by verdict "
            + r.verdicts()
            + ", stop blocks "
            + r.stopBlocks());
    System.out.println(
        "context lines delivered " + r.contextItems() + ", dropped " + r.contextDropped());
    System.out.println("audit log (names and sizes only):");
    session.audit().forEach(line -> System.out.println("  " + line));
    boolean clean =
        session.workspace().snapshot().values().stream()
            .allMatch(text -> SecretPatterns.find(text).isEmpty());
    System.out.println("workspace holds a credential-looking string: " + !clean);
    System.out.println(
        "workspace " + CONFIG + " is " + session.workspace().read(CONFIG).length() + " chars");
    System.out.println("answer: " + r.answer());
  }
}
