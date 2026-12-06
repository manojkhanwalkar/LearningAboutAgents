package com.learning.agents.rag;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.bsc.langgraph4j.state.AgentState;
import org.bsc.langgraph4j.state.Channel;
import org.bsc.langgraph4j.state.Channels;

/** State shared by the nodes of {@link MultiHopRagGraph}. */
public class MultiHopState extends AgentState {

  public static final String QUESTION = "question";
  public static final String QUERY = "query";
  public static final String RETRIEVED = "retrieved";
  public static final String HOPS = "hops";
  public static final String DONE = "done";
  public static final String STOP_REASON = "stopReason";
  public static final String ANSWER = "answer";

  /**
   * One hop: the sub-question searched, the ids of the documents found, and the fact read from
   * them. Serializable, since LangGraph4j copies state with Java serialization.
   */
  public record Hop(String subQuestion, List<String> docIds, String fact) implements Serializable {

    /** Copies {@code docIds} into an unmodifiable (and serializable) list. */
    public Hop {
      docIds = List.copyOf(docIds);
    }
  }

  /** {@code hops} accumulates, keeping duplicates: two hops may legitimately find the same fact. */
  public static final Map<String, Channel<?>> SCHEMA =
      Map.of(HOPS, Channels.appenderWithDuplicate(ArrayList::new));

  /**
   * Wraps the values of a graph run.
   *
   * @param initData the initial key-value pairs
   */
  public MultiHopState(Map<String, Object> initData) {
    super(initData);
  }

  /** Returns the original question; it must be set. */
  public String question() {
    return this.<String>value(QUESTION).orElseThrow();
  }

  /** The sub-question to search next: the plan's first query, then each NEXT. */
  public String query() {
    return this.<String>value(QUERY).orElseGet(this::question);
  }

  /** Ids of the documents the latest search returned. */
  public List<String> retrieved() {
    return this.<List<String>>value(RETRIEVED).orElse(List.of());
  }

  /** Every hop so far, oldest first. */
  public List<Hop> hops() {
    return this.<List<Hop>>value(HOPS).orElse(List.of());
  }

  /** Whether the reader said DONE or a guard stopped the hops. */
  public boolean done() {
    return this.<Boolean>value(DONE).orElse(false);
  }

  /** Why the hops stopped, once they have. */
  public Optional<String> stopReason() {
    return value(STOP_REASON);
  }

  /** Returns the answer, if set. */
  public Optional<String> answer() {
    return value(ANSWER);
  }
}
