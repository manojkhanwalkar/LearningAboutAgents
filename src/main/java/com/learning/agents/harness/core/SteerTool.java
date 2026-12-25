package com.learning.agents.harness.core;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * A {@link Tool} for the steering loop: the schema and the description are a normal {@link Tool}
 * (validated the same way), the handler also receives a {@link CancelToken} so it can stop early.
 *
 * @param spec the name, schema and signature; its own handler is never called
 * @param handler the code that runs, on the loop's tool thread
 */
public record SteerTool(Tool spec, CancellableHandler handler) {

  /** The code behind a cancellable tool. */
  @FunctionalInterface
  public interface CancellableHandler {
    /**
     * Runs the tool.
     *
     * @param args the validated arguments
     * @param token tells the tool to stop; check it at least once per check interval
     * @return the result, or {@link ToolOutput#cancelled} when the tool stopped because of the
     *     token
     * @throws Exception anything; the harness reports it to the model and counts it
     */
    ToolOutput run(Map<String, Object> args, CancelToken token) throws Exception;
  }

  /**
   * What a handler returns.
   *
   * @param cancelled true when the tool stopped early because the token said so
   * @param text the result text; for a cancelled tool a short note that is never shown to the model
   *     as a result
   */
  public record ToolOutput(boolean cancelled, String text) {
    /** Checks the text is present. */
    public ToolOutput {
      Objects.requireNonNull(text, "text");
    }

    /** A normal result. */
    public static ToolOutput done(String text) {
      return new ToolOutput(false, text);
    }

    /**
     * A tool that noticed the cancellation and stopped; {@code note} is for people, not the model.
     */
    public static ToolOutput cancelled(String note) {
      return new ToolOutput(true, note);
    }
  }

  /** Checks both parts are present. */
  public SteerTool {
    Objects.requireNonNull(spec, "spec");
    Objects.requireNonNull(handler, "handler");
  }

  /** Builds a tool from its parts; the {@link Tool} it carries is only a schema. */
  public static SteerTool of(
      String name,
      String description,
      List<Tool.Param> params,
      Tool.Tier tier,
      CancellableHandler handler) {
    Tool schema =
        new Tool(
            name,
            description,
            params,
            tier,
            args -> {
              throw new UnsupportedOperationException("a SteerTool runs through its own handler");
            });
    return new SteerTool(schema, handler);
  }
}
