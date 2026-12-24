package com.learning.agents.harness.core;

/** Why a run ended. Every run ends with exactly one, in its last event. */
public enum StopReason {
  /** The model sent a {@code FINAL:} line. */
  FINAL_ANSWER,
  /** {@link AgentLoop#MAX_TURNS} turns were used without a final answer. */
  MAX_TURNS,
  /** The model wrapper ({@code ObservedLlm}) refused a call that would pass its token budget. */
  TOKEN_BUDGET,
  /**
   * The model asked for the same call with the same arguments {@link AgentLoop#REPEAT_LIMIT} times.
   */
  NO_PROGRESS,
  /** The thread's interrupt flag was set. The loop reads it and leaves it set. */
  INTERRUPTED
}
