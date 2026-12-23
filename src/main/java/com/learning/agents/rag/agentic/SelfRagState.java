package com.learning.agents.rag.agentic;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.bsc.langgraph4j.state.AgentState;
import org.bsc.langgraph4j.state.Channel;
import org.bsc.langgraph4j.state.Channels;

/** State of {@link SelfRagGraph}: the question, the evidence, the draft and the critique labels. */
public class SelfRagState extends AgentState {

  public static final String QUESTION = "question";
  public static final String QUERY = "query";
  public static final String RETRIEVE = "retrieve";
  public static final String CHUNKS = "chunks";
  public static final String ANSWER = "answer";
  public static final String VERDICTS = "verdicts";
  public static final String REVISIONS = "revisions";
  public static final String RERETRIEVALS = "reretrievals";
  public static final String USEFUL = "useful";
  public static final String TRACE = "trace";

  /**
   * One retrieved chunk that was kept.
   *
   * @param id the document id
   * @param text the chunk text, already cut to its size limit
   */
  public record Chunk(String id, String text) implements Serializable {}

  /** {@code trace} accumulates and keeps duplicates: the same label can legitimately repeat. */
  public static final Map<String, Channel<?>> SCHEMA =
      Map.of(TRACE, Channels.appenderWithDuplicate(ArrayList::new));

  /**
   * Wraps the values of a graph run.
   *
   * @param initData the initial key-value pairs
   */
  public SelfRagState(Map<String, Object> initData) {
    super(initData);
  }

  /** Returns the original question; it must be set. */
  public String question() {
    return this.<String>value(QUESTION).orElseThrow();
  }

  /** The search query: the question at first, a rewrite after a re-retrieval. */
  public String query() {
    return this.<String>value(QUERY).orElseGet(this::question);
  }

  /** Whether the run uses retrieval. */
  public boolean retrieve() {
    return this.<Boolean>value(RETRIEVE).orElse(true);
  }

  /** The chunks that passed grading. */
  public List<Chunk> chunks() {
    return this.<List<Chunk>>value(CHUNKS).orElse(List.of());
  }

  /** The current answer. */
  public String answer() {
    return this.<String>value(ANSWER).orElse("");
  }

  /** The support label ({@code full}, {@code partial} or {@code none}) of each answer sentence. */
  public List<String> verdicts() {
    return this.<List<String>>value(VERDICTS).orElse(List.of());
  }

  /** How many times the draft has been revised. */
  public int revisions() {
    return this.<Integer>value(REVISIONS).orElse(0);
  }

  /** How many times the run searched again with a rewritten query. */
  public int reretrievals() {
    return this.<Integer>value(RERETRIEVALS).orElse(0);
  }

  /** The latest usefulness score, 1 to 5, if the answer was rated. */
  public Optional<Integer> useful() {
    return value(USEFUL);
  }

  /** Every critique label in order, oldest first. */
  public List<String> trace() {
    return this.<List<String>>value(TRACE).orElse(List.of());
  }
}
