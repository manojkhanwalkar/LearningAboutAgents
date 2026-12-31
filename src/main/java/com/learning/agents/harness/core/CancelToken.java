package com.learning.agents.harness.core;

import java.util.concurrent.TimeUnit;

/**
 * What a tool reads to learn that it should stop: the user interrupted the run, or the loop gave up
 * on this call because it ran past its time limit (chapter 81). Each call has its own token. It is
 * cooperative: nothing is forced on a tool, so a tool that wants to stop early checks {@link
 * #isCancelled()} at least once every check interval, or waits with {@link #awaitCancelled}, and
 * returns {@link SteerTool.ToolOutput#cancelled}. A tool that never checks is abandoned after a
 * hard deadline (see {@link SteeringLoop}).
 *
 * <p>The token reads the state of the run's {@link Steering} and its own call's time-out, never the
 * interrupt flag of the thread that happens to call it: tools run on a pool thread, and that
 * thread's flag says nothing about the person's request or about the caller. The caller thread's
 * flag is read through the thread object the run recorded.
 */
public final class CancelToken {

  private final Steering steering;
  private volatile boolean timedOut;

  CancelToken(Steering steering) {
    this.steering = steering;
  }

  /** Marks this call as given up on; the loop calls it before it cancels the future. */
  void timeOut() {
    timedOut = true;
  }

  /**
   * Returns whether this call should stop: it timed out, or the run was interrupted, by {@link
   * Steering#interrupt()} or by its caller.
   */
  public boolean isCancelled() {
    return timedOut || steering.isInterrupted();
  }

  /**
   * Waits up to {@code millis} to be cancelled and returns whether that happened. Returns at once
   * when already cancelled. If the waiting thread is itself interrupted, its flag is set again and
   * the method returns the current answer.
   */
  public boolean awaitCancelled(long millis) {
    if (isCancelled()) {
      return true;
    }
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
