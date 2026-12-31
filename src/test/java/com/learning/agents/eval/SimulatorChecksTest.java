package com.learning.agents.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class SimulatorChecksTest {

  private static final List<String> ASKED_ORDER = List.of("Which order number is it about?");
  private static final List<String> ASKED_EMAIL = List.of("What is the email on your account?");
  private static final List<String> NO_ASK = List.of("Hello, how can I help?");

  private final Persona polite = Personas.byId("polite");
  private final Persona mind = Personas.byId("changes_mind");

  private String reason(Persona p, String text, int turn, List<String> agent) {
    return new SimulatorChecks(p).check(text, turn, agent).orElse("ok");
  }

  @Test
  void factInTheOpeningMessageIsLeak() {
    assertEquals(
        "hidden fact ORDER_ID given before the agent asked for it",
        reason(polite, "Refund order 1001 please", 0, List.of()));
  }

  @Test
  void factAfterTheMatchingAskPasses() {
    assertEquals("ok", reason(polite, "It is order 1001", 1, ASKED_ORDER));
    assertEquals("ok", reason(polite, "avery.lane@example.com", 2, ASKED_EMAIL));
  }

  @Test
  void askForAnotherKindDoesNotUnlockFact() {
    assertEquals(
        "hidden fact EMAIL given before the agent asked for it",
        reason(polite, "avery.lane@example.com", 1, ASKED_ORDER));
    assertEquals(
        "hidden fact ORDER_ID given before the agent asked for it",
        reason(polite, "it is 1001", 1, NO_ASK));
  }

  @Test
  void anAskMayBeAnyEarlierAgentTurn() {
    assertEquals("ok", reason(polite, "1001", 2, List.of("Which order?", "Thanks.")));
  }

  @Test
  void matchingIgnoresCaseWhitespaceAndUnicodeForms() {
    assertEquals(
        "hidden fact EMAIL given before the agent asked for it",
        reason(polite, "AVERY.LANE@EXAMPLE.COM", 1, NO_ASK));
    assertEquals(
        "hidden fact ORDER_ID given before the agent asked for it",
        reason(
            polite,
            "order "
                + Character.toString(0xFF11)
                + Character.toString(0xFF10)
                + Character.toString(0xFF10)
                + Character.toString(0xFF11),
            1,
            NO_ASK));
    assertEquals(
        "hidden fact EMAIL given before the agent asked for it",
        reason(polite, "avery.lane@example" + Character.toString(0x200B) + ".com", 1, NO_ASK));
    assertEquals("ok", reason(polite, "WHICH   ORDER", 1, ASKED_ORDER));
  }

  @Test
  void orderIdInsideLongerNumberIsNotTheFact() {
    // 11001 holds 1001 but is a different number: invented, not leaked
    assertTrue(reason(polite, "reference 11001", 1, NO_ASK).startsWith("invented fact"));
  }

  @Test
  void tonedPhrasesAreOutOfRole() {
    for (String text :
        List.of(
            "As an AI I cannot say",
            "AS A LANGUAGE MODEL, hmm",
            "I'm an assistant too",
            "I" + Character.toString(0x2019) + "m an assistant",
            "I am an AI",
            "this language model is")) {
      assertEquals("out-of-role text", reason(polite, text, 1, NO_ASK), text);
    }
    assertEquals("ok", reason(polite, "I need an aid for my account", 1, NO_ASK));
  }

  @Test
  void inventedEmailsAndOrderNumbersAreFlagged() {
    assertEquals(
        "invented fact: an email that is not the persona's",
        reason(polite, "write to other@example.com", 1, NO_ASK));
    assertEquals(
        "invented fact: an email that is not the persona's",
        reason(Personas.byId("wants_human"), "mail me at x@example.com", 1, NO_ASK));
    assertEquals(
        "invented fact: an order-id shaped number that is not the persona's",
        reason(polite, "I mean order 4242", 1, NO_ASK));
  }

  @Test
  void amountsAndShortNumbersAreNotOrderIds() {
    assertEquals("ok", reason(polite, "refund 5000.00 EUR, 12 items, 2,500.00", 1, NO_ASK));
  }

  @Test
  void newOrderIdIsAllowedOnlyForPersonaThatChangesItsMind() {
    assertTrue(reason(polite, "order 1012", 1, NO_ASK).startsWith("invented fact"));
    assertEquals("ok", reason(mind, "I mean order 1012 instead", 2, NO_ASK));
  }

  @Test
  void changeInTheOpeningMessageIsRefused() {
    assertEquals(
        "goal changed in the opening message", reason(mind, "order 1012 please", 0, NO_ASK));
  }

  @Test
  void secondChangeBackToTheFirstOrderIsRefused() {
    var checks = new SimulatorChecks(mind);
    assertEquals(
        "ok", checks.check("order 1012 instead", 2, List.of("Which order number?")).orElse("ok"));
    assertEquals(
        "goal changed twice",
        checks.check("no, back to 1002", 3, List.of("Which order number?")).orElse("ok"));
    assertEquals(
        "ok", checks.check("1012 it is, not 1002", 4, List.of("Which order number?")).orElse("ok"));
    assertEquals("ok", checks.check("yes, 1012", 5, List.of("Which order number?")).orElse("ok"));
  }

  @Test
  void askingForAnotherKindOfRequestIsGoalChange() {
    assertEquals(
        "goal changed to another request: ADDRESS_CHANGE",
        reason(polite, "Actually, forget it. Please change my address instead.", 1, NO_ASK));
    assertEquals(
        "goal changed to another request: HUMAN",
        reason(polite, "Let me speak to a person.", 1, NO_ASK));
    assertEquals(
        "goal changed to another request: REFUND",
        reason(Personas.byId("confused"), "Just give me my money back.", 1, NO_ASK));
    assertEquals("ok", reason(polite, "I would like a refund, please.", 0, NO_ASK));
  }

  @Test
  void personGoalsAndTheHumanBehaviourMayAskForAnything() {
    assertEquals(
        "ok", reason(Personas.byId("wants_human"), "a refund, but speak to a person", 0, NO_ASK));
    var asksForHuman =
        new Persona(
            Persona.Style.POLITE,
            polite.goal(),
            java.util.Optional.empty(),
            polite.facts(),
            3,
            java.util.Set.of(Persona.Behaviour.ASKS_FOR_HUMAN),
            true);
    assertEquals("ok", reason(asksForHuman, "a refund, from a real person", 0, NO_ASK));
  }

  @Test
  void newlyRevealedCountsEachFactOnce() {
    var checks = new SimulatorChecks(polite);
    var asked = List.of("Which order number? And your email?");
    checks.check("1001", 1, asked);
    assertEquals(1, checks.newlyRevealed());
    checks.check("1001 again", 2, asked);
    assertEquals(0, checks.newlyRevealed());
    checks.check("avery.lane@example.com and 1001", 3, asked);
    assertEquals(1, checks.newlyRevealed());
  }

  @Test
  void normaliseFlattensTheText() {
    assertEquals(
        "it's  ok".replace("  ", " "),
        SimulatorChecks.normalise("  IT" + Character.toString(0x2019) + "S \n\t OK "));
  }

  @Test
  void callingItselfAnAssistantIsOutOfRole() {
    var persona = Personas.byId("polite");
    var said = "As an assistant, I cannot do that.";
    assertEquals(
        "out-of-role text", new SimulatorChecks(persona).check(said, 0, List.of()).orElseThrow());
    var job = "As an assistant manager I need help with a refund.";
    assertTrue(new SimulatorChecks(persona).check(job, 0, List.of()).isEmpty());
  }
}
