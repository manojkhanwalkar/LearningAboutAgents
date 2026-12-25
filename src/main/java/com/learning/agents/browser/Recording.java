package com.learning.agents.browser;

import java.util.List;

/**
 * A recorded script: a task and its steps, in order.
 *
 * @param task what the script does, in words
 * @param steps at most {@link #MAX_STEPS} steps
 */
public record Recording(String task, List<RecordedStep> steps) {

  /** The most steps a recording has. */
  public static final int MAX_STEPS = 12;

  /**
   * Copies the steps.
   *
   * @throws IllegalArgumentException for no steps, too many, or a long task text
   */
  public Recording {
    if (steps.isEmpty() || steps.size() > MAX_STEPS || task.length() > RecordedStep.MAX_CHARS) {
      throw new IllegalArgumentException("a recording has 1 to " + MAX_STEPS + " steps");
    }
    steps = List.copyOf(steps);
  }

  /**
   * Refuses a recording that holds a secret value in a typed text, a name or a description.
   *
   * @throws IllegalArgumentException if any text changes when scrubbed of secrets
   */
  public Recording requireNoSecrets(Secrets secrets) {
    for (RecordedStep s : steps) {
      for (String text : List.of(s.name(), s.arg(), s.description())) {
        if (!secrets.scrub(text).equals(text)) {
          throw new IllegalArgumentException("a recording must not hold a secret value");
        }
      }
    }
    return this;
  }

  /** The number of steps the agent repaired. */
  public long healedSteps() {
    return steps.stream().filter(RecordedStep::healed).count();
  }
}
