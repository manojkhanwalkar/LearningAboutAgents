package com.learning.agents.harness;

import com.learning.agents.harness.core.AgentEvent;
import com.learning.agents.harness.core.AgentLoop;
import com.learning.agents.harness.core.Outcome;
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
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Tool design (chapter 75). The same task, "change the config value {@code timeout = 30} to {@code
 * timeout = 60} in the three files that use it", runs on the same agent loop with two tool sets:
 * set A ({@link BadTools}), one generic {@code run(cmd)} with vague text, positional arguments,
 * relative paths, bare error numbers and unbounded-looking output, and set B ({@link GoodTools}),
 * three tools with when-to-use descriptions, examples, named arguments, absolute paths, errors that
 * say what to try, bounded output and a refusal to guess when a replacement is ambiguous. Each run
 * prints whether it succeeded, how many turns it took and how many tool errors it met.
 *
 * <p><b>The comparison is scripted and proves nothing about real models.</b> {@link #placeholder()}
 * plays the story out on purpose: with set A it misreads the bare {@code ERR 2} and retries the
 * wrong thing (the path, when the flag was the problem) before it succeeds, and with set B it
 * succeeds directly. Those numbers come from the script, not from tool design. {@code
 * LLM_BACKEND=ollama} runs the same two tool sets against a real model, which is the real
 * comparison; it was not run for this chapter.
 *
 * <p><b>Code is the authority.</b> Success is not what the model says. After the run, code compares
 * every file in the workspace copy with its state before: the three files must hold exactly the
 * original text with {@code timeout = 30} replaced by {@code timeout = 60}, and nothing else may
 * differ (no other file changed, none added or removed, no directory added or removed, no
 * permission changed, no link created).
 *
 * <p><b>Safety.</b> Both tool sets work only inside the temporary copy of the sample workspace, and
 * all paths pass through {@link WorkspaceFiles}: normalised against the root, links never followed,
 * regular UTF-8 files of at most {@value WorkspaceFiles#MAX_FILE_BYTES} bytes. Set A's {@code run}
 * is an interpreter of four fixed commands written in Java; this example starts no process and
 * opens no network connection.
 *
 * <p><b>Printing.</b> The lab prints fixed text, numbers and enum names; the model's final answer
 * is cut to {@value #MAX_PRINTED_ANSWER} chars with control characters replaced. Prompts, replies,
 * arguments and results are never printed or logged. The optional command-line arguments are
 * ignored, because the judge checks one fixed task.
 */
public final class ToolDesignLab {

  /** The value before and after. */
  static final String OLD_VALUE = "timeout = 30";

  static final String NEW_VALUE = "timeout = 60";

  /** The most chars of the model's final answer that are printed. */
  static final int MAX_PRINTED_ANSWER = 200;

  /** The token budget of one run; the scripted runs stay far under it. */
  static final int TOKEN_BUDGET = 20_000;

  /** The most tokens one reply may use, reserved before each call. */
  static final int MAX_REPLY_TOKENS = 200;

  /** The most problems the judge prints. */
  static final int MAX_PRINTED_PROBLEMS = 3;

  /**
   * The three files that use the value, added to the workspace copy before each run, in the order a
   * search lists them. Each holds the value once.
   */
  static final Map<String, String> CONFIG_FILES =
      Map.of(
          "config/app.properties",
          String.join("\n", "# Service settings", "retries = 3", OLD_VALUE, ""),
          "docs/setup.md",
          String.join(
              "\n",
              "# Setup",
              "",
              "Set `" + OLD_VALUE + "` in config/app.properties before the first start.",
              ""),
          "src/Config.java",
          String.join(
              "\n",
              "/** Settings read at start-up. */",
              "class Config {",
              "  static final int retries = 3;",
              "  static final int " + OLD_VALUE + ";",
              "}",
              ""));

  /**
   * The suffix of a snapshot key that holds a path's permissions. It holds a NUL, which no file
   * name can, so it never collides with a real path.
   */
  static final String MODE_KEY = "\0mode";

  private static final Pattern ROOT_LINE = Pattern.compile("Workspace root \\(absolute\\): (\\S+)");

  private ToolDesignLab() {}

  /** What the judge found after a run. */
  record Verdict(boolean success, List<String> problems) {}

  /** One run's numbers. */
  record Report(
      String name,
      Verdict verdict,
      StopReason reason,
      int turns,
      int toolErrors,
      int badReplies,
      int toolRuns,
      String answer) {}

  /** Writes the three config files into the workspace copy. */
  static void seed(Path root) throws IOException {
    for (var e : CONFIG_FILES.entrySet()) {
      Path file = root.resolve(e.getKey());
      Files.createDirectories(file.getParent());
      Files.writeString(file, e.getValue(), StandardCharsets.UTF_8);
    }
  }

  /** The task text; set B's names the absolute root, set A's says to use relative paths. */
  static String task(boolean wellDesigned, Path root) {
    String common =
        "Change the config value '"
            + OLD_VALUE
            + "' to '"
            + NEW_VALUE
            + "' in every file that uses it. Change nothing else.\n";
    return common
        + (wellDesigned
            ? "Workspace root (absolute): "
                + root
                + "\nEvery path you give a tool must be absolute and start with the root."
            : "The current directory is the workspace.");
  }

  /**
   * Reads every entry under {@code root} without following links: a file's path maps to its bytes
   * (or a marker for a link or special file), a directory's path plus {@code /} to a marker, and,
   * on a POSIX file system, each path plus {@link #MODE_KEY} to its permissions. So an added or
   * removed directory, or a changed mode, is a difference the judge sees.
   */
  static Map<String, String> snapshot(Path root) throws IOException {
    var out = new TreeMap<String, String>();
    Files.walkFileTree(
        root,
        new SimpleFileVisitor<>() {
          @Override
          public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs)
              throws IOException {
            if (!dir.equals(root)) {
              String key = root.relativize(dir) + "/";
              out.put(key, "<directory>");
              mode(dir, key);
            }
            return FileVisitResult.CONTINUE;
          }

          @Override
          public FileVisitResult visitFile(Path file, BasicFileAttributes attrs)
              throws IOException {
            String key = root.relativize(file).toString();
            if (attrs.isRegularFile()) {
              out.put(key, new String(Files.readAllBytes(file), StandardCharsets.ISO_8859_1));
              mode(file, key);
            } else {
              out.put(key, "<not a regular file>");
            }
            return FileVisitResult.CONTINUE;
          }

          private void mode(Path path, String key) throws IOException {
            try {
              out.put(
                  key + MODE_KEY,
                  PosixFilePermissions.toString(
                      Files.getPosixFilePermissions(path, LinkOption.NOFOLLOW_LINKS)));
            } catch (UnsupportedOperationException e) {
              // Not a POSIX file system: there is no mode to compare.
            }
          }
        });
    return out;
  }

  /** Judges a run by code: only the three config files changed, each exactly as expected. */
  static Verdict judge(Map<String, String> before, Map<String, String> after) {
    var problems = new ArrayList<String>();
    var expected = new LinkedHashMap<>(before);
    CONFIG_FILES.keySet().forEach(k -> expected.computeIfPresent(k, (key, v) -> replaced(v)));
    for (var e : expected.entrySet()) {
      String now = after.get(e.getKey());
      if (now == null) {
        problems.add("missing: " + e.getKey());
      } else if (!now.equals(e.getValue())) {
        problems.add(
            CONFIG_FILES.containsKey(e.getKey())
                ? "not changed as expected: " + e.getKey()
                : "changed by mistake: " + e.getKey());
      }
    }
    after.keySet().stream()
        .filter(k -> !expected.containsKey(k))
        .forEach(k -> problems.add("extra: " + WorkspaceFiles.echo(k)));
    return new Verdict(problems.isEmpty(), List.copyOf(problems));
  }

  private static String replaced(String text) {
    return text.replace(OLD_VALUE, NEW_VALUE);
  }

  private static int results(String prompt) {
    return prompt.split("<result>", -1).length - 1;
  }

  private static String json(String text) {
    return text.replace("\\", "\\\\").replace("\"", "\\\"");
  }

  private static String call(String tool, String... keyValues) {
    var sb = new StringBuilder("TOOL: ").append(tool).append(" {");
    for (int i = 0; i < keyValues.length; i += 2) {
      sb.append(i > 0 ? ", " : "")
          .append('"')
          .append(keyValues[i])
          .append("\": \"")
          .append(json(keyValues[i + 1]))
          .append('"');
    }
    return sb.append('}').toString();
  }

  private static String root(String prompt) {
    Matcher m = ROOT_LINE.matcher(prompt);
    return m.find() ? m.group(1).replace("&amp;", "&") : "/missing-root";
  }

  private static String sed(String file) {
    return call("run", "cmd", "sed \"" + OLD_VALUE + "\" \"" + NEW_VALUE + "\" " + file);
  }

  private static String replace(String prompt, String file) {
    return call(
        "replace_in_file", "path", root(prompt) + "/" + file, "old", OLD_VALUE, "new", NEW_VALUE);
  }

  private static boolean setB(String prompt) {
    return prompt.contains("search_files(");
  }

  /**
   * The scripted model, which plays the story out on purpose; it is not a measurement. With set A
   * it reads {@code ERR 2} (really: {@code grep} takes no flags) as a problem with the path and
   * retries the path before it drops the flag, then edits the three files with quoted words. With
   * set B it searches once, replaces in the three files and finishes. {@code LLM_BACKEND=ollama}
   * gives the real comparison.
   */
  static ScriptedLlm placeholder() {
    return ScriptedLlm.create()
        .when(p -> !setB(p) && results(p) == 0, p -> call("run", "cmd", "grep -r timeout ."))
        .when(p -> !setB(p) && results(p) == 1, p -> call("run", "cmd", "grep -r timeout src"))
        .when(p -> !setB(p) && results(p) == 2, p -> call("run", "cmd", "grep timeout ."))
        .when(p -> !setB(p) && results(p) == 3, p -> sed("config/app.properties"))
        .when(p -> !setB(p) && results(p) == 4, p -> sed("docs/setup.md"))
        .when(p -> !setB(p) && results(p) == 5, p -> sed("src/Config.java"))
        .when(
            p -> setB(p) && results(p) == 0,
            p -> call("search_files", "pattern", OLD_VALUE, "path", root(p)))
        .when(p -> setB(p) && results(p) == 1, p -> replace(p, "config/app.properties"))
        .when(p -> setB(p) && results(p) == 2, p -> replace(p, "docs/setup.md"))
        .when(p -> setB(p) && results(p) == 3, p -> replace(p, "src/Config.java"))
        .otherwise("FINAL: Changed " + OLD_VALUE + " to " + NEW_VALUE + " in the 3 files.");
  }

  /** Prints the parts of an event worth showing: how each turn ended, and why the run stopped. */
  static void trace(AgentEvent e) {
    switch (e.kind()) {
      case TOOL_RETURNED, REPLY_REJECTED ->
          System.out.printf(
              Locale.ROOT,
              "    turn %d: %s -> %s%n",
              e.turn(),
              e.tool() == null ? "-" : e.tool(),
              e.outcome());
      case STOPPED -> System.out.println("    stopped: " + e.reason());
      default -> {}
    }
  }

  /** The tool errors of a run: calls that threw, named an unknown tool or failed validation. */
  static int toolErrors(Map<Outcome, Integer> outcomes) {
    return outcomes.getOrDefault(Outcome.TOOL_ERROR, 0)
        + outcomes.getOrDefault(Outcome.UNKNOWN_TOOL, 0)
        + outcomes.getOrDefault(Outcome.INVALID_ARGS, 0);
  }

  /** Runs the task once on a fresh workspace copy with the chosen tool set and judges it. */
  static Report runSet(
      String name,
      boolean wellDesigned,
      Function<String, String> llm,
      java.util.function.Consumer<AgentEvent> listener) {
    try (SampleWorkspace workspace = SampleWorkspace.copy()) {
      var files = new WorkspaceFiles(workspace.root());
      seed(files.root());
      Map<String, String> before = snapshot(files.root());
      ToolRegistry registry = wellDesigned ? GoodTools.registry(files) : BadTools.registry(files);
      var observed = new ObservedLlm(llm, TOKEN_BUDGET, MAX_REPLY_TOKENS);
      var result =
          new AgentLoop(observed, registry, listener).run(task(wellDesigned, files.root()));
      Verdict verdict = judge(before, snapshot(files.root()));
      return new Report(
          name,
          verdict,
          result.reason(),
          result.turns(),
          toolErrors(result.outcomes()),
          result.outcomes().getOrDefault(Outcome.INVALID_REPLY, 0),
          result.toolRuns(),
          result.answer());
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static String printable(String text, int max) {
    return PromptText.truncate(text, max).replaceAll("\\p{Cntrl}", "?");
  }

  static void print(Report r) {
    System.out.println(
        "  "
            + (r.verdict().success() ? "success" : "FAILED")
            + ": judged from the files, run stopped with "
            + r.reason());
    for (String p : r.verdict().problems().stream().limit(MAX_PRINTED_PROBLEMS).toList()) {
      System.out.println("    problem: " + printable(p, 80));
    }
    System.out.println("  answer: " + printable(r.answer(), MAX_PRINTED_ANSWER));
  }

  /** Runs both tool sets on the same task and prints a comparison. */
  public static void main(String[] args) {
    Function<String, String> llm = LlmProvider.resolve(placeholder());
    System.out.println("Task: change '" + OLD_VALUE + "' to '" + NEW_VALUE + "' in every file.");
    System.out.println("The comparison below is scripted and proves nothing about real models.");
    System.out.println();
    System.out.println("Tool set A: one run(cmd), terse and unforgiving");
    Report a = runSet("set A (bad)", false, llm, ToolDesignLab::trace);
    print(a);
    System.out.println();
    System.out.println("Tool set B: search_files, read_file, replace_in_file");
    Report b = runSet("set B (good)", true, llm, ToolDesignLab::trace);
    print(b);
    System.out.println();
    System.out.printf(
        Locale.ROOT,
        "  %-14s %-8s %6s %12s %12s %10s%n",
        "",
        "success",
        "turns",
        "tool errors",
        "bad replies",
        "tool runs");
    for (Report r : List.of(a, b)) {
      System.out.printf(
          Locale.ROOT,
          "  %-14s %-8s %6d %12d %12d %10d%n",
          r.name(),
          r.verdict().success() ? "yes" : "no",
          r.turns(),
          r.toolErrors(),
          r.badReplies(),
          r.toolRuns());
    }
  }
}
