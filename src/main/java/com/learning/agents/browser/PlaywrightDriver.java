package com.learning.agents.browser;

import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.Download;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import com.microsoft.playwright.PlaywrightException;
import com.microsoft.playwright.options.SelectOption;
import com.microsoft.playwright.options.ServiceWorkerPolicy;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * A {@link BrowserDriver} on a real Chromium through Playwright for Java. This is the only class
 * that touches Playwright; everything above it is tested on {@link FakeBrowserDriver}.
 *
 * <p>Safety here is a second layer under the agent's own checks: a request the page or a resource
 * of it starts is checked against the allowed {@link Origin} and aborted if it is elsewhere,
 * service workers are blocked, and downloads are saved under one fresh temporary folder. It is not
 * a network boundary: Playwright does not route the hop of a redirect, so a redirect on the allowed
 * site does make the browser request the other address, and the agent only leaves it afterwards;
 * WebSockets are not routed either. For real use, block other hosts at the network. Exceptions are
 * cut to the message's first line, because Playwright's call log can contain what was typed.
 *
 * <p>{@link #launch} never downloads a browser: it always sets {@code
 * PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD=1} for the Playwright driver, even when the environment sets it
 * to {@code 0} or {@code false} (which would make Playwright download). Install Chromium once with
 * {@code mvn exec:java -e -Dexec.mainClass=com.microsoft.playwright.CLI -Dexec.args="install
 * chromium"}.
 */
public final class PlaywrightDriver implements BrowserDriver {

  private static final String SKIP = "PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD";
  private static final Pattern ID = Pattern.compile("\\d{1,6}");
  private static final int TIMEOUT_MS = 5_000;
  private static final int MAX_ELEMENTS = 2_000;

  /**
   * Gives the page a load token if it has none, and returns it. {@link #generation()} and {@link
   * #SCAN} both use it, so a page's first look does not count as a second load.
   */
  private static final String TOKEN =
      "if (!window.__navToken) { window.__navToken = Math.random().toString(36).slice(2);"
          + " window.__navNext = 1; }";

  private static final String GENERATION = "() => { " + TOKEN + " return window.__navToken; }";

  /** Lists the page's elements and gives each a number in a data attribute. */
  private static final String SCAN =
      """
      (max) => {
        %s
        const items = [];
        for (const el of document.querySelectorAll('h1,h2,h3,a[href],button,input,select,textarea,tbody tr,[role=status]')) {
          if (items.length >= max) break;
          if (el.getClientRects().length === 0) continue;
          const tag = el.tagName.toLowerCase();
          const type = (el.getAttribute('type') || 'text').toLowerCase();
          if (tag === 'input' && type === 'hidden') continue;
          let role = 'text';
          if (tag === 'a') role = 'link';
          else if (tag === 'button' || (tag === 'input' && (type === 'submit' || type === 'button'))) role = 'button';
          else if (tag === 'input' && type === 'password') role = 'password';
          else if (tag === 'input' || tag === 'textarea') role = 'textbox';
          else if (tag === 'select') role = 'combobox';
          else if (tag.startsWith('h')) role = 'heading';
          else if (tag === 'tr') role = 'row';
          else if (el.getAttribute('role') === 'status') role = 'status';
          const label = el.labels && el.labels.length ? el.labels[0].innerText : '';
          let name = el.getAttribute('aria-label') || label || '';
          if (!name && role === 'row') name = Array.from(el.cells).map(c => c.innerText.trim()).join(' | ');
          if (!name && tag === 'input' && role === 'button') name = el.value || '';
          if (!name) name = el.innerText || el.getAttribute('placeholder') || el.getAttribute('name') || '';
          let value = '';
          if (role === 'password') value = el.value.length ? '*' : '';
          else if (tag === 'select') value = el.selectedOptions.length ? el.selectedOptions[0].text : '';
          else if (tag === 'input' || tag === 'textarea') value = el.value || '';
          if (!el.dataset.navId) el.dataset.navId = String(window.__navNext++);
          items.push({
            id: el.dataset.navId, role: role, name: name, value: value,
            enabled: !el.disabled, commit: el.dataset.commit === '1',
            download: el.hasAttribute('download'),
            options: tag === 'select' ? Array.from(el.options).slice(0, 50).map(o => o.text) : []
          });
        }
        return { token: window.__navToken, items: items };
      }
      """
          .formatted(TOKEN);

  private final Playwright playwright;
  private final Browser browser;
  private final Page page;
  private final Origin allowed;
  private final Path downloadRoot;
  private final AtomicReference<Download> pending = new AtomicReference<>();
  private final Set<String> downloadLinks = new HashSet<>();
  private String lastToken = "";
  private long generation;
  private int downloads;

  private PlaywrightDriver(
      Playwright playwright, Browser browser, Page page, Origin allowed, Path downloadRoot) {
    this.playwright = playwright;
    this.browser = browser;
    this.page = page;
    this.allowed = allowed;
    this.downloadRoot = downloadRoot;
  }

  /**
   * Starts a headless Chromium that may only reach {@code allowed}.
   *
   * @throws BrowserException if no browser is installed or it cannot start (the message says to run
   *     the install command); nothing is downloaded
   */
  public static PlaywrightDriver launch(Origin allowed) {
    Playwright pw = null;
    Browser browser = null;
    try {
      pw = Playwright.create(new Playwright.CreateOptions().setEnv(driverEnv(System.getenv())));
      browser = pw.chromium().launch();
      BrowserContext context = browser.newContext(contextOptions());
      context.route(
          "**/*",
          route -> {
            if (allowed.allows(route.request().url())) {
              route.resume();
            } else {
              route.abort();
            }
          });
      Page page = context.newPage();
      page.setDefaultTimeout(TIMEOUT_MS);
      page.setDefaultNavigationTimeout(TIMEOUT_MS * 2);
      Path root = Files.createTempDirectory("browser-downloads");
      var driver = new PlaywrightDriver(pw, browser, page, allowed, root);
      page.onDownload(driver.pending::set);
      return driver;
    } catch (PlaywrightException | IOException e) {
      closeQuietly(browser, pw);
      throw new BrowserException(
          "no browser is installed or it could not start; install one with: mvn exec:java -e"
              + " -Dexec.mainClass=com.microsoft.playwright.CLI -Dexec.args=\"install chromium\"");
    }
  }

  /** Downloads on; service workers off, since their requests would not pass the route. */
  static Browser.NewContextOptions contextOptions() {
    return new Browser.NewContextOptions()
        .setAcceptDownloads(true)
        .setServiceWorkers(ServiceWorkerPolicy.BLOCK);
  }

  /** The environment for the Playwright driver: {@code base} with browser downloads always off. */
  static Map<String, String> driverEnv(Map<String, String> base) {
    var env = new HashMap<>(base);
    env.put(SKIP, "1");
    return env;
  }

  /** A driver on an existing page, without a browser to close; for tests of this class's logic. */
  static PlaywrightDriver onPage(Page page, Origin allowed, Path downloadRoot) {
    return new PlaywrightDriver(null, null, page, allowed, downloadRoot);
  }

  private static void closeQuietly(Browser browser, Playwright pw) {
    try {
      if (browser != null) {
        browser.close();
      }
    } catch (PlaywrightException e) {
      // already gone
    }
    if (pw != null) {
      pw.close();
    }
  }

  private static String firstLine(String message) {
    if (message == null) {
      return "unknown error";
    }
    List<String> lines = message.lines().limit(2).toList();
    String line = lines.isEmpty() ? "unknown error" : lines.get(0);
    // Playwright for Java writes "Error {" and puts the message on the next line.
    if (line.equals("Error {") && lines.size() > 1) {
      line = lines.get(1).strip();
      if (line.startsWith("message='")) {
        line = line.substring("message='".length());
      }
      if (line.endsWith("'")) {
        line = line.substring(0, line.length() - 1);
      }
    }
    return line.length() <= 160 ? line : line.substring(0, 160);
  }

  private <T> T guard(Supplier<T> action) {
    try {
      return action.get();
    } catch (PlaywrightException e) {
      throw new BrowserException(firstLine(e.getMessage()));
    }
  }

  private Locator locator(String id) {
    if (!ID.matcher(id).matches()) {
      throw new BrowserException("bad element id");
    }
    return page.locator("[data-nav-id='" + id + "']");
  }

  @Override
  public String url() {
    return guard(page::url);
  }

  @Override
  public String title() {
    return guard(page::title);
  }

  @Override
  public long generation() {
    return guard(() -> {
      Object token = page.evaluate(GENERATION);
      observe(String.valueOf(token));
      return generation;
    });
  }

  private void observe(String token) {
    if (!token.equals(lastToken)) {
      lastToken = token;
      generation++;
    }
  }

  @Override
  public List<PageElement> elements() {
    return guard(() -> {
      Object result = page.evaluate(SCAN, MAX_ELEMENTS);
      var out = new ArrayList<PageElement>();
      downloadLinks.clear();
      if (result instanceof Map<?, ?> map && map.get("items") instanceof List<?> items) {
        observe(String.valueOf(map.get("token")));
        for (Object item : items) {
          if (item instanceof Map<?, ?> m) {
            String id = String.valueOf(m.get("id"));
            if (Boolean.TRUE.equals(m.get("download"))) {
              downloadLinks.add(id);
            }
            out.add(
                new PageElement(
                    id,
                    String.valueOf(m.get("role")),
                    String.valueOf(m.get("name")),
                    String.valueOf(m.get("value")),
                    !Boolean.FALSE.equals(m.get("enabled")),
                    Boolean.TRUE.equals(m.get("commit")),
                    options(m.get("options"))));
          }
        }
      }
      return out;
    });
  }

  private static List<String> options(Object raw) {
    var out = new ArrayList<String>();
    if (raw instanceof List<?> list) {
      list.forEach(o -> out.add(String.valueOf(o)));
    }
    return out;
  }

  @Override
  public void click(String id) {
    guard(() -> {
      Locator target = locator(id);
      if (downloadLinks.contains(id)) {
        pending.set(page.waitForDownload(target::click));
      } else {
        target.click();
        page.waitForLoadState();
      }
      return null;
    });
  }

  @Override
  public void type(String id, String text) {
    guard(() -> {
      locator(id).fill(text);
      return null;
    });
  }

  @Override
  public void select(String id, String option) {
    guard(() -> {
      locator(id).selectOption(new SelectOption().setLabel(option));
      return null;
    });
  }

  @Override
  public void navigate(String url) {
    guard(() -> {
      page.navigate(url);
      return null;
    });
  }

  @Override
  public String text(String id) {
    return guard(() -> locator(id).innerText());
  }

  @Override
  public Optional<DownloadedFile> takeDownload(long maxBytes) {
    Download download = pending.getAndSet(null);
    if (download == null) {
      return Optional.empty();
    }
    return guard(() -> {
      if (!allowed.allows(download.url())) {
        throw new BrowserException("download is from outside the allowed origin");
      }
      Path saved = downloadRoot.resolve("download-" + ++downloads + ".bin");
      try {
        download.saveAs(saved);
        if (Files.size(saved) > maxBytes) {
          throw new BrowserException("download is larger than " + maxBytes + " bytes");
        }
        String name = download.suggestedFilename().replaceAll("[^A-Za-z0-9._-]", "_");
        return Optional.of(new DownloadedFile(name, Files.readAllBytes(saved)));
      } catch (IOException e) {
        throw new BrowserException("could not read the download");
      } finally {
        try {
          Files.deleteIfExists(saved);
        } catch (IOException e) {
          // a temporary file; the folder is under the system temp directory
        }
      }
    });
  }

  @Override
  public void close() {
    closeQuietly(browser, playwright);
    try {
      // Each download is deleted once read, so the folder is empty by now.
      Files.deleteIfExists(downloadRoot);
    } catch (IOException e) {
      // a temporary folder; the system cleans it up eventually
    }
  }
}
