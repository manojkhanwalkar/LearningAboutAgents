package com.learning.agents.reasoning;

import static org.bsc.langgraph4j.StateGraph.END;
import static org.bsc.langgraph4j.StateGraph.START;
import static org.bsc.langgraph4j.action.AsyncEdgeAction.edge_async;
import static org.bsc.langgraph4j.action.AsyncNodeAction.node_async;

import com.learning.agents.llm.LlmProvider;
import com.learning.agents.llm.PromptText;
import com.learning.agents.llm.Replies;
import com.learning.agents.llm.ScriptedLlm;
import com.learning.agents.llm.TextLists;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import org.bsc.langgraph4j.CompiledGraph;
import org.bsc.langgraph4j.GraphInput;
import org.bsc.langgraph4j.GraphStateException;
import org.bsc.langgraph4j.RunnableConfig;
import org.bsc.langgraph4j.StateGraph;

/**
 * Plan-and-execute with replanning: a planner writes a step-by-step plan, an executor does
 * <em>one</em> step, and a replanner looks at what that step revealed and rewrites the rest of the
 * plan, or declares the goal met with {@code FINAL:}. Unlike {@code
 * graph.OrchestratorWorkersGraph}, which plans once, the plan here changes as the agent learns.
 * {@link #MAX_STEPS} caps the run, and a {@code finish} node always writes an answer from what was
 * done.
 *
 * <pre>
 *   START → planner → executor → replanner ─┬─ FINAL: answer ─────────────→ END
 *                        ↑                  ├─ new plan → executor
 *                        └──────────────────┘
 *                                           └─ plan empty / step limit → finish → END
 * </pre>
 */
public class PlanExecuteGraph {

  static final int MAX_STEPS = 6;
  static final int MAX_PLAN_STEPS = 5;

  /**
   * Builds the graph around a pluggable LLM so it can be tested without Ollama.
   *
   * @param llm maps a prompt to a model reply
   */
  public static CompiledGraph<PlanExecuteState> build(Function<String, String> llm)
      throws GraphStateException {
    return new StateGraph<>(PlanExecuteState.SCHEMA, PlanExecuteState::new)
        .addNode(
            "planner",
            node_async(state -> {
              List<String> plan =
                  TextLists.items(
                      llm.apply(
                          String.format(
                              Locale.ROOT,
                              """
                              You are a planner. Write a short numbered plan (at most %d steps) to reach the goal.
                              Goal: %s\
                              """,
                              MAX_PLAN_STEPS,
                              tagged(state.goal()))),
                      MAX_PLAN_STEPS);
              return planUpdate(plan);
            }))
        .addNode(
            "executor",
            node_async(state -> {
              String step = state.plan().getFirst();
              String result =
                  llm.apply(
                          """
                          You are an executor. Do exactly this one step and report the result in one sentence.
                          Goal: %s
                          Done so far:
                          %s
                          Step: %s\
                          """
                              .formatted(tagged(state.goal()), done(state), step))
                      .strip();
              return Map.of(
                  PlanExecuteState.PAST_STEPS,
                  step + " → " + result,
                  PlanExecuteState.STEPS,
                  state.steps() + 1);
            }))
        .addNode(
            "replanner",
            node_async(state -> {
              String reply =
                  llm.apply(
                      """
                      You are a replanner. Given the goal, the steps done and the old plan, either
                      reply "FINAL: <answer>" if the goal is met, or write the updated numbered list of REMAINING steps.
                      Goal: %s
                      Done so far:
                      %s
                      Old remaining plan: %s\
                      """
                          .formatted(
                              tagged(state.goal()),
                              done(state),
                              String.join(" | ", state.plan().subList(1, state.plan().size()))));
              // FINAL: may follow a sentence of preamble; the answer runs to the end of the reply.
              var finalAnswer = Replies.after(reply, "FINAL:");
              if (finalAnswer.isPresent()) {
                return Map.of(
                    PlanExecuteState.ANSWER, finalAnswer.get(), PlanExecuteState.PLAN, List.of());
              }
              return planUpdate(TextLists.items(reply, MAX_PLAN_STEPS));
            }))
        .addNode(
            "finish",
            node_async(state ->
                Map.of(
                    PlanExecuteState.ANSWER,
                    llm.apply(
                            """
                            Summarise what was achieved towards the goal and what is still open, in two sentences.
                            Goal: %s
                            Done so far:
                            %s\
                            """
                                .formatted(tagged(state.goal()), done(state)))
                        .strip())))
        .addEdge(START, "planner")
        .addConditionalEdges(
            "planner",
            edge_async(state -> state.plan().isEmpty() ? "finish" : "executor"),
            Map.of("executor", "executor", "finish", "finish"))
        .addEdge("executor", "replanner")
        .addConditionalEdges(
            "replanner",
            edge_async(PlanExecuteGraph::afterReplan),
            Map.of("done", END, "executor", "executor", "finish", "finish"))
        .addEdge("finish", END)
        .compile();
  }

  /**
   * Routes after replanning: done on an answer, otherwise finish on an empty plan or at the step
   * cap, else execute.
   */
  static String afterReplan(PlanExecuteState state) {
    if (state.answer().isPresent()) {
      return "done";
    }
    return state.plan().isEmpty() || state.steps() >= MAX_STEPS ? "finish" : "executor";
  }

  /**
   * Sets the new plan, and records it in the history only if it has steps (an empty plan isn't a
   * version).
   */
  private static Map<String, Object> planUpdate(List<String> plan) {
    return plan.isEmpty()
        ? Map.of(PlanExecuteState.PLAN, plan)
        : Map.of(
            PlanExecuteState.PLAN, plan, PlanExecuteState.PLAN_HISTORY, String.join(" | ", plan));
  }

  /**
   * The user's goal fenced as data: it reaches every prompt, so it must not be able to pose as
   * instructions.
   */
  static String tagged(String goal) {
    return "<goal>" + PromptText.escape(goal) + "</goal>";
  }

  private static String done(PlanExecuteState state) {
    return state.pastSteps().isEmpty() ? "(nothing yet)" : String.join("\n", state.pastSteps());
  }

  /**
   * Canned replies: the first step reveals a dietary need, and the replanner changes the plan
   * because of it.
   */
  static ScriptedLlm placeholder() {
    return ScriptedLlm.create()
        .when(
            "You are a planner",
            """
            1. Ask the team about dietary needs
            2. Book a table at Steak Corner for 8
            3. Send the calendar invite\
            """)
        .when(
            p -> p.startsWith("You are a replanner") && p.contains("Invite sent"),
            p ->
                "FINAL: Lunch for 8 is booked at Green Fork on Friday at 12:30, and the invite is"
                    + " out.")
        .when(
            p -> p.startsWith("You are a replanner") && p.contains("Booked Green Fork"),
            p -> "1. Send the calendar invite for Green Fork, Friday 12:30")
        .when(
            p -> p.startsWith("You are a replanner") && p.contains("vegan"),
            p ->
                "1. Book Green Fork (good vegan options) for 8 on Friday at 12:30\n"
                    + "2. Send the calendar invite")
        .when(
            p -> p.startsWith("You are an executor") && p.contains("Step: Ask the team"),
            p -> "Two of the eight people are vegan.")
        .when(
            p -> p.startsWith("You are an executor") && p.contains("Step: Book Green Fork"),
            p -> "Booked Green Fork for 8 on Friday at 12:30.")
        .when(
            p ->
                p.startsWith("You are an executor") && p.contains("Step: Send the calendar invite"),
            p -> "Invite sent to all 8 people.")
        .otherwise("Partly done; see the steps above.");
  }

  /**
   * Runs plan-and-execute on a goal from {@code args} (or a default) and prints every plan version,
   * the steps and the answer.
   */
  public static void main(String[] args) throws Exception {
    String goal =
        args.length > 0
            ? String.join(" ", args)
            : "Organise a team lunch for 8 people this Friday.";

    PlanExecuteState result =
        build(LlmProvider.resolve(placeholder()))
            .invoke(
                GraphInput.args(Map.of(PlanExecuteState.GOAL, goal)),
                RunnableConfig.builder().build())
            .orElseThrow();

    System.out.println("Goal: " + goal);
    for (int i = 0; i < result.planHistory().size(); i++) {
      System.out.printf("Plan v%d: %s%n", i + 1, result.planHistory().get(i));
    }
    System.out.println("\nExecuted:");
    result.pastSteps().forEach(step -> System.out.println("  " + step));
    System.out.println(
        "\nAnswer after " + result.steps() + " step(s): " + result.answer().orElse("(none)"));
  }
}
