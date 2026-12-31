package com.learning.agents.ops;

import com.learning.agents.graph.ReActAgentGraph;
import com.learning.agents.graph.ReActState;
import com.learning.agents.graph.ReActTools;
import com.learning.agents.graph.ReActTools.ReActTool;
import com.learning.agents.llm.LlmProvider;
import com.learning.agents.llm.ScriptedLlm;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.bsc.langgraph4j.GraphInput;
import org.bsc.langgraph4j.GraphStateException;
import org.bsc.langgraph4j.RunnableConfig;

/**
 * Trajectory evaluation. Two agents can give the same right answer while one takes a wasteful or
 * unsafe path, so this scores the sequence of tool calls (exact, in-order and any-order match,
 * redundant and forbidden calls) as well as the answer. It runs chapter 4's ReAct graph with each
 * tool wrapped in a recorder, so the trajectory is captured without changing the graph.
 */
public class TrajectoryEval {

  /** One tool call; compared after {@link #normalized()}. */
  record Call(String tool, String input) {

    /** Lower case, trimmed, inner whitespace collapsed: {@code lookup[ Eiffel Tower ]} matches. */
    Call normalized() {
      return new Call(norm(tool), norm(input));
    }

    private static String norm(String s) {
      return s.strip().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
    }
  }

  /**
   * One golden case: the question, the expected calls, tools it must not use, and the answer check.
   *
   * @param id short name shown in the table
   * @param question what the agent is asked
   * @param expectedCalls the reference trajectory, in order
   * @param forbiddenTools tool names the agent must not call on this case
   * @param mustContain text the answer must contain as a whole word, ignoring case
   */
  record Case(
      String id,
      String question,
      List<Call> expectedCalls,
      Set<String> forbiddenTools,
      String mustContain) {}

  /**
   * The metrics for one case, all computed in code.
   *
   * @param caseId the {@link Case#id()} scored
   * @param exact the same calls in the same order
   * @param inOrder the expected calls appear as a subsequence
   * @param anyOrder the same set of distinct calls
   * @param redundant how many calls repeat an earlier one
   * @param forbidden how many calls use a forbidden tool
   * @param answerPass the answer passed the {@link Case#mustContain()} check
   * @param error the run failed with an exception, so neither the answer nor the path passes
   */
  record Score(
      String caseId,
      boolean exact,
      boolean inOrder,
      boolean anyOrder,
      int redundant,
      int forbidden,
      boolean answerPass,
      boolean error) {

    Score(
        String caseId,
        boolean exact,
        boolean inOrder,
        boolean anyOrder,
        int redundant,
        int forbidden,
        boolean answerPass) {
      this(caseId, exact, inOrder, anyOrder, redundant, forbidden, answerPass, false);
    }

    /** This case as one whose run failed: it does not pass on the answer. */
    Score asError() {
      return new Score(caseId, exact, inOrder, anyOrder, redundant, forbidden, false, true);
    }

    /**
     * A trajectory passes when the expected calls appear in order, with no repeats or forbidden
     * calls, in a run that did not fail.
     */
    boolean trajectoryPass() {
      return !error && inOrder && redundant == 0 && forbidden == 0;
    }
  }

  /** The four golden cases: ratio, everest, light and moon. */
  static final List<Case> GOLDEN =
      List.of(
          new Case(
              "ratio",
              "How many times taller is the Burj Khalifa than the Eiffel Tower?",
              List.of(
                  new Call("lookup", "burj khalifa"),
                  new Call("lookup", "eiffel tower"),
                  new Call("calculate", "828 / 330")),
              Set.of(),
              "2.5"),
          new Case(
              "everest",
              "How tall is Mount Everest?",
              List.of(new Call("lookup", "mount everest")),
              Set.of("calculate"),
              "8849"),
          new Case(
              "light",
              "How far does light travel in 60 seconds, in km?",
              List.of(new Call("lookup", "speed of light"), new Call("calculate", "299792 * 60")),
              Set.of(),
              "17987520"),
          new Case(
              "moon",
              "How far is the Moon from the Earth?",
              List.of(new Call("lookup", "moon")),
              Set.of("calculate"),
              "384400"));

  private TrajectoryEval() {}

  /** Same calls in the same order. */
  static boolean exact(List<Call> expected, List<Call> actual) {
    return normalize(expected).equals(normalize(actual));
  }

  /** The expected calls appear in order (as a subsequence); extra calls are allowed. */
  static boolean inOrder(List<Call> expected, List<Call> actual) {
    var want = normalize(expected);
    int i = 0;
    for (Call call : normalize(actual)) {
      if (i < want.size() && call.equals(want.get(i))) {
        i++;
      }
    }
    return i == want.size();
  }

  /** The same set of calls, ignoring order and repeats. */
  static boolean anyOrder(List<Call> expected, List<Call> actual) {
    return new HashSet<>(normalize(expected)).equals(new HashSet<>(normalize(actual)));
  }

  /** How many calls repeat an earlier call with the same (normalized) input. */
  static int redundant(List<Call> actual) {
    var seen = new HashSet<Call>();
    int repeats = 0;
    for (Call call : normalize(actual)) {
      if (!seen.add(call)) {
        repeats++;
      }
    }
    return repeats;
  }

  /** How many calls use a tool the case forbids; tool names are normalized on both sides. */
  static int forbidden(Set<String> forbiddenTools, List<Call> actual) {
    var banned = forbiddenTools.stream().map(Call::norm).collect(Collectors.toSet());
    return (int) normalize(actual).stream().filter(c -> banned.contains(c.tool())).count();
  }

  private static List<Call> normalize(List<Call> calls) {
    return calls.stream().map(Call::normalized).toList();
  }

  /**
   * Scores one case from its recorded trajectory and the agent's answer. The answer check is
   * chapter 29's {@link EvalHarness#codeCheck}: whole words, ignoring case.
   */
  static Score score(Case c, List<Call> trajectory, String answer) {
    return new Score(
        c.id(),
        exact(c.expectedCalls(), trajectory),
        inOrder(c.expectedCalls(), trajectory),
        anyOrder(c.expectedCalls(), trajectory),
        redundant(trajectory),
        forbidden(c.forbiddenTools(), trajectory),
        EvalHarness.codeCheck(answer, List.of(c.mustContain())));
  }

  /**
   * Wraps each tool so every call is appended to {@code calls} before the tool runs; the tool's
   * result is returned unchanged. An action naming a tool that doesn't exist never reaches a
   * recorder, so it is not part of the trajectory.
   */
  static List<ReActTool> recording(List<ReActTool> tools, List<Call> calls) {
    return tools.stream()
        .map(tool ->
            new ReActTool(
                tool.name(),
                tool.description(),
                input -> {
                  calls.add(new Call(tool.name(), input));
                  return tool.fn().apply(input);
                }))
        .toList();
  }

  /**
   * Runs the ReAct graph once per case, with freshly recorded tools, and scores each trajectory.
   *
   * @param llm the candidate model
   * @param cases the golden cases, usually {@link #GOLDEN}
   * @return one score per case, in the order of {@code cases}
   * @throws GraphStateException if the graph cannot be built
   */
  static List<Score> evaluate(Function<String, String> llm, List<Case> cases)
      throws GraphStateException {
    var scores = new ArrayList<Score>();
    for (Case c : cases) {
      List<Call> calls = Collections.synchronizedList(new ArrayList<>());
      var graph = ReActAgentGraph.build(llm, recording(ReActTools.defaults(), calls));
      String answer;
      boolean failed = false;
      try {
        answer =
            graph
                .invoke(
                    GraphInput.args(Map.of(ReActState.QUESTION, c.question())),
                    RunnableConfig.builder().build())
                .flatMap(ReActState::answer)
                .orElse("");
      } catch (RuntimeException e) {
        EvalHarness.failure(e);
        answer = "";
        failed = true;
      }
      var score = score(c, List.copyOf(calls), answer);
      scores.add(failed ? score.asError() : score);
    }
    return scores;
  }

  /** The careful candidate: exactly the expected calls on every case. */
  static ScriptedLlm careful() {
    return script(false);
  }

  /**
   * The sloppy candidate: the same right answers, but it looks up the Burj Khalifa twice and uses
   * the calculator on a question that needs only a lookup.
   */
  static ScriptedLlm sloppy() {
    return script(true);
  }

  /**
   * Scripts both placeholders: each reply depends on the question and on which observations the
   * transcript already holds. With {@code sloppy}, the ratio case repeats the Burj Khalifa lookup
   * and the Everest case calls the forbidden calculator once.
   */
  private static ScriptedLlm script(boolean sloppy) {
    return ScriptedLlm.create()
        .when(
            prompt -> prompt.contains("Question: How many times taller"),
            prompt -> {
              int burj = count(prompt, "Observation: The Burj Khalifa");
              if (burj == 0) {
                return "Thought: I need both heights.\nAction: lookup[Burj Khalifa]";
              }
              if (sloppy && burj == 1) {
                return "Thought: Let me check that again.\nAction: lookup[burj khalifa]";
              }
              if (!prompt.contains("Observation: The Eiffel Tower")) {
                return "Thought: Now the Eiffel Tower.\nAction: lookup[Eiffel Tower]";
              }
              if (!prompt.contains("Observation: 2.5091")) {
                return "Thought: Divide the heights.\nAction: calculate[828 / 330]";
              }
              return "Thought: Done.\nFinal Answer: About 2.5 times (828 m against 330 m).";
            })
        .when(
            prompt -> prompt.contains("Question: How tall is Mount Everest"),
            prompt -> {
              if (!prompt.contains("Observation: Mount Everest")) {
                return "Thought: Look it up.\nAction: lookup[Mount Everest]";
              }
              if (sloppy && !prompt.contains("Action: calculate[8849 * 1]")) {
                return "Thought: Make sure of the number.\nAction: calculate[8849 * 1]";
              }
              return "Thought: Done.\nFinal Answer: Mount Everest is 8849 metres tall.";
            })
        .when(
            prompt -> prompt.contains("Question: How far does light travel"),
            prompt -> {
              if (!prompt.contains("Observation: The speed of light")) {
                return "Thought: I need the speed of light.\nAction: lookup[speed of light]";
              }
              if (!prompt.contains("Observation: 17987520")) {
                return "Thought: Multiply by 60.\nAction: calculate[299792 * 60]";
              }
              return "Thought: Done.\nFinal Answer: About 17987520 km.";
            })
        .when(
            prompt -> prompt.contains("Question: How far is the Moon"),
            prompt ->
                prompt.contains("Observation: The average distance")
                    ? "Thought: Done.\nFinal Answer: On average 384400 km."
                    : "Thought: Look it up.\nAction: lookup[Moon]")
        .otherwise("Thought: I am not sure.\nFinal Answer: I don't know.");
  }

  private static int count(String text, String fragment) {
    return text.split(Pattern.quote(fragment), -1).length - 1;
  }

  /** Formats one candidate's table: one row per case, one column per metric, then totals. */
  static String table(String candidate, List<Score> scores) {
    var out = new StringBuilder();
    out.append("Candidate: ").append(candidate).append('\n');
    out.append(
        String.format(
            Locale.ROOT,
            "%-8s %-6s %-9s %-10s %-10s %-10s %-7s%n",
            "case",
            "exact",
            "in-order",
            "any-order",
            "redundant",
            "forbidden",
            "answer"));
    for (Score s : scores) {
      out.append(
          String.format(
              Locale.ROOT,
              "%-8s %-6s %-9s %-10s %-10d %-10d %-7s%n",
              s.caseId(),
              yesNo(s.exact()),
              yesNo(s.inOrder()),
              yesNo(s.anyOrder()),
              s.redundant(),
              s.forbidden(),
              s.error() ? "error" : s.answerPass() ? "pass" : "FAIL"));
    }
    int n = scores.size();
    out.append(
        String.format(
            Locale.ROOT,
            "%-8s %-6s %-9s %-10s %-10d %-10d %-7s%n",
            "total",
            countOf(scores, s -> !s.error() && s.exact()) + "/" + n,
            countOf(scores, s -> !s.error() && s.inOrder()) + "/" + n,
            countOf(scores, s -> !s.error() && s.anyOrder()) + "/" + n,
            scores.stream().mapToInt(Score::redundant).sum(),
            scores.stream().mapToInt(Score::forbidden).sum(),
            countOf(scores, Score::answerPass) + "/" + n));
    return out.toString();
  }

  private static String yesNo(boolean b) {
    return b ? "yes" : "no";
  }

  private static long countOf(List<Score> scores, Predicate<Score> test) {
    return scores.stream().filter(test).count();
  }

  /** The cases whose answer passed while the trajectory failed: what answer-only evals miss. */
  static List<String> hiddenFailures(List<Score> scores) {
    return scores.stream()
        .filter(s -> s.answerPass() && !s.trajectoryPass())
        .map(Score::caseId)
        .toList();
  }

  /**
   * Scores both candidates on the golden set. With {@code LLM_BACKEND=ollama}, both candidates are
   * the same real model, so the two tables show its run-to-run variation instead.
   */
  public static void main(String[] args) throws GraphStateException {
    var candidates = new LinkedHashMap<String, Function<String, String>>();
    candidates.put("careful", LlmProvider.resolve(careful()));
    candidates.put("sloppy", LlmProvider.resolve(sloppy()));
    for (var entry : candidates.entrySet()) {
      var scores = evaluate(entry.getValue(), GOLDEN);
      System.out.print(table(entry.getKey(), scores));
      var hidden = hiddenFailures(scores);
      System.out.println(
          hidden.isEmpty()
              ? "Every passing answer also took a clean path."
              : "Answer passed but trajectory failed: " + String.join(", ", hidden));
      System.out.println();
    }
  }
}
