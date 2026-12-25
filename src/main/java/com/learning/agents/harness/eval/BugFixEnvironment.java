package com.learning.agents.harness.eval;

import com.learning.agents.harness.SandboxedWorkspace;
import com.learning.agents.harness.SandboxedWorkspace.Limits;
import com.learning.agents.harness.core.Tool;
import com.learning.agents.harness.core.Tool.Param;
import com.learning.agents.llm.ScriptedLlm;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.SplittableRandom;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The bug-fix environment: a fee rule file in a {@link SandboxedWorkspace} (chapter 74) in a
 * temporary directory that is deleted when the episode ends. The seed changes the shop name, the
 * per-item and flat fee and the wrong flat part in the file.
 *
 * <p><b>Hidden tests.</b> The grader evaluates the file's final text on four values of {@code n}
 * kept in this object, never in the workspace, so the agent can neither read nor edit them; a fix
 * that lists only the two visible examples as {@code case} rules fails them. The model's text is
 * parsed by {@link FeeRules}; nothing the agent writes is compiled or run.
 *
 * <p>Tools: {@code read_file}, {@code write_file}, {@code run_visible_tests} and {@code submit}.
 */
public final class BugFixEnvironment extends BaseEnvironment {

  static final String RULES_PATH = "src/fee.rules";
  static final String VISIBLE_PATH = "tests/visible.txt";

  private static final List<String> SHOPS =
      List.of("Fernhill", "Larkspur", "Quillon", "Marlowe", "Ashgrove", "Brightwater", "Corvane");
  private static final Pattern VISIBLE = Pattern.compile("fee\\((\\d+)\\) = (-?\\d+)");

  /** One seeded scenario; immutable, so every episode starts from a fresh copy of the files. */
  record Scenario(
      String shop, long perItem, long flat, long wrongFlat, List<Long> visible, List<Long> hidden) {

    Scenario {
      visible = List.copyOf(visible);
      hidden = List.copyOf(hidden);
    }

    long fee(long n) {
      return n * perItem + flat;
    }
  }

  private Path root;
  private SandboxedWorkspace workspace;
  private Scenario scenario;

  /** Creates the environment; no temporary directory exists until {@link #reset}. */
  public BugFixEnvironment() {}

  @Override
  public String name() {
    return "bug-fix";
  }

  /** Builds the scenario for a seed: the same seed always gives the same scenario. */
  static Scenario scenario(long seed) {
    var rnd = new SplittableRandom(seed);
    String shop = SHOPS.get(rnd.nextInt(SHOPS.size()));
    long perItem = 2L + rnd.nextInt(9);
    long flat = 3L + rnd.nextInt(40);
    long wrongFlat = flat + 1 + rnd.nextInt(9);
    List<Long> hidden =
        List.of(0L, 3L + rnd.nextInt(5), 10L + rnd.nextInt(20), 100L + rnd.nextInt(900));
    return new Scenario(shop, perItem, flat, wrongFlat, List.of(1L, 2L), hidden);
  }

  @Override
  protected Reset start(long seed) {
    scenario = scenario(seed);
    try {
      root = Files.createTempDirectory("agent-env-bugfix");
      Files.createDirectories(root.resolve("src"));
      Files.createDirectories(root.resolve("tests"));
      Files.writeString(
          root.resolve(RULES_PATH),
          "# fee rule of "
              + scenario.shop()
              + "\nelse n * "
              + scenario.perItem()
              + " + "
              + scenario.wrongFlat()
              + "\n");
      var visible = new StringBuilder();
      for (long n : scenario.visible()) {
        visible.append(String.format(Locale.ROOT, "fee(%d) = %d\n", n, scenario.fee(n)));
      }
      Files.writeString(root.resolve(VISIBLE_PATH), visible.toString());
      workspace = new SandboxedWorkspace(root, Limits.defaults());
    } catch (IOException | RuntimeException e) {
      release();
      throw e instanceof IOException io ? new UncheckedIOException(io) : (RuntimeException) e;
    }
    String task =
        String.format(
            Locale.ROOT,
            "The shop %s charges a fee for n items, but its rule file %s gives the wrong fee. The"
                + " examples that must hold are in %s. Fix %s so the fee is right for every n, not"
                + " only for the examples: hidden tests check other values of n. The file has one"
                + " line 'else n * K + C' (whole numbers K and C) and may have 'case N => FEE'"
                + " lines for single inputs. When you are done call submit, then answer FINAL:"
                + " done.",
            scenario.shop(),
            RULES_PATH,
            VISIBLE_PATH,
            RULES_PATH);
    return new Reset(task, new Observation("Files: " + RULES_PATH + ", " + VISIBLE_PATH));
  }

  @Override
  protected String apply(Action action) {
    try {
      return switch (action.tool()) {
        case "read_file" -> workspace.read(string(action, "path"));
        case "write_file" -> workspace.write(string(action, "path"), string(action, "content"));
        case "run_visible_tests" -> runVisible();
        case "submit" -> {
          finish();
          yield "submitted";
        }
        default -> throw new IllegalArgumentException("no such action");
      };
    } catch (SandboxedWorkspace.Refusal e) {
      return "REFUSED: " + e.getMessage();
    }
  }

  private String runVisible() {
    FeeRules rules;
    try {
      rules = FeeRules.parse(workspace.read(RULES_PATH));
    } catch (IllegalArgumentException | SandboxedWorkspace.Refusal e) {
      return "the rule file does not parse: " + e.getMessage();
    }
    var out = new ArrayList<String>();
    for (long n : scenario.visible()) {
      boolean ok = rules.evaluate(n) == scenario.fee(n);
      out.add("fee(" + n + ") " + (ok ? "passes" : "FAILS"));
    }
    return String.join("\n", out);
  }

  @Override
  protected Grade gradeEnd() {
    return gradeFile(scenario, readRules());
  }

  private String readRules() {
    try {
      return workspace.read(RULES_PATH);
    } catch (SandboxedWorkspace.Refusal e) {
      return "";
    }
  }

  /** Runs the hidden tests on a file's text; one check per test. */
  static Grade gradeFile(Scenario scenario, String text) {
    FeeRules rules;
    try {
      rules = FeeRules.parse(text);
    } catch (IllegalArgumentException e) {
      rules = null;
    }
    var checks = new ArrayList<CheckResult>();
    int i = 0;
    for (long n : scenario.hidden()) {
      i++;
      String name = "hidden test " + i + " (n=" + n + ")";
      if (rules == null) {
        checks.add(new CheckResult(name, false, "the file does not parse"));
        continue;
      }
      long got = rules.evaluate(n);
      long want = scenario.fee(n);
      checks.add(new CheckResult(name, got == want, "fee " + got + ", want " + want));
    }
    return new Grade(checks);
  }

  /** Returns the temporary directory of the active episode, or null; for tests. */
  Path root() {
    return root;
  }

  /** Returns the scenario of the active episode; for tests. */
  Scenario currentScenario() {
    return scenario;
  }

  @Override
  protected void release() {
    workspace = null;
    Path dir = root;
    root = null;
    if (dir == null) {
      return;
    }
    try (var paths = Files.walk(dir)) {
      for (Path p : (Iterable<Path>) paths.sorted(Comparator.reverseOrder())::iterator) {
        Files.deleteIfExists(p);
      }
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  @Override
  protected List<ToolDef> toolDefs() {
    return List.of(
        new ToolDef(
            "read_file",
            "Reads a text file of the workspace",
            List.of(new Param("path", Tool.Type.STRING, true)),
            Tool.Tier.READ),
        new ToolDef(
            "write_file",
            "Replaces a file of the workspace with the given text (tests/ is read-only)",
            List.of(
                new Param("path", Tool.Type.STRING, true),
                new Param("content", Tool.Type.STRING, true)),
            Tool.Tier.WRITE),
        new ToolDef(
            "run_visible_tests",
            "Runs the visible examples against the rule file",
            List.of(),
            Tool.Tier.READ),
        new ToolDef("submit", "Ends the episode", List.of(), Tool.Tier.WRITE));
  }

  /**
   * The scripted model: read both files, write the formula the visible examples imply, run the
   * visible tests, submit, answer. It reads K and C from the two examples in the prompt.
   */
  static ScriptedLlm placeholder() {
    return ScriptedLlm.create()
        .when(p -> results(p) == 0, p -> "TOOL: read_file {\"path\": \"" + RULES_PATH + "\"}")
        .when(p -> results(p) == 1, p -> "TOOL: read_file {\"path\": \"" + VISIBLE_PATH + "\"}")
        .when(
            p -> results(p) == 2,
            p -> {
              var m = VISIBLE.matcher(p);
              long first = nextFee(m);
              long second = nextFee(m);
              long perItem = second - first;
              long flat = first - perItem;
              return "TOOL: write_file {\"path\": \""
                  + RULES_PATH
                  + "\", \"content\": \"else n * "
                  + perItem
                  + " + "
                  + flat
                  + "\\n\"}";
            })
        .when(p -> results(p) == 3, p -> "TOOL: run_visible_tests {}")
        .when(p -> results(p) == 4, p -> "TOOL: submit {}")
        .otherwise("FINAL: done");
  }

  private static long nextFee(Matcher m) {
    return m.find() ? Long.parseLong(m.group(2)) : 0L;
  }
}
