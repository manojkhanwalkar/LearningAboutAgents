package com.learning.agents.workflow;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.bsc.langgraph4j.state.AgentState;
import org.bsc.langgraph4j.state.Channel;
import org.bsc.langgraph4j.state.Channels;

/** The state of one onboarding process ({@link HybridWorkflow}). Every value is serializable. */
public class OnboardingState extends AgentState {

  /** The new hire's name. */
  public static final String HIRE = "hire";

  /** The new hire's email. */
  public static final String EMAIL = "email";

  /** The role description. */
  public static final String ROLE = "role";

  /** Account ids created, as {@code service=id} strings. */
  public static final String ACCOUNTS = "accounts";

  /** The equipment order id. */
  public static final String EQUIPMENT_ID = "equipmentId";

  /** When the laptop was ordered, epoch seconds. */
  public static final String ORDERED_AT = "orderedAt";

  /** Whether IT was told the laptop is late. */
  public static final String ESCALATED = "escalated";

  /** The first-week plan. */
  public static final String PLAN = "plan";

  /** Where the plan came from: {@code llm} or {@code template}. */
  public static final String PLAN_SOURCE = "planSource";

  /** The manager's decision, set from outside before the review step runs. */
  public static final String REVIEW = "review";

  /** The new hire's questions. */
  public static final String QUESTIONS = "questions";

  /** The answers, one per question. */
  public static final String ANSWERS = "answers";

  /** What the process is doing or why it stopped. */
  public static final String STATUS = "status";

  /** One row per finished step (appended, repeats kept). */
  public static final String STEPS = "steps";

  /** Status while the laptop has not shipped. */
  public static final String WAITING_LAPTOP = "waiting for the laptop";

  /** Status while the manager has not reviewed the plan. */
  public static final String WAITING_REVIEW = "waiting for the manager";

  /** Status at the end. */
  public static final String DONE = "done";

  /** The channels: steps accumulate, everything else is replaced. */
  public static final Map<String, Channel<?>> SCHEMA =
      Map.of(STEPS, Channels.appenderWithDuplicate(ArrayList::new));

  /**
   * One finished step, for the end-of-process table.
   *
   * @param step the node name
   * @param kind code, LLM, human or wait
   * @param minutes simulated minutes it took
   * @param retries retries it needed
   * @param outcome how it ended
   */
  public record Step(String step, Kind kind, long minutes, int retries, String outcome)
      implements Serializable {}

  /** What runs a step. */
  public enum Kind {
    /** Plain code. */
    CODE,
    /** A model call. */
    LLM,
    /** A person. */
    HUMAN,
    /** Waiting for something outside. */
    WAIT
  }

  /** Wraps the raw state map. */
  public OnboardingState(Map<String, Object> initData) {
    super(initData);
  }

  /** The new hire's name. */
  public String hire() {
    return this.<String>value(HIRE).orElseThrow();
  }

  /** The new hire's email. */
  public String email() {
    return this.<String>value(EMAIL).orElseThrow();
  }

  /** The role description. */
  public String role() {
    return this.<String>value(ROLE).orElse("");
  }

  /** The equipment order id, or empty. */
  public String equipmentId() {
    return this.<String>value(EQUIPMENT_ID).orElse("");
  }

  /** When the laptop was ordered, epoch seconds, or 0. */
  public long orderedAt() {
    return this.<Long>value(ORDERED_AT).orElse(0L);
  }

  /** Whether IT was told. */
  public boolean escalated() {
    return this.<Boolean>value(ESCALATED).orElse(false);
  }

  /** The plan, or empty. */
  public String plan() {
    return this.<String>value(PLAN).orElse("");
  }

  /** {@code llm} or {@code template}. */
  public String planSource() {
    return this.<String>value(PLAN_SOURCE).orElse("");
  }

  /** The manager's decision, or empty. */
  public String review() {
    return this.<String>value(REVIEW).orElse("");
  }

  /** The questions. */
  public List<String> questions() {
    return this.<List<String>>value(QUESTIONS).orElse(List.of());
  }

  /** The answers. */
  public List<String> answers() {
    return this.<List<String>>value(ANSWERS).orElse(List.of());
  }

  /** The status. */
  public String status() {
    return this.<String>value(STATUS).orElse("");
  }

  /** The step rows. */
  public List<Step> steps() {
    return this.<List<Step>>value(STEPS).orElse(List.of());
  }
}
