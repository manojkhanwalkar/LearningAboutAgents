package com.learning.agents.harness.core;

import com.learning.agents.llm.PromptText;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/**
 * The controls of one steered run (chapter 81): a thread-safe inbox for the person's messages, and
 * {@link #pause()}, {@link #resume}, {@link #interrupt()}. Any thread may call any of them at any
 * time; the loop thread is the only one that reads the inbox. A {@code Steering} serves one run
 * ({@link SteeringLoop#run}); a second run on it is refused.
 *
 * <p><b>The inbox.</b> It holds at most {@value #MAX_INBOX} messages of at most {@value
 * #MAX_MESSAGE_CHARS} chars (longer text is cut when it arrives, so memory is bounded), in arrival
 * order. The drop policy is <em>drop the newest</em>: a message that arrives when the inbox is full
 * is refused, {@link #post} returns {@code false} so the person's screen can say so, the {@code
 * dropped} counter rises, and the next prompt carries a note that messages were dropped. Nothing is
 * dropped silently. A blank message is ignored (and not counted). A message that arrives after the
 * run ended is not delivered, and is counted as undelivered; so is whatever is still in the inbox
 * when the run stops.
 *
 * <p><b>Pause, resume, interrupt.</b> {@link #pause()} only asks: the loop pauses between turns,
 * never in the middle of a tool. {@link #resume} ends the pause, with an optional instruction that
 * joins the inbox. {@link #interrupt()} cancels the tool in flight and stops the run; it also ends
 * a pause. Every call is defined in every state and none throws: each returns whether it changed
 * anything. After the run ended, all of them return {@code false}.
 *
 * <p><b>The caller's interrupt flag.</b> The thread that runs the loop is the <em>caller</em>.
 * {@link #isInterrupted()} is true after {@code interrupt()} or when the caller's own flag is set;
 * it reads that flag through the caller's {@link Thread} object, never through {@code
 * Thread.currentThread()}, because tools ask from a pool thread whose flag means nothing here.
 */
public final class Steering {

  /** The most messages the inbox holds. */
  public static final int MAX_INBOX = 20;

  /** A message is cut to this many chars when it arrives. */
  public static final int MAX_MESSAGE_CHARS = 500;

  /**
   * The counters of a run's inbox.
   *
   * @param posted messages accepted into the inbox
   * @param delivered messages the loop took from the inbox and put in a prompt
   * @param dropped messages refused because the inbox was full
   * @param undelivered messages accepted or sent after the last prompt that were never delivered
   */
  public record Stats(int posted, int delivered, int dropped, int undelivered) {}

  /** What one drain of the inbox returned. */
  record Drain(List<String> messages, int dropped) {}

  /** How a pause ended. */
  enum PauseEnd {
    RESUMED,
    INTERRUPTED,
    TIMED_OUT
  }

  private final Object lock = new Object();
  private final ArrayDeque<String> inbox = new ArrayDeque<>();
  private final CountDownLatch interrupted = new CountDownLatch(1);
  private final CancelToken token = new CancelToken(this);
  private int posted;
  private int delivered;
  private int dropped;
  private int droppedUntold;
  private int undelivered;
  private boolean pauseRequested;
  private boolean paused;
  private boolean started;
  private boolean finished;
  private volatile Thread caller;

  /** Creates the controls of one run. */
  public Steering() {}

  /**
   * Puts a message in the inbox. Callable from any thread.
   *
   * @param text what the person wrote; untrusted
   * @return {@code true} when it is in the inbox; {@code false} when it was blank, or refused
   *     because the inbox is full (counted as dropped), or because the run has ended (counted as
   *     undelivered)
   */
  public boolean post(String text) {
    synchronized (lock) {
      return postLocked(text);
    }
  }

  private boolean postLocked(String text) {
    if (text == null || text.isBlank()) {
      return false;
    }
    if (finished) {
      undelivered++;
      return false;
    }
    if (inbox.size() >= MAX_INBOX) {
      dropped++;
      droppedUntold++;
      return false;
    }
    inbox.addLast(PromptText.truncate(text, MAX_MESSAGE_CHARS));
    posted++;
    return true;
  }

  /**
   * Asks the loop to pause before its next turn. A tool that is running finishes first.
   *
   * @return {@code true} when the request was new; {@code false} when a pause was already asked
   *     for, the run was interrupted, or it has ended
   */
  public boolean pause() {
    synchronized (lock) {
      if (finished || pauseRequested || interrupted.getCount() == 0) {
        return false;
      }
      pauseRequested = true;
      return true;
    }
  }

  /**
   * Ends a pause. The instruction, when not blank, joins the inbox like any message (so it is
   * subject to the same limit) and reaches the first prompt after the pause.
   *
   * @return {@code true} when a pause was in force, whether or not the instruction fitted in the
   *     inbox (see {@link #stats()}); {@code false} (and the instruction is ignored) when none was,
   *     or the run has ended
   */
  public boolean resume(String instruction) {
    synchronized (lock) {
      if (finished || !pauseRequested) {
        return false;
      }
      pauseRequested = false;
      postLocked(instruction);
      lock.notifyAll();
      return true;
    }
  }

  /**
   * Cancels the tool in flight and stops the run with {@link SteeringLoop.Stop#INTERRUPTED}, also
   * when it is paused. Calling it again changes nothing.
   *
   * @return {@code true} for the first call during a run; {@code false} after that or after the run
   *     ended
   */
  public boolean interrupt() {
    synchronized (lock) {
      if (finished || interrupted.getCount() == 0) {
        return false;
      }
      interrupted.countDown();
      lock.notifyAll();
      return true;
    }
  }

  /** Returns the token tools read. */
  public CancelToken token() {
    return token;
  }

  /** Returns whether a pause is in force (asked for and not yet resumed). */
  public boolean isPauseRequested() {
    synchronized (lock) {
      return pauseRequested;
    }
  }

  /** Returns whether the loop is blocked in a pause right now. */
  public boolean isPaused() {
    synchronized (lock) {
      return paused;
    }
  }

  /** Returns the inbox counters so far. */
  public Stats stats() {
    synchronized (lock) {
      return new Stats(posted, delivered, dropped, undelivered);
    }
  }

  /**
   * Returns whether the run was interrupted: by {@link #interrupt()} or because the caller thread's
   * own interrupt flag is set. Callable from any thread.
   */
  public boolean isInterrupted() {
    Thread c = caller;
    return interrupted.getCount() == 0 || (c != null && c.isInterrupted());
  }

  // ---- used by the loop ---------------------------------------------------------------------

  /** Binds the run to its caller thread; a second run is refused. */
  void begin(Thread callerThread) {
    synchronized (lock) {
      if (started) {
        throw new IllegalStateException("a Steering serves one run");
      }
      started = true;
      caller = Objects.requireNonNull(callerThread, "callerThread");
    }
  }

  /** Records that the caller thread was interrupted while it waited for a tool. */
  void callerInterrupted() {
    synchronized (lock) {
      interrupted.countDown();
      lock.notifyAll();
    }
  }

  /** Waits for the interrupt; used by {@link CancelToken}. */
  boolean awaitInterrupt(long time, TimeUnit unit) throws InterruptedException {
    return interrupted.await(time, unit) || isInterrupted();
  }

  /** Takes every message, oldest first, and the number dropped since the last drain. */
  Drain drain() {
    synchronized (lock) {
      var out = new ArrayList<>(inbox);
      inbox.clear();
      delivered += out.size();
      int told = droppedUntold;
      droppedUntold = 0;
      return new Drain(List.copyOf(out), told);
    }
  }

  /** Marks the loop as blocked in a pause; call before the event that announces it. */
  void enterPause() {
    synchronized (lock) {
      paused = true;
    }
  }

  /**
   * Blocks the loop thread until the pause ends. Interrupt wins over resume, resume over the time
   * limit. The limit is measured on {@code clock}, which the loop polls every {@code pollMs} (real)
   * milliseconds, so a test that moves its clock ends the pause without a real wait.
   */
  PauseEnd awaitResume(LongSupplier clock, long maxPauseMs, long pollMs) {
    long start = clock.getAsLong();
    synchronized (lock) {
      try {
        while (true) {
          if (isInterrupted()) {
            return PauseEnd.INTERRUPTED;
          }
          if (!pauseRequested) {
            return PauseEnd.RESUMED;
          }
          if (clock.getAsLong() - start >= maxPauseMs) {
            return PauseEnd.TIMED_OUT;
          }
          lock.wait(pollMs);
        }
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        return PauseEnd.INTERRUPTED;
      } finally {
        paused = false;
      }
    }
  }

  /** Ends the run's use of the controls: later calls return {@code false}. */
  void finish() {
    synchronized (lock) {
      finished = true;
      undelivered += inbox.size();
      inbox.clear();
      lock.notifyAll();
    }
  }
}
