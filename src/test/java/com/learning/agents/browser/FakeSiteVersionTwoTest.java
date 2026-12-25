package com.learning.agents.browser;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.learning.agents.fakes.ManualClock;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;

class FakeSiteVersionTwoTest {

  private final ManualClock clock = new ManualClock();
  private final FakeBrowserDriver driver =
      new FakeBrowserDriver(new FakeSite(FakeSite.Variant.V2), clock);

  private PageElement find(String role, String name) {
    return driver.elements().stream()
        .filter(e -> e.role().equals(role) && e.name().equals(name))
        .findFirst()
        .orElseThrow(() -> new AssertionError(role + " " + name));
  }

  private void signIn() {
    driver.navigate(FakeBrowserDriver.BASE + "/login");
    driver.type(find("textbox", "Username").id(), FakeSite.USER);
    driver.type(find("password", "Password").id(), FakeSite.PASSWORD);
    driver.click(find("button", "Sign in").id());
  }

  @Test
  void versionTwoRenamesTheButtonMovesTheFiltersAndShowsBanner() {
    signIn();
    assertTrue(driver.elements().stream().anyMatch(e -> e.name().equals("Download report")));
    assertTrue(driver.elements().stream().noneMatch(e -> e.name().equals("Export CSV")));
    List<String> names = driver.elements().stream().map(PageElement::name).toList();
    assertTrue(names.indexOf("Download report") < names.indexOf("Month"));
    assertTrue(names.contains("Filters"));
    assertTrue(names.contains(FakeSite.NECESSARY_COOKIES));
  }

  @Test
  void theBannerCoversThePageUntilItIsAcceptedAndThenStaysGone() {
    signIn();
    String blocked = find("link", "Download report").id();
    assertThrows(BrowserException.class, () -> driver.click(blocked));
    String filters = find("button", "Apply filters").id();
    assertThrows(BrowserException.class, () -> driver.click(filters));
    driver.click(find("button", FakeSite.NECESSARY_COOKIES).id());
    assertEquals("necessary", driver.session().cookieChoice());
    assertTrue(
        driver.elements().stream().noneMatch(e -> e.name().equals(FakeSite.NECESSARY_COOKIES)));
    driver.click(find("link", "Subscribe to this report").id());
    assertTrue(driver.url().contains("/subscribe/1"));
    driver.navigate(FakeBrowserDriver.BASE + "/orders");
    assertTrue(
        driver.elements().stream().noneMatch(e -> e.name().equals(FakeSite.NECESSARY_COOKIES)));
  }

  @Test
  void theBannerOffersBothChoicesAndRecordsWhichOneWasMade() {
    signIn();
    assertNull(driver.session().cookieChoice());
    driver.click(find("button", FakeSite.ALL_COOKIES).id());
    assertEquals("all", driver.session().cookieChoice());
    assertTrue(driver.elements().stream().noneMatch(e -> e.name().equals(FakeSite.ALL_COOKIES)));
  }

  @Test
  void theTableAppearsOnlyAfterTheDelayOnTheInjectedClock() {
    signIn();
    driver.click(find("button", FakeSite.NECESSARY_COOKIES).id());
    assertTrue(driver.elements().stream().noneMatch(e -> e.role().equals("row")));
    assertTrue(driver.elements().stream().anyMatch(e -> e.name().equals("Loading orders...")));
    clock.advance(Duration.ofMillis(799));
    assertTrue(driver.elements().stream().noneMatch(e -> e.role().equals("row")));
    clock.advance(Duration.ofMillis(1));
    assertTrue(driver.elements().stream().anyMatch(e -> e.role().equals("row")));
    assertTrue(driver.elements().stream().noneMatch(e -> e.name().equals("Loading orders...")));
  }

  @Test
  void versionOneIsUnchanged() {
    var v1 = new FakeBrowserDriver(new FakeSite(FakeSite.Variant.V1), clock);
    v1.navigate(FakeBrowserDriver.BASE + "/login");
    v1.type("e2", FakeSite.USER);
    v1.type("e3", FakeSite.PASSWORD);
    v1.click("e4");
    List<String> names = v1.elements().stream().map(PageElement::name).toList();
    assertTrue(names.contains("Export CSV"));
    assertFalse(names.contains(FakeSite.NECESSARY_COOKIES));
    assertFalse(names.contains("Filters"));
    assertTrue(v1.elements().stream().anyMatch(e -> e.role().equals("row")));
    assertTrue(names.indexOf("Month") < names.indexOf("Export CSV"));
  }

  @Test
  void theHtmlHidesTheRowsUntilTheDelayHasPassed() {
    var delayed =
        new FakePage(
            "t", List.of(new FakePage.Row(List.of("a"))), Duration.ofMillis(800), "/cookies");
    String html = FakeSiteServer.html(delayed);
    assertTrue(html.contains("visibility:hidden"));
    assertTrue(html.contains("800ms"));
    assertEquals("/cookies", delayed.overlayAction());
    assertFalse(FakeSiteServer.html(new FakePage("t", List.of())).contains("<style>"));
  }
}
