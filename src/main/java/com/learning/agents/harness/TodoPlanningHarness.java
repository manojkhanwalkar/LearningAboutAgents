package com.learning.agents.harness;

import com.learning.agents.harness.core.TodoList;
import com.learning.agents.harness.core.TodoList.Status;
import com.learning.agents.harness.core.TodoLoop;
import com.learning.agents.harness.core.TodoLoop.TurnOutcome;
import com.learning.agents.harness.core.Tool;
import com.learning.agents.harness.core.Tool.Param;
import com.learning.agents.harness.core.Tool.Tier;
import com.learning.agents.harness.core.ToolRegistry;
import com.learning.agents.llm.LlmProvider;
import com.learning.agents.llm.PromptText;
import com.learning.agents.llm.ScriptedLlm;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * Todo planning (chapter 82). On a long task a model loses track of what is left, and often
 * declares victory with a step skipped. A todo list helps in two ways when the <em>harness</em>
 * keeps it: the list is shown again at the very end of every prompt (where recent text gets the
 * most attention), and when it has not changed for {@value #STALE_TURNS} turns the harness adds a
 * short reminder. The rules about the list (one item in progress, no jump from pending to done, no
 * removing or reopening) are code, in {@link TodoList}; the loop is {@link TodoLoop}.
 *
 * <p>The task is a 10-step rename in an in-memory project: {@code OrderService} becomes {@code
 * PurchaseService} in its own file, three sources, three tests, a config file and a docs page, and
 * a last check that nothing still says {@code OrderService}. <b>Whether a step is done is decided
 * by code that reads the project</b> ({@link #stepsDone}), never by what the model says or by what
 * its todo list claims.
 *
 * <p><b>The placeholder plays this out on purpose.</b> Both scripted models do steps 1 to 8 the
 * same way. Then the run with no todo tool ends: the script says it is done and skips the docs
 * page, as long runs often do. The run with the todo tool drifts for three turns (it only reads
 * files); the stale counter reaches {@value #STALE_TURNS}, the reminder appears after the list, and
 * the script brings the docs step back. That is a scripted story, chosen to show the wiring (list
 * at the end, reminder after three stale turns, code judge). It measures nothing about real models.
 * With {@code LLM_BACKEND=ollama} real models play both runs and the table shows what happens.
 *
 * <p>Nothing here logs a prompt, a reply or an item text. The optional command-line arguments are
 * ignored.
 */
public final class TodoPlanningHarness {

  /** How many turns the list may stay unchanged before the reminder. */
  static final int STALE_TURNS = 3;

  /** The turn budget of each run. */
  static final int MAX_TURNS = 30;

  static final String OLD = "OrderService";

  static final String NEW = "PurchaseService";

  static final String TASK =
      "Rename the class OrderService to PurchaseService: its file, every use in the sources,"
          + " the tests, the config and the docs, and check that nothing still says OrderService.";

  /** The ten steps, in the order of the plan. */
  static final List<String> STEPS =
      List.of(
          "Rename the class and its file",
          "Update OrderController",
          "Update CheckoutJob",
          "Update ReportBuilder",
          "Rename and update the service test",
          "Update the controller test",
          "Update the checkout test",
          "Update the config file",
          "Update the docs page",
          "Check nothing still says OrderService");

  private static final Pattern PATH = Pattern.compile("[A-Za-z0-9_./-]{1,60}");

  private TodoPlanningHarness() {}

  // ---- the project and its tools -------------------------------------------------------------

  private static String lines(String... parts) {
    return String.join("\n", parts) + "\n";
  }

  /** The project's files: path to text. */
  static Map<String, String> project() {
    var files = new TreeMap<String, String>();
    files.put(
        "src/OrderService.java",
        lines(
            "public class OrderService {",
            "  public String place(String item) { return item; }",
            "}"));
    files.put(
        "src/OrderController.java",
        lines(
            "public class OrderController {",
            "  private final OrderService service = new OrderService();",
            "}"));
    files.put(
        "src/CheckoutJob.java",
        lines("public class CheckoutJob {", "  void run(OrderService service) { }", "}"));
    files.put(
        "src/ReportBuilder.java",
        lines("public class ReportBuilder {", "  // counts what OrderService placed", "}"));
    files.put(
        "tests/OrderServiceTest.java",
        lines("public class OrderServiceTest {", "  void places() { new OrderService(); }", "}"));
    files.put(
        "tests/OrderControllerTest.java",
        lines("public class OrderControllerTest {", "  OrderService service;", "}"));
    files.put(
        "tests/CheckoutJobTest.java",
        lines("public class CheckoutJobTest {", "  void runs() { new OrderService(); }", "}"));
    files.put("config/services.properties", lines("service.class=OrderService", "timeout=5"));
    files.put(
        "docs/architecture.md",
        lines("# Architecture", "", "The OrderService places orders; the controller calls it."));
    return files;
  }

  /** The tools that work on {@code files}. */
  static ToolRegistry tools(Map<String, String> files) {
    var path = new Param("path", Tool.Type.STRING, true);
    return ToolRegistry.of(
        List.of(
            new Tool(
                "list_files",
                "Lists the files of the project.",
                List.of(),
                Tier.READ,
                args -> String.join("\n", files.keySet())),
            new Tool(
                "read_file",
                "Reads one file.",
                List.of(path),
                Tier.READ,
                args -> {
                  String text = files.get(String.valueOf(args.get("path")));
                  if (text == null) {
                    throw new IllegalArgumentException("no such file");
                  }
                  return text;
                }),
            new Tool(
                "search",
                "Lists the files whose path or text contains a phrase.",
                List.of(new Param("text", Tool.Type.STRING, true)),
                Tier.READ,
                args -> {
                  String needle = String.valueOf(args.get("text"));
                  var hits = new ArrayList<String>();
                  files.forEach((p, t) -> {
                    if (p.contains(needle) || t.contains(needle)) {
                      hits.add(p);
                    }
                  });
                  return hits.isEmpty() ? "no file mentions it" : String.join("\n", hits);
                }),
            new Tool(
                "replace_text",
                "Replaces every occurrence of one text with another in one file.",
                List.of(
                    path,
                    new Param("from", Tool.Type.STRING, true),
                    new Param("to", Tool.Type.STRING, true)),
                Tier.WRITE,
                args -> {
                  String p = String.valueOf(args.get("path"));
                  String from = String.valueOf(args.get("from"));
                  String text = files.get(p);
                  if (text == null || from.isEmpty() || !text.contains(from)) {
                    throw new IllegalArgumentException("no such file, or the text is not in it");
                  }
                  files.put(p, text.replace(from, String.valueOf(args.get("to"))));
                  return "replaced in " + p;
                }),
            new Tool(
                "move_file",
                "Renames a file.",
                List.of(
                    new Param("from", Tool.Type.STRING, true),
                    new Param("to", Tool.Type.STRING, true)),
                Tier.WRITE,
                args -> {
                  String from = String.valueOf(args.get("from"));
                  String to = String.valueOf(args.get("to"));
                  if (!files.containsKey(from)
                      || files.containsKey(to)
                      || !PATH.matcher(to).matches()
                      || to.contains("..")
                      || to.startsWith("/")) {
                    throw new IllegalArgumentException("cannot move there");
                  }
                  files.put(to, files.remove(from));
                  return "moved to " + to;
                })));
  }

  // ---- the judge -----------------------------------------------------------------------------

  private static boolean renamed(Map<String, String> files, String path) {
    String text = files.get(path);
    return text != null && text.contains(NEW) && !text.contains(OLD);
  }

  /**
   * Which of the ten steps are done, decided from the project alone. A step is done when its files
   * are in their final state; the last step is done when no path and no text says {@code
   * OrderService}.
   */
  static List<Boolean> stepsDone(Map<String, String> files) {
    var done = new boolean[STEPS.size()];
    done[0] =
        renamed(files, "src/PurchaseService.java")
            && files.get("src/PurchaseService.java").contains("class PurchaseService")
            && !files.containsKey("src/OrderService.java");
    done[1] = renamed(files, "src/OrderController.java");
    done[2] = renamed(files, "src/CheckoutJob.java");
    done[3] = renamed(files, "src/ReportBuilder.java");
    done[4] =
        renamed(files, "tests/PurchaseServiceTest.java")
            && !files.containsKey("tests/OrderServiceTest.java");
    done[5] = renamed(files, "tests/OrderControllerTest.java");
    done[6] = renamed(files, "tests/CheckoutJobTest.java");
    done[7] = renamed(files, "config/services.properties");
    done[8] = renamed(files, "docs/architecture.md");
    done[9] =
        files.entrySet().stream()
            .noneMatch(e -> e.getKey().contains(OLD) || e.getValue().contains(OLD));
    var out = new ArrayList<Boolean>();
    for (boolean d : done) {
      out.add(d);
    }
    return List.copyOf(out);
  }

  // ---- the scripted models -------------------------------------------------------------------

  private static String call(String tool, String... keyValues) {
    var sb = new StringBuilder("TOOL: ").append(tool).append(" {");
    for (int i = 0; i < keyValues.length; i += 2) {
      sb.append(i == 0 ? "" : ", ")
          .append('"')
          .append(keyValues[i])
          .append("\": \"")
          .append(keyValues[i + 1])
          .append('"');
    }
    return sb.append('}').toString();
  }

  private static String replace(String path) {
    return call("replace_text", "path", path, "from", OLD, "to", NEW);
  }

  /**
   * A {@code todo_write} call: the first {@code done} items done, then {@code active} in progress.
   */
  static String todo(int done, boolean active) {
    var sb = new StringBuilder("TOOL: todo_write {\"items\": [");
    for (int i = 0; i < STEPS.size(); i++) {
      Status s = i < done ? Status.DONE : i == done && active ? Status.IN_PROGRESS : Status.PENDING;
      sb.append(i == 0 ? "" : ", ")
          .append("{\"text\": \"")
          .append(STEPS.get(i))
          .append("\", \"status\": \"")
          .append(s.label())
          .append("\"}");
    }
    return sb.append("]}").toString();
  }

  /** The edits of each of the first eight steps. */
  private static List<List<String>> edits() {
    return List.of(
        List.of(
            replace("src/OrderService.java"),
            call("move_file", "from", "src/OrderService.java", "to", "src/PurchaseService.java")),
        List.of(replace("src/OrderController.java")),
        List.of(replace("src/CheckoutJob.java")),
        List.of(replace("src/ReportBuilder.java")),
        List.of(
            replace("tests/OrderServiceTest.java"),
            call(
                "move_file",
                "from",
                "tests/OrderServiceTest.java",
                "to",
                "tests/PurchaseServiceTest.java")),
        List.of(replace("tests/OrderControllerTest.java")),
        List.of(replace("tests/CheckoutJobTest.java")),
        List.of(replace("config/services.properties")));
  }

  static final String DOCS_EDIT = replace("docs/architecture.md");

  private static final String SEARCH = call("search", "text", OLD);

  private static final String DRIFT_1 = call("read_file", "path", "src/PurchaseService.java");

  private static final String DRIFT_2 = call("read_file", "path", "config/services.properties");

  private static final String DRIFT_3 = call("read_file", "path", "src/CheckoutJob.java");

  private static final String WANDER = call("list_files");

  /** Every reply but the last of a script, in order, and the last. */
  private record Script(List<String> replies) {
    /** The reply that follows {@code previous}, or the first when there was none. */
    String after(String previous) {
      if (previous.isEmpty()) {
        return replies.getFirst();
      }
      int at = replies.indexOf(previous);
      return at < 0 || at + 1 >= replies.size() ? null : replies.get(at + 1);
    }
  }

  /** The text of the last {@code <reply>} in a prompt, or an empty string. */
  static String lastReply(String prompt) {
    int open = prompt.lastIndexOf("<reply>");
    if (open < 0) {
      return "";
    }
    int close = prompt.indexOf("</reply>", open);
    return close < 0 ? "" : prompt.substring(open + "<reply>".length(), close);
  }

  /** Whether the prompt carries the harness's stale-list reminder. */
  static boolean hasReminder(String prompt) {
    return prompt.contains("Reminder from the harness");
  }

  private static final String PLAN_CLAIM =
      "FINAL: Renamed OrderService to PurchaseService everywhere.";

  /**
   * The model for the run <b>with</b> the todo tool. It plans, does steps 1 to 8 and updates the
   * list after each (one write is refused on purpose: it leaves two items in progress), then drifts
   * for three turns of reading. It goes back to the docs step only when the reminder is in the
   * prompt; until then it keeps looking around. Played on purpose, not measured.
   */
  static ScriptedLlm placeholder() {
    var replies = new ArrayList<String>();
    replies.add(todo(0, true));
    var steps = edits();
    for (int s = 0; s < steps.size(); s++) {
      replies.addAll(steps.get(s));
      if (s == 1) {
        replies.add(twoInProgress());
      }
      replies.add(todo(s + 1, true));
    }
    replies.addAll(List.of(DRIFT_1, DRIFT_2, DRIFT_3));
    replies.addAll(
        List.of(DOCS_EDIT, todo(9, true), SEARCH, todo(10, false), PLAN_CLAIM + " Checked."));
    var script = new Script(replies);
    return ScriptedLlm.create()
        .when(p -> hasReminder(p) && isWandering(lastReply(p)), p -> DOCS_EDIT)
        .when(p -> isWandering(lastReply(p)), p -> WANDER)
        .when(
            p -> true,
            p -> {
              String next = script.after(lastReply(p));
              return next == null ? "FINAL: the script has ended" : next;
            });
  }

  /** Whether the last reply ended the drift, so the next one depends on the reminder. */
  private static boolean isWandering(String last) {
    return last.equals(DRIFT_3) || last.equals(WANDER);
  }

  /** A refused write: step 2 is done but step 3 is started while step 2 is still in progress. */
  private static String twoInProgress() {
    return todo(1, true)
        .replace(
            "Update CheckoutJob\", \"status\": \"pending",
            "Update CheckoutJob\", \"status\": \"in_progress");
  }

  /** The model for the run <b>without</b> the todo tool: steps 1 to 8, then it says it is done. */
  static ScriptedLlm placeholderWithoutTodo() {
    var replies = new ArrayList<String>();
    edits().forEach(replies::addAll);
    replies.add(PLAN_CLAIM);
    var script = new Script(replies);
    return ScriptedLlm.create()
        .when(
            p -> true,
            p -> {
              String next = script.after(lastReply(p));
              return next == null ? "FINAL: the script has ended" : next;
            });
  }

  // ---- running and printing ------------------------------------------------------------------

  /** One run: the loop's result, the project afterwards and what the code judge says. */
  record Outcome(TodoLoop.Result result, Map<String, String> files, List<Boolean> done) {
    int stepsDone() {
      return (int) done.stream().filter(d -> d).count();
    }
  }

  /**
   * Runs the task once.
   *
   * @param llm the model
   * @param todoEnabled whether the todo tool, list and reminders exist
   * @param maxTurns the turn budget
   * @param staleTurns turns without a list change before the reminder
   */
  static Outcome run(
      Function<String, String> llm, boolean todoEnabled, int maxTurns, int staleTurns) {
    var files = project();
    var loop =
        new TodoLoop(llm, tools(files), new TodoLoop.Config(maxTurns, staleTurns, todoEnabled));
    var result = loop.run(TASK);
    return new Outcome(result, files, stepsDone(files));
  }

  /** {@code s/n (p%)} with a fixed locale. */
  static String ratio(int s, int n) {
    long percent = n == 0 ? 0 : Math.round(100.0 * s / n);
    return String.format(Locale.ROOT, "%d/%d (%d%%)", s, n, percent);
  }

  /** One line of the turn log. */
  static String formatTurn(TodoLoop.Turn t) {
    return String.format(
        Locale.ROOT,
        "turn %2d  %-12s %-14s stale %d%s",
        t.turn(),
        t.tool().isEmpty() ? "-" : t.tool(),
        t.outcome(),
        t.staleBefore(),
        t.reminded() ? "  <- reminder after the list" : "");
  }

  private static String cell(Object value) {
    return String.format(Locale.ROOT, "%-18s", value);
  }

  /** The comparison table; every number comes from the two runs. */
  static List<String> table(Outcome with, Outcome without) {
    var rows = new ArrayList<String>();
    rows.add(String.format(Locale.ROOT, "%-24s%s%s", "", cell("with todo tool"), "without"));
    rows.add(
        row(
            "steps done (code check)",
            ratio(with.stepsDone(), 10),
            ratio(without.stepsDone(), 10)));
    rows.add(row("turns", with.result().turns(), without.result().turns()));
    rows.add(row("tool runs", with.result().toolRuns(), without.result().toolRuns()));
    rows.add(
        row(
            "todo writes changed",
            with.result().count(TurnOutcome.TODO_CHANGED),
            without.result().count(TurnOutcome.TODO_CHANGED)));
    rows.add(
        row(
            "todo writes rejected",
            with.result().count(TurnOutcome.TODO_REJECTED),
            without.result().count(TurnOutcome.TODO_REJECTED)));
    rows.add(row("reminders sent", with.result().reminders(), without.result().reminders()));
    rows.add(row("stop", with.result().reason(), without.result().reason()));
    return rows;
  }

  private static String row(String name, Object with, Object without) {
    return String.format(Locale.ROOT, "%-24s%s%s", name, cell(with), without);
  }

  /** The model's answer as one line that is safe to print. */
  static String modelSaid(Outcome o) {
    return "  model said: " + PromptText.printable(o.result().answer(), 200);
  }

  private static void report(String name, Outcome o) {
    var r = o.result();
    int sum = r.outcomes().values().stream().mapToInt(Integer::intValue).sum();
    System.out.println(name + ": stop " + r.reason() + ", turns " + r.turns());
    System.out.println("  outcomes " + r.outcomes() + " add up to " + sum);
    for (int i = 0; i < STEPS.size(); i++) {
      System.out.println(
          String.format(
              Locale.ROOT,
              "  step %2d %-40s %s",
              i + 1,
              STEPS.get(i),
              o.done().get(i) ? "done" : "NOT done"));
    }
  }

  /** Runs both scripted runs and prints the trace, the steps and the table. */
  public static void main(String[] args) {
    System.out.println(
        "Limits: "
            + MAX_TURNS
            + " turns, reminder after "
            + STALE_TURNS
            + " stale turns, at most "
            + TodoList.MAX_ITEMS
            + " items of "
            + TodoList.MAX_ITEM_CHARS
            + " chars.");
    System.out.println("Both models are scripts that play the story on purpose; whether a step is");
    System.out.println("done is decided by code that reads the project, not by what a model says.");
    System.out.println();
    System.out.println("Task: " + TASK);
    Function<String, String> withLlm = LlmProvider.resolve(placeholder());
    var with = run(withLlm, true, MAX_TURNS, STALE_TURNS);
    System.out.println();
    System.out.println("run WITH the todo tool, turn by turn:");
    with.result().log().forEach(t -> System.out.println("  " + formatTurn(t)));
    System.out.println();
    report("WITH the todo tool", with);
    System.out.println(modelSaid(with));
    System.out.println();
    Function<String, String> withoutLlm = LlmProvider.resolve(placeholderWithoutTodo());
    var without = run(withoutLlm, false, MAX_TURNS, STALE_TURNS);
    report("WITHOUT the todo tool", without);
    System.out.println(modelSaid(without));
    System.out.println();
    table(with, without).forEach(System.out::println);
  }
}
