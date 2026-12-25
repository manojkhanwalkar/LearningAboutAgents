package com.learning.agents.browser;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import org.junit.jupiter.api.Test;

class SecretsTest {

  @Test
  void scrubsEveryValueAndNeverPrintsOne() {
    var secrets = new Secrets(Map.of("shop_password", "pw-1", "api_key", "key-2"));
    assertEquals("a [secret] b [secret] c", secrets.scrub("a pw-1 b key-2 c"));
    assertTrue(secrets.has("api_key"));
    assertFalse(secrets.has("other"));
    assertFalse(secrets.toString().contains("pw-1"));
    assertTrue(secrets.toString().contains("shop_password"));
    assertEquals("pw-1", secrets.reveal("shop_password").orElseThrow());
    assertTrue(secrets.reveal("nope").isEmpty());
  }

  @Test
  void refusesBadNamesAndEmptyValues() {
    assertThrows(IllegalArgumentException.class, () -> new Secrets(Map.of("Bad Name", "x")));
    assertThrows(IllegalArgumentException.class, () -> new Secrets(Map.of("ok_name", "")));
  }
}
