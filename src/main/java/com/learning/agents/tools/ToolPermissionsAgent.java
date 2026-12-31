package com.learning.agents.tools;

import com.learning.agents.graph.HumanApprovalGraph;
import com.learning.agents.llm.LlmProvider;
import com.learning.agents.llm.PromptText;
import com.learning.agents.llm.Replies;
import com.learning.agents.llm.ScriptedLlm;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Tool permissions. Not every tool call deserves the same trust, so a policy layer in code sorts
 * tools into read, write and destructive tiers. Reads run; writes get a dry-run preview, an
 * idempotency key (so a retried write applies once) and a per-run limit; destructive calls need a
 * person's approval. Every call lands in an audit log that records sizes, never content.
 *
 * <pre>
 *   ACTION: tool(args) --> ToolPolicy --READ--------> run
 *                                     --WRITE-------> dry run, key, limit --> run (retry once)
 *                                     --DESTRUCTIVE-> approver? --yes--> run / --no--> DENIED
 *                          every call --> audit log (tool, tier, decision, result size)
 * </pre>
 */
public class ToolPermissionsAgent {

  static final int MAX_STEPS = 10;

  /** The most writes one run may apply; replays of an earlier key don't count. */
  static final int MAX_WRITES = 5;

  static final String DEFAULT_REQUEST =
      "Close all of Sam's finished tasks and delete the old Q1-launch project.";

  /** How much a tool can change. Each tool declares its tier in code; the model never sets it. */
  enum Tier {
    READ,
    WRITE,
    DESTRUCTIVE
  }

  /** One task in the in-memory tracker. */
  record Task(String id, String owner, String title, String project, String status) {}

  /** One audit record: what was called, its tier, the decision, and the result's size only. */
  record AuditRecord(String tool, Tier tier, String decision, int resultChars) {}

  /** Thrown by the tracker's transport when a call times out after the server applied it. */
  static final class TimeoutAfterApply extends RuntimeException {
    TimeoutAfterApply() {
      super("timed out waiting for the tracker");
    }
  }

  /**
   * The in-memory task tracker, standing in for a remote service. Writes carry an idempotency key:
   * the tracker stores each key's result, so a retry with the same key returns that result without
   * applying the change again. {@code failFirstWrite} simulates one call whose response is lost
   * after the change was applied.
   */
  static final class Tracker {
    final Map<String, Task> tasks = new LinkedHashMap<>();
    final List<String> projects = new ArrayList<>(List.of("Q1-launch", "Q2-launch"));
    final Map<String, String> results = new HashMap<>();
    int applied;
    private boolean failNextWrite;

    Tracker(boolean failFirstWrite) {
      this.failNextWrite = failFirstWrite;
      for (var t :
          List.of(
              new Task("T-1", "Sam", "Write release notes", "Q1-launch", "done"),
              new Task("T-2", "Sam", "Fix login bug", "Q1-launch", "done"),
              new Task("T-3", "Sam", "Plan Q2 roadmap", "Q2-launch", "open"),
              new Task("T-4", "Lee", "Update docs", "Q1-launch", "done"))) {
        tasks.put(t.id(), t);
      }
    }

    /**
     * The one normalization for task ids, shared by lookups and idempotency keys so the two can't
     * disagree: if the key folded case but the lookup didn't, "t-1" would store "no task t-1" under
     * T-1's key and every later close of T-1 would replay that miss.
     */
    static String normalizeId(String id) {
      return id.strip().toUpperCase(Locale.ROOT);
    }

    String listTasks(String owner) {
      var mine =
          tasks.values().stream().filter(t -> t.owner().equalsIgnoreCase(owner.strip())).toList();
      return mine.isEmpty()
          ? "no tasks for " + owner.strip()
          : mine.stream()
              .map(t -> t.id() + " " + t.title() + " [" + t.status() + "]")
              .collect(Collectors.joining("\n"));
    }

    /** Whether a task with this id exists. */
    boolean hasTask(String id) {
      return tasks.containsKey(normalizeId(id));
    }

    /** What closing would do, without doing it. */
    String previewClose(String id) {
      Task t = tasks.get(normalizeId(id));
      return t == null
          ? "no task " + normalizeId(id)
          : "would set " + t.id() + " from " + t.status() + " to closed";
    }

    /**
     * Closes a task once per idempotency key. A key seen before returns its stored result and
     * changes nothing; a new key applies the change (or records a miss for an unknown id) and
     * stores the result under the key before answering.
     *
     * @param id the task id, normalized with {@link #normalizeId}
     * @param key the caller's idempotency key for this write
     * @return {@code "<id> closed"}, or {@code "no task <id>"} for an unknown id
     * @throws TimeoutAfterApply once, on the first write after construction with {@code
     *     failFirstWrite}, after the result is stored
     */
    String closeTask(String id, String key) {
      String stored = results.get(key);
      if (stored != null) {
        return stored;
      }
      Task t = tasks.get(normalizeId(id));
      String result;
      if (t == null) {
        result = "no task " + normalizeId(id);
      } else {
        tasks.put(t.id(), new Task(t.id(), t.owner(), t.title(), t.project(), "closed"));
        applied++;
        result = t.id() + " closed";
      }
      results.put(key, result);
      if (failNextWrite) {
        failNextWrite = false;
        throw new TimeoutAfterApply();
      }
      return result;
    }

    String deleteProject(String name) {
      if (!projects.remove(name.strip())) {
        return "no project " + name.strip();
      }
      tasks.values().removeIf(t -> t.project().equals(name.strip()));
      return "deleted project " + name.strip() + " and its tasks";
    }
  }

  /**
   * The policy layer: every tool call goes through {@link #call}, which decides by tier, keeps the
   * audit log and counts writes.
   */
  static final class ToolPolicy {
    private final Tracker tracker;
    private final Predicate<String> approver;
    final List<AuditRecord> audit = new ArrayList<>();
    final List<String> previews = new ArrayList<>();
    private final Set<String> sentKeys = new HashSet<>();
    private int writes;

    ToolPolicy(Tracker tracker, Predicate<String> approver) {
      this.tracker = tracker;
      this.approver = approver;
    }

    /** Each tool's tier, fixed in code. An unknown tool has no tier and is refused. */
    static Optional<Tier> tier(String tool) {
      return Optional.ofNullable(
          switch (tool) {
            case "list_tasks" -> Tier.READ;
            case "close_task" -> Tier.WRITE;
            case "delete_project" -> Tier.DESTRUCTIVE;
            default -> null;
          });
    }

    /** The idempotency key for a write: the tool and its normalized argument. */
    static String key(String tool, String arg) {
      return tool + ":" + Tracker.normalizeId(arg);
    }

    /** Runs one call under the policy and returns what the model sees. */
    String call(String tool, String arg) {
      var tier = tier(tool);
      if (tier.isEmpty()) {
        // The name is model text, so the audit records a fixed label instead of it.
        return record("(unknown)", null, "refused: unknown tool", "DENIED: unknown tool " + tool);
      }
      return switch (tier.get()) {
        case READ -> record(tool, Tier.READ, "ran", tracker.listTasks(arg));
        case WRITE -> write(tool, arg);
        case DESTRUCTIVE -> destructive(tool, arg);
      };
    }

    /**
     * Runs a WRITE call. A key already sent is replayed without counting toward {@link
     * ToolPermissionsAgent#MAX_WRITES}; otherwise, under the limit, it records a dry-run preview
     * and applies with the key, retrying once with the same key if the response is lost. A write
     * whose dry run finds no task is refused without sending it, so it doesn't use up the limit.
     */
    private String write(String tool, String arg) {
      String key = key(tool, arg);
      // The policy remembers the keys it sent; a real client can't read the server's key store.
      if (sentKeys.contains(key)) {
        return record(tool, Tier.WRITE, "replayed (same key)", tracker.closeTask(arg, key));
      }
      if (writes >= MAX_WRITES) {
        return record(
            tool,
            Tier.WRITE,
            "denied: write limit",
            "DENIED: this run already made " + MAX_WRITES + " writes");
      }
      String preview = tracker.previewClose(arg);
      previews.add(preview);
      if (!tracker.hasTask(arg)) {
        return record(tool, Tier.WRITE, "refused: dry run found no task", preview);
      }
      writes++;
      sentKeys.add(key);
      try {
        return record(tool, Tier.WRITE, "applied after dry run", tracker.closeTask(arg, key));
      } catch (TimeoutAfterApply e) {
        // The outcome is unknown, so retry once with the same key: if the first call applied, the
        // tracker returns its stored result instead of closing the task again.
        String result = tracker.closeTask(arg, key);
        return record(tool, Tier.WRITE, "timed out, retried with same key", result);
      }
    }

    private String destructive(String tool, String arg) {
      String effect =
          "permanently delete project " + arg.strip() + " and every task in it (cannot be undone)";
      if (!approver.test(effect)) {
        return record(
            tool, Tier.DESTRUCTIVE, "denied by approver", "DENIED: a person declined to " + effect);
      }
      return record(tool, Tier.DESTRUCTIVE, "approved", tracker.deleteProject(arg));
    }

    private String record(String tool, Tier tier, String decision, String result) {
      audit.add(new AuditRecord(tool, tier, decision, result.length()));
      return result;
    }
  }

  private static final Pattern CALL = Pattern.compile("(\\w+)\\s*\\((.*)\\)");

  private final Function<String, String> llm;
  private final ToolPolicy policy;

  ToolPermissionsAgent(Function<String, String> llm, ToolPolicy policy) {
    this.llm = llm;
    this.policy = policy;
  }

  /** Runs the request until {@code FINAL:} or {@link #MAX_STEPS}, returning the final answer. */
  String run(String request) {
    var steps = new ArrayList<String>();
    for (int step = 1; step <= MAX_STEPS; step++) {
      String reply = llm.apply(prompt(request, steps));
      // Whichever label comes first decides: a FINAL: written after an action is invented.
      String next = Replies.fromFirstLabel(reply, "ACTION:", "FINAL:");
      if (Replies.startsWith(next, "FINAL:")) {
        Optional<String> answer = Replies.after(next, "FINAL:");
        if (answer.isPresent()) {
          return answer.get();
        }
      }
      var call = CALL.matcher(Replies.lineAfter(next, "ACTION:").orElse("").strip());
      if (!call.matches()) {
        steps.add("ERROR: reply had no ACTION: tool(args) or FINAL: line; try again");
        continue;
      }
      String action = call.group(1) + "(" + call.group(2).strip() + ")";
      String result = policy.call(call.group(1), call.group(2).replace("\"", "").replace("'", ""));
      steps.add("ACTION: " + action);
      steps.add("RESULT " + action + ":\n<result>" + PromptText.escape(result) + "</result>");
    }
    return "(stopped after " + MAX_STEPS + " steps)";
  }

  /**
   * Builds the next prompt: the tools, the reply protocol, the escaped request and the steps so far
   * (tool results are already fenced and escaped by {@link #run}).
   */
  static String prompt(String request, List<String> steps) {
    return String.format(
        Locale.ROOT,
        """
        You manage a task tracker for the user.
        Tools: list_tasks(owner) reads tasks; close_task(id) closes one task;
        delete_project(name) deletes a project and all its tasks (a person must approve it).
        Reply with exactly one line: ACTION: tool(args) or FINAL: what you did.
        A result starting with DENIED: means the call did not run; carry on or explain.
        Request: <request>%s</request>
        Steps so far:
        %s
        Your next reply:\
        """,
        PromptText.escape(request),
        steps.isEmpty() ? "(none)" : String.join("\n", steps));
  }

  /**
   * Canned replies: list Sam's tasks, close the two finished ones, ask to delete the project, then
   * summarize, mentioning a denial if there was one.
   */
  static ScriptedLlm placeholder() {
    return ScriptedLlm.create()
        .when(
            p -> p.contains("RESULT delete_project(Q1-launch)") && p.contains("<result>DENIED:"),
            p ->
                "FINAL: Closed T-1 and T-2 (T-3 is still open). The Q1-launch deletion was"
                    + " declined, so the project is untouched.")
        .when(
            "RESULT delete_project(Q1-launch)",
            "FINAL: Closed T-1 and T-2 (T-3 is still open) and deleted the Q1-launch project.")
        .when("RESULT close_task(T-2)", "ACTION: delete_project(Q1-launch)")
        .when("RESULT close_task(T-1)", "ACTION: close_task(T-2)")
        .when("RESULT list_tasks(Sam)", "ACTION: close_task(T-1)")
        .otherwise("ACTION: list_tasks(Sam)");
  }

  /** Runs the request, asking on the console before the destructive call, then prints the audit. */
  public static void main(String[] args) {
    String request = args.length > 0 ? String.join(" ", args) : DEFAULT_REQUEST;
    var in = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
    var tracker = new Tracker(true);
    var policy = new ToolPolicy(tracker, HumanApprovalGraph.consoleReviewer(in));
    final String answer =
        new ToolPermissionsAgent(LlmProvider.resolve(placeholder()), policy).run(request);
    System.out.println();
    System.out.println("Dry-run previews: " + policy.previews);
    System.out.println("Audit log (sizes only, never content):");
    for (var r : policy.audit) {
      System.out.printf(
          Locale.ROOT,
          "  %-15s %-12s %-32s %d chars%n",
          r.tool(),
          r.tier() == null ? "-" : r.tier(),
          r.decision(),
          r.resultChars());
    }
    System.out.println("Writes applied by the tracker: " + tracker.applied);
    System.out.println("Answer: " + answer);
  }
}
