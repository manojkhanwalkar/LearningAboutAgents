package com.learning.agents.browser;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class OriginTest {

  private final Origin origin = Origin.parse("http://127.0.0.1:8080/login");

  @Test
  void allowsOnlyTheExactSchemeHostAndPort() {
    assertTrue(origin.allows("http://127.0.0.1:8080/orders?month=2026-02"));
    assertTrue(origin.allows("HTTP://127.0.0.1:8080"));
    assertFalse(origin.allows("https://127.0.0.1:8080/"));
    assertFalse(origin.allows("http://127.0.0.1:8081/"));
    assertFalse(origin.allows("http://127.0.0.1/"));
    assertFalse(origin.allows("http://localhost:8080/"));
    assertFalse(origin.allows("http://127.1:8080/"));
    assertFalse(origin.allows("http://127.0.0.1.:8080/"));
    assertFalse(origin.allows("http://evil.example:8080/"));
  }

  @Test
  void refusesNonWebSchemesUserInfoAndOddAddresses() {
    for (String bad :
        new String[] {
          "file:///etc/passwd",
          "data:text/html,hi",
          "javascript:alert(1)",
          "about:blank",
          "http://alice@127.0.0.1:8080/",
          "http://alice:pw@127.0.0.1:8080/",
          "http://127.0.0.1:8080@evil.example/",
          "http://127.0.0.1:8080\\@evil.example/",
          "http://127.0.0.1:8080/a b",
          "http://127.0.0.1:8080/\n",
          "http:///orders",
          "//127.0.0.1:8080/",
          "",
          "ftp://127.0.0.1:8080/"
        }) {
      assertFalse(origin.allows(bad), bad);
    }
    assertFalse(origin.allows(null));
    assertFalse(origin.allows("http://127.0.0.1:8080/" + "a".repeat(Origin.MAX_URL_CHARS)));
  }

  @Test
  void resolvesPathsOntoTheOriginAndRefusesEverythingElse() {
    assertEquals("http://127.0.0.1:8080/orders", origin.resolve("/orders"));
    assertEquals("http://127.0.0.1:8080/x", origin.resolve("http://127.0.0.1:8080/x"));
    assertThrows(IllegalArgumentException.class, () -> origin.resolve("//evil.example/x"));
    assertThrows(IllegalArgumentException.class, () -> origin.resolve("/a\\b"));
    assertThrows(IllegalArgumentException.class, () -> origin.resolve("orders"));
    assertThrows(IllegalArgumentException.class, () -> origin.resolve("http://evil.example/"));
  }

  @Test
  void parsesDefaultPortsAndBase() {
    assertEquals(new Origin("https", "shop.test", 443), Origin.parse("https://Shop.test/x"));
    assertEquals("https://shop.test", Origin.parse("https://shop.test/x").base());
    assertEquals("http://shop.test", Origin.parse("http://shop.test").base());
    assertEquals("http://127.0.0.1:8080", origin.base());
    assertThrows(IllegalArgumentException.class, () -> Origin.parse("file:///x"));
    assertThrows(IllegalArgumentException.class, () -> new Origin("ftp", "x", 21));
    assertThrows(IllegalArgumentException.class, () -> new Origin("http", "", 80));
    assertThrows(IllegalArgumentException.class, () -> new Origin("http", "x", 0));
    assertThrows(IllegalArgumentException.class, () -> new Origin("http", "x", 70_000));
  }
}
