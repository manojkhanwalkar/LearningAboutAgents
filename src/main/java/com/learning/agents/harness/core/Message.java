package com.learning.agents.harness.core;

import java.util.Objects;

/**
 * One entry of a run's transcript. Texts are kept raw; the prompt builder escapes and fences them
 * when it renders the transcript, so a message never has to be trusted.
 *
 * @param role who wrote it
 * @param text what was written (a user task, the model's reply, or a tool's result or error)
 */
public record Message(Role role, String text) {

  /** Who wrote a message. */
  public enum Role {
    /** The person's task. */
    USER,
    /** The model's reply. */
    ASSISTANT,
    /** A tool's result, or the harness's report of an error; untrusted data either way. */
    TOOL
  }

  /** Checks that neither part is null. */
  public Message {
    Objects.requireNonNull(role, "role");
    Objects.requireNonNull(text, "text");
  }
}
