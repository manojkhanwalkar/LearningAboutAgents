package com.learning.agents.rag.agentic;

import com.learning.agents.rag.MultiHopState;
import java.io.Serializable;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.bsc.langgraph4j.state.Channel;
import org.bsc.langgraph4j.state.Channels;

/**
 * State of {@link AdaptiveRagGraph}. It extends {@link MultiHopState} so the multi-hop graph can
 * run inside it as a subgraph; the multi-hop keys ({@code question}, {@code hops}, {@code answer}
 * and the rest) are shared.
 */
public class AdaptiveState extends MultiHopState {

  public static final String ROUTE = "route";
  public static final String TRAIL = "trail";
  public static final String ESCALATIONS = "escalations";
  public static final String SOURCES = "sources";
  public static final String VERIFIED = "verified";

  /**
   * One piece of context an answer was built from: a document or a web page.
   *
   * @param id the document or page id
   * @param text its text, as the judge sees it
   */
  public record Source(String id, String text) implements Serializable {}

  /**
   * The multi-hop channels plus {@code trail}, which keeps every route visited in order (a route
   * may in principle repeat, so duplicates are kept).
   */
  public static final Map<String, Channel<?>> SCHEMA = schema();

  private static Map<String, Channel<?>> schema() {
    var all = new HashMap<String, Channel<?>>(MultiHopState.SCHEMA);
    all.put(TRAIL, Channels.appenderWithDuplicate(ArrayList::new));
    return Map.copyOf(all);
  }

  /**
   * Wraps the values of a graph run.
   *
   * @param initData the initial key-value pairs
   */
  public AdaptiveState(Map<String, Object> initData) {
    super(initData);
  }

  /** The route being run now. */
  public String route() {
    return this.<String>value(ROUTE).orElse(AdaptiveRagGraph.SIMPLE);
  }

  /** Every route run, oldest first. */
  public List<String> trail() {
    return this.<List<String>>value(TRAIL).orElse(List.of());
  }

  /** How many times the run has escalated to a stronger route. */
  public int escalations() {
    return this.<Integer>value(ESCALATIONS).orElse(0);
  }

  /** The context of the latest single-shot or web answer. */
  public List<Source> sources() {
    return this.<List<Source>>value(SOURCES).orElse(List.of());
  }

  /** Whether the check passed. A run that has not been checked is not verified. */
  public boolean verified() {
    return this.<Boolean>value(VERIFIED).orElse(false);
  }
}
