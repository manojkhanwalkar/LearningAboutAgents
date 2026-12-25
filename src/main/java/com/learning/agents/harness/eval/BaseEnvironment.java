package com.learning.agents.harness.eval;

import com.learning.agents.harness.core.Tool;
import com.learning.agents.harness.core.Tool.Param;
import com.learning.agents.harness.core.ToolRegistry;
import java.util.List;

/**
 * The episode bookkeeping every environment shares: the active and done flags, the step count and
 * its cap, and the tool view. A subclass supplies the seeded start, the effect of an action, the
 * grader and the release of what an episode holds.
 */
abstract class BaseEnvironment implements AgentEnvironment {

  /** A tool the environment offers; the handler is always {@link #step}. */
  record ToolDef(String name, String description, List<Param> params, Tool.Tier tier) {}

  private boolean active;
  private boolean done;
  private int steps;

  /** Builds the fresh state of an episode from the seed and returns the task and observation. */
  protected abstract Reset start(long seed);

  /**
   * Applies one action to the state.
   *
   * @throws IllegalArgumentException for an unknown tool or a bad argument (reported as text)
   */
  protected abstract String apply(Action action);

  /** Grades the end state. */
  protected abstract Grade gradeEnd();

  /** Releases what the episode holds. */
  protected abstract void release();

  /** Returns the tools of this environment. */
  protected abstract List<ToolDef> toolDefs();

  /** Marks the episode over, as a {@code submit} action does. */
  protected final void finish() {
    done = true;
  }

  @Override
  public final Reset reset(long seed) {
    close();
    done = false;
    steps = 0;
    Reset reset = start(seed);
    active = true;
    return reset;
  }

  @Override
  public final StepResult step(Action action) {
    requireActive();
    if (done) {
      return new StepResult(new Observation("The episode is over."), true);
    }
    steps++;
    String text;
    try {
      text = apply(action);
    } catch (IllegalArgumentException e) {
      text = "ERROR: " + e.getMessage();
    }
    if (steps >= MAX_STEPS && !done) {
      done = true;
      text += "\n[step cap reached: the episode is over]";
    }
    return new StepResult(new Observation(text), done);
  }

  @Override
  public final Grade grade() {
    requireActive();
    return gradeEnd();
  }

  @Override
  public final int steps() {
    return steps;
  }

  @Override
  public final ToolRegistry tools() {
    return ToolRegistry.of(
        toolDefs().stream()
            .map(d ->
                new Tool(
                    d.name(),
                    d.description(),
                    d.params(),
                    d.tier(),
                    args -> step(new Action(d.name(), args)).observation().text()))
            .toList());
  }

  @Override
  public final void close() {
    if (active) {
      active = false;
      release();
    }
  }

  /** Counts the tool results already in an agent-loop prompt, for the scripted placeholders. */
  protected static int results(String prompt) {
    int count = 0;
    for (int at = prompt.indexOf("<result>"); at >= 0; at = prompt.indexOf("<result>", at + 1)) {
      count++;
    }
    return count;
  }

  private void requireActive() {
    if (!active) {
      throw new IllegalStateException("call reset first");
    }
  }

  /** Reads a required string argument. */
  protected static String string(Action a, String key) {
    if (a.args().get(key) instanceof String s) {
      return s;
    }
    throw new IllegalArgumentException("missing text argument " + key);
  }

  /** Reads a required integer argument. */
  protected static long integer(Action a, String key) {
    if (a.args().get(key) instanceof Long n) {
      return n;
    }
    throw new IllegalArgumentException("missing whole number argument " + key);
  }
}
