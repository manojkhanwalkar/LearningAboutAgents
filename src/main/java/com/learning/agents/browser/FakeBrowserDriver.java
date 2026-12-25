package com.learning.agents.browser;

import com.learning.agents.browser.FakePage.Button;
import com.learning.agents.browser.FakePage.Choice;
import com.learning.agents.browser.FakePage.Field;
import com.learning.agents.browser.FakePage.Form;
import com.learning.agents.browser.FakePage.Heading;
import com.learning.agents.browser.FakePage.Link;
import com.learning.agents.browser.FakePage.Row;
import com.learning.agents.browser.FakePage.Text;
import java.net.URI;
import java.net.URISyntaxException;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * An in-memory browser on a {@link FakeSite}: no network and no real browser. It behaves like one
 * where the agent can tell: a click on a link or a button loads a new page (the {@linkplain
 * #generation() generation} changes), typing and choosing change a value and nothing else, a
 * redirect is followed (also off the site, which is how tests exercise the allowlist), and a
 * download link stores a file for {@link #takeDownload}.
 *
 * <p>The site lives at {@link #BASE}, a made-up address; any other address leads to an empty
 * "External site" page.
 */
public final class FakeBrowserDriver implements BrowserDriver {

  /** The address the fake site is served at. */
  public static final String BASE = "http://shop.test";

  private static final int MAX_REDIRECTS = 5;

  private final FakeSite site;
  private final FakeSite.Session session;
  private final Map<String, String> typed = new HashMap<>();
  private String url = "about:blank";
  private FakePage page = new FakePage("", List.of());
  private long generation;
  private FakeSite.Download pending;
  private int closed;
  private final Clock clock;
  private Instant loadedAt;

  /** Opens a browser on {@code site}, on a blank page. */
  public FakeBrowserDriver(FakeSite site) {
    this(site, Clock.systemUTC());
  }

  /**
   * Opens a browser whose pages with delayed rows (see {@link FakePage#rowDelay()}) take their
   * delay from {@code clock}, so a test moves time instead of sleeping.
   */
  public FakeBrowserDriver(FakeSite site, Clock clock) {
    this.clock = clock;
    this.loadedAt = clock.instant();
    this.site = site;
    this.session = site.newSession();
  }

  /** The site's session, so tests can see what a submitted form did. */
  public FakeSite.Session session() {
    return session;
  }

  /** How many times {@link #close} was called, for tests. */
  int closedCount() {
    return closed;
  }

  @Override
  public String url() {
    return url;
  }

  @Override
  public String title() {
    return page.title();
  }

  @Override
  public long generation() {
    return generation;
  }

  @Override
  public List<PageElement> elements() {
    List<PageElement> all = page.elements(typed);
    if (page.rowDelay().isZero() || !clock.instant().isBefore(loadedAt.plus(page.rowDelay()))) {
      return all;
    }
    var shown = new ArrayList<PageElement>();
    for (PageElement e : all) {
      if (!e.role().equals("row")) {
        shown.add(e);
      }
    }
    shown.add(PageElement.of("loading", "status", "Loading orders..."));
    return shown;
  }

  @Override
  public void click(String id) {
    FakePage.Entry entry = page.entry(id);
    String overlay = page.overlayAction();
    if (overlay != null
        && (entry.form() == null || !entry.form().action().startsWith(overlay + "/"))) {
      throw new BrowserException("an overlay covers the page");
    }
    switch (entry.node()) {
      case Link l -> load("GET", l.href(), Map.of());
      case Button b -> submit(entry.form());
      default -> {
        // clicking text or a field changes nothing
      }
    }
  }

  private void submit(Form form) {
    if (form == null) {
      return;
    }
    var params = new LinkedHashMap<String, String>();
    for (FakePage.Entry e : page.entries()) {
      if (form.equals(e.form())) {
        switch (e.node()) {
          case Field f -> params.put(f.param(), typed.getOrDefault(e.id(), f.value()));
          case Choice c -> params.put(c.param(), typed.getOrDefault(e.id(), c.selected()));
          default -> {
            // buttons carry no value
          }
        }
      }
    }
    load(form.method(), form.action(), params);
  }

  @Override
  public void type(String id, String text) {
    if (!(page.entry(id).node() instanceof Field)) {
      throw new BrowserException("element cannot be typed into");
    }
    typed.put(id, text);
  }

  @Override
  public void select(String id, String option) {
    if (!(page.entry(id).node() instanceof Choice c) || !c.options().contains(option)) {
      throw new BrowserException("no such option");
    }
    typed.put(id, option);
  }

  @Override
  public void navigate(String target) {
    load("GET", target, Map.of());
  }

  @Override
  public String text(String id) {
    return switch (page.entry(id).node()) {
      case Heading h -> h.text();
      case Text t -> t.text();
      case Link l -> l.name();
      case Button b -> b.name();
      case Row r -> String.join(" | ", r.cells());
      default ->
          page.elements(typed).stream()
              .filter(e -> e.id().equals(id))
              .findFirst()
              .orElseThrow()
              .value();
    };
  }

  @Override
  public Optional<DownloadedFile> takeDownload(long maxBytes) {
    FakeSite.Download d = pending;
    pending = null;
    if (d == null) {
      return Optional.empty();
    }
    if (d.content().length > maxBytes) {
      throw new BrowserException("download is larger than " + maxBytes + " bytes");
    }
    return Optional.of(
        new DownloadedFile(d.filename().replaceAll("[^A-Za-z0-9._-]", "_"), d.content()));
  }

  @Override
  public void close() {
    closed++;
  }

  /** Follows a request and up to {@link #MAX_REDIRECTS} redirects, like a browser. */
  private void load(String method, String target, Map<String, String> params) {
    String currentUrl = url.startsWith("http") ? url : BASE + "/";
    String method0 = method;
    Map<String, String> params0 = params;
    String next = target;
    for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
      URI uri = resolve(currentUrl, next);
      if (uri == null || !BASE.equals(uri.getScheme() + "://" + uri.getAuthority())) {
        enter(next, new FakePage("External site", List.of(new Heading("External site"))));
        return;
      }
      String path = uri.getPath() == null || uri.getPath().isEmpty() ? "/" : uri.getPath();
      Map<String, String> all = new LinkedHashMap<>(FakeSite.parseParams(uri.getRawQuery()));
      all.putAll(params0);
      FakeSite.Response r = site.handle(session, method0, path, all);
      String full =
          BASE
              + path
              + (method0.equals("GET") && !all.isEmpty() ? "?" + FakeSite.encodeParams(all) : "");
      if (r.location() != null) {
        currentUrl = full;
        next = r.location();
        method0 = "GET";
        params0 = Map.of();
        continue;
      }
      if (r.download() != null) {
        pending = r.download();
        return;
      }
      enter(full, r.page());
      return;
    }
    throw new BrowserException("too many redirects");
  }

  private static URI resolve(String base, String target) {
    try {
      return new URI(base).resolve(new URI(target));
    } catch (URISyntaxException | IllegalArgumentException e) {
      return null;
    }
  }

  private void enter(String newUrl, FakePage newPage) {
    url = newUrl;
    page = newPage;
    loadedAt = clock.instant();
    typed.clear();
    generation++;
  }
}
