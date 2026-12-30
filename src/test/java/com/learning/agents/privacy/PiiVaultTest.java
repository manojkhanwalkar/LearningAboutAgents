package com.learning.agents.privacy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Set;
import org.junit.jupiter.api.Test;

class PiiVaultTest {

  private static final Clock CLOCK =
      Clock.fixed(Instant.parse("2026-12-26T09:00:00Z"), ZoneOffset.UTC);
  private final PiiVault vault = new PiiVault(CLOCK);

  @Test
  void onlyTheOwnerRestoresAndDenialIsAuditedByIdOnly() {
    vault.open("c1", "alice");
    String token = vault.tokenFor("c1", PiiRedaction.Type.EMAIL, "alice@secret.example");
    var denied = vault.restore("c1", "mallory", "hi " + token);
    assertTrue(denied.denied());
    assertEquals("hi " + token, denied.text());
    assertEquals(0, denied.restored());
    var ok = vault.restore("c1", "alice", "hi " + token);
    assertEquals("hi alice@secret.example", ok.text());
    assertEquals(1, ok.restored());
    var audit = vault.auditTrail();
    assertEquals("restore-denied", audit.get(0).action());
    assertEquals("mallory", audit.get(0).requester());
    assertFalse(audit.toString().contains("secret"));
    assertEquals(Instant.parse("2026-12-26T09:00:00Z"), audit.get(0).at());
  }

  @Test
  void roleBasedAccessCheckCanWidenAccess() {
    var custom = new PiiVault(CLOCK, (requester, owner) -> requester.equals("privacy-officer"));
    custom.open("c1", "alice");
    String token = custom.tokenFor("c1", PiiRedaction.Type.PERSON, "Alice Roe");
    assertTrue(custom.restore("c1", "alice", token).denied());
    assertEquals("Alice Roe", custom.restore("c1", "privacy-officer", token).text());
    assertTrue(custom.restore("c1", null, token).denied());
    assertEquals("null", custom.auditTrail().get(2).requester());
  }

  @Test
  void anUnknownConversationRestoresNothing() {
    var result = vault.restore("none", "alice", "<EMAIL_1>");
    assertEquals("<EMAIL_1>", result.text());
    assertFalse(result.denied());
  }

  @Test
  void tokenIsNeverRestoredUnderAnotherConversationId() {
    vault.open("c1", "alice");
    String token = vault.tokenFor("c1", PiiRedaction.Type.EMAIL, "alice@secret.example");
    assertEquals(token, vault.restore("c2", "alice", token).text());
    vault.open("c2", "alice");
    var other = vault.restore("c2", "alice", token);
    assertEquals(token, other.text());
    assertEquals(1, other.unknown());
  }

  @Test
  void anotherOwnerCannotTakeOverAnOpenConversation() {
    assertTrue(vault.open("c1", "alice"));
    assertTrue(vault.open("c1", "alice"));
    assertFalse(vault.open("c1", "bob"));
    assertEquals(1, vault.refusals());
  }

  @Test
  void idsAreValidated() {
    assertThrows(IllegalArgumentException.class, () -> vault.open("../x", "alice"));
    assertThrows(IllegalArgumentException.class, () -> vault.open("c1", "a b"));
    assertThrows(IllegalArgumentException.class, () -> vault.open(null, "a"));
  }

  @Test
  void conversationsAreBounded() {
    for (int i = 0; i < PiiVault.MAX_CONVERSATIONS; i++) {
      assertTrue(vault.open("c" + i, "u"));
    }
    assertFalse(vault.open("overflow", "u"));
    assertEquals(PiiVault.MAX_CONVERSATIONS, vault.conversationCount());
    assertEquals(
        "<EMAIL_UNSTORED>", vault.tokenFor("overflow", PiiRedaction.Type.EMAIL, "x@y.example"));
  }

  @Test
  void valuesAreBoundedAndOverflowIsUnrestorable() {
    vault.open("c1", "u");
    for (int i = 0; i < PiiVault.MAX_VALUES; i++) {
      assertEquals(
          "<PHONE_" + (i + 1) + ">", vault.tokenFor("c1", PiiRedaction.Type.PHONE, "555000" + i));
    }
    assertEquals("<PHONE_UNSTORED>", vault.tokenFor("c1", PiiRedaction.Type.PHONE, "999"));
    assertEquals(
        "<PHONE_UNSTORED>", vault.tokenFor("c1", PiiRedaction.Type.PHONE, "x".repeat(300)));
    assertEquals("<PHONE_1>", vault.tokenFor("c1", PiiRedaction.Type.PHONE, "555 000 0"));
  }

  @Test
  void theAuditTrailIsBounded() {
    vault.open("c1", "u");
    for (int i = 0; i < PiiVault.MAX_AUDIT + 3; i++) {
      vault.restore("c1", "x", "t");
    }
    assertEquals(PiiVault.MAX_AUDIT, vault.auditTrail().size());
    assertEquals(3, vault.droppedAudit());
  }

  @Test
  void deleteRemovesTheMappingOnceAndListsByOwner() {
    vault.open("c1", "alice");
    vault.open("c2", "alice");
    vault.open("c3", "bob");
    vault.tokenFor("c1", PiiRedaction.Type.EMAIL, "a@x.example");
    vault.tokenFor("c1", PiiRedaction.Type.PERSON, "Al Roe");
    assertEquals(java.util.List.of("c1", "c2"), vault.conversationsOf("alice"));
    assertEquals(java.util.List.of("<EMAIL_1>", "<PERSON_1>"), vault.tokensOf("c1"));
    assertEquals(Set.of("a@x.example", "Al Roe"), vault.rawValuesOf("alice"));
    assertEquals(2, vault.delete("c1"));
    assertEquals(0, vault.delete("c1"));
    assertEquals(java.util.List.of(), vault.tokensOf("c1"));
    assertEquals("delete", vault.auditTrail().get(0).action());
    assertEquals(2, vault.auditTrail().get(0).count());
    assertTrue(vault.toString().contains("conversations=2"));
  }

  @Test
  void overlongValueIsUnrestorableAndCallerIdsAreNeverAuditedRaw() {
    vault.open("c1", "owner");
    String longValue = "a".repeat(PiiVault.MAX_VALUE_CHARS + 1);
    assertEquals("<PERSON_UNSTORED>", vault.tokenFor("c1", PiiRedaction.Type.PERSON, longValue));
    assertEquals("<PERSON_1>", vault.tokenFor("c1", PiiRedaction.Type.PERSON, "a".repeat(200)));
    vault.restore("c1", "alice@example.com", "<PERSON_1>");
    var last = vault.auditTrail().get(vault.auditTrail().size() - 1);
    assertEquals("restore-denied", last.action());
    assertEquals("(invalid-id)", last.requester());
  }

  private static String arabic(String ascii) {
    var out = new StringBuilder();
    ascii
        .chars()
        .forEach(c -> out.appendCodePoint(Character.isDigit(c) ? 0x0660 + c - '0' : c));
    return out.toString();
  }

  @Test
  void numbersInOtherDigitsGetTheirOwnPlaceholders() {
    vault.open("c1", "alice");
    var redaction = PiiRedaction.rulesOnly(vault);
    String text = "call " + arabic("020 7946 0321") + ", or " + arabic("020 7946 0999");
    String safe = redaction.redact("c1", text);
    assertEquals("call <PHONE_1>, or <PHONE_2>", safe);
    assertEquals(text, vault.restore("c1", "alice", safe).text());
    assertEquals("<PHONE_1>", redaction.redact("c1", "020 7946 0321"));
  }
}
