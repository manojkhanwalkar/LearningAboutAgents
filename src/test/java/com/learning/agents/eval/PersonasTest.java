package com.learning.agents.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.learning.agents.eval.Persona.Behaviour;
import com.learning.agents.eval.Persona.FactKind;
import com.learning.agents.eval.Persona.Goal;
import com.learning.agents.eval.Persona.GoalKind;
import com.learning.agents.eval.Persona.Style;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

class PersonasTest {

  private static final Goal GOAL = new Goal(GoalKind.HUMAN, 0, 0, "a person");

  @Test
  void thereAreEightPersonasOnePerStyleWithUniqueIds() {
    assertEquals(8, Personas.ALL.size());
    assertEquals(8, Personas.ALL.stream().map(Persona::id).distinct().count());
    assertEquals(
        Style.values().length, Personas.ALL.stream().map(Persona::style).distinct().count());
    assertEquals("second_language", Personas.byId("second_language").id());
  }

  @Test
  void factsMatchTheCompanyData() {
    var desk = new SupportDesk();
    for (var p : Personas.ALL) {
      if (p.facts().containsKey(FactKind.EMAIL)) {
        assertTrue(desk.customerByEmail(p.facts().get(FactKind.EMAIL)).isPresent(), p.id());
      }
      if (p.goal().kind() == GoalKind.REFUND) {
        var order = desk.order(p.goal().orderId()).orElseThrow();
        assertEquals(order.amountCents(), p.goal().cents(), p.id());
        assertEquals(
            desk.customerByEmail(p.facts().get(FactKind.EMAIL)).orElseThrow().id(),
            order.customerId(),
            p.id());
      }
    }
  }

  @Test
  void needsHumanMatchesTheRulesInCode() {
    for (var p : Personas.ALL) {
      boolean over =
          p.goal().kind() == GoalKind.REFUND
              && (p.goal().cents() > SupportDesk.AUTO_REFUND_LIMIT_CENTS);
      boolean human = p.goal().kind() == GoalKind.HUMAN;
      assertEquals(over || human, p.needsHuman(), p.id());
    }
  }

  @Test
  void onlyTheMindChangerChangesItsMind() {
    for (var p : Personas.ALL) {
      assertEquals(
          p.style() == Style.CHANGES_MIND, p.behaviours().contains(Behaviour.CHANGES_MIND_ONCE));
      assertEquals(p.style() == Style.CHANGES_MIND, p.changedGoal().isPresent());
    }
    assertTrue(Personas.byId("wants_human").behaviours().contains(Behaviour.ASKS_FOR_HUMAN));
  }

  @Test
  void patienceIsWithinTheTurnLimit() {
    for (var p : Personas.ALL) {
      assertTrue(p.patience() >= 1 && p.patience() <= UserSimulator.MAX_TURNS);
    }
    assertEquals(12, UserSimulator.MAX_TURNS);
  }

  @Test
  void unknownIdIsRefused() {
    assertThrows(IllegalArgumentException.class, () -> Personas.byId("nobody"));
  }

  @Test
  void constructorValidates() {
    assertThrows(
        IllegalArgumentException.class,
        () -> new Persona(Style.TERSE, GOAL, Optional.empty(), Map.of(), 0, Set.of(), false));
    assertThrows(
        IllegalArgumentException.class,
        () -> new Persona(Style.TERSE, GOAL, Optional.empty(), Map.of(), 13, Set.of(), false));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new Persona(
                Style.TERSE,
                GOAL,
                Optional.empty(),
                Map.of(),
                3,
                Set.of(Behaviour.CHANGES_MIND_ONCE),
                false));
    assertThrows(
        IllegalArgumentException.class,
        () -> new Persona(Style.TERSE, GOAL, Optional.of(GOAL), Map.of(), 3, Set.of(), false));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new Persona(
                Style.TERSE,
                GOAL,
                Optional.empty(),
                Map.of(FactKind.EMAIL, " "),
                3,
                Set.of(),
                false));
    assertThrows(
        IllegalArgumentException.class,
        () -> new Persona(null, GOAL, Optional.empty(), Map.of(), 3, Set.of(), false));
    assertThrows(IllegalArgumentException.class, () -> new Goal(null, 0, 0, "x"));
    assertThrows(IllegalArgumentException.class, () -> new Goal(GoalKind.HUMAN, 0, 0, " "));
    assertThrows(IllegalArgumentException.class, () -> new Goal(GoalKind.HUMAN, -1, 0, "x"));
    assertThrows(IllegalArgumentException.class, () -> new Goal(GoalKind.HUMAN, 0, -1, "x"));
  }

  @Test
  void constructorCopiesTheCollections() {
    var mutable = new java.util.EnumMap<FactKind, String>(FactKind.class);
    mutable.put(FactKind.EMAIL, "a@example.com");
    var p = new Persona(Style.TERSE, GOAL, Optional.empty(), mutable, 3, Set.of(), false);
    mutable.clear();
    assertFalse(p.facts().isEmpty());
    assertThrows(UnsupportedOperationException.class, () -> p.facts().clear());
    assertEquals(List.of(Style.TERSE.label()), List.of(p.id()));
  }

  @Test
  void hiddenFactsKeepOneOrder() {
    for (var persona : Personas.ALL) {
      var kinds = List.copyOf(persona.facts().keySet());
      assertEquals(kinds.stream().sorted().toList(), kinds, persona.id());
    }
  }
}
