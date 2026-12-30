package com.learning.agents.browser;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.PlaywrightException;
import com.microsoft.playwright.options.ServiceWorkerPolicy;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests {@link PlaywrightDriver}'s own logic on a stand-in {@link Page} that models only the page
 * state the driver reads: the load token a script sets on {@code window}, which a navigation
 * clears. No browser and no network.
 */
class PlaywrightDriverLogicTest {

  @TempDir Path temp;

  /** A page whose window holds a load token that a navigation clears, like a real reload. */
  private static final class FakeWindow {
    String token;
    int loads;
    final List<String> calls = new ArrayList<>();
    RuntimeException onClick;

    Object evaluate(String script) {
      if (token == null && script.contains("window.__navToken = Math.random()")) {
        token = "t" + loads;
      }
      if (script.contains("querySelectorAll")) {
        Map<String, Object> item =
            Map.of(
                "id",
                "1",
                "role",
                "button",
                "name",
                "Go",
                "value",
                "",
                "enabled",
                true,
                "commit",
                false,
                "download",
                false,
                "options",
                List.of());
        return Map.of("token", token == null ? "" : token, "items", List.of(item));
      }
      return token == null ? "" : token;
    }

    Page page() {
      return (Page)
          Proxy.newProxyInstance(
              Page.class.getClassLoader(),
              new Class<?>[] {Page.class},
              (proxy, method, args) ->
                  switch (method.getName()) {
                    case "evaluate" -> evaluate((String) args[0]);
                    case "navigate" -> {
                      loads++;
                      token = null;
                      calls.add("navigate " + args[0]);
                      yield null;
                    }
                    case "url" -> "http://127.0.0.1:8080/page";
                    case "title" -> "Title";
                    case "locator" -> locator((String) args[0]);
                    case "waitForLoadState" -> null;
                    default -> throw new UnsupportedOperationException(method.getName());
                  });
    }

    private Locator locator(String selector) {
      return (Locator)
          Proxy.newProxyInstance(
              Locator.class.getClassLoader(),
              new Class<?>[] {Locator.class},
              (proxy, method, args) -> {
                calls.add(method.getName() + " " + selector);
                if (method.getName().equals("click") && onClick != null) {
                  throw onClick;
                }
                return method.getName().equals("innerText") ? "inner" : null;
              });
    }
  }

  private PlaywrightDriver driver(FakeWindow window) {
    return PlaywrightDriver.onPage(
        window.page(), Origin.parse("http://127.0.0.1:8080"), temp.resolve("downloads"));
  }

  @Test
  void referencesFromTheFirstLookAtNewPageAreValid() {
    var window = new FakeWindow();
    var driver = driver(window);
    var snapshots = new SnapshotBuilder();
    driver.navigate("http://127.0.0.1:8080/page");
    Snapshot first = snapshots.build(driver);
    int ref = first.refs().keySet().iterator().next();
    assertDoesNotThrow(() -> snapshots.resolve(ref, driver));
    driver.navigate("http://127.0.0.1:8080/page");
    assertThrows(SnapshotBuilder.StaleRefException.class, () -> snapshots.resolve(ref, driver));
    Snapshot second = snapshots.build(driver);
    int newRef = second.refs().keySet().iterator().next();
    assertDoesNotThrow(() -> snapshots.resolve(newRef, driver));
  }

  @Test
  void actionsGoToTheNumberedElementAndErrorsKeepOnlyTheirFirstLine() {
    var window = new FakeWindow();
    var driver = driver(window);
    driver.elements();
    driver.click("1");
    driver.type("1", "x");
    driver.select("1", "a");
    assertEquals("inner", driver.text("1"));
    assertEquals("Title", driver.title());
    assertTrue(window.calls.contains("click [data-nav-id='1']"), window.calls.toString());
    assertTrue(window.calls.contains("fill [data-nav-id='1']"), window.calls.toString());
    assertThrows(BrowserException.class, () -> driver.click("1'] , a[href"));
    window.onClick = new PlaywrightException("Timeout 5000ms exceeded.\ncall log: typed hunter2");
    var e = assertThrows(BrowserException.class, () -> driver.click("1"));
    assertEquals("Timeout 5000ms exceeded.", e.getMessage());
    assertTrue(driver.takeDownload(10).isEmpty());
  }

  @Test
  void theDriverEnvironmentAlwaysTurnsBrowserDownloadsOff() {
    for (String set : List.of("0", "false", "")) {
      var env =
          PlaywrightDriver.driverEnv(Map.of("PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD", set, "A", "b"));
      assertEquals("1", env.get("PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD"));
      assertEquals("b", env.get("A"));
    }
    assertEquals("1", PlaywrightDriver.driverEnv(Map.of()).get("PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD"));
  }

  @Test
  void closeRemovesTheDownloadFolder() throws Exception {
    Files.createDirectories(temp.resolve("downloads"));
    var driver = driver(new FakeWindow());
    driver.close();
    assertFalse(Files.exists(temp.resolve("downloads")));
  }

  @Test
  void javaDriverMessageShapeKeepsItsMessage() {
    var window = new FakeWindow();
    var driver = driver(window);
    window.onClick =
        new PlaywrightException(
            "Error {\n  message='Timeout 5000ms exceeded.\n  name='TimeoutError\n}\n");
    var e = assertThrows(BrowserException.class, () -> driver.click("1"));
    assertEquals("Timeout 5000ms exceeded.", e.getMessage());
  }

  @Test
  void serviceWorkersAreBlockedOnTheContext() {
    var options = PlaywrightDriver.contextOptions();
    assertEquals(ServiceWorkerPolicy.BLOCK, options.serviceWorkers);
    assertEquals(Boolean.TRUE, options.acceptDownloads);
  }
}
