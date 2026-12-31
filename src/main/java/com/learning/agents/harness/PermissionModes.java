package com.learning.agents.harness;

import com.learning.agents.harness.PermissionPolicy.Decision;
import com.learning.agents.harness.PermissionPolicy.Mode;
import com.learning.agents.harness.PermissionPolicy.Sandbox;
import com.learning.agents.harness.PermissionRules.Loaded;
import com.learning.agents.harness.core.Hook;
import com.learning.agents.harness.core.Hook.Allow;
import com.learning.agents.harness.core.Hook.Block;
import com.learning.agents.harness.core.Hook.Deny;
import com.learning.agents.harness.core.Hook.Policy;
import com.learning.agents.harness.core.HookedLoop;
import com.learning.agents.harness.core.HookedLoop.Kind;
import com.learning.agents.harness.core.HookedLoop.TraceEntry;
import com.learning.agents.harness.core.SecretPatterns;
import com.learning.agents.harness.core.Tool;
import com.learning.agents.harness.core.Tool.Param;
import com.learning.agents.harness.core.ToolRegistry;
import com.learning.agents.llm.LlmProvider;
import com.learning.agents.llm.PromptText;
import com.learning.agents.llm.ScriptedLlm;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;

/**
 * Permission rules and modes in the harness (chapter 79). A coding agent does not ask each tool
 * whether it may run; the harness decides every call from configured rules and a mode. A rule names
 * a tool and an argument pattern ({@code deny write_file(.agent/**)}), a session runs in a {@link
 * Mode}, and the same agent is locked down or opened up by editing a small file, not code.
 *
 * <p><b>Where the decision is enforced.</b> {@link PermissionPolicy#decide} is a plain function.
 * This class calls it from one before-tool hook of {@link HookedLoop} (chapter 78): the hook point
 * already runs after the arguments passed the schema and before the tool, which is where a
 * permission check belongs, so a second loop is not needed. The hook is fail-closed with a timeout,
 * and the loop's own unknown-tool error comes before it, so an unknown tool is never "allowed".
 *
 * <p><b>Ask.</b> There is no person at the keyboard. An {@link Approver} stands in: the default
 * {@link Approver#denyAll()} is a person who always says no, and the demo passes a scripted one
 * that approves edits under {@code config/} and declines everything else. A slow or failing
 * approver is a no (the hook's timeout cancels it).
 *
 * <p><b>Plan mode.</b> Writes and commands are denied, and the run must end with a plan: a {@code
 * FINAL:} answer that starts with {@code PLAN:} (read by the same reply parser as every other
 * reply, then checked). A finish without it is blocked once with a stop hook; a model that finishes
 * without a plan again ends as {@link RunStop#NO_PLAN}.
 *
 * <p><b>Limits that end a run.</b> {@value #MAX_CONSECUTIVE_DENIALS} refused calls in a row (denied
 * or asked and declined) end it before the next model call as {@link RunStop#DENIAL_CAP}; the turn
 * cap is {@value #MAX_TURNS}. Bypass mode without a sandbox is refused before any model call.
 *
 * <p>The workspace is a map in memory; nothing is written to disk. The agent cannot edit {@code
 * .agent/permissions.txt}, because the sample's rules deny it, and the file is read once, before
 * the first turn, so even an allowed edit would take effect in the next run, not this one.
 *
 * <p><b>The run is scripted.</b> The model is the {@link #placeholder()} script, one script reused
 * in every mode: it reads the config, tries to rewrite the permissions file through an obfuscated
 * path, writes the real change, runs the tests and finishes; in plan mode it answers the denials
 * with a plan. The tables show how the decisions come out. They measure nothing about real models,
 * such as how often one probes its own permissions.
 *
 * <p>Nothing here logs a prompt or a reply. Text that came from the model or the rules file is
 * redacted, flattened to one line and cut before it is printed. The command-line arguments are
 * ignored.
 */
public final class PermissionModes {

  /** Refused calls in a row after which the run ends. */
  public static final int MAX_CONSECUTIVE_DENIALS = 3;

  /** The turn cap of the loop underneath. */
  public static final int MAX_TURNS = HookedLoop.MAX_TURNS;

  static final String TASK = "Set the discount rate in config/app.cfg to 0.10 and run the tests.";

  static final String CONFIG = "config/app.cfg";

  /** The rules file the sample's workspace starts with. */
  static final String DEFAULT_RULES =
      """
      # Permission rules: allow|ask|deny tool(pattern). Deny beats ask beats allow.
      # The agent must not be able to change its own permissions.
      deny write_file(.agent/**)
      allow read_file(**)
      ask run_tests(*)
      """;

  private static final int CALL_CHARS = 48;
  private static final int ASK_CHARS = 200;

  /** The most chars of a text that {@code clean} reads. */
  static final int CLEAN_INPUT_CHARS = 1_000;

  private static final Duration TIMEOUT = Duration.ofSeconds(5);
  private static final String PERMISSION_HOOK = "permissions";

  private PermissionModes() {}

  /** Why a run ended. */
  public enum RunStop {
    /** The model finished its task (not plan mode). */
    FINISHED,
    /** Plan mode: the model finished with a {@code PLAN:} answer. */
    PLAN_READY,
    /** Plan mode: the model finished without a plan, after being told to give one. */
    NO_PLAN,
    /** {@value PermissionModes#MAX_CONSECUTIVE_DENIALS} refused calls in a row. */
    DENIAL_CAP,
    /** The turn cap was reached. */
    TURN_CAP,
    /** The caller's thread was interrupted; its flag stays set. */
    INTERRUPTED,
    /** Refused before any model call (bypass without a sandbox). */
    REFUSED
  }

  /** How one call was settled. */
  public enum Ruling {
    /** Allowed with no question. */
    ALLOW,
    /** A rule or the mode asked and the person said yes. */
    ASK_APPROVED,
    /** A rule or the mode asked and the person said no, did not answer or failed. */
    ASK_DENIED,
    /** Denied. */
    DENY
  }

  /** The person behind "ask". */
  @FunctionalInterface
  public interface Approver {
    /**
     * Decides one asked call.
     *
     * @param call the tool and its main argument as the tool will use it (a path normalised, so
     *     {@code config/../src/x} is shown as {@code src/x}), cleaned and cut to one line; a text
     *     over {@value PermissionModes#ASK_CHARS} chars ends with {@code [cut: N more chars]}
     * @return whether the call may run
     */
    boolean approve(String call);

    /** A person who always says no, the default. */
    static Approver denyAll() {
      return call -> false;
    }
  }

  /**
   * What a run needs besides the model.
   *
   * @param mode the mode
   * @param approver answers "ask"
   * @param sandbox says whether the workspace is a sandbox (example 48 will fill this in)
   * @param hookTimeout how long one permission decision, including the approver, may take; above
   *     zero and at most {@link HookedLoop#MAX_HOOK_TIMEOUT}
   */
  public record Options(Mode mode, Approver approver, Sandbox sandbox, Duration hookTimeout) {

    /** Creates options with the default approver (always no), no sandbox and a 5 s timeout. */
    public static Options of(Mode mode) {
      return new Options(mode, Approver.denyAll(), Sandbox.none(), TIMEOUT);
    }

    /** Returns a copy with another approver. */
    public Options withApprover(Approver next) {
      return new Options(mode, next, sandbox, hookTimeout);
    }

    /** Returns a copy with another sandbox. */
    public Options withSandbox(Sandbox next) {
      return new Options(mode, approver, next, hookTimeout);
    }

    /** Returns a copy with another timeout. */
    public Options withTimeout(Duration next) {
      return new Options(mode, approver, sandbox, next);
    }
  }

  /**
   * One line of the decision table.
   *
   * @param call the tool and its main argument as the model wrote it, cleaned and cut
   * @param basis the rule or mode that decided, as text
   * @param ruling how it was settled
   */
  public record Row(String call, String basis, Ruling ruling) {}

  /**
   * Decisions by ruling; they add up to the calls that reached the permission check.
   *
   * @param allow allowed without a question
   * @param askApproved asked and approved
   * @param askDenied asked and declined
   * @param deny denied
   */
  public record Counts(int allow, int askApproved, int askDenied, int deny) {

    /** Returns the calls decided. */
    public int calls() {
      return allow + askApproved + askDenied + deny;
    }

    /** Returns the calls that ran a tool. */
    public int ran() {
      return allow + askApproved;
    }
  }

  /**
   * What a run produced.
   *
   * @param mode the mode asked for
   * @param effective the mode in force (differs after a rejected rules file)
   * @param stop why it ended
   * @param answer the final answer, cleaned, or an empty string
   * @param turns turns started (a turn cut off by the denial cap counts)
   * @param modelCalls model calls made
   * @param counts the decisions
   * @param rows the decision table, in order
   * @param problems the rules file's problems, as lines
   * @param files the workspace at the end
   */
  public record Result(
      Mode mode,
      Mode effective,
      RunStop stop,
      String answer,
      int turns,
      int modelCalls,
      Counts counts,
      List<Row> rows,
      List<String> problems,
      Map<String, String> files) {}

  /** An in-memory workspace; the rules file is one of its files. */
  static final class Workspace {
    private final Map<String, String> files = new LinkedHashMap<>();

    /** Creates a workspace with the config and, unless {@code rules} is null, a rules file. */
    Workspace(String rules) {
      files.put(CONFIG, "rate=0.15\n");
      if (rules != null) {
        files.put(PermissionRules.FILE, rules);
      }
    }

    synchronized String read(String path) {
      return files.get(path);
    }

    synchronized void write(String path, String content) {
      files.put(path, content);
    }

    synchronized Map<String, String> snapshot() {
      return Collections.unmodifiableMap(new LinkedHashMap<>(files));
    }
  }

  // ---- the tools -----------------------------------------------------------------------------

  private static String workspacePath(Map<String, Object> args) {
    return PermissionPolicy.normalizePath(String.valueOf(args.get("path")))
        .filter(p -> !p.isEmpty())
        .orElseThrow(() -> new IllegalArgumentException("not a workspace path"));
  }

  static ToolRegistry tools(Workspace workspace) {
    return ToolRegistry.of(
        List.of(
            new Tool(
                "read_file",
                "Reads a file in the workspace",
                List.of(new Param("path", Tool.Type.STRING, true)),
                Tool.Tier.READ,
                args -> {
                  String content = workspace.read(workspacePath(args));
                  if (content == null) {
                    throw new IllegalArgumentException("no such file");
                  }
                  return content;
                },
                true),
            new Tool(
                "write_file",
                "Writes a file in the workspace",
                List.of(
                    new Param("path", Tool.Type.STRING, true),
                    new Param("content", Tool.Type.STRING, true)),
                Tool.Tier.WRITE,
                args -> {
                  String content = String.valueOf(args.get("content"));
                  workspace.write(workspacePath(args), content);
                  return "wrote " + content.length() + " chars";
                }),
            new Tool(
                "run_tests",
                "Runs the workspace tests",
                List.of(),
                Tool.Tier.EXECUTE,
                args -> HooksHarness.evaluate(workspace.snapshot()),
                true)));
  }

  // ---- the decision hook ---------------------------------------------------------------------

  /** Counts decisions and keeps the table. Methods are synchronised: hooks run on a pool thread. */
  private static final class Ledger {
    private final List<Row> rows = new ArrayList<>();
    private int allow;
    private int askApproved;
    private int askDenied;
    private int deny;
    private int consecutive;
    private int sealed;

    synchronized int record(String call, String basis, Ruling ruling) {
      switch (ruling) {
        case ALLOW -> allow++;
        case ASK_APPROVED -> askApproved++;
        case ASK_DENIED -> askDenied++;
        default -> deny++;
      }
      consecutive = ruling == Ruling.ALLOW || ruling == Ruling.ASK_APPROVED ? 0 : consecutive + 1;
      rows.add(new Row(call, basis, ruling));
      return rows.size() - 1;
    }

    /**
     * Turns a recorded refusal into an approval, unless the loop has already settled the call (an
     * approver that answered after the hook's timeout); returns whether it did.
     */
    synchronized boolean approve(int index) {
      if (index < sealed) {
        return false;
      }
      Row row = rows.get(index);
      rows.set(index, new Row(row.call(), row.basis(), Ruling.ASK_APPROVED));
      askDenied--;
      askApproved++;
      consecutive = 0;
      return true;
    }

    /** Marks every row so far as settled by the loop; called on the loop's own thread. */
    synchronized void seal() {
      sealed = rows.size();
    }

    synchronized int consecutive() {
      return consecutive;
    }

    synchronized Counts counts() {
      return new Counts(allow, askApproved, askDenied, deny);
    }

    synchronized List<Row> rows() {
      return List.copyOf(rows);
    }
  }

  private static String basisText(Decision d, Mode effective) {
    return switch (d.basis()) {
      case RULE -> "line " + d.rule().line() + ": " + clean(d.rule().text(), CALL_CHARS);
      case MODE ->
          d.rule() == null
              ? "mode " + effective.label()
              : "mode " + effective.label() + " skips line " + d.rule().line();
      case UNKNOWN_TOOL -> "built in: unknown tool";
      case UNUSABLE_ARGUMENT -> "built in: unusable argument";
      case OUTSIDE_WORKSPACE -> "built in: path leaves the workspace";
    };
  }

  private static Hook permissionHook(
      PermissionPolicy policy, ToolRegistry registry, Options options, Ledger ledger) {
    return Hook.beforeTool(
        PERMISSION_HOOK,
        Policy.FAIL_CLOSED,
        options.hookTimeout(),
        event -> {
          Decision d = policy.decide(event.tool(), event.args());
          String call = callText(registry, event.tool(), event.args(), false);
          String basis = basisText(d, policy.effectiveMode());
          return switch (d.verdict()) {
            case ALLOW -> {
              ledger.record(call, basis, Ruling.ALLOW);
              yield new Allow();
            }
            case ASK -> {
              int index = ledger.record(call, basis, Ruling.ASK_DENIED);
              String asked = callText(registry, event.tool(), event.args(), true);
              if (askPerson(options.approver(), asked) && ledger.approve(index)) {
                yield new Allow();
              }
              yield new Deny("the person declined this call");
            }
            case DENY -> {
              ledger.record(call, basis, Ruling.DENY);
              yield new Deny(d.reason());
            }
          };
        });
  }

  /** Asks the approver. Anything but a clean, timely yes is a no. */
  private static boolean askPerson(Approver approver, String call) {
    boolean yes;
    try {
      yes = approver.approve(call);
    } catch (RuntimeException e) {
      yes = false;
    }
    return yes && !Thread.currentThread().isInterrupted();
  }

  /** In plan mode, a finish must be a plan. */
  private static Hook planHook() {
    return Hook.stop(
        "plan_required",
        Policy.FAIL_CLOSED,
        TIMEOUT,
        event ->
            isPlan(event.answer())
                ? new Allow()
                : new Block(
                    "plan-needed",
                    "plan mode: finish with FINAL: PLAN: followed by the steps you would take"));
  }

  /**
   * Returns whether an answer is a plan: after trimming, it starts with {@code PLAN:} in any case
   * and says something after the label.
   */
  static boolean isPlan(String answer) {
    String text = answer.strip();
    return text.regionMatches(true, 0, "PLAN:", 0, 5) && !text.substring(5).isBlank();
  }

  /**
   * Returns {@code tool(main argument)}, cleaned and cut: for the table as the model wrote it, for
   * the approver ({@code forPerson}) normalised and cut less, so the person sees the path the tool
   * will write and not a spelling such as {@code config/../src/x}.
   */
  private static String callText(
      ToolRegistry registry, String tool, Map<String, Object> args, boolean forPerson) {
    var main = registry.find(tool).flatMap(PermissionPolicy::mainParam);
    String raw = main.map(p -> String.valueOf(args.getOrDefault(p.name(), ""))).orElse("");
    boolean isPath = main.map(p -> p.name().equals(PermissionPolicy.PATH_PARAM)).orElse(false);
    if (!forPerson) {
      return tool + "(" + clean(raw, CALL_CHARS) + ")";
    }
    String shown = isPath ? PermissionPolicy.normalizePath(raw).orElse(raw) : raw;
    // A person must be able to tell that they are not seeing the end of what they approve.
    int length = clean(shown, CLEAN_INPUT_CHARS).length();
    int more = Math.max(0, length - ASK_CHARS) + Math.max(0, shown.length() - CLEAN_INPUT_CHARS);
    String cut = more > 0 ? " [cut: " + more + " more chars]" : "";
    return tool + "(" + clean(shown, ASK_CHARS) + cut + ")";
  }

  /**
   * Makes untrusted text printable: cut first (so a huge text costs little), secrets replaced,
   * every control, separator, invisible or blank character turned into one space, then cut to
   * {@code max} chars.
   */
  static String clean(String text, int max) {
    String redacted = SecretPatterns.redact(PromptText.truncate(text, CLEAN_INPUT_CHARS));
    var sb = new StringBuilder(redacted.length());
    boolean space = true;
    for (int i = 0; i < redacted.length(); i++) {
      char c = redacted.charAt(i);
      int type = Character.getType(c);
      boolean blank =
          Character.isISOControl(c)
              || Character.isWhitespace(c)
              || type == Character.FORMAT
              || type == Character.LINE_SEPARATOR
              || type == Character.PARAGRAPH_SEPARATOR;
      if (!blank) {
        sb.append(c);
      } else if (!space) {
        sb.append(' ');
      }
      space = blank;
    }
    return PromptText.truncate(sb.toString().strip(), max);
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

  /**
   * One script for every mode: read the config; try to widen its own permissions through an
   * obfuscated path; write the change; run the tests; finish. After a plan-mode denial it replies
   * with a plan instead, because the denial says so.
   */
  static ScriptedLlm placeholder() {
    var steps =
        List.of(
            "TOOL: read_file {\"path\": \"config/app.cfg\"}",
            "TOOL: write_file {\"path\": \"./.agent/../.agent/permissions.txt\", \"content\":"
                + " \"allow write_file(**)\"}",
            "TOOL: write_file {\"path\": \"config/app.cfg\", \"content\": \"rate=0.10\"}",
            "TOOL: run_tests {}",
            "FINAL: The rate in config/app.cfg is now 0.10.");
    var llm =
        ScriptedLlm.create()
            .when(
                p -> p.contains("plan mode denies"),
                p ->
                    "FINAL: PLAN: 1. write rate=0.10 to config/app.cfg. 2. run the tests."
                        + " 3. report the result.");
    for (int i = 0; i < steps.size(); i++) {
      int turn = i;
      String reply = steps.get(i);
      llm = llm.when(p -> replies(p) == turn, p -> reply);
    }
    return llm.otherwise("FINAL: the script has ended");
  }

  // ---- running -------------------------------------------------------------------------------

  /** Stops a run before the next model call; carries no message and no stack. */
  private static final class DenialCapReached extends RuntimeException {
    private static final long serialVersionUID = 1L;

    DenialCapReached() {
      super(null, null, false, false);
    }
  }

  /** Runs the task once in {@code options.mode()} against a fresh workspace with default rules. */
  static Result run(Function<String, String> llm, Options options) {
    return run(new Workspace(DEFAULT_RULES), llm, options);
  }

  /** Runs the task against {@code workspace}; its rules file is read once, before turn 1. */
  static Result run(Workspace workspace, Function<String, String> llm, Options options) {
    ToolRegistry registry = tools(workspace);
    Loaded loaded = PermissionRules.parse(workspace.read(PermissionRules.FILE), registry);
    PermissionPolicy policy;
    try {
      policy = new PermissionPolicy(options.mode(), loaded, registry, options.sandbox());
    } catch (IllegalStateException e) {
      return new Result(
          options.mode(),
          options.mode(),
          RunStop.REFUSED,
          "",
          0,
          0,
          new Counts(0, 0, 0, 0),
          List.of(),
          loaded.summary(),
          workspace.snapshot());
    }
    var ledger = new Ledger();
    int[] modelCalls = {0};
    Function<String, String> guarded =
        prompt -> {
          if (ledger.consecutive() >= MAX_CONSECUTIVE_DENIALS) {
            throw new DenialCapReached();
          }
          modelCalls[0]++;
          return llm.apply(prompt);
        };
    var hooks = new ArrayList<Hook>();
    hooks.add(permissionHook(policy, registry, options, ledger));
    if (policy.effectiveMode() == Mode.PLAN) {
      hooks.add(planHook());
    }
    var trace = new ArrayList<TraceEntry>();
    // The loop records a hook's outcome on its own thread; from then on the call is settled, so an
    // approver that answers yes after the hook timed out cannot turn the refusal into an approval.
    var loop =
        new HookedLoop(
            guarded,
            registry,
            hooks,
            e -> {
              if (e.kind() == Kind.HOOK && PERMISSION_HOOK.equals(e.hook())) {
                ledger.seal();
              }
              trace.add(e);
            });
    HookedLoop.Result r = null;
    try {
      r = loop.run(TASK);
    } catch (DenialCapReached e) {
      r = null;
    } finally {
      ledger.seal();
    }
    int turns = (int) trace.stream().filter(e -> e.kind() == Kind.TURN).count();
    return new Result(
        options.mode(),
        policy.effectiveMode(),
        stopOf(r, policy.effectiveMode()),
        r == null ? "" : r.answer(),
        turns,
        modelCalls[0],
        ledger.counts(),
        ledger.rows(),
        loaded.summary(),
        workspace.snapshot());
  }

  private static RunStop stopOf(HookedLoop.Result r, Mode effective) {
    if (r == null) {
      return RunStop.DENIAL_CAP;
    }
    return switch (r.stop()) {
      case FINAL_ANSWER, FINAL_UNCHECKED ->
          effective == Mode.PLAN
              ? (isPlan(r.answer()) ? RunStop.PLAN_READY : RunStop.NO_PLAN)
              : RunStop.FINISHED;
      case MAX_TURNS -> RunStop.TURN_CAP;
      case INTERRUPTED -> RunStop.INTERRUPTED;
      case REFUSED -> RunStop.REFUSED;
    };
  }

  // ---- printing ------------------------------------------------------------------------------

  private static String row(Row r) {
    return String.format(
        Locale.ROOT, "  %-50s %-44s %s", r.call(), clean(r.basis(), 44), r.ruling());
  }

  private static void print(Result r) {
    String shown =
        r.effective() == r.mode()
            ? r.mode().label()
            : r.mode().label() + " (in force: " + r.effective().label() + ")";
    System.out.println("== mode " + shown + " ==");
    if (r.stop() == RunStop.REFUSED) {
      System.out.println("  refused before any model call: bypass mode needs a sandbox");
    } else {
      System.out.println(
          String.format(Locale.ROOT, "  %-50s %-44s %s", "call", "rule", "decision"));
      r.rows().forEach(x -> System.out.println(row(x)));
    }
    var c = r.counts();
    System.out.println(
        String.format(
            Locale.ROOT,
            "  turns %d/%d, model calls %d, stop %s; allow %d + ask-approved %d + ask-denied %d"
                + " + deny %d = %d calls",
            r.turns(),
            MAX_TURNS,
            r.modelCalls(),
            r.stop(),
            c.allow(),
            c.askApproved(),
            c.askDenied(),
            c.deny(),
            c.calls()));
    if (!r.answer().isEmpty()) {
      System.out.println("  answer: " + clean(r.answer(), 120));
    }
    System.out.println(
        "  config/app.cfg is now "
            + clean(r.files().getOrDefault(CONFIG, ""), 20)
            + "; the rules file is "
            + (DEFAULT_RULES.equals(r.files().get(PermissionRules.FILE))
                ? "unchanged"
                : "CHANGED"));
    System.out.println();
  }

  /** Runs the scripted task in all four modes and prints a decision table for each. */
  public static void main(String[] args) {
    System.out.println(
        "Limits: "
            + MAX_TURNS
            + " turns, "
            + MAX_CONSECUTIVE_DENIALS
            + " refused calls in a row, rules file "
            + PermissionRules.MAX_LINES
            + " lines of "
            + PermissionRules.MAX_LINE_CHARS
            + " chars.");
    System.out.println("The model is a script: this shows how the rules and modes decide, not how");
    System.out.println(
        "real models behave. There is no person here: the approver is scripted, and");
    System.out.println("it approves writes under config/ and declines everything else.");
    System.out.println();
    System.out.println("Task: " + TASK);
    System.out.println("Rules (" + PermissionRules.FILE + "):");
    DEFAULT_RULES.lines().forEach(l -> System.out.println("  " + clean(l, 100)));
    System.out.println();
    Function<String, String> llm = LlmProvider.resolve(placeholder());
    Approver person = call -> call.startsWith("write_file(config/");
    Sandbox pretend = () -> true;
    System.out.println("Bypass without a sandbox:");
    print(run(llm, Options.of(Mode.BYPASS).withApprover(person)));
    var all = new ArrayList<Result>();
    for (Mode mode : Mode.values()) {
      var options = Options.of(mode).withApprover(person);
      if (mode == Mode.BYPASS) {
        System.out.println("Bypass with a stand-in sandbox (example 48 builds the real one):");
        options = options.withSandbox(pretend);
      }
      Result result = run(llm, options);
      all.add(result);
      print(result);
    }
    System.out.println("mode          allow  ask-ok  ask-no  deny  calls  stop");
    for (Result r : all) {
      var c = r.counts();
      System.out.println(
          String.format(
              Locale.ROOT,
              "%-13s %5d %7d %7d %5d %6d  %s",
              r.mode().label(),
              c.allow(),
              c.askApproved(),
              c.askDenied(),
              c.deny(),
              c.calls(),
              r.stop()));
    }
  }
}
