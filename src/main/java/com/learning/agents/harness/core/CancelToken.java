package com.learning.agents.harness.core;

import java.util.concurrent.TimeUnit;

/**
 * What a tool reads to learn that the user interrupted the run (chapter 81). The token is
 * cooperative: nothing is forced on a tool, so a tool that wants to stop early checks {@link
 * #isCancelled()} at least once every check interval, or waits with {@link #awaitCancelled}, and
 * returns {@link SteerTool.ToolOutput#cancelled}. A tool that never checks is abandoned after a
 * hard deadline (see {@link SteeringLoop}).
 *
 * <p>The token reads the state of the run's {@link Steering}, never the interrupt flag of the
 * thread that happens to call it: tools run on a pool thread, and that thread's flag says nothing
 * about the person's request or about the caller. The caller thread's flag is read through the
 * thread object the run recorded.
 */
public final class CancelToken {

  private final Steering steering;

  CancelToken(Steering steering) {
    this.steering = steering;
  }

  /** Returns whether the run was interrupted, by {@link Steering#interrupt()} or by its caller. */
  public boolean isCancelled() {
    return steering.isInterrupted();
  }

  /**
   * Waits up to {@code millis} for the interrupt and returns whether it came. Returns at once when
   * already cancelled. If the waiting thread is itself interrupted, its flag is set again and the
   * method returns the current answer.
   */
  public boolean awaitCancelled(long millis) {
    try {
      if (steering.awaitInterrupt(millis, TimeUnit.MILLISECONDS)) {
        return true;
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
    return isCancelled();
  }
}
