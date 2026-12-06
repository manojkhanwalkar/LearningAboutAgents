package com.learning.agents.graph;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.bsc.langgraph4j.state.AgentState;
import org.bsc.langgraph4j.state.Channel;
import org.bsc.langgraph4j.state.Channels;

/** State shared by the nodes of {@link ReActAgentGraph}. */
public class ReActState extends AgentState {

  public static final String QUESTION = "question";
  public static final String TRANSCRIPT = "transcript";
  public static final String ACTION = "action";
  public static final String ACTION_INPUT = "actionInput";
  public static final String ANSWER = "answer";
  public static final String STEPS = "steps";

  /**
   * {@code transcript} accumulates Thought/Action/Observation entries; other keys are overwritten.
   * It keeps duplicates ({@code Channels.appender} silently drops a value equal to one already in
   * the list), because a model can repeat a step and get the same Observation back, and the
   * transcript must show every step that ran.
   */
  public static final Map<String, Channel<?>> SCHEMA =
      Map.of(TRANSCRIPT, Channels.appenderWithDuplicate(ArrayList::new));

  /**
   * Wraps the values of a graph run.
   *
   * @param initData the initial key-value pairs
   */
  public ReActState(Map<String, Object> initData) {
    super(initData);
  }

  /** Returns the question; it must be set. */
  public String question() {
    return this.<String>value(QUESTION).orElseThrow();
  }

  /** Every Thought/Action and Observation so far, in order. Fed back to the model on each step. */
  public List<String> transcript() {
    return this.<List<String>>value(TRANSCRIPT).orElse(List.of());
  }

  /**
   * The tool chosen by the latest reasoning step; empty string if the model's reply could not be
   * parsed.
   */
  public String action() {
    return this.<String>value(ACTION).orElse("");
  }

  /** Returns the action input, or "" when unset. */
  public String actionInput() {
    return this.<String>value(ACTION_INPUT).orElse("");
  }

  /** Returns the answer, if set. */
  public Optional<String> answer() {
    return value(ANSWER);
  }

  /** Returns the steps, or 0 when unset. */
  public int steps() {
    return this.<Integer>value(STEPS).orElse(0);
  }
}
