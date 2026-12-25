package com.learning.agents.harness.core;

import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * A lifecycle hook: code the harness runs at one fixed point of the loop (chapter 78). A hook
 * enforces a rule or adds behaviour without touching the model's prompt, and the model cannot talk
 * its way past it, because the harness calls it, not the model.
 *
 * <p><b>Production note.</b> Real harnesses often run hooks as external commands that receive the
 * event as JSON on standard input and answer with an exit code or JSON on standard output. This
 * sample keeps hooks in Java, so a hook is a {@link Handler} and an event is a record; the points,
 * decisions, ordering, timeouts and failure policies are the same ideas.
 *
 * <p><b>Points and what each may decide.</b> A hook is attached to one {@link Point}, and only some
 * decisions make sense there; a hook that returns another one has failed (see {@link Policy}).
 *
 * <ul>
 *   <li>{@link Point#SESSION_START}: {@link AddContext}, {@link Allow}.
 *   <li>{@link Point#PROMPT_SUBMITTED}: {@link Allow}, {@link Deny} (the run is refused), {@link
 *       AddContext}.
 *   <li>{@link Point#BEFORE_TOOL}: {@link Allow}, {@link Deny} (the call does not run), {@link
 *       Modify} (new arguments, checked against the tool's schema again), {@link AddContext}.
 *   <li>{@link Point#AFTER_TOOL}: {@link Allow}, {@link AddContext}. The tool has already run.
 *   <li>{@link Point#STOP}: {@link Allow}, {@link Block} (the finish is refused and the model is
 *       told what is missing), {@link AddContext}.
 * </ul>
 *
 * <p>A hook instance may keep state, so build hooks fresh for each run. Events hold the raw text a
 * hook needs (a scanner must read the content); the harness never puts event text in its trace.
 *
 * @param name lower-case letters, digits, {@code _} and {@code -}, starting with a letter, at most
 *     32 chars; shown in the trace, so it is code-authored and trusted
 * @param point where it runs
 * @param policy what the harness does when the hook throws, times out or answers wrongly
 * @param timeout how long the harness waits for one call, above zero and at most {@link
 *     HookedLoop#MAX_HOOK_TIMEOUT}
 * @param handler the code
 */
public record Hook(String name, Point point, Policy policy, Duration timeout, Handler handler) {

  private static final Pattern NAME = Pattern.compile("[a-z][a-z0-9_-]{0,31}");

  /** Where in the loop a hook runs. */
  public enum Point {
    /** Once, before the first turn. */
    SESSION_START,
    /** Once, with the person's task, before the first turn. */
    PROMPT_SUBMITTED,
    /** After a call passed validation, before the tool runs. */
    BEFORE_TOOL,
    /** After the tool ran, before its result goes to the model. */
    AFTER_TOOL,
    /** When the model sends {@code FINAL:}, before the run ends. */
    STOP
  }

  /** What the harness does when a hook fails (throws, times out, or returns a wrong decision). */
  public enum Policy {
    /** Carry on as if the hook had allowed; the failure is reported in the trace. */
    FAIL_OPEN,
    /**
     * Refuse: deny the call or the prompt, withhold the result, or block the finish, with a fixed
     * message that holds no exception text.
     */
    FAIL_CLOSED
  }

  /** The event a hook receives; one record per {@link Point}. */
  public sealed interface Event {}

  /**
   * Passed at {@link Point#SESSION_START}.
   *
   * @param toolNames the registered tools
   */
  public record SessionStart(java.util.List<String> toolNames) implements Event {}

  /**
   * Passed at {@link Point#PROMPT_SUBMITTED}.
   *
   * @param prompt the task text, cut to the loop's task limit
   */
  public record PromptSubmitted(String prompt) implements Event {}

  /**
   * Passed at {@link Point#BEFORE_TOOL}: the call as it stands after earlier hooks' changes.
   *
   * @param tool a registered tool's name
   * @param args the validated arguments (String, Long, Double or Boolean values)
   */
  public record BeforeTool(String tool, Map<String, Object> args) implements Event {}

  /**
   * Passed at {@link Point#AFTER_TOOL}.
   *
   * @param tool the tool that ran
   * @param args the arguments it ran with
   * @param result the result or error text, cut to the loop's result limit
   * @param error whether the tool threw
   */
  public record AfterTool(String tool, Map<String, Object> args, String result, boolean error)
      implements Event {}

  /**
   * Passed at {@link Point#STOP}.
   *
   * @param answer the text after {@code FINAL:}
   */
  public record Stop(String answer) implements Event {}

  /** What a hook decides. */
  public sealed interface Decision {}

  /** Carry on. */
  public record Allow() implements Decision {}

  /**
   * Refuse, and tell the model why.
   *
   * @param reason one line for the model; the harness flattens, redacts and cuts it
   */
  public record Deny(String reason) implements Decision {}

  /**
   * Replace the tool's arguments. The tool's name cannot change, and the new arguments must pass
   * the tool's schema again before any later hook or the tool sees them.
   *
   * @param args the complete new arguments
   */
  public record Modify(Map<String, Object> args) implements Decision {}

  /**
   * Add a line to the next prompt.
   *
   * @param text one line; the harness flattens, redacts, cuts and escapes it
   */
  public record AddContext(String text) implements Decision {
    /** Checks the text, so a hook that passes {@code null} fails under its own policy. */
    public AddContext {
      Objects.requireNonNull(text, "text");
    }
  }

  /**
   * Refuse a finish and say what is still missing.
   *
   * @param condition a short id for what is missing; the harness blocks at most once per id
   * @param missing one line for the model
   */
  public record Block(String condition, String missing) implements Decision {
    /** Checks the id. */
    public Block {
      Objects.requireNonNull(missing, "missing");
      if (condition == null || !Pattern.matches("[a-z][a-z0-9_-]{0,47}", condition)) {
        throw new IllegalArgumentException("bad condition id");
      }
    }
  }

  /** The code behind a hook. */
  @FunctionalInterface
  public interface Handler {
    /**
     * Decides.
     *
     * @param event the record for this hook's point
     * @return the decision, never {@code null}
     * @throws Exception anything; the hook's {@link Policy} says what happens
     */
    Decision handle(Event event) throws Exception;
  }

  /** A typed handler for {@link Point#BEFORE_TOOL}. */
  @FunctionalInterface
  public interface BeforeToolHandler {
    /** Decides about one call. */
    Decision handle(BeforeTool event) throws Exception;
  }

  /** A typed handler for {@link Point#AFTER_TOOL}. */
  @FunctionalInterface
  public interface AfterToolHandler {
    /** Decides after one tool run. */
    Decision handle(AfterTool event) throws Exception;
  }

  /** A typed handler for {@link Point#STOP}. */
  @FunctionalInterface
  public interface StopHandler {
    /** Decides about one finish. */
    Decision handle(Stop event) throws Exception;
  }

  /** Checks the name and the timeout. */
  public Hook {
    if (name == null || !NAME.matcher(name).matches()) {
      throw new IllegalArgumentException("bad hook name");
    }
    Objects.requireNonNull(point, "point");
    Objects.requireNonNull(policy, "policy");
    Objects.requireNonNull(handler, "handler");
    if (timeout == null
        || timeout.isNegative()
        || timeout.isZero()
        || timeout.compareTo(HookedLoop.MAX_HOOK_TIMEOUT) > 0) {
      throw new IllegalArgumentException("timeout must be above zero and at most the limit");
    }
  }

  /** Creates a {@link Point#BEFORE_TOOL} hook from a typed handler. */
  public static Hook beforeTool(
      String name, Policy policy, Duration timeout, BeforeToolHandler handler) {
    return new Hook(name, Point.BEFORE_TOOL, policy, timeout, e -> handler.handle((BeforeTool) e));
  }

  /** Creates an {@link Point#AFTER_TOOL} hook from a typed handler. */
  public static Hook afterTool(
      String name, Policy policy, Duration timeout, AfterToolHandler handler) {
    return new Hook(name, Point.AFTER_TOOL, policy, timeout, e -> handler.handle((AfterTool) e));
  }

  /** Creates a {@link Point#STOP} hook from a typed handler. */
  public static Hook stop(String name, Policy policy, Duration timeout, StopHandler handler) {
    return new Hook(name, Point.STOP, policy, timeout, e -> handler.handle((Stop) e));
  }
}
