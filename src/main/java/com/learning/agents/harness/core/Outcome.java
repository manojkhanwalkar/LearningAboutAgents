package com.learning.agents.harness.core;

/**
 * How one turn ended. Every started turn ends in exactly one outcome, so the outcome counts of a
 * run add up to its turn count.
 */
public enum Outcome {
  /** A tool ran and returned a result. */
  TOOL_OK,
  /** A tool ran and threw; the error was reported to the model. */
  TOOL_ERROR,
  /** The reply named a tool that is not registered; reported to the model, nothing ran. */
  UNKNOWN_TOOL,
  /** The arguments failed validation against the tool's schema; nothing ran. */
  INVALID_ARGS,
  /** The reply did not hold exactly one well-formed protocol line; nothing ran. */
  INVALID_REPLY,
  /** The turn produced the final answer. */
  FINAL,
  /** The call was the third identical one; it was not run and the run stopped. */
  NO_PROGRESS,
  /** The model call was refused by the token budget; the run stopped. */
  BUDGET,
  /** An interrupt arrived before the tool; it was not run and the run stopped. */
  INTERRUPTED
}
