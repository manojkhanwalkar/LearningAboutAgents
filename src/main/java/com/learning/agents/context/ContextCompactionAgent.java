package com.learning.agents.context;

import com.learning.agents.llm.LlmProvider;
import com.learning.agents.llm.PromptText;
import com.learning.agents.llm.Replies;
import com.learning.agents.llm.ScriptedLlm;
import com.learning.agents.ops.ObservedLlm;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Context compaction for a long tool-using run. Each step resends the agent's whole trajectory, and
 * most of it is old tool output, so before every call the agent checks the prompt against a token
 * budget and compacts in three tiers: clear stale tool results, summarize old steps, then drop the
 * summary. A notes scratchpad survives all three.
 *
 * <pre>
 *   step: render prompt --(over budget?)--> tier 1 clear --> tier 2 summarize --> tier 3 drop
 *              |                            (stop at the first tier that fits)
 *              v
 *         LLM reply: ACTION: tool(arg) -> run tool, append result
 *                    NOTE: text        -> append to notes (never compacted)
 *                    FINAL: answer     -> done (or MAX_STEPS)
 * </pre>
 */
public class ContextCompactionAgent {

  private static final Logger log = LoggerFactory.getLogger(ContextCompactionAgent.class);

  /** Hard cap on model calls for the task, so a model that never answers still stops. */
  static final int MAX_STEPS = 12;

  /** The most tokens (estimated) a task prompt may hold before compaction starts. */
  static final int BUDGET_TOKENS = 1500;

  /** The second run's budget: too small for tier 1 alone, so tiers 2 and 3 show. */
  static final int TIGHT_BUDGET_TOKENS = 760;

  /** Tier 1 keeps this many of the newest tool results word for word. */
  static final int KEEP_RECENT = 2;

  /** The prompt asks for a short summary, but only code can guarantee it. */
  static final int MAX_SUMMARY_CHARS = 600;

  /**
   * Notes are never compacted, so each one is capped when it is written; otherwise one long note
   * would keep every later prompt over budget.
   */
  static final int MAX_NOTE_CHARS = 300;

  /** Roughly how long each fake log is. */
  static final int LOG_CHARS = 2200;

  static final String DEFAULT_TASK = "Find why checkout failed last night.";

  /** What an entry in the trajectory is. */
  enum Kind {
    ACTION,
    RESULT,
    CLEARED,
    SUMMARY,
    ERROR
  }

  /**
   * One entry of the agent's working context. {@code call} names the tool call for {@code ACTION},
   * {@code RESULT} and {@code CLEARED}, and is empty otherwise.
   */
  record Entry(Kind kind, String call, String text) {}

  /** Which compaction tier ran before a call; {@code NONE} when the prompt already fit. */
  enum Tier {
    NONE(0),
    CLEAR(1),
    SUMMARIZE(2),
    DROP(3);

    final int number;

    Tier(int number) {
      this.number = number;
    }
  }

  /** One step as printed: what the model did and how the prompt was compacted before the call. */
  record Step(int number, String action, int tokensBefore, int tokensAfter, Tier tier) {}

  /**
   * The outcome of a run: the final answer (or a note that the step limit was hit) and every step.
   */
  record Result(String answer, boolean finished, List<Step> steps, int summarizerCalls) {}

  private static final Pattern CALL = Pattern.compile("(\\w+)\\s*\\(([^()]*)\\)");

  private final Function<String, String> llm;
  private final Map<String, String> logs;
  private final int budgetTokens;
  private final int keepRecent;

  private final List<Entry> entries = new ArrayList<>();
  private final List<String> notes = new ArrayList<>();
  private int summarizerCalls;

  /**
   * Creates an agent for one task. Not thread-safe, and it keeps its entries and notes after {@link
   * #run}, so use a new instance per task.
   *
   * @param llm the model, called for each step and for each tier 2 summary
   * @param logs the logs {@code read_log} can return, by name (copied)
   * @param budgetTokens the estimated prompt size, in tokens, above which compaction starts
   * @param keepRecent how many of the newest tool results tier 1 keeps word for word
   */
  ContextCompactionAgent(
      Function<String, String> llm, Map<String, String> logs, int budgetTokens, int keepRecent) {
    this.llm = llm;
    this.logs = Map.copyOf(logs);
    this.budgetTokens = budgetTokens;
    this.keepRecent = keepRecent;
  }

  /** Runs the task until the model replies {@code FINAL:} or {@link #MAX_STEPS} calls are made. */
  Result run(String task) {
    var steps = new ArrayList<Step>();
    for (int step = 1; step <= MAX_STEPS; step++) {
      int before = ObservedLlm.estimateTokens(prompt(task));
      Tier tier = compact(task);
      String prompt = prompt(task);
      String reply = llm.apply(prompt);

      // Whichever label comes first decides: a FINAL: written after an action is invented.
      String next = Replies.fromFirstLabel(reply, "ACTION:", "FINAL:");
      Optional<String> answer =
          Replies.startsWith(next, "FINAL:") ? Replies.lineAfter(next, "FINAL:") : Optional.empty();
      if (answer.isPresent()) {
        steps.add(new Step(step, "FINAL", before, ObservedLlm.estimateTokens(prompt), tier));
        return new Result(answer.get(), true, steps, summarizerCalls);
      }
      String action = act(reply);
      steps.add(new Step(step, action, before, ObservedLlm.estimateTokens(prompt), tier));
    }
    return new Result(
        "(stopped after " + MAX_STEPS + " steps without FINAL:)", false, steps, summarizerCalls);
  }

  /** Applies one non-final reply: runs a tool, stores a note, or records an error for the model. */
  private String act(String reply) {
    Optional<String> action = Replies.lineAfter(reply, "ACTION:");
    if (action.isPresent()) {
      String call = action.get();
      entries.add(new Entry(Kind.ACTION, call, "ACTION: " + call));
      runTool(call)
          .ifPresentOrElse(
              result -> entries.add(new Entry(Kind.RESULT, call, result)),
              () ->
                  entries.add(
                      new Entry(
                          Kind.ERROR,
                          "",
                          "ERROR: unknown call " + call + "; use list_logs() or read_log(name)")));
      return call;
    }
    Optional<String> note = Replies.lineAfter(reply, "NOTE:");
    if (note.isPresent()) {
      String text = note.get();
      notes.add(PromptText.truncate(text, MAX_NOTE_CHARS));
      return "NOTE";
    }
    entries.add(
        new Entry(Kind.ERROR, "", "ERROR: reply had no ACTION:, NOTE: or FINAL: line; try again"));
    return "(no action)";
  }

  /**
   * Runs {@code list_logs()} or {@code read_log(name)}; empty for any other call. An unknown log
   * name is a normal result that lists the valid names.
   */
  Optional<String> runTool(String call) {
    var match = CALL.matcher(call.strip());
    if (!match.matches()) {
      return Optional.empty();
    }
    String arg = match.group(2).strip().replace("\"", "").replace("'", "");
    return switch (match.group(1)) {
      case "list_logs" -> Optional.of(String.join(", ", logs.keySet().stream().sorted().toList()));
      case "read_log" ->
          Optional.of(
              logs.getOrDefault(
                  arg,
                  "no log named '"
                      + arg
                      + "'; available: "
                      + String.join(", ", logs.keySet().stream().sorted().toList())));
      default -> Optional.empty();
    };
  }

  /**
   * Compacts the context until the prompt fits the budget, stopping at the first tier that is
   * enough, and returns the last tier that ran.
   */
  Tier compact(String task) {
    if (fits(task)) {
      return Tier.NONE;
    }
    clearOldResults();
    if (fits(task)) {
      return Tier.CLEAR;
    }
    summarizeOldSteps();
    if (fits(task)) {
      return Tier.SUMMARIZE;
    }
    dropSummaries();
    if (!fits(task)) {
      log.warn(
          "Context still over budget after all three tiers ({} tokens); sending it anyway",
          ObservedLlm.estimateTokens(prompt(task)));
    }
    return Tier.DROP;
  }

  private boolean fits(String task) {
    return ObservedLlm.estimateTokens(prompt(task)) <= budgetTokens;
  }

  /**
   * Tier 1: replaces every tool result older than the newest {@code keepRecent} with a stub that
   * names the call and its size, so the model knows it can make the call again.
   */
  private void clearOldResults() {
    var resultIndexes = new ArrayList<Integer>();
    for (int i = 0; i < entries.size(); i++) {
      if (entries.get(i).kind() == Kind.RESULT) {
        resultIndexes.add(i);
      }
    }
    for (int k = 0; k < resultIndexes.size() - keepRecent; k++) {
      int i = resultIndexes.get(k);
      var old = entries.get(i);
      entries.set(
          i,
          new Entry(
              Kind.CLEARED,
              old.call(),
              String.format(
                  Locale.ROOT,
                  "[cleared: %s %,d chars; call it again if needed]",
                  old.call(),
                  old.text().length())));
    }
  }

  /**
   * Tier 2: folds every entry before the latest step (its {@code ACTION} and what followed) into
   * one "Progress so far" entry written by the model. Earlier summaries are folded in too. Does
   * nothing, and makes no model call, when the latest step is the first entry or only one earlier
   * summary precedes it.
   */
  private void summarizeOldSteps() {
    int lastAction = -1;
    for (int i = entries.size() - 1; i >= 0; i--) {
      if (entries.get(i).kind() == Kind.ACTION) {
        lastAction = i;
        break;
      }
    }
    if (lastAction <= 0) {
      return;
    }
    var old = entries.subList(0, lastAction);
    if (old.size() == 1 && old.getFirst().kind() == Kind.SUMMARY) {
      return; // already one summary: summarizing it again would cost a call and save nothing
    }
    String reply =
        llm.apply(
            """
            Summarize these agent steps for the agent itself. Keep which tools were called and what
            each one found; drop raw log lines. Reply with one line: SUMMARY: <at most 80 words>
            <steps>
            %s
            </steps>\
            """
                .formatted(render(old)));
    summarizerCalls++;
    String summary =
        PromptText.truncate(
            Replies.lineAfter(reply, "SUMMARY:").orElse(reply.strip()), MAX_SUMMARY_CHARS);
    old.clear();
    entries.addFirst(new Entry(Kind.SUMMARY, "", "Progress so far: " + summary));
  }

  /** Tier 3: drops the summary of earlier steps, with a warning; the latest step stays. */
  private void dropSummaries() {
    if (entries.removeIf(entry -> entry.kind() == Kind.SUMMARY)) {
      log.warn("Dropped the summary of earlier steps to stay under the budget");
    }
  }

  /** Builds the prompt: task, tools, protocol, notes (never compacted), then the trajectory. */
  String prompt(String task) {
    return String.format(
        Locale.ROOT,
        """
        You are an on-call engineer finding the cause of an incident. Work one step at a time.
        Task: <task>%s</task>
        Tools: list_logs() lists the logs; read_log(name) returns one log.
        Reply with exactly one line, one of:
        ACTION: tool(arg)
        NOTE: a clue worth keeping (notes are never cleared)
        FINAL: the root cause
        Old tool results may be cleared or summarized to save space; call a tool again if needed.
        Notes:
        %s
        Steps so far:
        %s
        Your next reply:\
        """,
        PromptText.escape(task),
        notes.isEmpty()
            ? "(none)"
            : notes.stream()
                .map(n -> "- " + PromptText.escape(n))
                .collect(Collectors.joining("\n")),
        entries.isEmpty() ? "(none)" : render(entries));
  }

  /**
   * Renders entries for a prompt. Every text that came from the model or a tool is escaped,
   * including the model-written call in each {@code RESULT} header, so none of it can close or
   * forge a {@code <result>} or {@code <steps>} fence.
   */
  private static String render(List<Entry> entries) {
    return entries.stream()
        .map(entry ->
            switch (entry.kind()) {
              case RESULT ->
                  "RESULT "
                      + PromptText.escape(entry.call())
                      + ":\n<result>\n"
                      + PromptText.escape(entry.text())
                      + "\n</result>";
              case CLEARED ->
                  "RESULT "
                      + PromptText.escape(entry.call())
                      + ": "
                      + PromptText.escape(entry.text());
              case ACTION, SUMMARY, ERROR -> PromptText.escape(entry.text());
            })
        .collect(Collectors.joining("\n"));
  }

  List<Entry> entries() {
    return List.copyOf(entries);
  }

  List<String> notes() {
    return List.copyOf(notes);
  }

  /**
   * Four fake logs of about {@link #LOG_CHARS} characters each. Three hide one clue apiece; the
   * inventory log holds none.
   */
  static Map<String, String> sampleLogs() {
    return Map.of(
        "web", log("web", "02:00:07 ERROR web POST /checkout/pay -> 502 upstream payments-svc"),
        "payments",
            log(
                "payments",
                "02:00:05 ERROR payments TLS handshake with bank-gw failed: client certificate"
                    + " expired 2026-12-05T02:00Z"),
        "cron",
            log(
                "cron",
                "01:30:00 WARN  cron job cert-rotation SKIPPED: lock held by run 4411 (stale)"),
        "inventory", log("inventory", "02:00:10 INFO  inventory nightly stock sync complete"));
  }

  /** Builds one log: routine lines with the clue buried two thirds of the way in. */
  private static String log(String service, String clue) {
    var lines = new ArrayList<String>();
    int n = 0;
    while (String.join("\n", lines).length() < LOG_CHARS) {
      lines.add(
          String.format(
              Locale.ROOT,
              "01:%02d:%02d INFO  %s GET /health 200 req=%05d",
              n % 60,
              (n * 7) % 60,
              service,
              10_000 + n * 37));
      n++;
    }
    lines.add(lines.size() * 2 / 3, clue);
    return String.join("\n", lines);
  }

  /**
   * Canned replies that walk the investigation: list the logs, read web, payments and cron, write a
   * NOTE after each clue, then answer. Steps are keyed on the notes and the latest tool result,
   * both of which survive compaction.
   */
  static ScriptedLlm placeholder() {
    return ScriptedLlm.create()
        .when(
            prompt -> prompt.startsWith("Summarize these agent steps"),
            ContextCompactionAgent::scriptedSummary)
        .when(
            "Clue 3",
            "FINAL: The nightly cert-rotation job was skipped (stale lock), so the payments client"
                + " certificate expired at 02:00; TLS to the bank failed and checkout returned"
                + " 502s.")
        .when(
            prompt -> latestResult(prompt).equals("read_log(cron)"),
            prompt -> "NOTE: Clue 3: cert-rotation was skipped at 01:30 because of a stale lock.")
        .when("Clue 2", "ACTION: read_log(cron)")
        .when(
            prompt -> latestResult(prompt).equals("read_log(payments)"),
            prompt -> "NOTE: Clue 2: payments' client certificate for the bank expired at 02:00.")
        .when("Clue 1", "ACTION: read_log(payments)")
        .when(
            prompt -> latestResult(prompt).equals("read_log(web)"),
            prompt -> "NOTE: Clue 1: checkout got 502s from payments-svc from 02:00.")
        .when(
            prompt -> latestResult(prompt).equals("list_logs()"), prompt -> "ACTION: read_log(web)")
        .otherwise("ACTION: list_logs()");
  }

  /** The call named by the last {@code RESULT} line of a task prompt, or empty. */
  private static String latestResult(String prompt) {
    int i = prompt.lastIndexOf("\nRESULT ");
    if (i < 0) {
      return "";
    }
    int end = prompt.indexOf(':', i);
    return end < 0 ? "" : prompt.substring(i + "\nRESULT ".length(), end);
  }

  /** A placeholder summary that lists the calls it was asked to summarize. */
  private static String scriptedSummary(String prompt) {
    var calls =
        prompt
            .lines()
            .filter(line -> line.startsWith("ACTION: "))
            .map(line -> line.substring("ACTION: ".length()))
            .toList();
    return "SUMMARY: called " + String.join(", ", calls) + "; findings are in the notes.";
  }

  /** Runs the task twice, at the normal budget and at a tight one, printing each step. */
  public static void main(String[] args) {
    String task = args.length > 0 ? String.join(" ", args) : DEFAULT_TASK;
    var llm = LlmProvider.resolve(placeholder());
    runAndPrint(llm, task, BUDGET_TOKENS);
    System.out.println();
    runAndPrint(llm, task, TIGHT_BUDGET_TOKENS);
  }

  /**
   * Runs the task once at {@code budget} and prints each step's tokens and tier, the notes and the
   * answer.
   */
  private static void runAndPrint(Function<String, String> llm, String task, int budget) {
    System.out.printf(
        Locale.ROOT, "=== Budget %,d tokens, keep %d recent results ===%n", budget, KEEP_RECENT);
    var agent = new ContextCompactionAgent(llm, sampleLogs(), budget, KEEP_RECENT);
    var result = agent.run(task);
    for (var step : result.steps()) {
      System.out.printf(
          Locale.ROOT,
          "step %2d  %-22s tokens %,5d -> %,5d  %s%n",
          step.number(),
          step.action(),
          step.tokensBefore(),
          step.tokensAfter(),
          step.tier() == Tier.NONE ? "" : "tier " + step.tier().number + " " + step.tier());
    }
    System.out.println("Notes   : " + agent.notes());
    System.out.println("Summarizer calls: " + result.summarizerCalls());
    System.out.println("Answer  : " + result.answer());
  }
}
