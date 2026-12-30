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
  void contiguousPhonesIbansLongNumbersAndNonAsciiEmailsAreReplaced() {
    assertEquals("call [PHONE] now", redactor.redact("call 4155550132 now"));
    assertEquals("call [PHONE]", redactor.redact("call +14155550132"));
    assertEquals("iban [ACCOUNT] x", redactor.redact("iban DE89370400440532013000 x"));
    assertEquals("iban [ACCOUNT].", redactor.redact("iban GB29 NWBK 6016 1331 9268 19."));
    assertEquals("acct [NUMBER]", redactor.redact("acct 12345678901234567890"));
    assertEquals("mail [EMAIL]", redactor.redact("mail josé@exämple.com"));
    assertEquals(
        "order 1042, 12.00 EUR, FAQ12 ok", redactor.redact("order 1042, 12.00 EUR, FAQ12 ok"));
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

  @Test
  void numbersWithUnusualSeparatorsAreReplaced() {
    String nbsp = Character.toString(0xA0);
    for (String sep :
        new String[] {nbsp, Character.toString(0x202F), Character.toString(0x2011), "\t", "\n"}) {
      String card = String.join(sep, "4111", "1111", "1111", "1111");
      assertEquals("card [CARD].", redactor.redact("card " + card + "."), sep);
    }
    assertEquals(
        "call [PHONE] now",
        redactor.redact("call " + String.join(nbsp, "+1", "415", "555", "0132") + " now"));
    assertEquals(
        "card [CARD]",
        redactor.redact("card 4111 11" + Character.toString(0x200B) + "11 1111 1111"));
    assertEquals("on 2026-03-02\n2026-03-03", redactor.redact("on 2026-03-02\n2026-03-03"));
  }
}
