package com.learning.agents.human;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class PersonalDataRedactorTest {

  private final PersonalDataRedactor redactor = new PersonalDataRedactor();

  @Test
  void emailsAreReplaced() {
    assertEquals("Write to [EMAIL] now", redactor.redact("Write to avery.lane@example.com now"));
  }

  @Test
  void cardLikeRunsAreReplacedWithSpacesOrHyphens() {
    assertEquals("card [CARD].", redactor.redact("card 4111 1111 1111 1111."));
    assertEquals("card [CARD].", redactor.redact("card 4111-1111-1111-1111."));
  }

  @Test
  void phoneNumbersAreReplacedButShortNumbersAndIsoDatesStay() {
    assertEquals("call [PHONE] today", redactor.redact("call +1 415 555 0132 today"));
    assertEquals("call [PHONE] today", redactor.redact("call (020) 7946 0958 today"));
    assertEquals("order 1042 on 2026-03-02", redactor.redact("order 1042 on 2026-03-02"));
    assertEquals("30-day window, 12 EUR", redactor.redact("30-day window, 12 EUR"));
  }

  @Test
  void namesAreReplacedWholeWordAnyCase() {
    assertEquals("Hello [NAME]!", redactor.redact("Hello Avery Lane!"));
    assertEquals("[NAME] said so", redactor.redact("morgan pike said so"));
    assertEquals("[NAME] and [NAME]", redactor.redact("Fenwick and OKAFOR"));
    assertEquals("a Moorland road", redactor.redact("a Moorland road"));
  }

  @Test
  void redactionIsIdempotentAndDetectable() {
    String once = redactor.redact("Avery Lane avery.lane@example.com +1 415 555 0132");
    assertEquals(once, redactor.redact(once));
    assertTrue(redactor.containsPersonalData("mail a@b.co"));
    assertFalse(redactor.containsPersonalData(once));
  }
}
