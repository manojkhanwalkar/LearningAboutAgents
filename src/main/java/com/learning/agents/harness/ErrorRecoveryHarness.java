package com.learning.agents.harness;

import com.learning.agents.harness.FaultyTool.Fault;
import com.learning.agents.harness.core.RecoveringLoop;
import com.learning.agents.harness.core.RecoveringLoop.Failure;
import com.learning.agents.harness.core.RecoveringLoop.Incident;
import com.learning.agents.harness.core.RecoveringLoop.Resolution;
import com.learning.agents.harness.core.Tool;
import com.learning.agents.harness.core.Tool.Param;
import com.learning.agents.harness.core.ToolRegistry;
import com.learning.agents.llm.LlmProvider;
import com.learning.agents.llm.PromptText;
import com.learning.agents.llm.ScriptedLlm;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;

/**
 * Error recovery in the harness (chapter 77). A model's calls fail in ways a harness has to expect:
 * a reply that is not a call, a misspelled tool, a missing argument, a tool that throws or times
 * out, an empty reply. {@link RecoveringLoop} gives each its own handler, re-runs only what is safe
 * to re-run, and opens a circuit breaker on a tool that keeps failing; {@link FaultyTool} injects a
 * fixed schedule of failures so the runs repeat exactly.
 *
 * <p>The sample runs three scenarios and prints, for each, the recovery table: every failure, the
 * handler that dealt with it, the retries it used and the outcome.
 *
 * <ol>
 *   <li><b>Mistakes</b>: the {@link #placeholder()} script makes one malformed call, one call to a
 *       misspelled tool and one call with a missing argument, then calls the tool correctly and
 *       finishes.
 *   <li><b>Faults</b>: an empty reply, then a tool that fails once and times out once (it is
 *       idempotent, so the timeout is retried and succeeds), then a tool that is not idempotent and
 *       times out (it is <em>not</em> re-run; the model is told the outcome is unknown).
 *   <li><b>Breaker</b>: a tool that fails three times with the same call (the second failure
 *       carries a nudge, the third opens the breaker) and a fourth call that is refused without
 *       running.
 * </ol>
 *
 * <p><b>All of it is scripted.</b> The failures are injected and the model is a script (scenarios 2
 * and 3 use their scripts whatever {@code LLM_BACKEND} says, so the drill repeats), which shows
 * that the handlers work, not how often real models or tools fail. "Retries only where safe" is a
 * design rule the {@code idempotent} flag lets code enforce; whether a tool really is idempotent is
 * the author's claim, and for a tool that is not, an idempotency key (which turns a repeat into a
 * no-op) is the real fix, not a smarter harness.
 *
 * <p>Nothing here prints or logs a prompt, a reply or an error message: the table holds enum names
 * and counts, and the final answer is cut to {@value #MAX_PRINTED_ANSWER} chars with control
 * characters replaced. The optional command-line arguments are ignored.
 */
public final class ErrorRecoveryHarness {

  /** The most chars of the final answer that are printed. */
  static final int MAX_PRINTED_ANSWER = 200;

  static final String TASK_PRICE = "What does a widget cost?";
  static final String TASK_FAULTS = "Check the widget stock, then send the receipt for order A-1.";
  static final String TASK_BREAKER = "Get report r1.";

  private static final Map<String, String> PRICES = Map.of("widget", "12.50", "gadget", "30.00");

  private ErrorRecoveryHarness() {}

  // ---- the tools -----------------------------------------------------------------------------

  private static Param text(String name) {
    return new Param(name, Tool.Type.STRING, true);
  }

  /** {@code get_price(item)}: a read, so it is idempotent. */
  static Tool getPrice() {
    return new Tool(
        "get_price",
        "Returns the price of an item",
        List.of(text("item")),
        Tool.Tier.READ,
        args -> {
          String price = PRICES.get(String.valueOf(args.get("item")));
          if (price == null) {
            throw new IllegalArgumentException("no such item");
          }
          return "price " + price;
        },
        true);
  }

  /** {@code lookup_stock(item)}: a read, so it is idempotent. */
  static Tool lookupStock() {
    return new Tool(
        "lookup_stock",
        "Returns how many of an item are in stock",
        List.of(text("item")),
        Tool.Tier.READ,
        args -> "widget: 14 in stock",
        true);
  }

  /** {@code send_receipt(order)}: sends an email, so it is not idempotent. */
  static Tool sendReceipt() {
    return new Tool(
        "send_receipt",
        "Emails the receipt for an order",
        List.of(text("order")),
        Tool.Tier.WRITE,
        args -> "receipt sent",
        false);
  }

  /** {@code fetch_report(id)}: a read of a service that is down in scenario 3. */
  static Tool fetchReport() {
    return new Tool(
        "fetch_report",
        "Fetches a report by id",
        List.of(text("id")),
        Tool.Tier.READ,
        args -> "report body",
        false);
  }

  // ---- the scripts ---------------------------------------------------------------------------

  private static int replies(String prompt) {
    int n = 0;
    int at = prompt.indexOf("<reply>");
    while (at >= 0) {
      n++;
      at = prompt.indexOf("<reply>", at + 1);
    }
    return n;
  }

  private static ScriptedLlm script(List<String> replies) {
    var llm = ScriptedLlm.create();
    for (int i = 0; i < replies.size(); i++) {
      int turn = i;
      String reply = replies.get(i);
      llm = llm.when(p -> replies(p) == turn, p -> reply);
    }
    return llm.otherwise("FINAL: the script has ended");
  }

  /**
   * Scenario 1's script: a malformed reply, a call to the misspelled {@code get_prise}, a call with
   * a missing argument, then the right call and the answer.
   */
  static ScriptedLlm placeholder() {
    return script(
        List.of(
            "I will look the price up for you.",
            "TOOL: get_prise {\"item\": \"widget\"}",
            "TOOL: get_price {}",
            "TOOL: get_price {\"item\": \"widget\"}",
            "FINAL: A widget costs 12.50."));
  }

  /** Scenario 2's script. */
  static ScriptedLlm faultScript() {
    return script(
        List.of(
            "",
            "TOOL: lookup_stock {\"item\": \"widget\"}",
            "TOOL: lookup_stock {\"item\": \"widget\"}",
            "TOOL: send_receipt {\"order\": \"A-1\"}",
            "FINAL: 14 widgets are in stock. The receipt for A-1 may or may not have been sent."));
  }

  /** Scenario 3's script. */
  static ScriptedLlm breakerScript() {
    var same = "TOOL: fetch_report {\"id\": \"r1\"}";
    return script(List.of(same, same, same, same, "FINAL: the report service is unavailable."));
  }

  // ---- the scenarios -------------------------------------------------------------------------

  /** Scenario 1: the model's own mistakes. */
  static RecoveringLoop.Result mistakes(Function<String, String> llm) {
    return new RecoveringLoop(llm, ToolRegistry.of(List.of(getPrice()))).run(TASK_PRICE);
  }

  /** Scenario 2: an empty reply, a fail-then-timeout tool and a non-idempotent timeout. */
  static RecoveringLoop.Result faults(Function<String, String> llm) {
    var stock = new FaultyTool(lookupStock(), List.of(Fault.FAIL, Fault.TIMEOUT, Fault.OK));
    var receipt = new FaultyTool(sendReceipt(), List.of(Fault.TIMEOUT));
    var registry = ToolRegistry.of(List.of(stock.tool(), receipt.tool()));
    return new RecoveringLoop(llm, registry).run(TASK_FAULTS);
  }

  /** Scenario 3: a tool that fails every time. */
  static RecoveringLoop.Result breaker(Function<String, String> llm) {
    var report = new FaultyTool(fetchReport(), List.of(Fault.FAIL, Fault.FAIL, Fault.FAIL));
    var registry = ToolRegistry.of(List.of(report.tool(), getPrice()));
    return new RecoveringLoop(llm, registry).run(TASK_BREAKER);
  }

  // ---- printing ------------------------------------------------------------------------------

  /** The handler's name, in the recovery table. */
  static String handler(Failure failure) {
    return switch (failure) {
      case UNPARSEABLE -> "parse error + expected format";
      case EMPTY_REPLY -> "re-prompt once";
      case UNKNOWN_TOOL -> "list the tools";
      case INVALID_ARGS -> "schema error";
      case TOOL_EXCEPTION -> "one-line message";
      case TIMEOUT -> "retry if idempotent";
      case BREAKER_REFUSED -> "refuse, say unavailable";
      case REPEATED_CALL -> "nudge";
      case BREAKER_OPENED -> "open breaker, tell model";
    };
  }

  private static String outcome(Resolution resolution) {
    return switch (resolution) {
      case REPORTED -> "reported to the model";
      case RE_PROMPTED -> "model asked again";
      case RECOVERED -> "recovered on retry";
      case GAVE_UP -> "gave up, run stopped";
      case NOT_RETRIED_UNSAFE -> "not re-run: outcome unknown";
      case NOT_RETRIED_LIMIT -> "not re-run: limit reached";
      case REFUSED -> "refused, not run";
      case NOTED -> "noted in the report";
    };
  }

  /** Formats {@code part/whole (p%)}, or {@code n/a} when {@code whole} is zero. */
  static String ratio(long part, long whole) {
    return RecoveringLoop.ratio(part, whole);
  }

  private static String printable(String text, int max) {
    return PromptText.truncate(text, max).replaceAll("\\p{Cntrl}", "?");
  }

  private static void print(String title, RecoveringLoop.Result r, Map<Failure, int[]> totals) {
    System.out.println(title);
    System.out.printf(
        Locale.ROOT,
        "  %2s %4s %-16s %-30s %7s  %s%n",
        "#",
        "turn",
        "failure",
        "handler",
        "retries",
        "outcome");
    for (Incident i : r.incidents()) {
      System.out.printf(
          Locale.ROOT,
          "  %2d %4d %-16s %-30s %7d  %s%n",
          i.seq(),
          i.turn(),
          i.failure(),
          handler(i.failure()),
          i.retries(),
          outcome(i.resolution()));
      int[] t = totals.computeIfAbsent(i.failure(), f -> new int[3]);
      t[0]++;
      t[1] += i.retries();
      t[2] += i.resolution() == Resolution.RECOVERED ? 1 : 0;
    }
    System.out.printf(
        Locale.ROOT,
        "  stopped %s: turns %d/%d (one model call each), tool runs %d, retries %d/%d%n",
        r.stop(),
        r.turns(),
        RecoveringLoop.MAX_TURNS,
        r.toolRuns(),
        r.retries(),
        RecoveringLoop.MAX_RETRIES);
    int sum = r.steps().values().stream().mapToInt(Integer::intValue).sum();
    System.out.println(
        "  turn outcomes " + r.steps() + " add up to " + sum + " = turns " + r.turns());
    if (!r.openedTools().isEmpty()) {
      System.out.println("  breakers opened: " + r.openedTools());
    }
    System.out.println("  answer: " + printable(r.answer(), MAX_PRINTED_ANSWER));
    System.out.println();
  }

  /** Runs the three scenarios and prints their recovery tables and the totals. */
  public static void main(String[] args) {
    System.out.println(
        "Limits: "
            + RecoveringLoop.MAX_TURNS
            + " turns (one model call each), "
            + RecoveringLoop.MAX_RETRIES
            + " retries, "
            + RecoveringLoop.MAX_PARSE_RETRIES
            + " parse retries, "
            + RecoveringLoop.MAX_EMPTY_RETRIES
            + " empty-reply retry, breaker at "
            + RecoveringLoop.BREAKER_THRESHOLD
            + " failures in a row.");
    System.out.println("The failures are injected and the model is scripted: this shows the");
    System.out.println("handlers, not how often real models or tools fail.");
    System.out.println();
    var totals = new EnumMap<Failure, int[]>(Failure.class);
    Function<String, String> llm = LlmProvider.resolve(placeholder());
    print("Scenario 1: the model's mistakes", mistakes(llm), totals);
    print("Scenario 2: injected faults (scripted)", faults(faultScript()), totals);
    print("Scenario 3: a tool that keeps failing (scripted)", breaker(breakerScript()), totals);
    System.out.printf(
        Locale.ROOT,
        "%-16s %-30s %5s %7s %10s%n",
        "failure",
        "handler",
        "times",
        "retries",
        "recovered");
    long times = 0;
    for (var e : totals.entrySet()) {
      int[] t = e.getValue();
      times += t[0];
      System.out.printf(
          Locale.ROOT,
          "%-16s %-30s %5d %7d %10s%n",
          e.getKey(),
          handler(e.getKey()),
          t[0],
          t[1],
          t[2] == 0 ? "-" : ratio(t[2], t[0]));
    }
    System.out.println("incidents in total: " + times);
  }
}
