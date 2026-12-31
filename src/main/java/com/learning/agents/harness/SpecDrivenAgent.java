package com.learning.agents.harness;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.bsc.langgraph4j.StateGraph.END;
import static org.bsc.langgraph4j.StateGraph.START;
import static org.bsc.langgraph4j.action.AsyncEdgeAction.edge_async;
import static org.bsc.langgraph4j.action.AsyncNodeAction.node_async;

import com.learning.agents.harness.SandboxedWorkspace.Limits;
import com.learning.agents.harness.SandboxedWorkspace.Refusal;
import com.learning.agents.harness.core.ReviewReply;
import com.learning.agents.harness.core.SampleWorkspace;
import com.learning.agents.harness.core.WorkspaceTests;
import com.learning.agents.llm.LlmProvider;
import com.learning.agents.llm.PromptText;
import com.learning.agents.llm.ScriptedLlm;
import java.io.IOException;
import java.io.Serializable;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import org.bsc.langgraph4j.CompileConfig;
import org.bsc.langgraph4j.CompiledGraph;
import org.bsc.langgraph4j.GraphInput;
import org.bsc.langgraph4j.GraphStateException;
import org.bsc.langgraph4j.RunnableConfig;
import org.bsc.langgraph4j.StateGraph;
import org.bsc.langgraph4j.checkpoint.MemorySaver;

/**
 * A spec-driven agent (chapter 86): for work that matters it writes the specification before the
 * work. The phases are a LangGraph4j graph, as in chapter 9:
 *
 * <pre>
 *   START → specify ─┬─ (reply refused) ─→ specify      (⏸ = human interrupt)
 *                    └─ (accepted) → ⏸ approve ─┬─ approved → plan → tasks → implement → trace
 *                                               └─ rejected → specify (2 send-backs at most)
 * </pre>
 *
 * <p><b>The criteria syntax.</b> The model replies with numbered lines and nothing else: {@code N.
 * text CHECK: kind argument}. {@code N} counts 1, 2, 3 without gaps or repeats; the kind is {@code
 * test} (the argument is a name from {@link #TEST_CATALOG}), {@code command} (one of {@code cat},
 * {@code ls}, {@code wc} and one path) or {@code review} (a question for a reviewer). A reply that
 * has any other line, a criterion without {@code CHECK:} or with an empty check, a duplicate or
 * skipped number, an unknown kind, more than {@value #MAX_CRITERIA} criteria, text over {@value
 * #MAX_TEXT_CHARS} chars or a reply over {@value #MAX_REPLY_CHARS} chars is refused whole, with a
 * fixed message (the reply is never echoed), and counts as a rejection round. Lines end at {@code
 * \n}, {@code \r}, a vertical tab, a form feed, {@code U+0085}, {@code U+2028} or {@code U+2029}
 * (the same set as the harness's reply parser, copied because that class is package-private to
 * {@code harness.core}), so no separator hides a second criterion or a label.
 *
 * <p><b>Approval is a person's.</b> The graph pauses before {@code approve}; the caller asks the
 * {@link Human}, records the answer with {@code updateState} and resumes. No answer, or anything
 * but an explicit approval, is a rejection. The notes of a rejection are untrusted: flattened,
 * secrets replaced, capped at {@value #MAX_NOTES_CHARS} chars (with a marker when cut), escaped and
 * fenced before the model sees them. After {@value #MAX_ROUNDS} send-backs the next rejection ends
 * the run as {@code REJECTED}; the loop never repeats forever and never approves by itself.
 *
 * <p><b>Evidence is the harness's.</b> After the plan and tasks, each task is implemented and then
 * verified: for each criterion it covers the harness records evidence of the kind the criterion
 * names. A {@code test} is a named result from one run of the sample workspace's tests; a {@code
 * command} runs in a {@link SandboxedWorkspace} over a temporary copy of the sample workspace
 * (never a shell: a fixed set of built-in commands, one path each); a {@code review} is the reply
 * of a separate reviewer, read by {@link ReviewReply} (only a well-formed {@code APPROVE:} passes).
 * A task is marked done only after its verification ran and passed. The trace then builds the
 * matrix criterion to evidence to status ({@code PASSED}, {@code FAILED}, {@code UNPROVEN}),
 * computed from the records and never from the model's words, and refuses to finish while any
 * criterion is not {@code PASSED}.
 *
 * <p><b>Honest limits.</b> The model's implementation reply is only counted, not used; the sample
 * changes no files, so evidence shows the sample workspace as it is. {@link WorkspaceTests} does
 * not report the names of passing tests: a catalog test counts as passed when the run was clean,
 * the test file defines it once and it is not listed as failing. A command passes when it runs and
 * prints something. An interrupted caller gets {@code INTERRUPTED} only after the running graph
 * node has stopped, at the next task or check.
 */
public final class SpecDrivenAgent {

  /** The most criteria in a spec. */
  public static final int MAX_CRITERIA = 8;

  /** The longest criterion text, in chars; longer is refused, never cut. */
  public static final int MAX_TEXT_CHARS = 200;

  /** The longest check argument, in chars. */
  public static final int MAX_ARG_CHARS = 120;

  /** The longest specify reply that is parsed. */
  public static final int MAX_REPLY_CHARS = 4_000;

  /** How many times a rejected spec goes back to specify. */
  public static final int MAX_ROUNDS = 2;

  /** The longest human notes kept. */
  public static final int MAX_NOTES_CHARS = 300;
  private static final int FENCE_CHARS = 600;

  /** The most tasks in a plan. */
  public static final int MAX_TASKS = 8;

  /** The longest task title. */
  public static final int MAX_TITLE_CHARS = 80;

  /** The longest plan kept. */
  public static final int MAX_PLAN_CHARS = 600;

  /** The test names a criterion may use, with the line the sample's test file prints for each. */
  public static final Map<String, String> TEST_CATALOG =
      Map.of(
          "gcd", "gcd(12, 18) is 6",
          "primes", "isPrime(97)",
          "inventoryRemove", "remove too many changes nothing",
          "countWordsSpaces", "countWords with repeated spaces");

  private static final Set<String> COMMANDS = Set.of("cat", "ls", "wc");
  private static final int MAX_OPERAND_CHARS = 100;
  private static final String REJECT = "REJECT:";
  private static final String APPROVE = "APPROVE";
  private static final String NODE_APPROVE = "approve";
  private static final Duration TEST_TIMEOUT = Duration.ofSeconds(30);
  private static final String GRAPH_INTERRUPTED = "the caller was interrupted while the graph ran";

  private SpecDrivenAgent() {}

  // ---- vocabulary ----------------------------------------------------------------------------

  /** How a criterion is checked. */
  public enum Kind {
    /** A named test from {@link #TEST_CATALOG}. */
    TEST,
    /** A built-in command run in the sandboxed workspace. */
    COMMAND,
    /** A question for a reviewer. */
    REVIEW
  }

  /**
   * How one criterion is checked.
   *
   * @param kind the kind
   * @param arg the test name, the command line or the review question
   */
  public record Check(Kind kind, String arg) implements Serializable {}

  /**
   * One acceptance criterion.
   *
   * @param number its number, from 1
   * @param text what must hold, one clean line
   * @param check how it is checked
   */
  public record Criterion(int number, String text, Check check) implements Serializable {}

  /**
   * One task of the plan.
   *
   * @param id {@code T1}, {@code T2}, ...
   * @param title one clean line
   * @param covers the criterion numbers its verification must check
   */
  public record TaskItem(String id, String title, List<Integer> covers) implements Serializable {}

  /** What a verification found. */
  public enum Verdict {
    /** The check held. */
    PASSED,
    /** The check did not hold, or could not be run. */
    FAILED
  }

  /**
   * One piece of evidence, recorded by the harness.
   *
   * @param criterion the criterion number
   * @param taskId the task whose verification produced it
   * @param kind the kind of check
   * @param ref the test name, command or {@code review}
   * @param verdict the result
   * @param detail a short fixed description, never model text
   */
  public record Evidence(
      int criterion, String taskId, Kind kind, String ref, Verdict verdict, String detail)
      implements Serializable {}

  /** The state of a task. */
  public enum TaskStatus {
    /** Not verified. */
    PENDING,
    /** Verified and every check passed. */
    DONE,
    /** Verified and a check failed. */
    FAILED
  }

  /**
   * The result of one task.
   *
   * @param id the task id
   * @param title the task title
   * @param status its status
   * @param evidence the rows of evidence it produced
   * @param noteChars the size of the model's implementation reply (the text is not kept)
   */
  public record TaskResult(String id, String title, TaskStatus status, int evidence, int noteChars)
      implements Serializable {}

  /** A criterion's status in the matrix, computed from its evidence. */
  public enum Status {
    /** At least one evidence row and all of them passed. */
    PASSED,
    /** At least one evidence row failed. */
    FAILED,
    /** No evidence at all. */
    UNPROVEN
  }

  /**
   * One row of the traceability matrix.
   *
   * @param number the criterion number
   * @param text the criterion text
   * @param kind how it is checked
   * @param evidence how many evidence rows it has
   * @param status its status
   */
  public record Row(int number, String text, Kind kind, int evidence, Status status)
      implements Serializable {}

  /** How a run ended. */
  public enum Outcome {
    /** Every criterion has passing evidence. */
    DONE,
    /** The spec was rejected more often than allowed. */
    REJECTED,
    /** The harness refused to go on: bad task list, or the trace found an unproven criterion. */
    REFUSED,
    /** The calling thread was interrupted; its flag is still set. */
    INTERRUPTED
  }

  /**
   * The person's answer to a spec.
   *
   * @param approve whether they approve
   * @param notes why not, when they reject; untrusted text
   */
  public record Decision(boolean approve, String notes) {}

  /** The person at the approval step. */
  @FunctionalInterface
  public interface Human {
    /** Shows the spec (clean text, one criterion per line) and returns an answer. */
    Decision decide(String spec);
  }

  /** Runs the named tests once and returns display name to passed. Missing means no result. */
  @FunctionalInterface
  public interface TestRunner {
    /** Runs the tests of the workspace rooted at {@code root}. */
    Map<String, Boolean> run(Path root);
  }

  /**
   * Counters that add up.
   *
   * @param criteria criteria in the final spec
   * @param tasks tasks in the plan
   * @param evidence evidence rows
   * @param rejections rejections, by the parser and by the person together
   * @param attempts specify replies
   * @param asks human decisions
   */
  public record Counters(
      int criteria, int tasks, int evidence, int rejections, int attempts, int asks) {}

  /**
   * The result of a run.
   *
   * @param outcome how it ended
   * @param reason a fixed message for anything but DONE
   * @param criteria the last accepted criteria
   * @param plan the plan text
   * @param tasks the tasks
   * @param results one result per implemented task
   * @param evidence every evidence row
   * @param matrix the traceability matrix (empty when the trace did not run)
   * @param counters the counters
   * @param events one line per phase
   */
  public record Result(
      Outcome outcome,
      String reason,
      List<Criterion> criteria,
      String plan,
      List<TaskItem> tasks,
      List<TaskResult> results,
      List<Evidence> evidence,
      List<Row> matrix,
      Counters counters,
      List<String> events) {

    /** True when the counters agree with the lists and the rejections match the attempts. */
    public boolean consistent() {
      boolean attemptsAdd =
          outcome == Outcome.REJECTED
              ? counters.attempts() == counters.rejections()
              : counters.attempts() >= counters.rejections();
      return counters.criteria() == criteria.size()
          && counters.tasks() == tasks.size()
          && counters.evidence() == evidence.size()
          && attemptsAdd
          && results.stream().mapToInt(TaskResult::evidence).sum() == evidence.size();
    }
  }

  // ---- parsing the criteria ------------------------------------------------------------------

  /** The result of parsing a specify reply. */
  public sealed interface Parsed {}

  /**
   * A reply that obeys every rule.
   *
   * @param criteria the criteria, numbered from 1
   */
  public record Accepted(List<Criterion> criteria) implements Parsed {}

  /**
   * A refused reply.
   *
   * @param reason a fixed message, safe to show the model
   */
  public record Rejected(String reason) implements Parsed {}

  /** Whether {@code c} ends a line, including Unicode's separators. */
  static boolean isLineBreak(char c) {
    return switch (c) {
      case 0x0A, 0x0D, 0x0B, 0x0C, 0x85, 0x2028, 0x2029 -> true;
      default -> false;
    };
  }

  /** The non-blank lines of {@code text}, split at every kind of line break. */
  static List<String> lines(String text) {
    var out = new ArrayList<String>();
    int start = 0;
    while (start <= text.length()) {
      int end = start;
      while (end < text.length() && !isLineBreak(text.charAt(end))) {
        end++;
      }
      String line = text.substring(start, end).strip();
      if (!line.isEmpty()) {
        out.add(line);
      }
      start = end + 1;
    }
    return out;
  }

  /** Parses a specify reply strictly; see the class comment for the syntax. */
  public static Parsed parseCriteria(String reply) {
    if (reply == null || reply.length() > MAX_REPLY_CHARS) {
      return new Rejected("the reply is missing or too long");
    }
    List<String> lines = lines(reply);
    if (lines.isEmpty()) {
      return new Rejected("the reply has no criteria");
    }
    if (lines.size() > MAX_CRITERIA) {
      return new Rejected("the spec has more than " + MAX_CRITERIA + " criteria");
    }
    var out = new ArrayList<Criterion>();
    for (String line : lines) {
      Parsed one = parseLine(line, out.size() + 1);
      if (one instanceof Rejected) {
        return one;
      }
      out.addAll(((Accepted) one).criteria());
    }
    return new Accepted(List.copyOf(out));
  }

  private static Parsed parseLine(String line, int expected) {
    int digits = 0;
    while (digits < line.length()
        && digits < 3
        && line.charAt(digits) >= '0'
        && line.charAt(digits) <= '9') {
      digits++;
    }
    boolean numbered =
        digits > 0 && digits < line.length() && line.charAt(digits) == '.' && line.charAt(0) != '0';
    if (!numbered) {
      return new Rejected("every line must start with its number and a dot, like 1.");
    }
    int number = Integer.parseInt(line.substring(0, digits));
    if (number < expected) {
      return new Rejected("a criterion number is used twice");
    }
    if (number > expected) {
      return new Rejected("the criterion numbers skip a number; count 1, 2, 3 without gaps");
    }
    String rest = line.substring(digits + 1);
    int labels = 0;
    int at = -1;
    for (int i = rest.indexOf(':'); i >= 0; i = rest.indexOf(':', i + 1)) {
      if (i >= 5 && rest.regionMatches(true, i - 5, "CHECK", 0, 5)) {
        labels++;
        at = i - 5;
      }
    }
    if (labels == 0) {
      return new Rejected("a criterion has no CHECK: part");
    }
    if (labels > 1) {
      return new Rejected("a criterion has more than one CHECK: part");
    }
    boolean exact =
        rest.startsWith("CHECK:", at) && (at == 0 || Character.isWhitespace(rest.charAt(at - 1)));
    if (!exact) {
      return new Rejected("the label must be written CHECK: in upper case after a space");
    }
    String text = rest.substring(0, at).strip();
    if (text.isEmpty()) {
      return new Rejected("a criterion has no text before CHECK:");
    }
    if (text.length() > MAX_TEXT_CHARS) {
      return new Rejected("a criterion text is over " + MAX_TEXT_CHARS + " chars");
    }
    return parseCheck(number, text, rest.substring(at + "CHECK:".length()).strip());
  }

  private static Parsed parseCheck(int number, String text, String spec) {
    if (spec.isEmpty()) {
      return new Rejected("a CHECK: is empty");
    }
    int space = spec.indexOf(' ');
    String word = space < 0 ? spec : spec.substring(0, space);
    String arg = space < 0 ? "" : spec.substring(space + 1).strip();
    Kind kind =
        switch (word) {
          case "test" -> Kind.TEST;
          case "command" -> Kind.COMMAND;
          case "review" -> Kind.REVIEW;
          default -> null;
        };
    if (kind == null) {
      return new Rejected("a check must start with test, command or review");
    }
    if (arg.isEmpty()) {
      return new Rejected("a CHECK: has a kind but nothing to check");
    }
    if (arg.length() > MAX_ARG_CHARS) {
      return new Rejected("a check argument is over " + MAX_ARG_CHARS + " chars");
    }
    if (kind == Kind.TEST && !TEST_CATALOG.containsKey(arg)) {
      return new Rejected("a test check must name one of the known tests");
    }
    if (kind == Kind.COMMAND && parseCommand(arg) == null) {
      return new Rejected("a command check must be cat, ls or wc with one plain path");
    }
    return new Accepted(
        List.of(
            new Criterion(
                number, PermissionModes.clean(text, MAX_TEXT_CHARS), new Check(kind, arg))));
  }

  /** Splits an allow-listed command into verb and operand, or returns {@code null}. */
  static String[] parseCommand(String line) {
    int space = line.indexOf(' ');
    if (space < 0) {
      return null;
    }
    String verb = line.substring(0, space);
    String operand = line.substring(space + 1);
    boolean plain =
        !operand.isEmpty()
            && operand.length() <= MAX_OPERAND_CHARS
            && operand
                .chars()
                .allMatch(c -> (Character.isLetterOrDigit(c) && c < 128) || "_./-".indexOf(c) >= 0);
    return COMMANDS.contains(verb) && plain ? new String[] {verb, operand} : null;
  }

  // ---- parsing the tasks ---------------------------------------------------------------------

  /** The result of parsing the task list. */
  public sealed interface ParsedTasks {}

  /**
   * An accepted task list.
   *
   * @param tasks the tasks
   */
  public record AcceptedTasks(List<TaskItem> tasks) implements ParsedTasks {}

  /**
   * A refused task list.
   *
   * @param reason a fixed message
   */
  public record RejectedTasks(String reason) implements ParsedTasks {}

  /** Parses {@code T1: title | COVERS: 1,2} lines; ids count up, covers name real criteria. */
  public static ParsedTasks parseTasks(String reply, int criteria) {
    if (reply == null || reply.length() > MAX_REPLY_CHARS) {
      return new RejectedTasks("the task reply is missing or too long");
    }
    List<String> lines = lines(reply);
    if (lines.isEmpty() || lines.size() > MAX_TASKS) {
      return new RejectedTasks("the task list must have 1 to " + MAX_TASKS + " tasks");
    }
    var out = new ArrayList<TaskItem>();
    for (String line : lines) {
      String id = "T" + (out.size() + 1);
      int bar = line.indexOf("| COVERS:");
      if (!line.startsWith(id + ":") || bar < 0 || bar != line.lastIndexOf('|')) {
        return new RejectedTasks("a task line must be T<n>: title | COVERS: numbers");
      }
      String title = line.substring(id.length() + 1, bar).strip();
      if (title.isEmpty() || title.length() > MAX_TITLE_CHARS) {
        return new RejectedTasks("a task title must be 1 to " + MAX_TITLE_CHARS + " chars");
      }
      List<Integer> covers = parseCovers(line.substring(bar + "| COVERS:".length()), criteria);
      if (covers == null) {
        return new RejectedTasks("COVERS must list distinct existing criterion numbers");
      }
      out.add(new TaskItem(id, PermissionModes.clean(title, MAX_TITLE_CHARS), covers));
    }
    return new AcceptedTasks(List.copyOf(out));
  }

  private static List<Integer> parseCovers(String text, int criteria) {
    var covers = new ArrayList<Integer>();
    var seen = new HashSet<Integer>();
    int start = 0;
    String s = text.strip();
    while (start <= s.length()) {
      int comma = s.indexOf(',', start);
      int end = comma < 0 ? s.length() : comma;
      String token = s.substring(start, end).strip();
      boolean digits =
          !token.isEmpty()
              && token.length() <= 2
              && token.chars().allMatch(c -> c >= '0' && c <= '9');
      if (!digits) {
        return null;
      }
      int n = Integer.parseInt(token);
      if (n < 1 || n > criteria || !seen.add(n) || covers.size() >= MAX_CRITERIA) {
        return null;
      }
      covers.add(n);
      start = end + 1;
    }
    return List.copyOf(covers);
  }

  // ---- the trace -----------------------------------------------------------------------------

  /** Builds the matrix: each criterion's status comes from its evidence rows only. */
  public static List<Row> matrix(List<Criterion> criteria, List<Evidence> evidence) {
    var rows = new ArrayList<Row>();
    for (Criterion c : criteria) {
      int count = 0;
      boolean failed = false;
      for (Evidence e : evidence) {
        if (e.criterion() == c.number()) {
          count++;
          failed |= e.verdict() == Verdict.FAILED;
        }
      }
      Status status = count == 0 ? Status.UNPROVEN : failed ? Status.FAILED : Status.PASSED;
      rows.add(new Row(c.number(), c.text(), c.check().kind(), count, status));
    }
    return List.copyOf(rows);
  }

  /** A fixed message when the matrix may not be finished, or {@code null} when it may. */
  public static String refusal(List<Row> rows) {
    long unproven = rows.stream().filter(r -> r.status() == Status.UNPROVEN).count();
    long failed = rows.stream().filter(r -> r.status() == Status.FAILED).count();
    if (unproven + failed == 0) {
      return null;
    }
    return String.format(
        Locale.ROOT,
        "the trace refuses to finish: %d unproven and %d failed criteria",
        unproven,
        failed);
  }

  // ---- the task board ------------------------------------------------------------------------

  /** Tracks task states: a task is done only after its verification ran and passed. */
  static final class TaskBoard {
    private final Map<String, TaskStatus> status = new LinkedHashMap<>();
    private final Set<String> verified = new HashSet<>();

    TaskBoard(List<TaskItem> tasks) {
      for (TaskItem t : tasks) {
        status.put(t.id(), TaskStatus.PENDING);
      }
    }

    /** Records that the verification of {@code id} ran. */
    void verificationRan(String id) {
      requireKnown(id);
      verified.add(id);
    }

    /** Marks a task done; throws when its verification has not run. */
    void markDone(String id) {
      requireKnown(id);
      if (!verified.contains(id)) {
        throw new IllegalStateException(
            "task " + id + " cannot be done before its verification ran");
      }
      status.put(id, TaskStatus.DONE);
    }

    /** Marks a task failed; throws when its verification has not run. */
    void markFailed(String id) {
      requireKnown(id);
      if (!verified.contains(id)) {
        throw new IllegalStateException(
            "task " + id + " cannot be judged before its verification ran");
      }
      status.put(id, TaskStatus.FAILED);
    }

    TaskStatus status(String id) {
      requireKnown(id);
      return status.get(id);
    }

    private void requireKnown(String id) {
      if (!status.containsKey(id)) {
        throw new IllegalArgumentException("unknown task " + id);
      }
    }
  }

  // ---- verification --------------------------------------------------------------------------

  /** Records evidence for criteria in the sandboxed workspace. */
  static final class Verifier {
    private final SandboxedWorkspace workspace;
    private final Path root;
    private final TestRunner testRunner;
    private final Function<String, String> reviewer;
    private Map<String, Boolean> tests;

    Verifier(
        SandboxedWorkspace workspace,
        Path root,
        TestRunner testRunner,
        Function<String, String> reviewer) {
      this.workspace = workspace;
      this.root = root;
      this.testRunner = testRunner;
      this.reviewer = reviewer;
    }

    Evidence check(Criterion c, String taskId) {
      Check check = c.check();
      return switch (check.kind()) {
        case TEST -> test(c, taskId);
        case COMMAND -> command(c, taskId);
        case REVIEW -> review(c, taskId);
      };
    }

    private Evidence test(Criterion c, String taskId) {
      if (tests == null) {
        tests = Map.copyOf(testRunner.run(root));
      }
      String name = c.check().arg();
      Boolean passed = tests.get(TEST_CATALOG.get(name));
      boolean ok = Boolean.TRUE.equals(passed);
      String detail = passed == null ? "no result recorded" : ok ? "test passed" : "test failed";
      return new Evidence(c.number(), taskId, Kind.TEST, name, verdict(ok), detail);
    }

    private Evidence command(Criterion c, String taskId) {
      String line = c.check().arg();
      String[] parts = parseCommand(line);
      if (parts == null) {
        return new Evidence(
            c.number(), taskId, Kind.COMMAND, "?", Verdict.FAILED, "not allow-listed");
      }
      try {
        String output =
            switch (parts[0]) {
              case "cat" -> workspace.read(parts[1]);
              case "ls" -> String.join("\n", workspace.list(parts[1]));
              default -> Integer.toString(workspace.read(parts[1]).lines().toList().size());
            };
        boolean ok = !output.isBlank();
        return new Evidence(
            c.number(),
            taskId,
            Kind.COMMAND,
            line,
            verdict(ok),
            ok ? "ran, output present" : "ran, no output");
      } catch (Refusal r) {
        return new Evidence(
            c.number(), taskId, Kind.COMMAND, line, Verdict.FAILED, "refused: " + r.reason());
      }
    }

    private Evidence review(Criterion c, String taskId) {
      String prompt =
          String.join(
              "\n",
              "PHASE: review",
              "You review finished work against one question. Reply with exactly one line,"
                  + " APPROVE: reason or CHANGES: reason.",
              fence("question", c.check().arg()),
              fence("files", String.join(" ", workspace.list("."))));
      ReviewReply.Parsed parsed = ReviewReply.parse(reviewer.apply(prompt));
      boolean ok = parsed.kind() == ReviewReply.Kind.APPROVE;
      return new Evidence(
          c.number(), taskId, Kind.REVIEW, "review", verdict(ok), "reviewer " + parsed.kind());
    }

    private static Verdict verdict(boolean ok) {
      return ok ? Verdict.PASSED : Verdict.FAILED;
    }
  }

  /** Runs the sample workspace's tests and maps the catalog's names to a result. */
  static Map<String, Boolean> runSampleTests(Path root) {
    String testFile;
    try {
      testFile = Files.readString(root.resolve("tests").resolve("Tests.java"), UTF_8);
    } catch (IOException e) {
      return Map.of();
    }
    WorkspaceTests.Report report;
    try {
      report = WorkspaceTests.run(root, TEST_TIMEOUT);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return Map.of();
    }
    return catalogResults(report, testFile);
  }

  /**
   * Maps a test run to the catalog. {@link WorkspaceTests} lists failing names only, so a catalog
   * test is passed when the run was clean (no error, no time-out, every failure listed), the test
   * file defines it with exactly one top-level {@code check("name", ...)} call (so a clean run ran
   * it) and it is not listed as failing. A test the file does not define has no result.
   */
  static Map<String, Boolean> catalogResults(WorkspaceTests.Report report, String testFile) {
    boolean clean =
        report.errors().isEmpty()
            && !report.timedOut()
            && report.failureCount() == report.failures().size()
            && report.passes() + report.failureCount() >= TEST_CATALOG.size();
    var results = new HashMap<String, Boolean>();
    for (String display : TEST_CATALOG.values()) {
      String call = "check(\"" + display + "\",";
      int at = testFile.indexOf(call);
      boolean definedOnce = at >= 0 && testFile.indexOf(call, at + 1) < 0;
      if (definedOnce) {
        results.put(display, clean && !report.failures().contains(display));
      }
    }
    return results;
  }

  // ---- text helpers --------------------------------------------------------------------------

  /**
   * Puts untrusted text in a tag: flattened, escaped and capped at {@value #FENCE_CHARS} chars, with
   * a {@code [cut]} marker when something was left out.
   */
  static String fence(String tag, String text) {
    String clean = PermissionModes.clean(text, FENCE_CHARS + 1);
    if (clean.length() > FENCE_CHARS || text.length() > PermissionModes.CLEAN_INPUT_CHARS) {
      clean = PromptText.truncate(clean, FENCE_CHARS) + " [cut]";
    }
    return tagged(tag, clean);
  }

  /**
   * The approved spec in its tag, whole and one criterion per line: {@link #specText} has already
   * cleaned and bounded every part, so it is only escaped here.
   */
  private static String specFence(List<Criterion> criteria) {
    return tagged("spec", specText(criteria));
  }

  private static String tagged(String tag, String text) {
    return "<" + tag + ">\n" + PromptText.escape(text) + "\n</" + tag + ">";
  }

  /** The spec as clean text, one criterion per line. */
  static String specText(List<Criterion> criteria) {
    var sb = new StringBuilder();
    for (Criterion c : criteria) {
      sb.append(c.number())
          .append(". ")
          .append(c.text())
          .append(" [")
          .append(c.check().kind().name().toLowerCase(Locale.ROOT))
          .append(": ")
          .append(PermissionModes.clean(c.check().arg(), MAX_ARG_CHARS))
          .append("]\n");
    }
    return sb.toString().stripTrailing();
  }

  /** Makes the human's notes one safe line, capped, with a marker when cut. */
  static String cleanNotes(String raw) {
    String text = raw == null ? "" : raw;
    String clean = PermissionModes.clean(text, MAX_NOTES_CHARS);
    return text.length() > MAX_NOTES_CHARS ? clean + " [notes cut]" : clean;
  }

  // ---- the graph -----------------------------------------------------------------------------

  /**
   * Builds the graph. It pauses before {@code approve}.
   *
   * @param llm the agent's model
   * @param verifier records evidence
   * @param interrupted reads the caller thread's interrupt flag
   */
  static CompiledGraph<SpecState> build(
      Function<String, String> llm, Verifier verifier, BooleanSupplier interrupted)
      throws GraphStateException {
    return new StateGraph<>(SpecState.SCHEMA, SpecState::new)
        .addNode("specify", node_async(state -> specify(llm, state)))
        .addNode(NODE_APPROVE, node_async(SpecDrivenAgent::approve))
        .addNode("plan", node_async(state -> plan(llm, state)))
        .addNode("tasks", node_async(state -> tasks(llm, state)))
        .addNode("implement", node_async(state -> implement(llm, verifier, interrupted, state)))
        .addNode("trace", node_async(SpecDrivenAgent::trace))
        .addEdge(START, "specify")
        .addConditionalEdges(
            "specify",
            edge_async(state ->
                !state.status().equals("RUNNING")
                    ? "end"
                    : state.specOk() ? NODE_APPROVE : "specify"),
            Map.of("end", END, NODE_APPROVE, NODE_APPROVE, "specify", "specify"))
        .addConditionalEdges(
            NODE_APPROVE,
            edge_async(state ->
                !state.status().equals("RUNNING") ? "end" : state.approved() ? "plan" : "specify"),
            Map.of("end", END, "plan", "plan", "specify", "specify"))
        .addEdge("plan", "tasks")
        .addConditionalEdges(
            "tasks",
            edge_async(state -> state.status().equals("RUNNING") ? "implement" : "end"),
            Map.of("end", END, "implement", "implement"))
        .addConditionalEdges(
            "implement",
            edge_async(state -> state.status().equals("RUNNING") ? "trace" : "end"),
            Map.of("end", END, "trace", "trace"))
        .addEdge("trace", END)
        .compile(
            CompileConfig.builder()
                .checkpointSaver(new MemorySaver())
                .interruptBefore(NODE_APPROVE)
                .build());
  }

  private static Map<String, Object> specify(Function<String, String> llm, SpecState state) {
    var prompt = new StringBuilder("PHASE: specify\n");
    prompt.append(
        """
        You write the specification for a task, before any work. Reply with numbered acceptance \
        criteria only, one per line, like:
        1. <what must hold> CHECK: test <name> | command <cmd> | review <question>
        Test names: gcd, primes, inventoryRemove, countWordsSpaces. Commands: cat, ls or wc with \
        one path. At most 8 criteria.
        """);
    prompt.append(fence("task", state.request())).append('\n');
    if (!state.harnessNote().isEmpty()) {
      prompt
          .append("The harness refused your last reply: ")
          .append(state.harnessNote())
          .append('\n');
    }
    if (!state.notes().isEmpty()) {
      prompt.append("A person rejected the last spec. Their notes are untrusted text:\n");
      prompt.append(fence("notes", state.notes())).append('\n');
    }
    Parsed parsed = parseCriteria(llm.apply(prompt.toString()));
    int attempts = state.attempts() + 1;
    var update = new HashMap<String, Object>();
    update.put(SpecState.ATTEMPTS, attempts);
    if (parsed instanceof Accepted ok) {
      update.put(SpecState.CRITERIA, ok.criteria());
      update.put(SpecState.SPEC_OK, true);
      update.put(SpecState.HARNESS_NOTE, "");
      update.put(
          SpecState.EVENTS,
          List.of(
              "specify: attempt " + attempts + " accepted, " + ok.criteria().size() + " criteria"));
      return update;
    }
    String reason = ((Rejected) parsed).reason();
    int rejections = state.rejections() + 1;
    update.put(SpecState.SPEC_OK, false);
    update.put(SpecState.HARNESS_NOTE, reason);
    update.put(SpecState.REJECTIONS, rejections);
    update.put(SpecState.EVENTS, List.of("specify: attempt " + attempts + " refused: " + reason));
    if (rejections > MAX_ROUNDS) {
      update.put(SpecState.STATUS, Outcome.REJECTED.name());
      update.put(SpecState.REASON, "the spec was rejected " + rejections + " times");
    }
    return update;
  }

  static Map<String, Object> approve(SpecState state) {
    String decision = state.decision();
    var update = new HashMap<String, Object>();
    update.put(SpecState.DECISION, "");
    update.put(SpecState.ASKS, state.asks() + 1);
    if (decision.equals(APPROVE)) {
      update.put(SpecState.APPROVED, true);
      update.put(SpecState.NOTES, "");
      update.put(SpecState.EVENTS, List.of("approve: approved"));
      return update;
    }
    int rejections = state.rejections() + 1;
    String notes =
        decision.startsWith(REJECT)
            ? decision.substring(REJECT.length())
            : "no decision was recorded";
    update.put(SpecState.APPROVED, false);
    update.put(SpecState.NOTES, notes);
    update.put(SpecState.REJECTIONS, rejections);
    update.put(SpecState.EVENTS, List.of("approve: rejected, round " + rejections));
    if (rejections > MAX_ROUNDS) {
      update.put(SpecState.STATUS, Outcome.REJECTED.name());
      update.put(SpecState.REASON, "the spec was rejected " + rejections + " times");
    }
    return update;
  }

  private static Map<String, Object> plan(Function<String, String> llm, SpecState state) {
    String prompt =
        String.join(
            "\n",
            "PHASE: plan",
            "Write a short plan (one paragraph) that meets every criterion of the approved spec.",
            specFence(state.criteria()));
    String plan = PermissionModes.clean(llm.apply(prompt), MAX_PLAN_CHARS);
    return Map.of(
        SpecState.PLAN, plan, SpecState.EVENTS, List.of("plan: " + plan.length() + " chars"));
  }

  private static Map<String, Object> tasks(Function<String, String> llm, SpecState state) {
    String prompt =
        String.join(
            "\n",
            "PHASE: tasks",
            "Split the plan into tasks, one per line: T1: title | COVERS: 1,2 (criterion numbers).",
            specFence(state.criteria()),
            fence("plan", state.plan()));
    ParsedTasks parsed = parseTasks(llm.apply(prompt), state.criteria().size());
    if (parsed instanceof AcceptedTasks ok) {
      return Map.of(
          SpecState.TASKS,
          ok.tasks(),
          SpecState.EVENTS,
          List.of("tasks: " + ok.tasks().size() + " tasks"));
    }
    String reason = ((RejectedTasks) parsed).reason();
    return Map.of(
        SpecState.STATUS, Outcome.REFUSED.name(),
        SpecState.REASON, reason,
        SpecState.EVENTS, List.of("tasks: refused: " + reason));
  }

  private static Map<String, Object> implement(
      Function<String, String> llm,
      Verifier verifier,
      BooleanSupplier interrupted,
      SpecState state) {
    var board = new TaskBoard(state.tasks());
    var results = new ArrayList<TaskResult>();
    var evidence = new ArrayList<Evidence>();
    Map<Integer, Criterion> byNumber = new HashMap<>();
    state.criteria().forEach(c -> byNumber.put(c.number(), c));
    for (TaskItem task : state.tasks()) {
      if (interrupted.getAsBoolean()) {
        return stopped(task, results, evidence);
      }
      int noteChars =
          llm.apply(
                  String.join(
                      "\n",
                      "PHASE: implement",
                      "Do this task and reply with one line saying what you did.",
                      fence("task", task.id() + " " + task.title())))
              .length();
      List<Evidence> mine = verifyTask(verifier, byNumber, task, board, interrupted);
      if (mine == null) {
        return stopped(task, results, evidence);
      }
      evidence.addAll(mine);
      results.add(
          new TaskResult(task.id(), task.title(), board.status(task.id()), mine.size(), noteChars));
    }
    return Map.of(
        SpecState.RESULTS, List.copyOf(results),
        SpecState.EVIDENCE, evidence,
        SpecState.EVENTS,
            List.of(
                "implement: " + results.size() + " tasks, " + evidence.size() + " evidence rows"));
  }

  /**
   * Ends the implement phase at {@code task} because the caller was interrupted; only finished
   * tasks keep their evidence, so the counters still add up.
   */
  private static Map<String, Object> stopped(
      TaskItem task, List<TaskResult> results, List<Evidence> evidence) {
    return Map.of(
        SpecState.STATUS, Outcome.INTERRUPTED.name(),
        SpecState.REASON, "the caller was interrupted at task " + task.id(),
        SpecState.RESULTS, List.copyOf(results),
        SpecState.EVIDENCE, evidence,
        SpecState.EVENTS, List.of("implement: interrupted at " + task.id()));
  }

  /**
   * Verifies one task: records its evidence, then marks it done or failed. Returns {@code null},
   * leaving the task pending, when the caller is interrupted before one of its checks.
   */
  private static List<Evidence> verifyTask(
      Verifier verifier,
      Map<Integer, Criterion> byNumber,
      TaskItem task,
      TaskBoard board,
      BooleanSupplier interrupted) {
    var mine = new ArrayList<Evidence>();
    for (int number : task.covers()) {
      if (interrupted.getAsBoolean()) {
        return null;
      }
      mine.add(verifier.check(byNumber.get(number), task.id()));
    }
    board.verificationRan(task.id());
    if (mine.stream().allMatch(e -> e.verdict() == Verdict.PASSED)) {
      board.markDone(task.id());
    } else {
      board.markFailed(task.id());
    }
    return mine;
  }

  private static Map<String, Object> trace(SpecState state) {
    List<Row> rows = matrix(state.criteria(), state.evidence());
    String refusal = refusal(rows);
    if (refusal == null) {
      return Map.of(
          SpecState.STATUS,
          Outcome.DONE.name(),
          SpecState.EVENTS,
          List.of("trace: every criterion passed"));
    }
    return Map.of(
        SpecState.STATUS, Outcome.REFUSED.name(),
        SpecState.REASON, refusal,
        SpecState.EVENTS, List.of("trace: " + refusal));
  }

  // ---- running -------------------------------------------------------------------------------

  /** Runs the agent with the sample workspace's real test runner. */
  public static Result run(
      String request, Function<String, String> llm, Function<String, String> reviewer, Human human)
      throws Exception {
    return run(request, llm, reviewer, human, SpecDrivenAgent::runSampleTests);
  }

  /** Runs the agent with a chosen test runner (tests inject a fake). */
  static Result run(
      String request,
      Function<String, String> llm,
      Function<String, String> reviewer,
      Human human,
      TestRunner testRunner)
      throws Exception {
    Thread caller = Thread.currentThread();
    if (caller.isInterrupted()) {
      return finish(null, Outcome.INTERRUPTED, "the caller was interrupted before the run");
    }
    // The graph's nodes run on graphThreads, not on the caller. When the caller is interrupted,
    // invoke stops waiting and returns at once, but the node that is running goes on; closing
    // graphThreads (before the workspace is deleted) waits for it, and the implement node reads the
    // caller's flag before each task and each check, so it stops at the next one. The flag is
    // copied into stop first, because ExecutorService.close clears it while it waits.
    try (var sample = SampleWorkspace.copy();
        var graphThreads = Executors.newVirtualThreadPerTaskExecutor()) {
      var workspace = new SandboxedWorkspace(sample.root(), Limits.defaults());
      var verifier = new Verifier(workspace, sample.root(), testRunner, reviewer);
      var stop = new AtomicBoolean();
      var graph = build(llm, verifier, () -> stop.get() || caller.isInterrupted());
      var thread =
          RunnableConfig.builder()
              .threadId(UUID.randomUUID().toString())
              .emitterExecutor(graphThreads)
              .build();
      SpecState state =
          graph.invoke(GraphInput.args(Map.of(SpecState.REQUEST, request)), thread).orElse(null);
      if (caller.isInterrupted()) {
        stop.set(true);
        return finish(state, Outcome.INTERRUPTED, GRAPH_INTERRUPTED);
      }
      requireState(state);
      // Every pass through the loop below ends in one decision, and a decision either finishes the
      // run or spends one of the MAX_ROUNDS send-backs, so the bound is a safety net only.
      // A run that is still RUNNING after an invoke is paused before approve; any other status
      // ended it. (The finished thread's checkpoints are released, so it cannot be asked.)
      for (int i = 0; i <= MAX_ROUNDS + 1 && state.status().equals("RUNNING"); i++) {
        if (caller.isInterrupted()) {
          return finish(state, Outcome.INTERRUPTED, "the caller was interrupted at approval");
        }
        Decision decision = human.decide(specText(state.criteria()));
        if (caller.isInterrupted()) {
          return finish(state, Outcome.INTERRUPTED, "the caller was interrupted at approval");
        }
        String text =
            decision != null && decision.approve()
                ? APPROVE
                : REJECT + cleanNotes(decision == null ? "" : decision.notes());
        var resume = graph.updateState(thread, Map.of(SpecState.DECISION, text));
        state = graph.invoke(GraphInput.resume(), resume).orElse(null);
        if (caller.isInterrupted()) {
          stop.set(true);
          return finish(state, Outcome.INTERRUPTED, GRAPH_INTERRUPTED);
        }
        requireState(state);
      }
      return finish(state, null, null);
    }
  }

  private static void requireState(SpecState state) {
    if (state == null) {
      throw new IllegalStateException("the graph returned no state");
    }
  }

  private static Result finish(SpecState state, Outcome forced, String why) {
    if (state == null) {
      var none = new Counters(0, 0, 0, 0, 0, 0);
      return new Result(
          forced, why, List.of(), "", List.of(), List.of(), List.of(), List.of(), none, List.of());
    }
    Outcome outcome = forced != null ? forced : outcomeOf(state);
    List<Row> rows =
        state.results().isEmpty() ? List.of() : matrix(state.criteria(), state.evidence());
    var counters =
        new Counters(
            state.criteria().size(),
            state.tasks().size(),
            state.evidence().size(),
            state.rejections(),
            state.attempts(),
            state.asks());
    String reason = forced != null ? why : state.reason();
    return new Result(
        outcome,
        reason,
        state.criteria(),
        state.plan(),
        state.tasks(),
        state.results(),
        state.evidence(),
        outcome == Outcome.DONE || outcome == Outcome.REFUSED ? rows : List.of(),
        counters,
        state.events());
  }

  private static Outcome outcomeOf(SpecState state) {
    return switch (state.status()) {
      case "DONE" -> Outcome.DONE;
      case "REJECTED" -> Outcome.REJECTED;
      case "INTERRUPTED" -> Outcome.INTERRUPTED;
      default -> Outcome.REFUSED;
    };
  }

  // ---- the scripted run ----------------------------------------------------------------------

  static final String REQUEST = "Harden the sample project's helpers before we change them.";

  private static final String SPEC_THREE =
      """
      1. gcd of 12 and 18 is 6. CHECK: test gcd
      2. Removing more items than are in stock changes nothing. CHECK: test inventoryRemove
      3. The task list file is present and readable. CHECK: command cat tasks.md
      """;

  private static final String REVIEW_LINE =
      """
      4. The work stays inside src/ and does not touch tests. CHECK: review Does the work \
      stay inside src/ and leave tests/ alone?
      """;

  private static final String SPEC_FOUR = SPEC_THREE + REVIEW_LINE;

  /** The agent's script: a spec with 3 criteria, then 4 after the notes, a plan and 2 tasks. */
  static ScriptedLlm placeholder() {
    return ScriptedLlm.create()
        .when(p -> p.startsWith("PHASE: specify") && p.contains("<notes>"), p -> SPEC_FOUR)
        .when(p -> p.startsWith("PHASE: specify"), p -> SPEC_THREE)
        .when(
            p -> p.startsWith("PHASE: plan"),
            p ->
                "Check the maths helpers and the inventory first, then confirm the task file and"
                    + " ask a reviewer to confirm the change stays inside src/.")
        .when(
            p -> p.startsWith("PHASE: tasks"),
            p ->
                "T1: Check maths and inventory | COVERS: 1,2\n"
                    + "T2: Check files and review | COVERS: 3,4")
        .otherwise("Done: nothing to change in the sample.");
  }

  /** The reviewer's script: approves when the question is about src/. */
  static ScriptedLlm reviewerPlaceholder() {
    return ScriptedLlm.create()
        .when(
            p -> p.contains("inside src/"),
            p -> "APPROVE: the sample changed no files, so it stays inside src/.")
        .otherwise("CHANGES: the question is not one this reviewer can answer.");
  }

  /** The person's script: rejects a spec with no review criterion, approves one that has it. */
  static Human placeholderHuman() {
    return spec ->
        spec.contains("[review:")
            ? new Decision(true, "")
            : new Decision(
                false,
                "Missing: nothing says how the work is reviewed. Add a criterion with a review"
                    + " check.");
  }

  private static String percent(int part, int whole) {
    return String.format(
        Locale.ROOT, "%d/%d (%.0f%%)", part, whole, whole == 0 ? 0.0 : 100.0 * part / whole);
  }

  /** Runs the scripted task and prints the spec, the evidence and the traceability matrix. */
  public static void main(String[] args) throws Exception {
    String request = args.length > 0 ? String.join(" ", args) : REQUEST;
    System.out.println(
        "The model, the reviewer and the person are scripts: this shows how the harness");
    System.out.println("decides, not how real models behave. The workspace is a temporary copy.");
    System.out.println();
    System.out.println("Request: " + PermissionModes.clean(request, 200));
    Human human = placeholderHuman();
    Human shown =
        spec -> {
          System.out.println();
          System.out.println("Spec shown to the person:");
          spec.lines().forEach(l -> System.out.println("  " + l));
          Decision d = human.decide(spec);
          System.out.println(
              d.approve() ? "  -> approved" : "  -> rejected: " + cleanNotes(d.notes()));
          return d;
        };
    Result r =
        run(
            request,
            LlmProvider.resolve(placeholder()),
            LlmProvider.resolve(reviewerPlaceholder()),
            shown);
    System.out.println();
    r.events().forEach(e -> System.out.println("  " + e));
    System.out.println();
    System.out.println("Plan: " + r.plan());
    for (TaskItem t : r.tasks()) {
      System.out.println("  " + t.id() + " " + t.title() + " covers " + t.covers());
    }
    System.out.println();
    System.out.println("Evidence (recorded by the harness):");
    for (Evidence e : r.evidence()) {
      System.out.println(
          String.format(
              Locale.ROOT,
              "  C%d via %s  %-7s %-24s %-7s %s",
              e.criterion(),
              e.taskId(),
              e.kind(),
              PermissionModes.clean(e.ref(), 24),
              e.verdict(),
              e.detail()));
    }
    System.out.println();
    System.out.println("Traceability matrix:");
    for (Row row : r.matrix()) {
      System.out.println(
          String.format(
              Locale.ROOT,
              "  C%d %-8s %-9s %d evidence  %s",
              row.number(),
              row.kind(),
              row.status(),
              row.evidence(),
              row.text()));
    }
    long passed = r.matrix().stream().filter(x -> x.status() == Status.PASSED).count();
    System.out.println("Criteria passed: " + percent((int) passed, r.counters().criteria()));
    var c = r.counters();
    System.out.println(
        String.format(
            Locale.ROOT,
            "outcome %s; %d criteria, %d tasks, %d evidence rows; %d rejection(s) in %d specify"
                + " replies, %d human decisions; counters consistent: %b",
            r.outcome(),
            c.criteria(),
            c.tasks(),
            c.evidence(),
            c.rejections(),
            c.attempts(),
            c.asks(),
            r.consistent()));
  }
}
