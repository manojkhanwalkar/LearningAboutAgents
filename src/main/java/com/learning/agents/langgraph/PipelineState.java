package com.learning.agents.langgraph;

import java.util.Map;
import java.util.Optional;
import org.bsc.langgraph4j.state.AgentState;
import org.bsc.langgraph4j.state.Channel;

/** State shared by the nodes of {@link DurableResumeGraph}: one string per pipeline step. */
public class PipelineState extends AgentState {

  public static final String ANNOUNCEMENT = "announcement";
  public static final String FACTS = "facts";
  public static final String SUMMARY = "summary";
  public static final String TRANSLATION = "translation";
  public static final String REVIEW = "review";
  public static final String PUBLISHED = "published";

  /** Every key is overwritten by the node that owns it; nothing accumulates. */
  public static final Map<String, Channel<?>> SCHEMA = Map.of();

  /**
   * Wraps the values of a graph run.
   *
   * @param initData the initial key-value pairs
   */
  public PipelineState(Map<String, Object> initData) {
    super(initData);
  }

  /** The text the pipeline works on; it must be set. */
  public String announcement() {
    return this.<String>value(ANNOUNCEMENT).orElseThrow();
  }

  /** The extracted facts, once the extract step ran. */
  public String facts() {
    return this.<String>value(FACTS).orElse("");
  }

  /** The summary, once the summarize step ran. */
  public String summary() {
    return this.<String>value(SUMMARY).orElse("");
  }

  /** The translation, once the translate step ran. */
  public String translation() {
    return this.<String>value(TRANSLATION).orElse("");
  }

  /** The reviewed text, once the review step ran. */
  public String review() {
    return this.<String>value(REVIEW).orElse("");
  }

  /** What publish did, once it ran. */
  public Optional<String> published() {
    return value(PUBLISHED);
  }
}
