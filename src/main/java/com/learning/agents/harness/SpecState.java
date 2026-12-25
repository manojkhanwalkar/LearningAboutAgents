package com.learning.agents.harness;

import com.learning.agents.harness.SpecDrivenAgent.Criterion;
import com.learning.agents.harness.SpecDrivenAgent.Evidence;
import com.learning.agents.harness.SpecDrivenAgent.TaskItem;
import com.learning.agents.harness.SpecDrivenAgent.TaskResult;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.bsc.langgraph4j.state.AgentState;
import org.bsc.langgraph4j.state.Channel;
import org.bsc.langgraph4j.state.Channels;

/**
 * State shared by the nodes of the {@link SpecDrivenAgent} graph (chapter 86). Every value is
 * {@link java.io.Serializable} (strings, numbers and records of them), because LangGraph4j copies
 * state between nodes with Java serialization. {@code evidence} and {@code events} accumulate
 * (duplicates kept: two tasks may record the same evidence text); every other key is overwritten.
 */
public class SpecState extends AgentState {

  /** The task, as the user wrote it. */
  public static final String REQUEST = "request";

  /** The accepted criteria of the current spec attempt. */
  public static final String CRITERIA = "criteria";

  /** Whether the latest specify reply was accepted by the parser. */
  public static final String SPEC_OK = "specOk";

  /** The fixed message for the last parser rejection, empty after an accepted reply. */
  public static final String HARNESS_NOTE = "harnessNote";

  /** The human's decision: {@code APPROVE} or {@code REJECT:notes}; empty means no decision. */
  public static final String DECISION = "decision";

  /** The cleaned, capped notes of the last human rejection. */
  public static final String NOTES = "notes";

  /** Rejections so far (parser and human together). */
  public static final String REJECTIONS = "rejections";

  /** Specify replies so far. */
  public static final String ATTEMPTS = "attempts";

  /** Human decisions so far. */
  public static final String ASKS = "asks";

  /** Whether the human approved the current spec. */
  public static final String APPROVED = "approved";

  /** The plan text. */
  public static final String PLAN = "plan";

  /** The parsed tasks. */
  public static final String TASKS = "tasks";

  /** One result per task, in order. */
  public static final String RESULTS = "results";

  /** One row per piece of evidence the harness recorded. */
  public static final String EVIDENCE = "evidence";

  /** The run status name, see {@code SpecDrivenAgent.Outcome}. */
  public static final String STATUS = "status";

  /** The fixed reason for a non-DONE status. */
  public static final String REASON = "reason";

  /** One line per phase, sizes and counts only. */
  public static final String EVENTS = "events";

  /** {@code evidence} and {@code events} accumulate, duplicates kept. */
  public static final Map<String, Channel<?>> SCHEMA =
      Map.of(
          EVIDENCE, Channels.appenderWithDuplicate(ArrayList::new),
          EVENTS, Channels.appenderWithDuplicate(ArrayList::new));

  /**
   * Wraps the values of a graph run.
   *
   * @param initData the initial key-value pairs
   */
  public SpecState(Map<String, Object> initData) {
    super(initData);
  }

  /** Returns the request; it must be set. */
  public String request() {
    return this.<String>value(REQUEST).orElseThrow();
  }

  /** The current criteria, empty before the first accepted spec. */
  public List<Criterion> criteria() {
    return this.<List<Criterion>>value(CRITERIA).orElse(List.of());
  }

  /** Whether the latest spec was accepted by the parser. */
  public boolean specOk() {
    return this.<Boolean>value(SPEC_OK).orElse(false);
  }

  /** The fixed parser message, or an empty string. */
  public String harnessNote() {
    return this.<String>value(HARNESS_NOTE).orElse("");
  }

  /** The human decision text; empty when none was recorded. */
  public String decision() {
    return this.<String>value(DECISION).orElse("");
  }

  /** The human's notes of the last rejection, cleaned and capped. */
  public String notes() {
    return this.<String>value(NOTES).orElse("");
  }

  /** Rejections so far. */
  public int rejections() {
    return this.<Integer>value(REJECTIONS).orElse(0);
  }

  /** Specify replies so far. */
  public int attempts() {
    return this.<Integer>value(ATTEMPTS).orElse(0);
  }

  /** Human decisions so far. */
  public int asks() {
    return this.<Integer>value(ASKS).orElse(0);
  }

  /** Whether the human approved; {@code false} until someone does, so nothing auto-approves. */
  public boolean approved() {
    return this.<Boolean>value(APPROVED).orElse(false);
  }

  /** The plan text, or an empty string. */
  public String plan() {
    return this.<String>value(PLAN).orElse("");
  }

  /** The tasks, empty before the tasks phase. */
  public List<TaskItem> tasks() {
    return this.<List<TaskItem>>value(TASKS).orElse(List.of());
  }

  /** The task results, empty before the implement phase. */
  public List<TaskResult> results() {
    return this.<List<TaskResult>>value(RESULTS).orElse(List.of());
  }

  /** All evidence recorded so far. */
  public List<Evidence> evidence() {
    return this.<List<Evidence>>value(EVIDENCE).orElse(List.of());
  }

  /** The run status name; {@code RUNNING} until a phase ends the run. */
  public String status() {
    return this.<String>value(STATUS).orElse("RUNNING");
  }

  /** The fixed reason for a status other than {@code RUNNING} and {@code DONE}. */
  public String reason() {
    return this.<String>value(REASON).orElse("");
  }

  /** The phase log, one line per event. */
  public List<String> events() {
    return this.<List<String>>value(EVENTS).orElse(List.of());
  }
}
