package com.learning.agents.langgraph;

import java.util.Map;
import java.util.Optional;
import org.bsc.langgraph4j.state.AgentState;
import org.bsc.langgraph4j.state.Channel;

/** State shared by the nodes of {@link StreamingAgent}. */
public class StreamingState extends AgentState {

  public static final String QUESTION = "question";
  public static final String KEY_POINTS = "keyPoints";
  public static final String ANSWER = "answer";

  /** Every key is overwritten, so no channels are needed. */
  public static final Map<String, Channel<?>> SCHEMA = Map.of();

  /**
   * Wraps the values of a graph run.
   *
   * @param initData the initial key-value pairs
   */
  public StreamingState(Map<String, Object> initData) {
    super(initData);
  }

  /** Returns the question; it must be set. */
  public String question() {
    return this.<String>value(QUESTION).orElseThrow();
  }

  /** Returns the key points, or "" when unset. */
  public String keyPoints() {
    return this.<String>value(KEY_POINTS).orElse("");
  }

  /** Returns the answer, if set. */
  public Optional<String> answer() {
    return value(ANSWER);
  }
}
