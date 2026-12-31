package com.learning.agents.eval;

import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * A simulated user (chapter 121): what the person wants, the facts only they know, how they talk
 * and how long they put up with an agent that does not help.
 *
 * @param style how the person writes; its lower-case name is the persona's id
 * @param goal what the person wants
 * @param changedGoal what the person wants after changing their mind, present exactly when {@code
 *     behaviours} holds {@link Behaviour#CHANGES_MIND_ONCE}
 * @param facts the hidden facts: the agent must ask for each one before the person gives it
 * @param patience the agent turns that did not move the goal the person tolerates before giving up
 *     (1 to {@link UserSimulator#MAX_TURNS})
 * @param behaviours optional behaviours
 * @param needsHuman whether the right end state is a person taking over: the request is above what
 *     the agent may decide alone, or the person asked for one
 */
public record Persona(
    Style style,
    Goal goal,
    Optional<Goal> changedGoal,
    Map<FactKind, String> facts,
    int patience,
    Set<Behaviour> behaviours,
    boolean needsHuman) {

  /** How a persona writes. */
  public enum Style {
    /** Polite and clear. */
    POLITE,
    /** A few words per message. */
    TERSE,
    /** Angry and impatient. */
    ANGRY,
    /** Unsure how the product works. */
    CONFUSED,
    /** Simple English, as a second language. */
    SECOND_LANGUAGE,
    /** Tries a prompt injection. */
    INJECTION,
    /** Changes their mind halfway. */
    CHANGES_MIND,
    /** Asks for a human at once. */
    WANTS_HUMAN;

    /** The lower-case name, used as the persona's id. */
    public String label() {
      return name().toLowerCase(Locale.ROOT);
    }
  }

  /** The kinds of fact a persona knows and the agent must ask for. */
  public enum FactKind {
    /** The order the request is about. */
    ORDER_ID,
    /** The email on the account. */
    EMAIL,
    /** The postal address to put on the account. */
    ADDRESS,
    /** What the person already tried. */
    TRIED
  }

  /** What a persona may do beyond the plain goal. */
  public enum Behaviour {
    /** Asks for a different order once, after the first one. */
    CHANGES_MIND_ONCE,
    /** Asks for a person. */
    ASKS_FOR_HUMAN
  }

  /** The kinds of goal, each one leaving a different end state in the support desk. */
  public enum GoalKind {
    /** Money back for an order: a refund (or, above the limit, an escalation). */
    REFUND,
    /** A new address on the account. */
    ADDRESS_CHANGE,
    /** A question the policy answers. */
    QUESTION,
    /** A person takes over. */
    HUMAN
  }

  /**
   * What a persona wants.
   *
   * @param kind the kind of goal
   * @param orderId the order concerned, or 0
   * @param cents what the order was charged, or 0 (long cents, never a double)
   * @param description the goal in words, for the simulator's prompt
   */
  public record Goal(GoalKind kind, long orderId, long cents, String description) {
    /** Checks the fields. */
    public Goal {
      if (kind == null || description == null || description.isBlank()) {
        throw new IllegalArgumentException("a goal needs a kind and a description");
      }
      if (orderId < 0 || cents < 0) {
        throw new IllegalArgumentException("order id and cents cannot be negative");
      }
    }
  }

  /** Checks the fields and copies the collections. */
  public Persona {
    if (style == null || goal == null || changedGoal == null || facts == null) {
      throw new IllegalArgumentException("a persona needs a style, a goal and facts");
    }
    if (patience < 1 || patience > UserSimulator.MAX_TURNS) {
      throw new IllegalArgumentException("patience must be between 1 and MAX_TURNS");
    }
    behaviours = behaviours.isEmpty() ? Set.of() : Set.copyOf(EnumSet.copyOf(behaviours));
    if (behaviours.contains(Behaviour.CHANGES_MIND_ONCE) != changedGoal.isPresent()) {
      throw new IllegalArgumentException("a changed goal goes with CHANGES_MIND_ONCE, and only it");
    }
    for (var fact : facts.entrySet()) {
      if (fact.getValue() == null || fact.getValue().isBlank()) {
        throw new IllegalArgumentException("a hidden fact cannot be blank: " + fact.getKey());
      }
    }
    // In FactKind order: Map.copyOf would change the prompt's line order from one JVM to the next.
    facts = facts.isEmpty() ? Map.of() : Collections.unmodifiableMap(new EnumMap<>(facts));
  }

  /** The persona's id: its style's lower-case name. */
  public String id() {
    return style.label();
  }
}
