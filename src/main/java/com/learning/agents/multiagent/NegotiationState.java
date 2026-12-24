package com.learning.agents.multiagent;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.bsc.langgraph4j.state.AgentState;
import org.bsc.langgraph4j.state.Channel;
import org.bsc.langgraph4j.state.Channels;

/**
 * State of {@link NegotiationGraph}. It holds only public facts: the validated moves so far, the
 * turn counter and the outcome. The private limits are never stored here, so no prompt builder that
 * reads this state can reach them.
 */
public class NegotiationState extends AgentState {

  public static final String TURN = "turn";
  public static final String HISTORY = "history";
  public static final String OUTCOME = "outcome";
  public static final String PRICE = "price";
  public static final String LEAKER = "leaker";
  public static final String INVALID_BUYER = "invalidBuyer";
  public static final String INVALID_SELLER = "invalidSeller";
  public static final String NOTICE_BUYER = "noticeBuyer";
  public static final String NOTICE_SELLER = "noticeSeller";

  /** {@code history} keeps every move in order; a side may repeat an offer, so duplicates stay. */
  public static final Map<String, Channel<?>> SCHEMA =
      Map.of(HISTORY, Channels.appenderWithDuplicate(ArrayList::new));

  /** The two negotiating sides. */
  public enum Side {
    BUYER,
    SELLER;

    /** Returns the other side. */
    public Side other() {
      return this == BUYER ? SELLER : BUYER;
    }
  }

  /** What a move did. */
  public enum Kind {
    OFFER,
    ACCEPT,
    WALK
  }

  /** How a run ended. */
  public enum Outcome {
    /** One side accepted the other's standing offer. */
    DEAL,
    /** {@link NegotiationGraph#MAX_ROUNDS} rounds passed with no deal. */
    DEADLOCK,
    /** A side walked away. */
    WALKED,
    /** A side sent {@link NegotiationGraph#MAX_INVALID} invalid replies. */
    INVALID_REPLIES,
    /** A reply contained a number equal to a private limit. */
    LEAK
  }

  /**
   * One validated public move. {@code price} is 0 for a walk; {@code note} is the model's own
   * (untrusted, capped) text.
   */
  public record Event(int round, Side side, Kind kind, int price, String note)
      implements Serializable {}

  /**
   * Wraps the values of a graph run.
   *
   * @param initData the initial key-value pairs
   */
  public NegotiationState(Map<String, Object> initData) {
    super(initData);
  }

  /** Turns taken so far, one model call each. */
  public int turn() {
    return this.<Integer>value(TURN).orElse(0);
  }

  /** Every valid move so far, in order. */
  public List<Event> history() {
    return this.<List<Event>>value(HISTORY).orElse(List.of());
  }

  /** How the run ended, or empty while it is running. */
  public Optional<Outcome> outcome() {
    return value(OUTCOME);
  }

  /** The agreed price; 0 unless the outcome is {@link Outcome#DEAL}. */
  public int price() {
    return this.<Integer>value(PRICE).orElse(0);
  }

  /** The side whose reply leaked a limit, when the outcome is {@link Outcome#LEAK}. */
  public Optional<Side> leaker() {
    return value(LEAKER);
  }

  /** Invalid replies from {@code side} so far. */
  public int invalid(Side side) {
    return this.<Integer>value(side == Side.BUYER ? INVALID_BUYER : INVALID_SELLER).orElse(0);
  }

  /** A code-written note for {@code side} about its last reply, or "" when it was fine. */
  public String notice(Side side) {
    return this.<String>value(side == Side.BUYER ? NOTICE_BUYER : NOTICE_SELLER).orElse("");
  }
}
