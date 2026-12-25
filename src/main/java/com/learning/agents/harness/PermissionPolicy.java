package com.learning.agents.harness;

import com.learning.agents.harness.PermissionRules.Action;
import com.learning.agents.harness.PermissionRules.Loaded;
import com.learning.agents.harness.PermissionRules.Rule;
import com.learning.agents.harness.core.Tool;
import com.learning.agents.harness.core.ToolRegistry;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * The permission decision for one tool call (chapter 79): a plain function of the tool, its
 * arguments, the loaded rules and the mode. It runs before the tool does, and nothing else decides.
 *
 * <p><b>Order of decision</b>, first match wins:
 *
 * <ol>
 *   <li>an unknown tool is denied (the loop's own unknown-tool error normally comes first, so this
 *       is a second wall, never an "allow");
 *   <li>an argument that cannot be a subject is denied outright: over {@value #MAX_ARG_CHARS}
 *       chars, a control character, a line separator, an invisible format character; a path that
 *       leaves the workspace through {@code ..} or starts at a root is denied outright, not
 *       matched, because after normalisation it has no workspace name for a rule to match, and
 *       {@code allow write_file(**)} must not be able to reach outside;
 *   <li>a matching {@code deny} rule;
 *   <li>in {@link Mode#PLAN}, any tool that is not a read: denied, whatever an allow or ask rule
 *       says;
 *   <li>a matching {@code ask} rule (in {@link Mode#BYPASS} it is allowed: bypass skips asking);
 *   <li>a matching {@code allow} rule;
 *   <li>the mode's default for the tool's tier.
 * </ol>
 *
 * <p>So deny beats ask beats allow whatever the order of the lines, an allow rule can never
 * override a deny rule, and even bypass mode obeys deny rules.
 *
 * <p><b>The subject of a rule</b> is the tool's <em>main argument</em>: the value of the first
 * {@code STRING} parameter in the tool's schema (empty when the tool has none, or the call omits
 * it). When that parameter is named {@code path} it is normalised first: backslashes become
 * slashes, {@code .} and empty segments go, {@code ..} removes the segment before it, a trailing
 * slash goes. Any other main argument (a command line, say) is matched as written.
 *
 * <p><b>Case.</b> {@code deny} and {@code ask} rules match with ASCII case folded (and the few
 * non-ASCII letters that fold to an ASCII one, see {@link #fold}), so {@code
 * .AGENT/permissions.txt} is caught by {@code deny write_file(.agent/**)} on a file system that
 * ignores case. {@code allow} rules match case-sensitively, so folding can only ever make the
 * policy stricter. Tool names match exactly.
 *
 * <p><b>Mode defaults</b> when no rule matches: {@code DEFAULT} allows reads and asks for writes
 * and commands; {@code ACCEPT_EDITS} also allows a write whose main argument is a workspace path;
 * {@code PLAN} allows reads and denies the rest; {@code BYPASS} allows everything.
 *
 * <p><b>A rejected rules file</b> ({@link Loaded#rejected}) applies no rules. Because the lost
 * rules may have been denials, a mode that would allow writes unasked ({@code ACCEPT_EDITS}, {@code
 * BYPASS}) steps down to {@code DEFAULT}; see {@link #effectiveMode}.
 *
 * <p><b>Bypass</b> needs a {@link Sandbox}: constructing a policy in that mode without one throws.
 */
public final class PermissionPolicy {

  /** The longest argument looked at; longer is denied before any matching. */
  public static final int MAX_ARG_CHARS = 4_096;

  /** The name of the parameter that is treated as a workspace path. */
  public static final String PATH_PARAM = "path";

  /** How a session treats calls that no rule covers. */
  public enum Mode {
    /** Reads allowed; writes and commands ask. */
    DEFAULT("default"),
    /** Reads and workspace file writes allowed; commands ask. */
    ACCEPT_EDITS("accept-edits"),
    /** Reads allowed; every write and command denied; the agent ends with a plan. */
    PLAN("plan"),
    /** Everything allowed except what a deny rule forbids; needs a sandbox. */
    BYPASS("bypass");

    private final String label;

    Mode(String label) {
      this.label = label;
    }

    /** Returns the short name used in the printed tables. */
    public String label() {
      return label;
    }
  }

  /** The answer to a call. */
  public enum Verdict {
    /** Run it. */
    ALLOW,
    /** Run it only if a person says yes. */
    ASK,
    /** Do not run it. */
    DENY
  }

  /** What the decision rests on. */
  public enum Basis {
    /** A rule in the file; {@link Decision#rule} says which. */
    RULE,
    /** The mode's default or its plan-mode wall. */
    MODE,
    /** The tool is not registered. */
    UNKNOWN_TOOL,
    /** The argument is too long or holds a control, separator or invisible character. */
    UNUSABLE_ARGUMENT,
    /** The path leaves the workspace or starts at a root. */
    OUTSIDE_WORKSPACE
  }

  /**
   * A decision.
   *
   * @param verdict allow, ask or deny
   * @param basis what it rests on
   * @param rule the rule that decided it, or {@code null} when none did
   * @param reason a fixed line for the model; it names the rule's line number and never repeats the
   *     rules file or the argument
   */
  public record Decision(Verdict verdict, Basis basis, Rule rule, String reason) {}

  /**
   * Tells the policy whether the workspace is a sandbox. Example 48 builds the real one (a root the
   * file tools cannot leave); until then a caller passes its own, and this sample's {@code true} is
   * a claim nothing verifies.
   */
  @FunctionalInterface
  public interface Sandbox {
    /** Returns whether tool calls run inside an enforced sandbox. */
    boolean isSandboxed();

    /** A workspace that is not a sandbox. */
    static Sandbox none() {
      return () -> false;
    }
  }

  private final Mode mode;
  private final Mode effective;
  private final List<Rule> rules;
  private final List<Glob> globs;
  private final ToolRegistry tools;

  /**
   * Creates a policy.
   *
   * @throws IllegalStateException when the mode is {@link Mode#BYPASS} and the sandbox says no
   */
  public PermissionPolicy(Mode mode, Loaded loaded, ToolRegistry tools, Sandbox sandbox) {
    this.mode = Objects.requireNonNull(mode, "mode");
    this.tools = Objects.requireNonNull(tools, "tools");
    if (mode == Mode.BYPASS && !sandbox.isSandboxed()) {
      throw new IllegalStateException("bypass mode needs a sandbox");
    }
    this.effective = loaded.rejected() && widens(mode) ? Mode.DEFAULT : mode;
    this.rules = loaded.rules();
    var compiled = new ArrayList<Glob>();
    for (Rule rule : rules) {
      compiled.add(
          Glob.compile(rule.action() == Action.ALLOW ? rule.pattern() : fold(rule.pattern())));
    }
    this.globs = List.copyOf(compiled);
  }

  private static boolean widens(Mode mode) {
    return mode == Mode.ACCEPT_EDITS || mode == Mode.BYPASS;
  }

  /** Returns the mode asked for. */
  public Mode mode() {
    return mode;
  }

  /** Returns the mode in force: the mode asked for, stepped down after a rejected rules file. */
  public Mode effectiveMode() {
    return effective;
  }

  /** Returns the first {@code STRING} parameter of a tool: the subject of its rules. */
  public static Optional<Tool.Param> mainParam(Tool tool) {
    return tool.params().stream().filter(p -> p.type() == Tool.Type.STRING).findFirst();
  }

  /**
   * Decides one call.
   *
   * @param toolName the tool's name as the model wrote it
   * @param args the validated arguments
   */
  public Decision decide(String toolName, Map<String, Object> args) {
    Optional<Tool> found = tools.find(toolName);
    if (found.isEmpty()) {
      return new Decision(Verdict.DENY, Basis.UNKNOWN_TOOL, null, "there is no such tool");
    }
    Tool tool = found.get();
    Optional<Tool.Param> main = mainParam(tool);
    String raw = main.map(p -> String.valueOf(args.getOrDefault(p.name(), ""))).orElse("");
    boolean isPath = main.isPresent() && main.get().name().equals(PATH_PARAM);
    if (!usable(raw)) {
      return new Decision(
          Verdict.DENY,
          Basis.UNUSABLE_ARGUMENT,
          null,
          "the argument is too long or holds a control or invisible character");
    }
    String subject = raw;
    if (isPath) {
      Optional<String> normal = normalizePath(raw);
      if (normal.isEmpty()) {
        return new Decision(
            Verdict.DENY, Basis.OUTSIDE_WORKSPACE, null, "the path leaves the workspace");
      }
      subject = normal.get();
    }
    String folded = fold(subject);
    Rule deny = firstMatch(Action.DENY, tool.name(), subject, folded);
    if (deny != null) {
      return new Decision(Verdict.DENY, Basis.RULE, deny, "denied by rule " + deny.line());
    }
    if (effective == Mode.PLAN && tool.tier() != Tool.Tier.READ) {
      return new Decision(
          Verdict.DENY,
          Basis.MODE,
          null,
          "plan mode denies writes and commands; finish with FINAL: PLAN: and the steps you would"
              + " take");
    }
    Rule ask = firstMatch(Action.ASK, tool.name(), subject, folded);
    if (ask != null) {
      return effective == Mode.BYPASS
          ? new Decision(Verdict.ALLOW, Basis.MODE, ask, "bypass skips rule " + ask.line())
          : new Decision(Verdict.ASK, Basis.RULE, ask, "rule " + ask.line() + " asks");
    }
    Rule allow = firstMatch(Action.ALLOW, tool.name(), subject, folded);
    if (allow != null) {
      return new Decision(Verdict.ALLOW, Basis.RULE, allow, "allowed by rule " + allow.line());
    }
    return new Decision(modeDefault(tool, isPath), Basis.MODE, null, "mode " + effective.label());
  }

  private Verdict modeDefault(Tool tool, boolean isPath) {
    return switch (effective) {
      case BYPASS, PLAN -> Verdict.ALLOW;
      case ACCEPT_EDITS ->
          tool.tier() == Tool.Tier.READ || (tool.tier() == Tool.Tier.WRITE && isPath)
              ? Verdict.ALLOW
              : Verdict.ASK;
      case DEFAULT -> tool.tier() == Tool.Tier.READ ? Verdict.ALLOW : Verdict.ASK;
    };
  }

  /** Returns the matching rule of {@code action} with the lowest line number, or {@code null}. */
  private Rule firstMatch(Action action, String tool, String subject, String folded) {
    for (int i = 0; i < rules.size(); i++) {
      Rule rule = rules.get(i);
      if (rule.action() != action || !(rule.tool().equals("*") || rule.tool().equals(tool))) {
        continue;
      }
      if (globs.get(i).matches(action == Action.ALLOW ? subject : folded)) {
        return rule;
      }
    }
    return null;
  }

  /** Whether an argument may be a subject at all: bounded, and no control or invisible char. */
  static boolean usable(String text) {
    if (text.length() > MAX_ARG_CHARS) {
      return false;
    }
    for (int i = 0; i < text.length(); i++) {
      char c = text.charAt(i);
      int type = Character.getType(c);
      if (Character.isISOControl(c)
          || type == Character.LINE_SEPARATOR
          || type == Character.PARAGRAPH_SEPARATOR
          || type == Character.FORMAT) {
        return false;
      }
    }
    return true;
  }

  /**
   * Lower-cases ASCII letters, and turns a non-ASCII character whose case folds to an ASCII letter
   * into that letter (the long s {@code U+017F}, the Kelvin sign {@code U+212A}, the dotted and
   * dotless i), because a file system that folds Unicode case treats a name spelled with {@code
   * U+017F} in place of {@code s} as the same file. Every other character stays. Rule patterns are
   * ASCII, so only arguments are changed by the second step, and only toward a deny or ask match.
   */
  static String fold(String text) {
    var sb = new StringBuilder(text.length());
    for (int i = 0; i < text.length(); i++) {
      char c = text.charAt(i);
      if (c >= 'A' && c <= 'Z') {
        sb.append((char) (c + ('a' - 'A')));
      } else if (c > 0x7F) {
        char folded = Character.toLowerCase(Character.toUpperCase(c));
        sb.append(folded < 0x80 ? folded : c);
      } else {
        sb.append(c);
      }
    }
    return sb.toString();
  }

  /**
   * Normalises a workspace path: backslashes become slashes; empty and {@code .} segments go;
   * {@code ..} removes the segment before it. Returns empty when the path starts at a root (a
   * leading slash, or a drive letter and colon) or when {@code ..} would climb above the first
   * segment, because such a path is not inside the workspace under any name. The empty string is
   * the workspace root and stays empty.
   */
  public static Optional<String> normalizePath(String raw) {
    String s = raw.replace('\\', '/');
    boolean drive = s.length() >= 2 && s.charAt(1) == ':' && Character.isLetter(s.charAt(0));
    if (s.startsWith("/") || drive) {
      return Optional.empty();
    }
    var stack = new ArrayList<String>();
    int start = 0;
    while (start <= s.length()) {
      int end = s.indexOf('/', start);
      String segment = s.substring(start, end < 0 ? s.length() : end);
      if (segment.equals("..")) {
        if (stack.isEmpty()) {
          return Optional.empty();
        }
        stack.remove(stack.size() - 1);
      } else if (!segment.isEmpty() && !segment.equals(".")) {
        stack.add(segment);
      }
      if (end < 0) {
        break;
      }
      start = end + 1;
    }
    return Optional.of(String.join("/", stack));
  }
}
