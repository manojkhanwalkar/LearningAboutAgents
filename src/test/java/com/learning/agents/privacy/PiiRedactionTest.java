package com.learning.agents.privacy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

class PiiRedactionTest {

  private static final Clock CLOCK =
      Clock.fixed(Instant.parse("2026-12-26T09:00:00Z"), ZoneOffset.UTC);
  private static final String ZWSP = Character.toString(0x200B);
  private static final String FULL_AT = Character.toString(0xFF20);
  private static final String CYRILLIC_A = Character.toString(0x0430);

  private final PiiVault vault = new PiiVault(CLOCK);
  private final PiiRedaction rules = PiiRedaction.rulesOnly(vault);

  private static String fullwidth(String digits) {
    var out = new StringBuilder();
    for (int i = 0; i < digits.length(); i++) {
      char c = digits.charAt(i);
      out.append(Character.isDigit(c) ? Character.toString(0xFF10 + (c - '0')) : String.valueOf(c));
    }
    return out.toString();
  }

  private List<PiiRedaction.Type> types(String text) {
    return rules.detect(text).stream().map(PiiRedaction.Span::type).toList();
  }

  private String found(String text, PiiRedaction.Type type) {
    return rules.detect(text).stream()
        .filter(s -> s.type() == type)
        .map(s -> text.substring(s.start(), s.end()))
        .findFirst()
        .orElse("");
  }

  @Test
  void findsAnEmail() {
    assertEquals(
        "a.b+c@mail.example.org",
        found("mail a.b+c@mail.example.org now", PiiRedaction.Type.EMAIL));
    assertEquals(List.of(), types("a@b is not one"));
  }

  @Test
  void findsPhonesAndIgnoresDatesAndPlainOrderNumbers() {
    assertEquals("+44 20 7946 0958", found("call +44 20 7946 0958.", PiiRedaction.Type.PHONE));
    assertEquals(List.of(), types("shipped 2026-03-02"));
    assertEquals(List.of(), types("order 12345678"));
    assertEquals("0123456789", found("id 0123456789", PiiRedaction.Type.PHONE));
  }

  @Test
  void luhnValidNumberIsCardAndLuhnFailingOneIsNot() {
    assertEquals(List.of(PiiRedaction.Type.CARD), types("pay 4111 1111 1111 1111 now"));
    assertEquals(List.of(), types("pay 4111 1111 1111 1112 now"));
    assertEquals(List.of(PiiRedaction.Type.CARD), types("amex 378282246310005"));
  }

  @Test
  void ibanNeedsTheModulo97CheckAndAcceptsGroupsAndLowerCase() {
    assertEquals(
        "DE89 3704 0044 0532 0130 00",
        found("to DE89 3704 0044 0532 0130 00 ok", PiiRedaction.Type.IBAN));
    assertEquals(
        "gb82west12345698765432", found("to gb82west12345698765432 ok", PiiRedaction.Type.IBAN));
    assertFalse(types("to DE89 3704 0044 0532 0130 01 ok").contains(PiiRedaction.Type.IBAN));
    assertTrue(PiiRedaction.ibanValid("FR1420041010050500013M02606"));
    assertFalse(PiiRedaction.ibanValid("short"));
    assertFalse(PiiRedaction.ibanValid("DE8937040044053201300!"));
  }

  @Test
  void nationalIdFollowsTheNinoRules() {
    assertEquals("AB 12 34 56 C", found("ni AB 12 34 56 C.", PiiRedaction.Type.NATIONAL_ID));
    assertEquals(List.of(), types("code BG123456A"));
    assertEquals(List.of(), types("code QQ123456C"));
    assertEquals(List.of(), types("code AB123456E"));
  }

  @Test
  void fullwidthDigitsAndAtSignsAreCaught() {
    String card = fullwidth("4111 1111 1111 1111");
    assertEquals(List.of(PiiRedaction.Type.CARD), types("pay " + card + " now"));
    String email = "alice" + FULL_AT + "example.com";
    assertEquals(List.of(PiiRedaction.Type.EMAIL), types("mail " + email));
    assertEquals("mail <EMAIL_1>", openAndRedact("mail " + email));
  }

  private String openAndRedact(String text) {
    vault.open("c1", "u1");
    return rules.redact("c1", text);
  }

  @Test
  void lookalikeLettersAndOtherScriptDigitsAreCaught() {
    assertEquals(
        List.of(PiiRedaction.Type.EMAIL), types("mail " + CYRILLIC_A + "lice@example.com"));
    String arabicIndic = Character.toString(0x0664) + "111 1111 1111 1111";
    assertEquals(List.of(PiiRedaction.Type.CARD), types(arabicIndic));
  }

  @Test
  void zeroWidthCharactersAndOddDashesInsideValuesAreCaught() {
    String card = "4111" + ZWSP + " 1111 11" + ZWSP + "11 1111";
    assertEquals(List.of(PiiRedaction.Type.CARD), types(card));
    String email = "ali" + ZWSP + "ce@exam" + ZWSP + "ple.com";
    assertEquals(List.of(PiiRedaction.Type.EMAIL), types(email));
    String enDash =
        "4111" + Character.toString(0x2013) + "1111" + Character.toString(0x2212) + "1111-1111";
    assertEquals(List.of(PiiRedaction.Type.CARD), types(enDash));
    // the whole original span, zero-width characters included, is replaced
    vault.open("z", "u");
    assertEquals("pay <CARD_1>!", rules.redact("z", "pay " + card + "!"));
  }

  @Test
  void separatorsAndLineBreaksInsideValuesAreCaught() {
    assertEquals(List.of(PiiRedaction.Type.CARD), types("4111.1111.1111.1111"));
    assertEquals(List.of(PiiRedaction.Type.CARD), types("4111 1111\n1111 1111"));
    assertEquals(List.of(PiiRedaction.Type.IBAN), types("DE89 3704\n0044 0532 0130 00"));
    assertEquals(List.of(PiiRedaction.Type.PHONE), types("+44 (20) 7946-0958"));
    assertEquals(List.of(PiiRedaction.Type.EMAIL), types("ALICE@EXAMPLE.COM"));
    assertEquals(
        List.of(PiiRedaction.Type.CARD),
        types("4111" + Character.toString(0x2028) + "1111 1111 1111"));
  }

  private static String digitsOutsideTokens(String redacted) {
    return redacted.replaceAll("<[A-Z_]+_(?:\\d+|UNSTORED)>", "").replaceAll("[^0-9]", "");
  }

  @Test
  void cardAfterShortNumberInTheSameRunIsCaught() {
    vault.open("z", "user-z");
    assertEquals("1. <CARD_1>", rules.redact("z", "1. 4111 1111 1111 1111"));
    assertEquals("CVV 123 <CARD_1>", rules.redact("z", "CVV 123 4111 1111 1111 1111"));
    assertEquals("Ref 7 <CARD_2>", rules.redact("z", "Ref 7 5500 0000 0000 0004"));
  }

  @Test
  void spacedDashesAndCrlfWithSpaceInsideValuesAreCaught() {
    assertEquals(List.of(PiiRedaction.Type.CARD), types("4111 - 1111 - 1111 - 1111"));
    assertEquals(List.of(PiiRedaction.Type.CARD), types("4111 1111 \r\n1111 1111"));
    assertEquals(List.of(PiiRedaction.Type.PHONE), types("+1 - 555 - 010 - 4477"));
    assertEquals(List.of(PiiRedaction.Type.IBAN), types("GB82 - WEST - 1234 - 5698 - 7654 - 32"));
  }

  @Test
  void runTogetherNumbersLeaveNoDigitsInClearText() {
    assertEquals(
        "call 2026-03-02 <PHONE_UNSTORED>", rules.redact("z", "call 2026-03-02 07700900123"));
    for (String text : List.of("020 7946 0321 07700 900123", "Call 020 7946 0321 - 07700 900123")) {
      assertEquals("", digitsOutsideTokens(rules.redact("z", text)), text);
    }
    assertEquals(List.of(), types("The number 4111 1111 1111 1112 was mistyped."));
  }

  @Test
  void listsOfPhoneNumbersLeaveNoDigitsInClearText() {
    var random = new Random(115);
    for (int size : new int[] {2, 3, 5, 8}) {
      for (String between : List.of("\n", " ")) {
        for (int trial = 0; trial < 500; trial++) {
          var list = new ArrayList<String>();
          for (int i = 0; i < size; i++) {
            list.add(
                String.format(
                    Locale.ROOT, "020 7%03d %04d", random.nextInt(1_000), random.nextInt(10_000)));
          }
          String text = String.join(between, list);
          String masked = rules.mask(text);
          assertTrue(masked.chars().noneMatch(Character::isDigit), () -> text + " -> " + masked);
        }
      }
    }
  }

  @Test
  void localNumberBesideMobileLeavesAtMostThreeDigits() {
    assertEquals("[PHONE] [CARD]", rules.mask("07277 793614\n785 6882").replace('\n', ' '));
    var random = new Random(436);
    for (int trial = 0; trial < 5_000; trial++) {
      String local =
          String.format(
              Locale.ROOT, "%03d %04d", 200 + random.nextInt(800), random.nextInt(10_000));
      String mobile =
          String.format(
              Locale.ROOT, "07%03d %06d", random.nextInt(1_000), random.nextInt(1_000_000));
      String text = trial % 2 == 0 ? local + "\n" + mobile : mobile + "\n" + local;
      String masked = rules.mask(text);
      assertTrue(
          masked.chars().filter(Character::isDigit).count() <= 3, () -> text + " -> " + masked);
    }
    assertEquals("CVV 123 [CARD]", rules.mask("CVV 123 4111 1111 1111 1111"));
  }

  @Test
  void everyCardInLongRunIsFoundAndTheRestRedacted() {
    assertEquals(
        "[PHONE] [CARD] [CARD] [PHONE]",
        rules.mask("888888 4111 1111 1111 1111 5500 0000 0000 0004 98765"));
  }

  @Test
  void isoDatesAreLeftAloneBeforeShortNumbers() {
    for (String text :
        List.of("Shipped 2026-03-02 14:05 today", "Shipped 2026-03-02 14 boxes", "on 2026-03-02")) {
      assertEquals(text, rules.mask(text));
    }
    assertEquals("2026-03-02 [PHONE]", rules.mask("2026-03-02 7946 0321"));
    assertEquals("id [PHONE]", rules.mask("id 2026-03-02-1234"));
  }

  @Test
  void shortPhoneNumbersOnConsecutiveLinesAreNotTakenForMistypedCard() {
    assertEquals("[PHONE]", rules.mask("9123 4567\n9876 5432"));
    assertEquals("9123 4567 9876 5432", rules.mask("9123 4567 9876 5432"));
  }

  @Test
  void modelValueOverlappingRuleSpanStillRedactsTheRest() {
    var redaction = withModel(prompt -> "ADDRESS|14 Elm Street, Springfield 62704-1234");
    assertEquals(
        "I live at [ADDRESS] [PHONE].",
        redaction.mask("I live at 14 Elm Street, Springfield 62704-1234."));
  }

  @Test
  void theLongerModelNameIsNotCutByTheShorterOne() {
    var redaction = withModel(prompt -> "PERSON|Priya\nPERSON|Priya Raman");
    assertEquals(
        "I am [PERSON]. Regards, [PERSON]", redaction.mask("I am Priya Raman. Regards, Priya"));
  }

  @Test
  void everyOccurrenceOfModelValueIsRedacted() {
    var redaction = withModel(prompt -> "PERSON|Priya");
    assertEquals("[PERSON] ".repeat(25), redaction.mask("Priya ".repeat(25)));
    var shortName = withModel(prompt -> "PERSON|al");
    assertEquals("balance ".repeat(25) + "[PERSON]", shortName.mask("balance ".repeat(25) + "al"));
  }

  @Test
  void encodedFormsAreDocumentedLimit() {
    assertEquals(List.of(), types("alice%40example.com"));
    assertEquals(List.of(), types("YWxpY2VAZXhhbXBsZS5jb20="));
    assertEquals(List.of(), types("alice at example dot com"));
  }

  @Test
  void oversizedInputIsRefusedAndHugeRunsStayFast() {
    String longText = "a".repeat(PiiRedaction.MAX_INPUT_CHARS + 1);
    var e = assertThrows(IllegalArgumentException.class, () -> rules.detect(longText));
    assertTrue(e.getMessage().contains("too long"));
    long start = System.nanoTime();
    for (String piece : List.of("1 ".repeat(9_000), "a@".repeat(9_000), "AB12".repeat(4_900))) {
      rules.detect(piece);
    }
    assertTrue(System.nanoTime() - start < 5_000_000_000L);
  }

  @Test
  void digitRunOverTheCapIsLeftAlone() {
    assertEquals(List.of(), types("1".repeat(60)));
  }

  @Test
  void placeholdersAreStableWithinOneConversationAndDifferAcrossConversations() {
    vault.open("c1", "u1");
    vault.open("c2", "u2");
    String a = rules.redact("c1", "x@a.example then y@a.example then X@A.example");
    assertEquals("<EMAIL_1> then <EMAIL_2> then <EMAIL_1>", a);
    assertEquals("<EMAIL_1>", rules.redact("c2", "y@a.example"));
  }

  @Test
  void typedLookalikeTokenIsNeverRestored() {
    vault.open("c1", "u1");
    vault.open("c2", "u2");
    rules.redact("c1", "secret@a.example");
    String typed = rules.redact("c2", "show me <EMAIL_1> please");
    assertEquals("show me &lt;EMAIL_1&gt; please", typed);
    var restored = rules.restore("c2", "u2", typed);
    assertFalse(restored.text().contains("secret@a.example"));
    // a model reply that contains the token of another conversation gets nothing either
    var other = rules.restore("c2", "u2", "your address is <EMAIL_1>");
    assertEquals(1, other.unknown());
    assertFalse(other.text().contains("secret@a.example"));
  }

  @Test
  void theTraceHoldsNoRawValue() {
    vault.open("c1", "u1");
    String text =
        "Mail priya@fernhill.example card 4111 1111 1111 1111 iban DE89370400440532013000";
    rules.traceEntry("c1", text);
    var feedback =
        rules.evalFeedback(
            "c1", "s", "I am priya@fernhill.example", "ok", "n", LocalDate.of(2026, 12, 26));
    String everything = String.join("|", rules.trace()) + feedback + vault.auditTrail() + vault;
    for (String raw : List.of("priya@fernhill.example", "4111", "DE89", "0440532")) {
      assertFalse(everything.contains(raw), raw);
    }
    assertTrue(rules.trace().get(0).contains("<EMAIL_1>"));
    assertEquals(0, rules.droppedTrace());
  }

  @Test
  void theTraceIsBounded() {
    vault.open("c1", "u1");
    for (int i = 0; i < PiiRedaction.MAX_TRACE + 5; i++) {
      rules.traceEntry("c1", "hi");
    }
    assertEquals(PiiRedaction.MAX_TRACE, rules.trace().size());
    assertEquals(5, rules.droppedTrace());
  }

  @Test
  void oneCharacterModelValueIsIgnoredAndCounted() {
    var redaction = withModel(prompt -> "PERSON|a");
    assertEquals(List.of(), redaction.detect("a cat and a dog"));
    assertEquals(1, redaction.ignoredModelLines());
  }

  @Test
  void valuesAreStillRemovedWhenTheConversationIsNotOpen() {
    assertEquals("mail <EMAIL_UNSTORED>", rules.redact("nope", "mail a@b.example"));
    assertEquals(1, vault.refusals());
  }

  // ---- model detector ----------------------------------------------------------------------

  private PiiRedaction withModel(Function<String, String> llm) {
    vault.open("c", "u");
    return new PiiRedaction(llm, vault);
  }

  @Test
  void theModelDetectorFindsNamesAndWholeWordsOnly() {
    var r = withModel(p -> "PERSON|Ann Lee\nADDRESS|9 Mill Lane\nPERSON|Lee");
    String text = "Ann Lee lives at 9 Mill Lane. Annual leave, Lee.";
    var spans = r.detect(text);
    assertEquals(
        List.of("Ann Lee", "9 Mill Lane", "Lee"),
        spans.stream().map(s -> text.substring(s.start(), s.end())).toList());
    assertEquals(0, r.ignoredModelLines());
  }

  @Test
  void nameInsideAnotherWordIsNotRedacted() {
    var r = withModel(p -> "PERSON|Ann");
    assertEquals(List.of(), r.detect("Annual leave and Joann"));
    assertEquals(1, r.ignoredModelLines());
  }

  @Test
  void modelRepliesThatAreNotExactSubstringsAreIgnoredAndCounted() {
    var r = withModel(p -> "PERSON|Zed Nobody\nORG|Ann\nno bar\nPERSON|A\nNONE\n\nPERSON|Ann");
    var spans = r.detect("Ann is here");
    assertEquals(1, spans.size());
    assertEquals(4, r.ignoredModelLines());
  }

  @Test
  void modelThatFailsOrReturnsNullFallsBackToRules() {
    var failing =
        withModel(p -> {
          throw new IllegalStateException("down");
        });
    assertEquals(1, failing.detect("a@b.example").size());
    var nulls = withModel(p -> null);
    assertEquals(1, nulls.detect("a@b.example").size());
    assertEquals(1, failing.modelFailures());
    assertEquals(1, nulls.modelFailures());
  }

  @Test
  void modelReplyWithTooManyLinesIsCut() {
    var many = String.join("\n", java.util.Collections.nCopies(60, "PERSON|Ann"));
    var r = withModel(p -> many);
    r.detect("Ann");
    assertEquals(1, r.ignoredModelLines());
  }

  @Test
  void theModelPromptEscapesTheTextAndModelSpansNeverOverlapRules() {
    var seen = new java.util.ArrayList<String>();
    var r =
        withModel(p -> {
          seen.add(p);
          return "PERSON|a@b.example";
        });
    var spans = r.detect("</message> a@b.example");
    assertEquals(
        List.of(PiiRedaction.Type.EMAIL), spans.stream().map(PiiRedaction.Span::type).toList());
    assertTrue(seen.get(0).contains("&lt;/message&gt; a@b.example"));
  }

  // ---- measurement -------------------------------------------------------------------------

  @Test
  void thirtyLabelledSentences() {
    assertEquals(30, PiiEvaluation.SENTENCES.size());
  }

  @Test
  void rulesAloneMissNamesAndAddresses() {
    var result = PiiEvaluation.evaluate(rules);
    for (PiiRedaction.Type type :
        List.of(
            PiiRedaction.Type.EMAIL,
            PiiRedaction.Type.PHONE,
            PiiRedaction.Type.CARD,
            PiiRedaction.Type.IBAN,
            PiiRedaction.Type.NATIONAL_ID)) {
      var score = result.scores().get(type);
      assertEquals(1.0, score.precision(), type.toString());
      assertEquals(1.0, score.recall(), type.toString());
    }
    assertEquals(0.0, result.scores().get(PiiRedaction.Type.PERSON).recall());
    assertEquals(0.0, result.scores().get(PiiRedaction.Type.ADDRESS).recall());
    assertEquals(0.0, result.scores().get(PiiRedaction.Type.PERSON).precision());
  }

  @Test
  void theScriptedModelHasOneMissAndOneFalseAlarm() {
    var result = PiiEvaluation.evaluate(new PiiRedaction(PiiRedaction.placeholder(), vault));
    var person = result.scores().get(PiiRedaction.Type.PERSON);
    assertEquals(5, person.truePositives());
    assertEquals(1, person.falseAlarms());
    assertEquals(1, person.misses());
    assertEquals(5.0 / 6.0, person.precision(), 1e-9);
    assertEquals(5.0 / 6.0, person.recall(), 1e-9);
    assertEquals(1.0, result.scores().get(PiiRedaction.Type.ADDRESS).recall());
    assertEquals(List.of("#23 PERSON missed: Wei Ling Soo"), result.missed());
    assertEquals(List.of("#24 PERSON false alarm: Mercury"), result.falseAlarmLines());
    String table = PiiEvaluation.format(result);
    assertTrue(table.contains("PERSON"));
    assertTrue(table.contains("0.83"));
  }

  @Test
  void precisionAndRecallMathOnHandValuesAndZeroDenominators() {
    var score = new PiiEvaluation.Score(PiiRedaction.Type.EMAIL, 3, 1, 2);
    assertEquals(0.75, score.precision(), 1e-9);
    assertEquals(0.6, score.recall(), 1e-9);
    var empty = new PiiEvaluation.Score(PiiRedaction.Type.EMAIL, 0, 0, 0);
    assertEquals(0.0, empty.precision());
    assertEquals(0.0, empty.recall());
  }

  @Test
  void modelAddressLabelIsKept() {
    var r = withModel(p -> "ADDRESS|Priya");
    // one label sentence checked by hand through detect()
    assertEquals(PiiRedaction.Type.ADDRESS, r.detect("Hello Priya").get(0).type());
  }

  @Test
  void mainRunsAndShowsTheThreeViews() {
    var out = new java.io.ByteArrayOutputStream();
    var original = System.out;
    System.setOut(new java.io.PrintStream(out, true, java.nio.charset.StandardCharsets.UTF_8));
    try {
      PiiRedaction.main(new String[0]);
    } finally {
      System.setOut(original);
    }
    String text = out.toString(java.nio.charset.StandardCharsets.UTF_8);
    assertTrue(
        text.contains(
            "The model saw:   Hi, I am <PERSON_1>. My email is <EMAIL_1> and card <CARD_1>"));
    assertTrue(text.contains("The user sees:   Thanks Priya Raman."));
    assertTrue(text.contains("Another user:    Thanks <PERSON_1>."));
    String trace = text.lines().filter(l -> l.startsWith("The trace holds")).findFirst().orElse("");
    assertFalse(trace.contains("priya.raman@"));
  }

  @Test
  void maskReplacesValuesWithTypeTagsAndNeverTouchesTheVault() {
    String text =
        "Mail jane" + FULL_AT + "example.com, card " + fullwidth("4111 1111 1111 1111") + ".";
    assertEquals("Mail [EMAIL], card [CARD].", rules.mask(text));
    assertEquals("no personal data here", rules.mask("no personal data here"));
    assertTrue(vault.conversationIds().isEmpty());
    assertEquals("[UNSCANNED_TEXT]", rules.mask("x".repeat(PiiRedaction.MAX_INPUT_CHARS + 1)));
  }
}
