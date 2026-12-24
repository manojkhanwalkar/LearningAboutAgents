package com.learning.agents.harness.core;

/**
 * What a tool throws when it ran out of time. The harness never measures time itself: a handler (or
 * a wrapper around a call to a slow service, which owns the real timeout) throws this, and {@link
 * RecoveringLoop} reacts. Tests and fault injection throw it directly, so no test ever sleeps.
 *
 * <p>A timeout means the outcome is <em>unknown</em>: the work may have finished on the other side.
 */
public final class ToolTimeoutException extends Exception {

  private static final long serialVersionUID = 1L;

  /** Creates a timeout with a short, code-authored message. */
  public ToolTimeoutException(String message) {
    super(message);
  }
}
