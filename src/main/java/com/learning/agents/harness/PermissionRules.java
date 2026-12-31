package com.learning.agents.harness;

import com.learning.agents.harness.core.Tool;
import com.learning.agents.harness.core.ToolRegistry;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Permission rules and the file they load from (chapter 79).
 *
 * <p><b>Syntax.</b> One rule per line: {@code allow|ask|deny tool(pattern)}. The keyword is lower
 * case. The tool is a registered tool's name, or {@code *} for any tool. The pattern is a {@link
 * Glob} matched against the tool's main argument (see {@link PermissionPolicy#mainParam}). A tool
 * with no string argument takes the pattern {@code *} or an empty one. A line that starts with
 * {@code #} is a comment, and blank lines are skipped; there are no comments after a rule, because
 * {@code #} is a legal character in a pattern.
 *
 * <p><b>The file is all or nothing.</b> A line the parser cannot read as a rule is a
 * <em>problem</em> with its line number and a fixed message, and a file with any problem is
 * <em>rejected as a whole</em>: none of its rules apply. Skipping the bad line and loading the rest
 * would be the dangerous choice, because the line that fails to parse may be a {@code deny}. {@link
 * PermissionPolicy} reacts to a rejected file by falling back to the mode's defaults and by
 * stepping a mode that would allow writes without asking down to {@code DEFAULT}. Problems:
 *
 * <ul>
 *   <li>a character outside printable ASCII (this also catches look-alike parentheses and invisible
 *       characters), a control character or a NUL;
 *   <li>a line over {@value #MAX_LINE_CHARS} chars, more than {@value #MAX_LINES} lines, or a file
 *       over {@value #MAX_FILE_CHARS} chars (the excess is reported and never read);
 *   <li>a keyword other than {@code allow}, {@code ask} or {@code deny}; a missing, doubled or
 *       misplaced parenthesis; a space between the tool and the {@code (};
 *   <li>a tool that is not registered (a misspelt {@code deny} would otherwise silently deny
 *       nothing);
 *   <li>a pattern for a no-argument tool other than {@code *} or empty;
 *   <li>for a tool whose main argument is a path, a pattern that is not in normal form: a leading
 *       {@code /}, a {@code \}, a segment that is empty, {@code .} or {@code ..}, a trailing {@code
 *       /}. Paths are normalised before matching, so such a pattern could never match and would
 *       only look like protection.
 * </ul>
 *
 * <p>Duplicate rules are harmless. A problem's message never repeats the file's text, so a hostile
 * file cannot put words into the harness's output through it.
 */
public final class PermissionRules {

  /** Where the rules live in the workspace. */
  public static final String FILE = ".agent/permissions.txt";

  /** The most lines read. */
  public static final int MAX_LINES = 200;

  /** The longest line accepted. */
  public static final int MAX_LINE_CHARS = 200;

  /** The longest file read at all, so a huge file never reaches the line loop. */
  public static final int MAX_FILE_CHARS = MAX_LINES * (MAX_LINE_CHARS + 1);

  /** How many problems {@link Loaded#summary} lists before saying "and N more". */
  public static final int MAX_PROBLEMS_SHOWN = 10;

  private static final Pattern TOOL = Pattern.compile("[a-z][a-z0-9_]{0,31}");

  private PermissionRules() {}

  /** What a rule decides. */
  public enum Action {
    /** The call runs. */
    ALLOW,
    /** A person is asked. */
    ASK,
    /** The call is refused. */
    DENY;

    String keyword() {
      return name().toLowerCase(Locale.ROOT);
    }
  }

  /**
   * One rule.
   *
   * @param line the 1-based line number in the file, the rule's number everywhere it is reported
   * @param action allow, ask or deny
   * @param tool a tool name or {@code *}
   * @param pattern the glob text; for ask and deny rules it is matched with ASCII case folded
   */
  public record Rule(int line, Action action, String tool, String pattern) {

    /** Returns the rule as written, for the decision table. It holds validated ASCII only. */
    public String text() {
      return action.keyword() + " " + tool + "(" + pattern + ")";
    }
  }

  /**
   * One thing wrong with the file.
   *
   * @param line the 1-based line number, or 0 for the file as a whole
   * @param message a fixed message
   */
  public record Problem(int line, String message) {}

  /**
   * What loading produced.
   *
   * @param rules the rules, in file order; empty when the file was rejected
   * @param problems what was wrong; the file is rejected when this is not empty
   */
  public record Loaded(List<Rule> rules, List<Problem> problems) {

    /** Copies the lists. */
    public Loaded {
      rules = List.copyOf(rules);
      problems = List.copyOf(problems);
    }

    /** No rules and no problems: the state of a workspace without a rules file. */
    public static Loaded none() {
      return new Loaded(List.of(), List.of());
    }

    /** Returns whether the file was rejected. */
    public boolean rejected() {
      return !problems.isEmpty();
    }

    /** Returns the problems as lines, at most {@value #MAX_PROBLEMS_SHOWN}, then a count. */
    public List<String> summary() {
      var lines = new ArrayList<String>();
      for (Problem p : problems.stream().limit(MAX_PROBLEMS_SHOWN).toList()) {
        lines.add((p.line() == 0 ? "file" : "line " + p.line()) + ": " + p.message());
      }
      if (problems.size() > MAX_PROBLEMS_SHOWN) {
        lines.add("and " + (problems.size() - MAX_PROBLEMS_SHOWN) + " more");
      }
      return lines;
    }
  }

  /**
   * Parses a rules file. Never throws on any text; a rejected file comes back with its problems.
   *
   * @param text the file's content, or {@code null} for no file
   * @param tools the registered tools, to check names and arguments against
   */
  public static Loaded parse(String text, ToolRegistry tools) {
    if (text == null) {
      return Loaded.none();
    }
    if (text.length() > MAX_FILE_CHARS) {
      return rejected(new Problem(0, "the file is over " + MAX_FILE_CHARS + " chars; not read"));
    }
    var rules = new ArrayList<Rule>();
    var problems = new ArrayList<Problem>();
    int number = 0;
    for (String line : text.lines().toList()) {
      number++;
      if (number > MAX_LINES) {
        problems.add(
            new Problem(number, "over the " + MAX_LINES + " line limit; the rest is not read"));
        break;
      }
      String problem = parseLine(line, tools, rules, number);
      if (problem != null) {
        problems.add(new Problem(number, problem));
      }
    }
    return problems.isEmpty() ? new Loaded(rules, List.of()) : new Loaded(List.of(), problems);
  }

  private static Loaded rejected(Problem problem) {
    return new Loaded(List.of(), List.of(problem));
  }

  /** Reads one line; adds a rule to {@code rules} or returns what is wrong. */
  private static String parseLine(String line, ToolRegistry tools, List<Rule> rules, int number) {
    if (line.length() > MAX_LINE_CHARS) {
      return "the line is over " + MAX_LINE_CHARS + " chars";
    }
    if (!printableAscii(line)) {
      return "the line has a character outside printable ASCII";
    }
    String body = line.strip();
    if (body.isEmpty() || body.startsWith("#")) {
      return null;
    }
    int space = firstBlank(body);
    String keyword = space < 0 ? body : body.substring(0, space);
    Action action = actionOf(keyword);
    if (action == null) {
      return "a rule starts with allow, ask or deny";
    }
    String rest = space < 0 ? "" : body.substring(space).strip();
    int open = rest.indexOf('(');
    boolean shaped =
        open > 0
            && rest.endsWith(")")
            && rest.indexOf('(', open + 1) < 0
            && rest.indexOf(')') == rest.length() - 1;
    if (!shaped) {
      return "expected: allow|ask|deny tool(pattern), with one pair of parentheses";
    }
    String tool = rest.substring(0, open);
    String pattern = rest.substring(open + 1, rest.length() - 1);
    String bad = checkTool(tool, pattern, tools);
    if (bad == null) {
      rules.add(new Rule(number, action, tool, pattern));
    }
    return bad;
  }

  private static final String NOT_NORMAL =
      "a path pattern must be a normal relative path: no leading /, \\, ., .. or empty "
          + "segment, no trailing /";

  private static String checkTool(String tool, String pattern, ToolRegistry tools) {
    if (tool.equals("*")) {
      // A * rule covers the path tools too, where a pattern in another form never matches.
      return !normalForm(pattern) && tools.names().stream().anyMatch(n -> hasPathArg(tools, n))
          ? NOT_NORMAL
          : null;
    }
    if (!TOOL.matcher(tool).matches()) {
      return "the tool name is not a name";
    }
    Optional<Tool> found = tools.find(tool);
    if (found.isEmpty()) {
      return "unknown tool";
    }
    Optional<Tool.Param> main = PermissionPolicy.mainParam(found.get());
    if (main.isEmpty()) {
      return pattern.isEmpty() || pattern.equals("*")
          ? null
          : "this tool has no argument; the pattern must be empty or *";
    }
    return hasPathArg(tools, tool) && !normalForm(pattern) ? NOT_NORMAL : null;
  }

  private static boolean hasPathArg(ToolRegistry tools, String name) {
    return tools
        .find(name)
        .flatMap(PermissionPolicy::mainParam)
        .filter(p -> p.name().equals(PermissionPolicy.PATH_PARAM))
        .isPresent();
  }

  /** Whether a pattern is a relative path that normalisation would leave unchanged. */
  static boolean normalForm(String pattern) {
    if (pattern.isEmpty()) {
      return true;
    }
    if (pattern.indexOf('\\') >= 0 || pattern.startsWith("/") || pattern.endsWith("/")) {
      return false;
    }
    int start = 0;
    while (start <= pattern.length()) {
      int end = pattern.indexOf('/', start);
      String segment = pattern.substring(start, end < 0 ? pattern.length() : end);
      if (segment.isEmpty() || segment.equals(".") || segment.equals("..")) {
        return false;
      }
      if (end < 0) {
        break;
      }
      start = end + 1;
    }
    return true;
  }

  private static Action actionOf(String keyword) {
    return switch (keyword) {
      case "allow" -> Action.ALLOW;
      case "ask" -> Action.ASK;
      case "deny" -> Action.DENY;
      default -> null;
    };
  }

  private static int firstBlank(String s) {
    for (int i = 0; i < s.length(); i++) {
      if (s.charAt(i) == ' ' || s.charAt(i) == '\t') {
        return i;
      }
    }
    return -1;
  }

  /** Printable ASCII and the tab; everything else (controls, NUL, non-ASCII) is refused. */
  private static boolean printableAscii(String s) {
    for (int i = 0; i < s.length(); i++) {
      char c = s.charAt(i);
      if (c != '\t' && (c < 0x20 || c > 0x7E)) {
        return false;
      }
    }
    return true;
  }
}
