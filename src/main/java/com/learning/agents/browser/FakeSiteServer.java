package com.learning.agents.browser;

import com.learning.agents.browser.FakePage.Button;
import com.learning.agents.browser.FakePage.Choice;
import com.learning.agents.browser.FakePage.Field;
import com.learning.agents.browser.FakePage.Form;
import com.learning.agents.browser.FakePage.Heading;
import com.learning.agents.browser.FakePage.Link;
import com.learning.agents.browser.FakePage.Node;
import com.learning.agents.browser.FakePage.Row;
import com.learning.agents.browser.FakePage.Text;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Serves a {@link FakeSite} over real HTTP on a loopback port chosen by the system, so a real
 * browser ({@link PlaywrightDriver}) can work on it. Bodies are capped, each browser gets a session
 * cookie, and pages are rendered from the same {@link FakePage} tree the in-memory driver reads.
 */
public final class FakeSiteServer implements AutoCloseable {

  /** The largest form body read, in bytes. */
  public static final int MAX_BODY_BYTES = 16 * 1024;

  private static final Pattern SID = Pattern.compile("(?:^|;\\s*)sid=([0-9a-f-]{36})");

  private final FakeSite site;
  private final HttpServer server;
  private final ExecutorService executor = Executors.newFixedThreadPool(4);

  private FakeSiteServer(FakeSite site, HttpServer server) {
    this.site = site;
    this.server = server;
  }

  /** Starts serving {@code site} on a free loopback port. */
  public static FakeSiteServer start(FakeSite site) throws IOException {
    HttpServer http =
        HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    var fake = new FakeSiteServer(site, http);
    http.createContext("/", fake::handle);
    http.setExecutor(fake.executor);
    http.start();
    return fake;
  }

  /** The address the site is served at, such as {@code http://127.0.0.1:41234}. */
  public String baseUrl() {
    return "http://"
        + server.getAddress().getAddress().getHostAddress()
        + ":"
        + server.getAddress().getPort();
  }

  @Override
  public void close() {
    server.stop(0);
    executor.shutdownNow();
  }

  private void handle(HttpExchange ex) throws IOException {
    try (ex) {
      String method = ex.getRequestMethod();
      if (!method.equals("GET") && !method.equals("POST")) {
        send(
            ex,
            405,
            "text/plain; charset=utf-8",
            "method not allowed".getBytes(StandardCharsets.UTF_8));
        return;
      }
      Map<String, String> params = FakeSite.parseParams(ex.getRequestURI().getRawQuery());
      if (method.equals("POST")) {
        byte[] body = ex.getRequestBody().readNBytes(MAX_BODY_BYTES + 1);
        if (body.length > MAX_BODY_BYTES) {
          send(ex, 413, "text/plain; charset=utf-8", "too large".getBytes(StandardCharsets.UTF_8));
          return;
        }
        params.putAll(FakeSite.parseParams(new String(body, StandardCharsets.UTF_8)));
      }
      String cookie = ex.getRequestHeaders().getFirst("Cookie");
      Matcher m = cookie == null ? null : SID.matcher(cookie);
      String sid = m != null && m.find() ? m.group(1) : null;
      FakeSite.Session session = sid == null ? null : site.sessionFor(sid, false);
      if (session == null) {
        sid = UUID.randomUUID().toString();
        session = site.sessionFor(sid, true);
        ex.getResponseHeaders()
            .add("Set-Cookie", "sid=" + sid + "; Path=/; HttpOnly; SameSite=Strict");
      }
      FakeSite.Response r = site.handle(session, method, ex.getRequestURI().getPath(), params);
      if (r.location() != null) {
        ex.getResponseHeaders().add("Location", r.location());
        send(ex, r.status(), "text/plain; charset=utf-8", new byte[0]);
      } else if (r.download() != null) {
        ex.getResponseHeaders()
            .add("Content-Disposition", "attachment; filename=\"" + r.download().filename() + "\"");
        send(ex, 200, r.download().contentType(), r.download().content());
      } else {
        send(
            ex,
            r.status(),
            "text/html; charset=utf-8",
            html(r.page()).getBytes(StandardCharsets.UTF_8));
      }
    }
  }

  private static void send(HttpExchange ex, int status, String type, byte[] body)
      throws IOException {
    ex.getResponseHeaders().add("Content-Type", type);
    ex.getResponseHeaders().add("Cache-Control", "no-store");
    ex.getResponseHeaders().add("X-Content-Type-Options", "nosniff");
    ex.sendResponseHeaders(status, body.length == 0 ? -1 : body.length);
    if (body.length > 0) {
      try (OutputStream out = ex.getResponseBody()) {
        out.write(body);
      }
    }
  }

  /** Renders a page as HTML; every text is escaped. */
  static String html(FakePage page) {
    var out =
        new StringBuilder("<!DOCTYPE html><html lang=\"en\"><head><meta charset=\"utf-8\"><title>");
    out.append(esc(page.title())).append("</title>");
    if (!page.rowDelay().isZero()) {
      out.append("<style>tbody{visibility:hidden;animation:show 0s linear ")
          .append(page.rowDelay().toMillis())
          .append("ms forwards}@keyframes show{to{visibility:visible}}</style>");
    }
    out.append("</head><body><main>");
    boolean inTable = false;
    for (Node node : page.nodes()) {
      boolean row = node instanceof Row;
      if (inTable && !row) {
        out.append("</tbody></table>");
      } else if (!inTable && row) {
        out.append("<table><tbody>");
      }
      inTable = row;
      render(out, node);
    }
    if (inTable) {
      out.append("</tbody></table>");
    }
    return out.append("</main></body></html>").toString();
  }

  private static void render(StringBuilder out, Node node) {
    switch (node) {
      case Heading h -> out.append("<h1>").append(esc(h.text())).append("</h1>");
      case Text t ->
          out.append(t.status() ? "<p role=\"status\">" : "<p>")
              .append(esc(t.text()))
              .append("</p>");
      case Link l ->
          out.append("<p><a href=\"")
              .append(esc(l.href()))
              .append('"')
              .append(l.download() ? " download" : "")
              .append('>')
              .append(esc(l.name()))
              .append("</a></p>");
      case Button b ->
          out.append("<button type=\"submit\"")
              .append(b.commit() ? " data-commit=\"1\"" : "")
              .append('>')
              .append(esc(b.name()))
              .append("</button>");
      case Field f ->
          out.append("<p><label for=\"f_")
              .append(esc(f.param()))
              .append("\">")
              .append(esc(f.label()))
              .append("</label> <input id=\"f_")
              .append(esc(f.param()))
              .append("\" name=\"")
              .append(esc(f.param()))
              .append("\" type=\"")
              .append(f.secret() ? "password" : "text")
              .append("\" value=\"")
              .append(esc(f.value()))
              .append("\"></p>");
      case Choice c -> {
        out.append("<p><label for=\"f_")
            .append(esc(c.param()))
            .append("\">")
            .append(esc(c.label()))
            .append("</label> <select id=\"f_")
            .append(esc(c.param()))
            .append("\" name=\"")
            .append(esc(c.param()))
            .append("\">");
        for (String o : c.options()) {
          out.append("<option")
              .append(o.equals(c.selected()) ? " selected" : "")
              .append('>')
              .append(esc(o))
              .append("</option>");
        }
        out.append("</select></p>");
      }
      case Row r -> {
        out.append("<tr>");
        r.cells().forEach(cell -> out.append("<td>").append(esc(cell)).append("</td>"));
        out.append("</tr>");
      }
      case Form f -> {
        out.append("<form action=\"")
            .append(esc(f.action()))
            .append("\" method=\"")
            .append(f.method().toLowerCase(java.util.Locale.ROOT))
            .append("\">");
        f.children().forEach(child -> render(out, child));
        out.append("</form>");
      }
    }
  }

  private static String esc(String text) {
    return text.replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;");
  }
}
