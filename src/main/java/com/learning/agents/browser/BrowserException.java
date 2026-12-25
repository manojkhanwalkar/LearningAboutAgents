package com.learning.agents.browser;

/**
 * A browser action failed. The message is short and safe to show a model: a {@link BrowserDriver}
 * never puts typed text, page text or a call log in it.
 */
public final class BrowserException extends RuntimeException {
  private static final long serialVersionUID = 1L;

  /** Creates an exception with a short message. */
  public BrowserException(String message) {
    super(message);
  }
}
