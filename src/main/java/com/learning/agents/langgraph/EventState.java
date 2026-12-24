package com.learning.agents.langgraph;

import java.util.Map;
import org.bsc.langgraph4j.state.AgentState;
import org.bsc.langgraph4j.state.Channel;

/**
 * State of {@link EventDrivenAgent}: one key holding the whole serializable {@link
 * EventDrivenAgent.World}, which every node copies, changes and returns.
 */
public class EventState extends AgentState {

  public static final String WORLD = "world";

  /** The world is overwritten by each node; no key accumulates. */
  public static final Map<String, Channel<?>> SCHEMA = Map.of();

  /**
   * Wraps the values of a graph run.
   *
   * @param initData the initial key-value pairs
   */
  public EventState(Map<String, Object> initData) {
    super(initData);
  }

  /** The agent's world; it must be set. */
  public EventDrivenAgent.World world() {
    return this.<EventDrivenAgent.World>value(WORLD).orElseThrow();
  }
}
