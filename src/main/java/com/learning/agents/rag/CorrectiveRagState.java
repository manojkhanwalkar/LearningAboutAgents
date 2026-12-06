package com.learning.agents.rag;

import com.learning.agents.rag.VectorRetriever.Chunk;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.bsc.langgraph4j.state.AgentState;
import org.bsc.langgraph4j.state.Channel;
import org.bsc.langgraph4j.state.Channels;

/** State shared by the nodes of {@link CorrectiveRagGraph}. */
public class CorrectiveRagState extends AgentState {

  public static final String QUESTION = "question";
  public static final String QUERY = "query";
  public static final String RETRIEVED = "retrieved";
  public static final String RELEVANT = "relevant";
  public static final String REWRITES = "rewrites";
  public static final String ANSWER = "answer";
  public static final String LOG = "log";

  /**
   * {@code log} accumulates one line per step (duplicates kept, since a retry can repeat a step);
   * others are overwritten.
   */
  public static final Map<String, Channel<?>> SCHEMA =
      Map.of(LOG, Channels.appenderWithDuplicate(ArrayList::new));

  /**
   * Wraps the values of a graph run.
   *
   * @param initData the initial key-value pairs
   */
  public CorrectiveRagState(Map<String, Object> initData) {
    super(initData);
  }

  /** Returns the question; it must be set. */
  public String question() {
    return this.<String>value(QUESTION).orElseThrow();
  }

  /** The search query in use: the question itself at first, then each rewrite. */
  public String query() {
    return this.<String>value(QUERY).orElseGet(this::question);
  }

  /** What the latest search returned, before grading. */
  public List<Chunk> retrieved() {
    return this.<List<Chunk>>value(RETRIEVED).orElse(List.of());
  }

  /** The retrieved chunks the grader judged relevant. */
  public List<Chunk> relevant() {
    return this.<List<Chunk>>value(RELEVANT).orElse(List.of());
  }

  /** Returns the rewrites, or 0 when unset. */
  public int rewrites() {
    return this.<Integer>value(REWRITES).orElse(0);
  }

  /** Returns the answer, if set. */
  public Optional<String> answer() {
    return value(ANSWER);
  }

  /** Returns the log, or an empty list when unset. */
  public List<String> log() {
    return this.<List<String>>value(LOG).orElse(List.of());
  }
}
