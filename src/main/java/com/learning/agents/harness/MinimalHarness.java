package com.learning.agents.harness;

import com.learning.agents.harness.core.AgentEvent;
import com.learning.agents.harness.core.AgentLoop;
import com.learning.agents.harness.core.Tool;
import com.learning.agents.harness.core.Tool.Param;
import com.learning.agents.harness.core.ToolRegistry;
import com.learning.agents.llm.LlmProvider;
import com.learning.agents.llm.PromptText;
import com.learning.agents.llm.ScriptedLlm;
import com.learning.agents.ops.ObservedLlm;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;

/**
 * The agent loop from scratch (chapter 73). It runs chapter 2's calculator task through {@link
 * AgentLoop}, a loop of under 300 lines with no LangChain4j or LangGraph4j, and prints its live
 * trace and its step counts next to the ones chapter 2's AI Service gives.
 *
 * <p>The loop is the harness's {@code harness.core} package; this class is the demonstration: the
 * calculator tools, the scripted placeholder models and {@code main}. The trace it prints holds
 * names and sizes only, never argument or result text.
 */
public final class MinimalHarness {

  static final String TASK = "What is the square root of (12.5 multiplied by 8) plus 4?";

  /** Chapter 2's flow for {@link #TASK}: three tool calls and one final reply, four model calls. */
  static final int CHAPTER_2_TOOL_CALLS = 3;

  static final int CHAPTER_2_MODEL_CALLS = 4;

  /** The token budget of the demonstration runs, which the scripted runs stay far under. */
  static final int TOKEN_BUDGET = 4_000;

  /** The most tokens one reply may use, reserved from the budget before each call. */
  static final int MAX_REPLY_TOKENS = 200;

  /** The most chars of the final answer printed; a model's text is untrusted. */
  static final int MAX_PRINTED_ANSWER = 200;

  private MinimalHarness() {}

  /** The calculator tools of chapter 2: add, multiply and sqrt, each taking numbers. */
  static ToolRegistry calculator() {
    return ToolRegistry.of(
        List.of(
            new Tool(
                "add",
                "Adds two numbers",
                List.of(
                    new Param("a", Tool.Type.NUMBER, true), new Param("b", Tool.Type.NUMBER, true)),
                Tool.Tier.READ,
                args -> format(number(args, "a") + number(args, "b"))),
            new Tool(
                "multiply",
                "Multiplies two numbers",
                List.of(
                    new Param("a", Tool.Type.NUMBER, true), new Param("b", Tool.Type.NUMBER, true)),
                Tool.Tier.READ,
                args -> format(number(args, "a") * number(args, "b"))),
            new Tool(
                "sqrt",
                "Returns the square root of a number",
                List.of(new Param("x", Tool.Type.NUMBER, true)),
                Tool.Tier.READ,
                args -> {
                  double x = number(args, "x");
                  if (x < 0) {
                    throw new IllegalArgumentException("sqrt needs a number of 0 or more");
                  }
                  return format(Math.sqrt(x));
                })));
  }

  private static double number(Map<String, Object> args, String key) {
    return (Double) args.get(key);
  }

  /** Formats a result the way chapter 2 shows it ({@code 100.0}); a non-finite one is an error. */
  static String format(double value) {
    if (!Double.isFinite(value)) {
      throw new ArithmeticException("the result is not a finite number");
    }
    return Double.toString(value);
  }

  /**
   * The scripted model for the calculator task: one tool call per tool result already in the
   * prompt, then the answer.
   */
  static ScriptedLlm placeholder() {
    return ScriptedLlm.create()
        .when(prompt -> results(prompt) == 0, prompt -> "TOOL: multiply {\"a\": 12.5, \"b\": 8}")
        .when(prompt -> results(prompt) == 1, prompt -> "TOOL: sqrt {\"x\": 100.0}")
        .when(prompt -> results(prompt) == 2, prompt -> "TOOL: add {\"a\": 10.0, \"b\": 4}")
        .otherwise("FINAL: The answer is 14.");
  }

  /**
   * A scripted model that asks for the same call again and again, spelled differently each time
   * (key order, spacing, {@code 1} for {@code 1.0}), so only the loop's no-progress rule stops it.
   */
  static ScriptedLlm repeating() {
    return ScriptedLlm.create()
        .when(prompt -> results(prompt) == 0, prompt -> "TOOL: add {\"a\": 1, \"b\": 2}")
        .when(prompt -> results(prompt) == 1, prompt -> "TOOL: add {\"b\":2,   \"a\":1.0}")
        .otherwise("TOOL: add {\"a\": 1.0, \"b\": 2.0}");
  }

  private static int results(String prompt) {
    return prompt.split("<result>", -1).length - 1;
  }

  /** Prints one event: names and sizes only. */
  static void trace(AgentEvent e) {
    var line =
        new StringBuilder(
            String.format(Locale.ROOT, "  #%d turn %d %s", e.seq(), e.turn(), e.kind()));
    if (e.tool() != null) {
      line.append(" tool=").append(e.tool());
    }
    if (e.argChars() > 0) {
      line.append(" args=").append(e.argChars()).append(" chars");
    }
    if (e.resultChars() > 0) {
      line.append(" result=").append(e.resultChars()).append(" chars");
    }
    if (e.outcome() != null) {
      line.append(" outcome=").append(e.outcome());
    }
    if (e.reason() != null) {
      line.append(" reason=").append(e.reason());
    }
    System.out.println(line.append(" (").append(e.elapsedMs()).append(" ms)"));
  }

  /** Runs {@code task} with the given model, printing the live trace and the counters. */
  static AgentLoop.Result runAndPrint(String title, Function<String, String> llm, String task) {
    System.out.println(title);
    var observed = new ObservedLlm(llm, TOKEN_BUDGET, MAX_REPLY_TOKENS);
    var result = new AgentLoop(observed, calculator(), MinimalHarness::trace).run(task);
    System.out.println(
        "  stopped: "
            + result.reason()
            + ", turns "
            + result.turns()
            + ", model calls "
            + result.modelCalls()
            + ", tool runs "
            + result.toolRuns()
            + ", model tokens used (estimated) "
            + observed.usedTokens()
            + " of "
            + TOKEN_BUDGET);
    int sum = result.outcomes().values().stream().mapToInt(Integer::intValue).sum();
    System.out.println(
        "  turn outcomes "
            + result.outcomes()
            + " add up to "
            + sum
            + " = turns "
            + result.turns());
    return result;
  }

  /** Runs the calculator task and the no-progress script and prints both. */
  public static void main(String[] args) {
    String task = args.length > 0 ? String.join(" ", args) : TASK;
    System.out.println("Task: " + PromptText.truncate(task, 200).replaceAll("\\p{Cntrl}", "?"));
    System.out.println();
    var run =
        runAndPrint(
            "Run 1: the calculator task through the loop",
            LlmProvider.resolve(placeholder()),
            task);
    System.out.println(
        "  answer: "
            + PromptText.truncate(run.answer(), MAX_PRINTED_ANSWER).replaceAll("\\p{Cntrl}", "?"));
    System.out.println();
    System.out.println(
        "Step counts, side by side (chapter 2's counts are from its flow, not run here):");
    System.out.printf(Locale.ROOT, "  %-34s %10s %12s%n", "", "tool calls", "model calls");
    System.out.printf(
        Locale.ROOT,
        "  %-34s %10d %12d%n",
        "chapter 2 (AiServices)",
        CHAPTER_2_TOOL_CALLS,
        CHAPTER_2_MODEL_CALLS);
    System.out.printf(
        Locale.ROOT,
        "  %-34s %10d %12d%n",
        "this loop (AgentLoop)",
        run.toolRuns(),
        run.modelCalls());
    System.out.println();
    runAndPrint(
        "Run 2: the same call, spelled three ways",
        LlmProvider.resolve(repeating()),
        "Add 1 and 2.");
  }
}
