package com.learning.agents.browser;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/**
 * Runs the sample task against the local site in a real Chromium. Skipped, with a message, when no
 * browser is installed; it never downloads one and never leaves the loopback address.
 */
class PlaywrightDriverTest {

  @Test
  void theSampleTaskRunsInRealBrowser() throws Exception {
    var site = new FakeSite(FakeSite.Variant.V1);
    try (var server = FakeSiteServer.start(site)) {
      Origin origin = Origin.parse(server.baseUrl());
      try (PlaywrightDriver driver = launchOrSkip(origin)) {
        var agent =
            new WebNavigatorAgent(
                WebNavigatorAgent.placeholder(),
                driver,
                origin,
                new Secrets(java.util.Map.of("shop_password", FakeSite.PASSWORD)),
                what -> false,
                java.time.Clock.systemUTC(),
                d -> {},
                line -> {});
        var result = agent.run("Log in and report the best seller", origin.base() + "/login");
        assertEquals(WebNavigatorAgent.Status.DONE, result.status());
        assertTrue(result.bestSeller().isPresent());
        assertTrue(result.answer().contains(result.bestSeller().get().product()));
      }
    }
  }

  private static PlaywrightDriver launchOrSkip(Origin origin) {
    try {
      return PlaywrightDriver.launch(origin);
    } catch (BrowserException e) {
      assumeTrue(false, "skipped: no Chromium installed (" + e.getMessage() + ")");
      return null;
    }
  }

  @Test
  void withoutAnInstalledBrowserLaunchFailsWithAnInstallHintAndDownloadsNothing() {
    Path cache = Path.of(System.getProperty("user.home"), ".cache", "ms-playwright");
    assumeTrue(!Files.exists(cache), "skipped: a Playwright browser cache exists on this machine");
    var e =
        org.junit.jupiter.api.Assertions.assertThrows(
            BrowserException.class,
            () -> PlaywrightDriver.launch(Origin.parse("http://127.0.0.1:1")));
    assertTrue(e.getMessage().contains("install chromium"), e.getMessage());
  }
}
