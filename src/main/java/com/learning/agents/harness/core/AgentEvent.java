package com.learning.agents.harness.core;

import java.util.Objects;

/**
 * One step of a run, published in order. An event holds names, numbers and sizes only, never
 * prompt, reply, argument or result text, so a trace built from events cannot leak content.
 *
 * @param seq 1-based position in the run's stream
 * @param kind what happened
 * @param turn the turn number (1-based); 0 for a run stopped before its first turn
 * @param tool the registered tool's name, or {@code null} when none applies (an unknown name from
 *     the model is never copied here)
 * @param argChars size of the arguments text the model sent, in chars
 * @param resultChars size of what the tool returned (before the cap) or of the error report
 * @param elapsedMs milliseconds since the run started, from the loop's clock
 * @param outcome how the turn ended, on {@link Kind#TOOL_RETURNED} and {@link Kind#REPLY_REJECTED};
 *     otherwise {@code null}
 * @param reason why the run ended, on {@link Kind#STOPPED}; otherwise {@code null}
 */
public record AgentEvent(
    int seq,
    Kind kind,
    int turn,
    String tool,
    int argChars,
    int resultChars,
    long elapsedMs,
    Outcome outcome,
    StopReason reason) {

  /** What an event reports. */
  public enum Kind {
    /** A turn began: the model is about to be called. */
    TURN_STARTED,
    /** A call passed validation and the tool is about to run. */
    TOOL_CALLED,
    /** A tool returned or threw. */
    TOOL_RETURNED,
    /** A reply was turned down before anything ran (unknown tool, bad arguments, bad reply). */
    REPLY_REJECTED,
    /** The run ended; {@code reason} says why. Always the last event. */
    STOPPED
  }

  /** Checks the kind is present. */
  public AgentEvent {
    Objects.requireNonNull(kind, "kind");
  }
}
