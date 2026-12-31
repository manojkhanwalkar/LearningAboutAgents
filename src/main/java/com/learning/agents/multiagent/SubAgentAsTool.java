package com.learning.agents.multiagent;

import com.learning.agents.OllamaConfig;
import com.learning.agents.llm.LlmProvider;
import com.learning.agents.llm.PromptText;
import com.learning.agents.llm.Replies;
import com.learning.agents.llm.ScriptedLlm;
import com.learning.agents.ops.ObservedLlm;
import com.learning.agents.rag.KeywordRetriever;
import com.learning.agents.rag.KeywordRetriever.Doc;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Sub-agents as tools. A parent agent hands each self-contained task to a child agent that runs in
 * its own fresh context, searches a handbook, and returns only a short capped report. The child's
 * tool output never enters the parent's context, and independent children run in parallel.
 *
 * <pre>
 *   parent --DELEGATE: task--------------------> child (own prompt, search tool) --REPORT--+
 *     |    --DELEGATE_ALL: t1 | t2 --> child 1 --+                                          |
 *     |                            --> child 2 --+-- reports, capped, in task order --------+
 *     |  <------------------------------------------------------------------------------- +
 *     +--FINAL: answer (or MAX_PARENT_STEPS)
 * </pre>
 */
public class SubAgentAsTool {

  private static final Logger log = LoggerFactory.getLogger(SubAgentAsTool.class);

  static final int MAX_PARENT_STEPS = 6;
  static final int MAX_CHILD_STEPS = 5;

  /**
   * The most characters of a child's report the parent receives, counted before escaping: {@link
   * PromptText#escape} lengthens {@code <}, {@code >} and {@code &} in the parent's prompt.
   */
  static final int MAX_REPORT_CHARS = 600;

  /** The most children one {@code DELEGATE_ALL} may start; extra tasks are refused. */
  static final int MAX_PARALLEL_CHILDREN = 4;

  /** How long the parent waits for all children of one delegation, with scripted replies. */
  static final Duration CHILD_TIMEOUT = Duration.ofMinutes(2);

  /** Search hits per child search. */
  static final int SEARCH_HITS = 2;

  static final String DEFAULT_TASK =
      "Compare the refund policies of our two plans and recommend one for a small team.";

  private static final Pattern SEARCH = Pattern.compile("search\\s*\\((.*)\\)");

  /**
   * One child's run, as the demo prints it.
   *
   * @param report the capped report, or an {@code INCOMPLETE:} note
   * @param complete whether the child replied {@code REPORT:} within its steps
   * @param calls the child's model calls
   * @param tokens the child's estimated tokens (prompts and replies)
   * @param toolOutputChars characters of search results the child read; none reach the parent
   */
  record ChildRun(
      String task, String report, boolean complete, int calls, int tokens, int toolOutputChars) {}

  /** The parent's outcome: its answer, whether it finished, its children and its own tokens. */
  record Result(String answer, boolean finished, List<ChildRun> children, int parentTokens) {}

  private final Function<String, String> llm;
  private final KeywordRetriever retriever;
  private final Duration childTimeout;

  SubAgentAsTool(Function<String, String> llm, KeywordRetriever retriever) {
    this(llm, retriever, CHILD_TIMEOUT);
  }

  /** Same, with a different deadline for each delegation (tests use a short one). */
  SubAgentAsTool(Function<String, String> llm, KeywordRetriever retriever, Duration childTimeout) {
    this.llm = llm;
    this.retriever = retriever;
    this.childTimeout = childTimeout;
  }

  /**
   * Runs the parent loop until {@code FINAL:} or {@link #MAX_PARENT_STEPS}. Each delegation's
   * reports are fenced and added to the parent's context; an unparseable reply or an over-long
   * {@code DELEGATE_ALL} gets an {@code ERROR:} line instead. In the parent and in each child the
   * label that comes first decides the step, so an answer written after an action is ignored.
   *
   * @return the answer, or a "stopped" note with {@code finished} false
   * @throws InterruptedException if the thread is interrupted while waiting for children
   */
  Result run(String task) throws InterruptedException {
    var parent = new ObservedLlm(llm, Integer.MAX_VALUE);
    var context = new ArrayList<String>();
    var children = new ArrayList<ChildRun>();
    for (int step = 1; step <= MAX_PARENT_STEPS; step++) {
      String reply = parent.apply(parentPrompt(task, context));
      // The first label decides: a FINAL: written after a delegation was never based on a report.
      String labelled = Replies.fromFirstLabel(reply, "FINAL:", "DELEGATE:", "DELEGATE_ALL:");
      Optional<String> answer =
          Replies.startsWith(labelled, "FINAL:")
              ? Replies.after(labelled, "FINAL:")
              : Optional.empty();
      if (answer.isPresent()) {
        return new Result(answer.get(), true, children, parent.usedTokens());
      }
      List<String> tasks = delegations(labelled);
      if (tasks.isEmpty()) {
        context.add("ERROR: reply had no DELEGATE:, DELEGATE_ALL: or FINAL: line; try again");
        continue;
      }
      if (tasks.size() > MAX_PARALLEL_CHILDREN) {
        context.add(
            "ERROR: at most " + MAX_PARALLEL_CHILDREN + " tasks per DELEGATE_ALL; split the work");
        continue;
      }
      for (var run : runChildren(tasks)) {
        children.add(run);
        context.add(
            "Report for task <task>%s</task>:\n<report>\n%s\n</report>"
                .formatted(PromptText.escape(run.task()), PromptText.escape(run.report())));
      }
    }
    return new Result(
        "(stopped after " + MAX_PARENT_STEPS + " parent steps without FINAL:)",
        false,
        children,
        parent.usedTokens());
  }

  /**
   * The tasks named by a {@code DELEGATE:} line (one) or a {@code DELEGATE_ALL:} line (split on
   * {@code |}), blanks dropped; empty if neither is present.
   */
  static List<String> delegations(String reply) {
    Optional<String> all = Replies.lineAfter(reply, "DELEGATE_ALL:");
    if (all.isPresent()) {
      return Arrays.stream(all.get().split("\\|", -1))
          .map(String::strip)
          .filter(t -> !t.isEmpty())
          .toList();
    }
    return Replies.lineAfter(reply, "DELEGATE:").map(List::of).orElse(List.of());
  }

  /**
   * Runs one child per task on virtual threads and returns their runs in task order. A child that
   * fails or runs past the delegation's deadline ({@link #timeoutFor}) comes back {@code
   * INCOMPLETE:}, so one bad child doesn't lose the others' reports. The parent never waits past
   * the deadline: late children are interrupted and left to stop on their own, since a model call
   * that ignores interrupts would otherwise hold the parent.
   *
   * @throws InterruptedException if the thread is interrupted while waiting; the children are
   *     interrupted too
   */
  List<ChildRun> runChildren(List<String> tasks) throws InterruptedException {
    var executor = Executors.newVirtualThreadPerTaskExecutor();
    try {
      var observers = new ArrayList<ObservedLlm>();
      var futures = new ArrayList<Future<ChildRun>>();
      for (String t : tasks) {
        var child = new ObservedLlm(llm, Integer.MAX_VALUE);
        observers.add(child);
        futures.add(executor.submit(() -> runChild(t, child)));
      }
      long deadline = System.nanoTime() + childTimeout.toNanos();
      var runs = new ArrayList<ChildRun>();
      for (int i = 0; i < futures.size(); i++) {
        var future = futures.get(i);
        try {
          runs.add(future.get(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS));
        } catch (ExecutionException | TimeoutException e) {
          future.cancel(true);
          Throwable cause =
              e instanceof ExecutionException && e.getCause() != null ? e.getCause() : e;
          log.warn("Child {} failed: {}", i + 1, cause.getClass().getSimpleName());
          var child = observers.get(i);
          runs.add(
              new ChildRun(
                  tasks.get(i),
                  "INCOMPLETE: the sub-agent failed",
                  false,
                  child.calls(),
                  child.usedTokens(),
                  0));
        }
      }
      return runs;
    } finally {
      // Not close(): it waits for every child, including one stuck past the deadline.
      executor.shutdownNow();
    }
  }

  /**
   * Runs one child in a fresh context: only its task, its own search results and its own replies.
   * Returns its report capped at {@link #MAX_REPORT_CHARS}, or {@code INCOMPLETE:} with the
   * documents it found if it hits {@link #MAX_CHILD_STEPS}.
   */
  ChildRun runChild(String task) {
    return runChild(task, new ObservedLlm(llm, Integer.MAX_VALUE));
  }

  /**
   * Same, measured by {@code child}, so a caller can still read its cost if it fails. Stops early,
   * as {@code INCOMPLETE:}, once its thread is interrupted (the delegation was cancelled).
   */
  private ChildRun runChild(String task, ObservedLlm child) {
    var context = new ArrayList<String>();
    var found = new ArrayList<String>();
    int toolChars = 0;
    for (int step = 1; step <= MAX_CHILD_STEPS && !Thread.currentThread().isInterrupted(); step++) {
      String reply = child.apply(childPrompt(task, context));
      String labelled = Replies.fromFirstLabel(reply, "ACTION:", "REPORT:");
      Optional<String> report =
          Replies.startsWith(labelled, "REPORT:")
              ? Replies.after(labelled, "REPORT:")
              : Optional.empty();
      if (report.isPresent()) {
        return new ChildRun(
            task, cap(report.get()), true, child.calls(), child.usedTokens(), toolChars);
      }
      var action =
          Replies.lineAfter(labelled, "ACTION:")
              .map(a -> SEARCH.matcher(a.replace("`", "").strip()));
      if (action.isPresent() && action.get().matches()) {
        String query = action.get().group(1).strip().replace("\"", "");
        var hits = retriever.search(query, SEARCH_HITS);
        String results =
            hits.isEmpty()
                ? "(no documents found)"
                : hits.stream()
                    .map(h -> "[" + h.doc().id() + "] " + h.doc().text())
                    .collect(Collectors.joining("\n"));
        hits.forEach(h -> found.add(h.doc().id()));
        toolChars += hits.isEmpty() ? 0 : results.length();
        context.add(
            "RESULT search(%s):\n<results>\n%s\n</results>"
                .formatted(PromptText.escape(query), PromptText.escape(results)));
      } else {
        context.add("ERROR: reply had no ACTION: search(query) or REPORT: line; try again");
      }
    }
    String incomplete =
        "INCOMPLETE: no report after "
            + child.calls()
            + " steps; documents found: "
            + (found.isEmpty() ? "none" : String.join(", ", found.stream().distinct().toList()));
    return new ChildRun(task, cap(incomplete), false, child.calls(), child.usedTokens(), toolChars);
  }

  /** Cuts a report to {@link #MAX_REPORT_CHARS} raw characters, never inside a surrogate pair. */
  private static String cap(String report) {
    return PromptText.truncate(report, MAX_REPORT_CHARS);
  }

  /**
   * The parent's prompt: its reply format, the fenced and escaped task, and the context so far
   * (whose entries the caller has already escaped).
   */
  static String parentPrompt(String task, List<String> context) {
    return String.format(
        Locale.ROOT,
        """
        You are the lead agent. You never search yourself: hand self-contained research tasks to
        sub-agents, who reply with short reports. Reply with exactly one line, one of:
        DELEGATE: one task
        DELEGATE_ALL: task 1 | task 2   (independent tasks, run in parallel)
        FINAL: your answer
        A report that starts with INCOMPLETE: is partial; say so if you rely on it.
        Task: <task>%s</task>
        So far:
        %s
        Your next reply:\
        """,
        PromptText.escape(task),
        context.isEmpty() ? "(nothing yet)" : String.join("\n", context));
  }

  /**
   * A child's prompt: the search tool, its reply format, its fenced and escaped task, and only its
   * own context (search results, escaped by the caller, and error notes).
   */
  static String childPrompt(String task, List<String> context) {
    return String.format(
        Locale.ROOT,
        """
        You are a research sub-agent. Search the company handbook and report back.
        Tool: search(query) returns the best matching handbook entries.
        Reply with exactly one line, one of:
        ACTION: search(query)
        REPORT: what you found, at most 100 words, with [doc-id] citations
        Your task: <task>%s</task>
        So far:
        %s
        Your next reply:\
        """,
        PromptText.escape(task),
        context.isEmpty() ? "(nothing yet)" : String.join("\n", context));
  }

  /** A small handbook: the two plans' refund rules plus entries the children should skip. */
  static final List<Doc> HANDBOOK =
      List.of(
          new Doc(
              "starter-refunds",
              "Starter plan refund policy: a full refund within 14 days of the first payment."
                  + " After 14 days there are no refunds, including for unused time. Starter is"
                  + " billed monthly by card. Refund requests go through the billing page and are"
                  + " paid back to the original card within 5 to 10 business days."),
          new Doc(
              "team-refunds",
              "Team plan refund policy: a full refund within 30 days of the first payment. On"
                  + " annual billing, cancelling later refunds the unused whole months, prorated."
                  + " Refunds are issued by the account owner from the admin console and arrive"
                  + " within 5 to 10 business days. Seats removed mid-term are credited."),
          new Doc(
              "starter-limits",
              "Starter plan limits: 1 workspace, up to 3 members, 10 GB storage, community"
                  + " support only."),
          new Doc(
              "team-limits",
              "Team plan limits: unlimited workspaces, up to 50 members, 1 TB storage, email"
                  + " support within one business day, SSO."),
          new Doc(
              "support-hours",
              "Support hours: Monday to Friday, 08:00 to 18:00 CET. Outages are handled around"
                  + " the clock."),
          new Doc(
              "security",
              "Security: data is encrypted at rest and in transit; Team plan audit logs keep 1"
                  + " year of history."));

  /**
   * Canned replies, keyed on the prompt only so one instance is safe for parallel children. The
   * parent delegates both plans at once, then answers when two reports are in; each child searches
   * once for its plan, then reports.
   */
  static ScriptedLlm placeholder() {
    return ScriptedLlm.create()
        .when(
            prompt ->
                prompt.startsWith("You are a research sub-agent") && prompt.contains("RESULT"),
            prompt ->
                taskOf(prompt).contains("Team")
                    ? "REPORT: Team: full refund within 30 days; on annual billing, unused whole"
                        + " months are refunded prorated; removed seats are credited"
                        + " [team-refunds]."
                    : "REPORT: Starter: full refund within 14 days of the first payment, then no"
                        + " refunds, even for unused time [starter-refunds].")
        .when(
            prompt ->
                prompt.startsWith("You are a research sub-agent")
                    && taskOf(prompt).contains("Team"),
            prompt -> "ACTION: search(Team plan refund policy)")
        .when(
            prompt -> prompt.startsWith("You are a research sub-agent"),
            prompt -> "ACTION: search(Starter plan refund policy)")
        .when(
            prompt -> prompt.split("<report>", -1).length > 2,
            prompt ->
                "FINAL: Pick Team. Starter refunds only in the first 14 days; Team gives 30 days"
                    + " and, on annual billing, refunds unused months and credits removed seats,"
                    + " which suits a small team whose headcount changes.")
        .otherwise(
            "DELEGATE_ALL: Find the Starter plan's refund policy | Find the Team plan's refund"
                + " policy");
  }

  /** The text of the first {@code <task>} element in a prompt. */
  private static String taskOf(String prompt) {
    int start = prompt.indexOf("<task>");
    int end = prompt.indexOf("</task>", start);
    return start < 0 || end < 0 ? "" : prompt.substring(start, end);
  }

  /** {@link #CHILD_TIMEOUT}, or for Ollama time for every child's calls, one at a time. */
  static Duration timeoutFor(String backend) {
    return LlmProvider.timeoutFor(
        backend,
        CHILD_TIMEOUT,
        OllamaConfig.CHAT_TIMEOUT.multipliedBy((long) MAX_PARALLEL_CHILDREN * MAX_CHILD_STEPS));
  }

  /** Runs the task and prints, per child, the tokens it spent against what the parent received. */
  public static void main(String[] args) throws InterruptedException {
    String task = args.length > 0 ? String.join(" ", args) : DEFAULT_TASK;
    var agent =
        new SubAgentAsTool(
            LlmProvider.resolve(
                placeholder(), () -> OllamaConfig.chatModel(OllamaConfig.modelName(), 0)::chat),
            new KeywordRetriever(HANDBOOK),
            timeoutFor(System.getenv(LlmProvider.ENV)));
    var result = agent.run(task);

    System.out.println("Task: " + task);
    int i = 1;
    for (var child : result.children()) {
      System.out.printf(
          Locale.ROOT,
          "child %d %-45s %d calls, ~%,d tokens, read %,d chars of search results;"
              + " parent received %,d chars%s%n",
          i++,
          "\"" + child.task() + "\"",
          child.calls(),
          child.tokens(),
          child.toolOutputChars(),
          child.report().length(),
          child.complete() ? "" : " (INCOMPLETE)");
    }
    System.out.printf(Locale.ROOT, "parent: ~%,d tokens in total%n", result.parentTokens());
    System.out.println("Answer: " + result.answer());
  }
}
