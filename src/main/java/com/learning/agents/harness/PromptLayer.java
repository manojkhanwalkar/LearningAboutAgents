package com.learning.agents.harness;

import java.util.Objects;
import java.util.regex.Pattern;

/**
 * One layer of a system prompt: a named piece of text with a rank, a stability, a size budget and a
 * trust flag.
 *
 * <p>The layer text is never trusted to be well formed. {@link PromptAssembler} strips invisible
 * characters, escapes it and fences it, whatever {@code trusted} says. The flag decides only
 * whether the precedence scan looks for override attempts in it.
 *
 * @param name lower-case letters, digits, {@code _} and {@code -}, starting with a letter, at most
 *     32 chars; unique within one prompt
 * @param priority higher means more authoritative: it orders layers of equal stability and it
 *     decides which layer gives up tokens first when the whole prompt is over its budget
 * @param stability how often the text changes between turns; stable layers come first
 * @param text the layer's text
 * @param tokenBudget the most estimated tokens the layer's text may use after escaping; 0 or more
 * @param trusted {@code true} only for text the harness's own code wrote; project files, memory and
 *     tool descriptions are not
 */
public record PromptLayer(
    String name, int priority, Stability stability, String text, int tokenBudget, boolean trusted) {

  /** How often a layer changes, from the most stable to the most volatile. */
  public enum Stability {
    /** Fixed for the whole run: base instructions, safety rules, tool documentation. */
    STATIC,
    /** Fixed for a session, changing between sessions: environment, project file, memory. */
    SESSION,
    /** Changes every turn: the conversation. */
    TURN
  }

  private static final Pattern NAME = Pattern.compile("[a-z][a-z0-9_-]{0,31}");

  /** Checks the pieces; a negative budget, a bad name or a null is refused. */
  public PromptLayer {
    if (name == null || !NAME.matcher(name).matches()) {
      throw new IllegalArgumentException("bad layer name");
    }
    Objects.requireNonNull(stability, "stability");
    Objects.requireNonNull(text, "text");
    if (tokenBudget < 0) {
      throw new IllegalArgumentException("token budget must be 0 or more: " + tokenBudget);
    }
  }
}
