package com.learning.agents.browser;

import java.util.regex.Pattern;

/**
 * One step of a recorded browser script. It finds its element by role and accessible name (never by
 * position or id), waits for that element to be present and enabled, then acts.
 *
 * <p>A step stores no secret: a password is a {@link Kind#TYPE_SECRET} step that holds the secret's
 * name only, and a typed text that contains a secret value is refused by {@link Recording}.
 *
 * @param kind what the step does
 * @param role the element's role ({@code textbox}, {@code password}, {@code combobox}, {@code
 *     button}, {@code link} or {@code row})
 * @param name the element's accessible name, cleaned like a snapshot name; empty for "any element
 *     of that role" (only for {@link Kind#WAIT_FOR})
 * @param arg the text to type, the option to choose or the secret's name; empty otherwise
 * @param expect the effect that proves the step worked
 * @param description what the step is for, in words, used when the agent has to find the element
 *     again
 * @param healed true if the agent repaired this step
 */
public record RecordedStep(
    Kind kind,
    String role,
    String name,
    String arg,
    Expect expect,
    String description,
    boolean healed) {

  /** The longest name, argument or description. */
  public static final int MAX_CHARS = 120;

  private static final Pattern ROLE = Pattern.compile("[a-z]{3,12}");
  private static final Pattern CONTROL = Pattern.compile("[\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}]");

  /** What a step does. */
  public enum Kind {
    /** Types text into a text box. */
    TYPE,
    /** Types a named secret into a password field. */
    TYPE_SECRET,
    /** Chooses an option of a combobox. */
    SELECT,
    /** Clicks a button or a link. */
    CLICK,
    /** Waits until an element is there; changes nothing. */
    WAIT_FOR
  }

  /** The effect a step must have. */
  public enum Expect {
    /** Nothing to check beyond the action itself. */
    NONE,
    /** The page loads a new page. */
    NEW_PAGE,
    /** The click starts a file download. */
    DOWNLOAD
  }

  /**
   * Checks the fields.
   *
   * @throws IllegalArgumentException for a bad role, an over-long or control-character text, an
   *     empty name where one is needed, or a missing argument
   */
  public RecordedStep {
    if (!ROLE.matcher(role).matches()) {
      throw new IllegalArgumentException("bad role");
    }
    for (String text : new String[] {name, arg, description}) {
      if (text.length() > MAX_CHARS || CONTROL.matcher(text).find()) {
        throw new IllegalArgumentException("a step text is too long or has control characters");
      }
    }
    if (name.isEmpty() && kind != Kind.WAIT_FOR) {
      throw new IllegalArgumentException("a step needs an element name");
    }
    boolean needsArg = kind == Kind.TYPE || kind == Kind.TYPE_SECRET || kind == Kind.SELECT;
    if (needsArg && arg.isEmpty()) {
      throw new IllegalArgumentException("this kind of step needs an argument");
    }
    if (kind == Kind.TYPE_SECRET && !role.equals("password")) {
      throw new IllegalArgumentException("a secret is typed only into a password field");
    }
    if (expect == Expect.DOWNLOAD && kind != Kind.CLICK) {
      throw new IllegalArgumentException("only a click can download");
    }
  }

  /** True if the agent may be asked to find this step's element again. */
  public boolean healable() {
    return kind != Kind.WAIT_FOR && !name.isEmpty();
  }

  /** The same step with a new element name, marked as healed. */
  public RecordedStep healedTo(String newName) {
    return new RecordedStep(kind, role, newName, arg, expect, description, true);
  }
}
