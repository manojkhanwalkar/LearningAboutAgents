package com.learning.agents.graph;

import static org.bsc.langgraph4j.StateGraph.END;
import static org.bsc.langgraph4j.StateGraph.START;
import static org.bsc.langgraph4j.action.AsyncEdgeAction.edge_async;
import static org.bsc.langgraph4j.action.AsyncNodeAction.node_async;

import com.learning.agents.OllamaConfig;
import com.learning.agents.graph.ReActTools.ReActTool;
import dev.langchain4j.model.chat.ChatModel;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.bsc.langgraph4j.CompiledGraph;
import org.bsc.langgraph4j.GraphInput;
import org.bsc.langgraph4j.GraphStateException;
import org.bsc.langgraph4j.RunnableConfig;
import org.bsc.langgraph4j.StateGraph;

/**
 * The ReAct pattern (Reason + Act, Yao et al. 2022) with every step out in the open: the model
 * writes a {@code Thought} and an {@code Action: tool[input]} as plain text, the graph runs the
 * tool and appends an {@code Observation}, and the loop repeats until the model writes a {@code
 * Final Answer} or {@link #MAX_STEPS} is reached. Unlike {@code tools.ToolCallingAgent}, which uses
 * native tool calls, nothing here is hidden inside the framework, so you can see exactly what the
 * model is shown on each step.
 *
 * <pre>
 *   START → reason ─┬─ Final Answer / step limit → END
 *              ↑    │
 *              │    └─ Action → act
 *              └──── Observation ──┘
 * </pre>
 */
public class ReActAgentGraph {

  static final int MAX_STEPS = 6;

  /**
   * No {@code \s*} around the lazy group (it is stripped instead), which would make a long
   * whitespace run quadratic.
   */
  private static final Pattern THOUGHT =
      Pattern.compile("Thought:(.*?)(?=Action:|Final Answer:|$)", Pattern.DOTALL);

  private static final Pattern ACTION =
      Pattern.compile("Action:\\s*(\\w+)\\s*\\[(.*?)]", Pattern.DOTALL);
  private static final Pattern FINAL_ANSWER =
      Pattern.compile("Final Answer:\\s*(.*)", Pattern.DOTALL);

  /**
   * One parsed model reply: a final answer, or an action to run (blank when the reply had no
   * readable action).
   */
  sealed interface Step {
    String thought();

    /** The model is done: its last thought and the answer. */
    record FinalAnswer(String thought, String answer) implements Step {}

    /** The model wants a tool run: its thought, the tool name and the tool input. */
    record Action(String thought, String tool, String input) implements Step {}
  }

  /** Builds the graph with the {@linkplain ReActTools#defaults() default tools}. */
  public static CompiledGraph<ReActState> build(Function<String, String> llm)
      throws GraphStateException {
    return build(llm, ReActTools.defaults());
  }

  /**
   * Builds the graph around a pluggable LLM and tool set so it can be tested without Ollama.
   *
   * @param llm maps a prompt to a model reply
   * @param tools the actions the model may take
   */
  public static CompiledGraph<ReActState> build(Function<String, String> llm, List<ReActTool> tools)
      throws GraphStateException {
    Map<String, ReActTool> byName =
        tools.stream().collect(Collectors.toMap(ReActTool::name, Function.identity()));

    return new StateGraph<>(ReActState.SCHEMA, ReActState::new)
        // Reason: show the model the question plus the transcript so far, and parse its next step.
        .addNode(
            "reason",
            node_async(state -> {
              String reply = truncateAtObservation(llm.apply(prompt(state, tools)));
              int steps = state.steps() + 1;
              return switch (parse(reply, actionsRun(state.transcript()))) {
                case Step.FinalAnswer(_, var answer) ->
                    Map.of(
                        ReActState.TRANSCRIPT, reply,
                        ReActState.ANSWER, answer,
                        ReActState.STEPS, steps);
                case Step.Action(_, var tool, var input) ->
                    Map.of(
                        ReActState.TRANSCRIPT, reply,
                        ReActState.ACTION, tool,
                        ReActState.ACTION_INPUT, input,
                        ReActState.STEPS, steps);
              };
            }))
        // Act: run the chosen tool and record what it returned as an Observation.
        .addNode(
            "act",
            node_async(state -> {
              ReActTool tool = byName.get(state.action());
              String observation =
                  tool == null
                      ? ("Invalid action. Reply with 'Action: <tool>[<input>]' using one of: %s, "
                              + "or give a 'Final Answer:'.")
                          .formatted(String.join(", ", byName.keySet()))
                      : tool.fn().apply(state.actionInput());
              return Map.of(ReActState.TRANSCRIPT, "Observation: " + observation);
            }))
        .addEdge(START, "reason")
        .addConditionalEdges(
            "reason", edge_async(ReActAgentGraph::route), Map.of("act", "act", "finish", END))
        .addEdge("act", "reason")
        .compile();
  }

  static String route(ReActState state) {
    return state.answer().isPresent() || state.steps() >= MAX_STEPS ? "finish" : "act";
  }

  /**
   * Builds the model prompt: the tool list, the required reply format, the question and the
   * transcript so far.
   */
  static String prompt(ReActState state, List<ReActTool> tools) {
    String toolList =
        tools.stream()
            .map(t -> "- %s: %s".formatted(t.name(), t.description()))
            .collect(Collectors.joining("\n"));
    return String.format(
        Locale.ROOT,
        """
        Answer the question by reasoning step by step and using tools.
        Available tools:
        %s

        On each turn reply with exactly ONE step in this format:
        Thought: <what you know so far and what to do next>
        Action: <tool>[<input>]

        When you have enough information, reply instead with:
        Thought: <your final reasoning>
        Final Answer: <the answer>

        Never write an Observation yourself; it will be given to you after each Action.

        Question: %s
        %s\
        """,
        toolList,
        state.question(),
        String.join("\n", state.transcript()));
  }

  /**
   * Models often keep going and invent their own Observation; everything from there on is
   * discarded.
   */
  static String truncateAtObservation(String reply) {
    int i = reply.indexOf("Observation:");
    return (i >= 0 ? reply.substring(0, i) : reply).strip();
  }

  /** {@link #parse(String, Set)} for a reply before which no action has run. */
  static Step parse(String reply) {
    return parse(reply, Set.of());
  }

  /**
   * Parses a model reply into a {@link Step}. Whichever of the action and the final answer comes
   * first wins, because an answer written after an action is invented. An {@code Action:} in the
   * middle of a line with text after it is only a mention, and an action already run, restated with
   * a final answer, leaves the answer. A reply with neither becomes an action with a blank tool.
   *
   * @param ran the actions run so far, each a tool and its input
   */
  private static Step parse(String reply, Set<List<String>> ran) {
    var thought = THOUGHT.matcher(reply);
    String t = thought.find() ? thought.group(1).strip() : "";
    var answer = FINAL_ANSWER.matcher(reply);
    var action = ACTION.matcher(reply);
    boolean answers = answer.find();
    while (action.find()) {
      var call = List.of(action.group(1).strip(), action.group(2).strip());
      if (answers && action.start() < answer.start()) {
        if (isMention(reply, action.start(), action.end())) {
          continue;
        }
        if (ran.contains(call)) {
          break;
        }
      } else if (answers) {
        break;
      }
      return new Step.Action(t, call.get(0), call.get(1));
    }
    if (answers) {
      return new Step.FinalAnswer(t, answer.group(1).strip());
    }
    return new Step.Action(t, "", ""); // no readable action: the act node answers "Invalid action"
  }

  /** Whether {@code reply} has words both before and after the match on its line. */
  private static boolean isMention(String reply, int start, int end) {
    int lineStart = reply.lastIndexOf('\n', start) + 1;
    int lineEnd = reply.indexOf('\n', end);
    return reply.substring(lineStart, start).chars().anyMatch(Character::isLetterOrDigit)
        && reply
            .substring(end, lineEnd < 0 ? reply.length() : lineEnd)
            .chars()
            .anyMatch(Character::isLetterOrDigit);
  }

  /** The actions of the earlier replies in the transcript. */
  private static Set<List<String>> actionsRun(List<String> transcript) {
    var ran = new HashSet<List<String>>();
    for (String entry : transcript) {
      if (!entry.startsWith("Observation:")
          && parse(entry) instanceof Step.Action(_, var t, var in)) {
        ran.add(List.of(t, in));
      }
    }
    return ran;
  }

  /**
   * Runs the ReAct agent against Ollama on a question from {@code args} (or a default) and prints
   * the reasoning transcript and answer.
   */
  public static void main(String[] args) throws Exception {
    ChatModel model = OllamaConfig.chatModel();
    String question =
        args.length > 0
            ? String.join(" ", args)
            : "How many times taller is the Burj Khalifa than the Eiffel Tower?";

    ReActState result =
        build(model::chat)
            .invoke(
                GraphInput.args(Map.of(ReActState.QUESTION, question)),
                RunnableConfig.builder().build())
            .orElseThrow();

    System.out.println("Question: " + question);
    System.out.println();
    result.transcript().forEach(entry -> System.out.println(entry + "\n"));
    System.out.println(
        result
            .answer()
            .map(a -> "Answer after " + result.steps() + " reasoning step(s): " + a)
            .orElse("No final answer within " + MAX_STEPS + " steps."));
  }
}
