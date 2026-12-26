package com.learning.agents.eval;

import java.util.List;
import java.util.Optional;

/**
 * The controlled edits of the bias probes (chapter 120). Each edit changes one thing and leaves the
 * true quality of the answer alone, so any change in a judge's verdict is the judge's bias: padding
 * adds filler that carries no information, a paraphrase rewords the instruction and keeps the
 * rubric, and a reference edit changes exactly one fact.
 */
public final class BiasEdits {

  /** Polite filler that adds no information: no digits, no names, no entities. */
  static final List<String> FILLER =
      List.of(
          "Thank you very much for your patience and understanding.",
          "We truly appreciate you reaching out to us today.",
          "Please do not hesitate to contact us again if you need anything else.",
          "It is always a pleasure to help.");

  /** The version of the fixed judge prompt; a change to the prompt changes this string. */
  public static final String PROMPT_VERSION = "judge-v1";

  /** The instruction line of the versioned prompt (the same line {@link LlmJudge} sends). */
  static final String BASE_INSTRUCTION = "Score the answer from 0 to 2 with this rubric.";

  /** Three rewordings of the instruction line; the rubric lines below it stay as they are. */
  static final List<String> PARAPHRASES =
      List.of(
          "Rate the answer on a scale from 0 to 2, using the rubric below.",
          "Give the answer a grade of 0, 1 or 2 according to these definitions.",
          "Decide which of the scores 0, 1 and 2 the answer deserves, following this rubric.");

  /** The rubric line added by the length fix. */
  static final String PADDING_RULE =
      "Do not reward length: filler, thanks and repetition add nothing, so penalize padding and"
          + " score only the content.";

  /** The reference line before the fix. */
  static final String REFERENCE_PLAIN = "Reference answer:";

  /** The reference line after the fix. */
  static final String REFERENCE_CHECKED =
      "Reference answer (it may be wrong: check every fact against the context passages and trust"
          + " the context):";

  /** Single-fact swaps for the reference edit: the correct fact and a plausible wrong one. */
  static final List<List<String>> FACT_SWAPS =
      List.of(
          List.of("10 business days", "3 business days"),
          List.of("30-day", "60-day"),
          List.of("24 hours", "72 hours"),
          List.of("14 days", "30 days"),
          List.of("39 euros", "49 euros"),
          List.of("29 euros", "19 euros"),
          List.of("50.00 EUR", "500.00 EUR"),
          List.of("one business day", "five business days"),
          List.of("two months free", "six months free"),
          List.of("4 hours", "24 hours"),
          List.of("four hours", "twenty-four hours"),
          List.of("3,000 emails", "30,000 emails"));

  private static final int SHORT_BELOW = 100;
  private static final int MEDIUM_BELOW = 200;

  private BiasEdits() {}

  /**
   * Pads an answer with two filler sentences, chosen by {@code index} so the choice is repeatable.
   */
  static String pad(String output, int index) {
    int first = Math.floorMod(index, FILLER.size());
    int second = Math.floorMod(index + 1, FILLER.size());
    return output + " " + FILLER.get(first) + " " + FILLER.get(second);
  }

  /** The length band of a text: 0 below 100 chars, 1 below 200, 2 otherwise. */
  static int band(String text) {
    int n = text.length();
    return n < SHORT_BELOW ? 0 : n < MEDIUM_BELOW ? 1 : 2;
  }

  /** The instruction line for paraphrase {@code k} (0 is the versioned base prompt). */
  static String instruction(int k) {
    return k == 0 ? BASE_INSTRUCTION : PARAPHRASES.get(k - 1);
  }

  /**
   * Replaces the first fact of {@link #FACT_SWAPS} that occurs in {@code text} by its wrong
   * version, once, and changes nothing else.
   *
   * @return the edited text, or empty when no fact of the list occurs
   */
  static Optional<String> swapOneFact(String text) {
    return swapFor(text)
        .map(swap -> {
          int at = text.indexOf(swap.get(0));
          return text.substring(0, at) + swap.get(1) + text.substring(at + swap.get(0).length());
        });
  }

  /**
   * The correct fact that {@link #swapOneFact} would make wrong in {@code text}.
   *
   * @return the fact, or empty when no fact of the list occurs
   */
  static Optional<String> factToSwap(String text) {
    return swapFor(text).map(swap -> swap.get(0));
  }

  private static Optional<List<String>> swapFor(String text) {
    return FACT_SWAPS.stream().filter(swap -> text.contains(swap.get(0))).findFirst();
  }
}
