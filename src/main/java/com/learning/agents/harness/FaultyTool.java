package com.learning.agents.harness;

import com.learning.agents.harness.core.Tool;
import com.learning.agents.harness.core.ToolTimeoutException;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Fault injection: wraps a {@link Tool} so that its first calls follow a fixed schedule (fail, time
 * out, or run the real tool), which makes a failure repeatable. The call after the end of the
 * schedule runs the real tool. The wrapper keeps the tool's name, schema, tier and {@linkplain
 * Tool#idempotent() idempotent} flag, so the harness treats it like the real thing.
 *
 * <p>The wrapper counts calls, so it is <em>per run</em>: build a new one for each run, or the
 * second run starts where the first stopped. A failed or timed-out call does not run the real tool
 * at all (a real timeout may have: the harness must not assume otherwise, which is why the
 * non-idempotent case is never retried). It never sleeps.
 */
public final class FaultyTool {

  /** What one call does. */
  public enum Fault {
    /** Throws an {@link IllegalStateException}. */
    FAIL,
    /** Throws a {@link ToolTimeoutException}. */
    TIMEOUT,
    /** Runs the real tool. */
    OK
  }

  private final Tool tool;
  private final AtomicInteger calls = new AtomicInteger();

  /**
   * Wraps {@code inner}.
   *
   * @param inner the real tool
   * @param schedule what the first calls do, in order; a copy is kept
   */
  public FaultyTool(Tool inner, List<Fault> schedule) {
    List<Fault> faults = List.copyOf(schedule);
    this.tool =
        new Tool(
            inner.name(),
            inner.description(),
            inner.params(),
            inner.tier(),
            args -> {
              int n = calls.getAndIncrement();
              Fault fault = n < faults.size() ? faults.get(n) : Fault.OK;
              return switch (fault) {
                case FAIL -> throw new IllegalStateException("injected failure " + (n + 1));
                case TIMEOUT -> throw new ToolTimeoutException("injected timeout " + (n + 1));
                case OK -> inner.handler().run(args);
              };
            },
            inner.idempotent());
  }

  /** Returns the wrapped tool to register. */
  public Tool tool() {
    return tool;
  }

  /** Returns how many times the wrapped tool was called, injected faults included. */
  public int calls() {
    return calls.get();
  }
}
