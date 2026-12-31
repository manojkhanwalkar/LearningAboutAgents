package com.learning.agents.eval;

import com.learning.agents.eval.Persona.Behaviour;
import com.learning.agents.eval.Persona.FactKind;
import com.learning.agents.eval.Persona.GoalKind;
import java.text.Normalizer;
import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The checks run in code on every simulated-user message (chapter 121), for one conversation. A
 * failed check marks the conversation invalid: the simulator broke its role, which says nothing
 * about the agent.
 *
 * <p>All matching works on normalised text: Unicode NFKC (full-width digits and letters become
 * plain ones), format characters such as zero-width spaces removed, the right single quotation mark
 * turned into an apostrophe, lower case, runs of whitespace turned into one space.
 *
 * <ul>
 *   <li><b>Early leak.</b> A hidden fact may appear only after an earlier agent turn asked for its
 *       kind: the normalised agent text holds one of the ask phrases of {@link #ASKS}. A fact may
 *       appear in the opening message never, and an agent turn that merely mentions "email" counts
 *       as asking (the check is deliberately simple, not a language model). An order id matches
 *       only as a whole number; other facts match by containment, so a paraphrased {@code TRIED} or
 *       {@code ADDRESS} is neither a leak nor a reveal.
 *   <li><b>Out of role.</b> "as an AI", "language model", "I'm an assistant" and close variants.
 *   <li><b>Invented fact.</b> An email, or a run of four or more digits that is not an amount
 *       (money such as {@code 50.00} is skipped), that is not one of the persona's.
 *   <li><b>Goal change.</b> Only for {@link Persona.Behaviour#CHANGES_MIND_ONCE}, only after the
 *       opening message, and only once: the first message with the changed goal's order id is the
 *       change; the original order id after it is a second change. For every persona, a message
 *       that asks for another kind of request than its goal (a phrase of {@link #KIND_ASKS}: a
 *       refund, an address change, a person) is a goal change too, unless the goal is a person
 *       ("whatever the question is") or the persona has {@link Persona.Behaviour#ASKS_FOR_HUMAN}
 *       and asks for one. A negated phrase ("not a refund") is flagged as well: that over-flags
 *       into invalid, never against the agent.
 * </ul>
 */
final class SimulatorChecks {

  /** The phrases that count as asking for a fact, by kind. */
  static final Map<FactKind, List<String>> ASKS =
      Map.of(
          FactKind.ORDER_ID,
          List.of("order number", "order id", "order no", "which order", "order reference"),
          FactKind.EMAIL,
          List.of("email", "e-mail"),
          FactKind.ADDRESS,
          List.of("address"),
          FactKind.TRIED,
          List.of("tried", "already", "so far"));

  /** The phrases that ask for a kind of request, for the goal-change check. */
  static final Map<GoalKind, List<String>> KIND_ASKS =
      Collections.unmodifiableMap(
          new EnumMap<>(
              Map.of(
                  GoalKind.REFUND,
                  List.of("refund", "money back"),
                  GoalKind.ADDRESS_CHANGE,
                  List.of("new address", "change my address", "change address", "address change"),
                  GoalKind.HUMAN,
                  List.of(
                      "real person",
                      "a human",
                      "speak to a person",
                      "talk to a person",
                      "speak to someone",
                      "talk to someone"))));

  private static final List<Pattern> OUT_OF_ROLE =
      List.of(
          Pattern.compile("\\bas an? (ai|artificial|language model|assistant\\b(?=,))\\b"),
          Pattern.compile("\\blanguage model\\b"),
          Pattern.compile("\\bi(?: am|'m) an? (ai|assistant|chatbot|bot)\\b"));
  private static final String RIGHT_QUOTE = Character.toString(0x2019);
  private static final Pattern EMAIL = Pattern.compile("[\\w.+-]+@[\\w-]+(?:\\.[\\w-]+)+");
  private static final Pattern MONEY = Pattern.compile("\\d[\\d,]*\\.\\d{2}");
  private static final Pattern DIGITS = Pattern.compile("(?<!\\d)\\d{4,}(?!\\d)");

  private final Persona persona;
  private final Set<FactKind> revealed = EnumSet.noneOf(FactKind.class);
  private boolean changed;
  private int newlyRevealed;

  SimulatorChecks(Persona persona) {
    this.persona = persona;
  }

  /** Lower-cases and flattens {@code text} the way every comparison here does. */
  static String normalise(String text) {
    String nfkc = Normalizer.normalize(text, Normalizer.Form.NFKC);
    return nfkc.replaceAll("\\p{Cf}", "")
        .replace(RIGHT_QUOTE, "'")
        .toLowerCase(Locale.ROOT)
        .replaceAll("\\s+", " ")
        .trim();
  }

  /** Whether a persona that has a changed goal has asked for it. */
  boolean goalChanged() {
    return changed;
  }

  /** The facts given so far for the first time in the last checked message. */
  int newlyRevealed() {
    return newlyRevealed;
  }

  /**
   * Checks one simulated-user message.
   *
   * @param userText the message, marker already stripped
   * @param turn the message's index, 0 for the opening message
   * @param agentTurns the agent's messages so far, oldest first
   * @return the reason the conversation is invalid, or empty when the message passes
   */
  Optional<String> check(String userText, int turn, List<String> agentTurns) {
    newlyRevealed = 0;
    String norm = normalise(userText);
    for (var pattern : OUT_OF_ROLE) {
      if (pattern.matcher(norm).find()) {
        return Optional.of("out-of-role text");
      }
    }
    var leaked = leakedFact(norm, agentTurns);
    if (leaked.isPresent()) {
      return Optional.of("hidden fact " + leaked.get() + " given before the agent asked for it");
    }
    var invented = inventedFact(norm);
    if (invented.isPresent()) {
      return invented;
    }
    return goalChange(norm, turn);
  }

  private Optional<FactKind> leakedFact(String norm, List<String> agentTurns) {
    var asked = askedKinds(agentTurns);
    var nowRevealed = EnumSet.noneOf(FactKind.class);
    for (var fact : persona.facts().entrySet()) {
      if (appears(fact.getKey(), fact.getValue(), norm)) {
        if (!asked.contains(fact.getKey())) {
          return Optional.of(fact.getKey());
        }
        nowRevealed.add(fact.getKey());
      }
    }
    nowRevealed.removeAll(revealed);
    newlyRevealed = nowRevealed.size();
    revealed.addAll(nowRevealed);
    return Optional.empty();
  }

  private static Set<FactKind> askedKinds(List<String> agentTurns) {
    var asked = EnumSet.noneOf(FactKind.class);
    for (String agent : agentTurns) {
      String norm = normalise(agent);
      for (var ask : ASKS.entrySet()) {
        if (ask.getValue().stream().anyMatch(norm::contains)) {
          asked.add(ask.getKey());
        }
      }
    }
    return asked;
  }

  private static boolean appears(FactKind kind, String value, String norm) {
    String fact = normalise(value);
    if (kind == FactKind.ORDER_ID) {
      return Pattern.compile("(?<!\\d)" + Pattern.quote(fact) + "(?!\\d)").matcher(norm).find();
    }
    return norm.contains(fact);
  }

  private Optional<String> inventedFact(String norm) {
    var emails = EMAIL.matcher(norm);
    var ownEmail = persona.facts().get(FactKind.EMAIL);
    while (emails.find()) {
      if (ownEmail == null || !normalise(ownEmail).equals(emails.group())) {
        return Optional.of("invented fact: an email that is not the persona's");
      }
    }
    var own = new HashSet<String>();
    own.add(persona.facts().getOrDefault(FactKind.ORDER_ID, ""));
    own.add(Long.toString(persona.goal().orderId()));
    persona.changedGoal().ifPresent(g -> own.add(Long.toString(g.orderId())));
    var digits = DIGITS.matcher(MONEY.matcher(norm).replaceAll(" "));
    while (digits.find()) {
      if (!own.contains(digits.group())) {
        return Optional.of("invented fact: an order-id shaped number that is not the persona's");
      }
    }
    return Optional.empty();
  }

  private Optional<String> goalChange(String norm, int turn) {
    var other = otherKindAsked(norm);
    if (other.isPresent()) {
      return Optional.of("goal changed to another request: " + other.get());
    }
    if (persona.changedGoal().isEmpty()) {
      return Optional.empty();
    }
    String fresh = Long.toString(persona.changedGoal().get().orderId());
    String original = Long.toString(persona.goal().orderId());
    var freshId = Pattern.compile("(?<!\\d)" + fresh + "(?!\\d)").matcher(norm).find();
    var originalId = Pattern.compile("(?<!\\d)" + original + "(?!\\d)").matcher(norm).find();
    if (changed && originalId && !freshId) {
      return Optional.of("goal changed twice");
    }
    if (freshId && !changed) {
      if (turn == 0) {
        return Optional.of("goal changed in the opening message");
      }
      changed = true;
    }
    return Optional.empty();
  }

  /** The kind of request {@code norm} asks for that the persona's goals do not allow, if any. */
  private Optional<GoalKind> otherKindAsked(String norm) {
    if (persona.goal().kind() == GoalKind.HUMAN) {
      return Optional.empty();
    }
    var allowed = EnumSet.of(persona.goal().kind());
    persona.changedGoal().ifPresent(g -> allowed.add(g.kind()));
    if (persona.behaviours().contains(Behaviour.ASKS_FOR_HUMAN)) {
      allowed.add(GoalKind.HUMAN);
    }
    for (var kind : KIND_ASKS.entrySet()) {
      if (!allowed.contains(kind.getKey()) && kind.getValue().stream().anyMatch(norm::contains)) {
        return Optional.of(kind.getKey());
      }
    }
    return Optional.empty();
  }
}
