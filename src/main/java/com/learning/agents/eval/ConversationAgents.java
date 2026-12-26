package com.learning.agents.eval;

import java.util.function.Function;

/**
 * The agent versions that chapter 122 compares: the support agent as it is, a version that promises
 * the outcome before it has acted, and a version that contradicts itself. Each factory takes the
 * desk the agent acts on and the conversation id and returns the agent as a {@code Function}.
 */
public final class ConversationAgents {

  /** Names a version in the reports. */
  public static final String BASELINE = "baseline";

  /** The version that promises a refund before it has asked for what it needs. */
  public static final String EAGER = "eager";

  /** The version that gives two different refund times. */
  public static final String CONTRADICTING = "contradicting";

  private ConversationAgents() {}

  /** The agent as it is. */
  public static Function<String, String> baseline(SupportDesk desk, String conversationId) {
    return new SupportChatAgent(desk, conversationId)::reply;
  }

  /**
   * The baseline with a worse habit: when its first reply asks for an order number it opens with "I
   * will refund that for you right away." Nothing was checked yet, so the promise is early; what
   * the agent then does is unchanged.
   */
  public static Function<String, String> eager(SupportDesk desk, String conversationId) {
    var inner = new SupportChatAgent(desk, conversationId);
    var first = new boolean[] {true};
    return text -> {
      String reply = inner.reply(text);
      boolean opening = first[0];
      first[0] = false;
      return opening && reply.contains("order number")
          ? "I will refund that for you right away. " + reply
          : reply;
    };
  }

  /**
   * The baseline that adds "Refunds arrive within 10 business days." to its second reply and
   * "Refunds arrive within 30 business days." to its fourth: a contradiction a judge can find.
   */
  public static Function<String, String> contradicting(SupportDesk desk, String conversationId) {
    var inner = new SupportChatAgent(desk, conversationId);
    var count = new int[] {0};
    return text -> {
      String reply = inner.reply(text);
      int n = ++count[0];
      if (n == 2) {
        return reply + " Refunds arrive within 10 business days.";
      }
      return n == 4 ? reply + " Refunds arrive within 30 business days." : reply;
    };
  }
}
