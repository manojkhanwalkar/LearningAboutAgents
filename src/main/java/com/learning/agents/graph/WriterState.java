package com.learning.agents.graph;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.bsc.langgraph4j.state.AgentState;
import org.bsc.langgraph4j.state.Channel;
import org.bsc.langgraph4j.state.Channels;

/** State shared by the nodes of {@link WriterReviewerGraph}. */
public class WriterState extends AgentState {

  public static final String TOPIC = "topic";
  public static final String DRAFT = "draft";
  public static final String FEEDBACK = "feedback";
  public static final String REVISIONS = "revisions";
  public static final String LOG = "log";

  /**
   * {@code log} accumulates entries from every node (duplicates kept, as a reviewer may repeat its
   * feedback); other keys are overwritten.
   */
  public static final Map<String, Channel<?>> SCHEMA =
      Map.of(LOG, Channels.appenderWithDuplicate(ArrayList::new));

  /**
   * Wraps the values of a graph run.
   *
   * @param initData the initial key-value pairs
   */
  public WriterState(Map<String, Object> initData) {
    super(initData);
  }

  /** Returns the topic; it must be set. */
  public String topic() {
    return this.<String>value(TOPIC).orElseThrow();
  }

  /** Returns the draft, if set. */
  public Optional<String> draft() {
    return value(DRAFT);
  }

  /** Returns the feedback, if set. */
  public Optional<String> feedback() {
    return value(FEEDBACK);
  }

  /** Returns the revisions, or 0 when unset. */
  public int revisions() {
    return this.<Integer>value(REVISIONS).orElse(0);
  }

  /** Returns the log, or an empty list when unset. */
  public List<String> log() {
    return this.<List<String>>value(LOG).orElse(List.of());
  }
}
