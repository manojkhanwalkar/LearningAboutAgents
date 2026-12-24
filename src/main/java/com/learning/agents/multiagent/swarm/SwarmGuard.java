package com.learning.agents.multiagent.swarm;

import java.util.List;
import java.util.Optional;

/**
 * A detector over a swarm's handoff history: given the turns so far, say whether the run should
 * stop. A guard is pure (no clock, no model, no state of its own), so it can be tested on hand-made
 * sequences and plugged into any swarm that can list who took each turn, for example once per round
 * of {@link BlackboardSwarm} with the winning specialist as the agent and a hash of the board as
 * the state.
 */
@FunctionalInterface
public interface SwarmGuard {

  /**
   * One turn: the agent that took it (or is about to) and the hash of the shared context it saw.
   *
   * @param agent the agent's name
   * @param stateHash a stable hash of the shared context at the start of the turn, see {@link
   *     SwarmGuards#stateHash}
   * @param declined whether the agent answered "not my area"; false for a turn not yet taken
   */
  record Hop(String agent, String stateHash, boolean declined) {}

  /** Why a run ended. */
  enum Stop {
    /** An agent answered. */
    DONE,
    /** The hard cap on steps was reached. */
    STEP_CAP,
    /** Two agents handed the task back and forth. */
    PING_PONG,
    /** An agent saw the same shared context twice. */
    CYCLE,
    /** Nobody took the task, so the router assigned an owner. */
    UNOWNED,
    /** The token budget was used up. */
    BUDGET,
    /** The fallback agent or the forced owner did not answer. */
    UNRESOLVED,
    /** A reply could not be read as an answer, handoff or decline. */
    INVALID,
    /** The thread was interrupted; this is not a guard firing. */
    INTERRUPTED
  }

  /** What to do after a guard stops the run. */
  enum Escalation {
    /** End the run. */
    NONE,
    /** Ask the fallback agent once; it cannot hand off. */
    FALLBACK,
    /** Ask the owner chosen by the router once; it cannot decline. */
    FORCED_OWNER
  }

  /**
   * A guard's decision to stop.
   *
   * @param guard the guard's name, for the table
   * @param reason the stop reason to report
   * @param escalation what happens next
   * @param message a short explanation, never prompt or reply text
   */
  record Verdict(String guard, Stop reason, Escalation escalation, String message) {}

  /**
   * Checks the history, oldest turn first, last entry being the turn about to be taken.
   *
   * @return a verdict to stop, or empty to go on
   */
  Optional<Verdict> check(List<Hop> history);
}
