package com.learning.agents.browser;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * A page of the fake site as a small tree: headings, text, links, forms with fields and buttons,
 * and table rows. {@link FakeSiteServer} renders it as HTML and {@link FakeBrowserDriver} reads it
 * directly, so the real browser and the in-memory driver see the same page.
 */
public final class FakePage {

  /** A part of a page. */
  public sealed interface Node permits Heading, Text, Link, Button, Field, Choice, Row, Form {}

  /** A heading. */
  public record Heading(String text) implements Node {}

  /** A line of read-only text; {@code status} marks a status message. */
  public record Text(String text, boolean status) implements Node {}

  /** A link; {@code download} marks one that offers a file instead of a page. */
  public record Link(String name, String href, boolean download) implements Node {}

  /** A button; {@code commit} marks the one that finishes a multi-step form. */
  public record Button(String name, boolean commit) implements Node {}

  /** A text or password input. */
  public record Field(String param, String label, boolean secret, String value) implements Node {}

  /** A drop-down list. */
  public record Choice(String param, String label, List<String> options, String selected)
      implements Node {}

  /** A table row. */
  public record Row(List<String> cells) implements Node {}

  /** A form; its fields and buttons are the children. */
  public record Form(String action, String method, List<Node> children) implements Node {}

  /** An element of the page with the id the driver hands out and the form around it, if any. */
  public record Entry(String id, Node node, Form form) {}

  private final String title;
  private final List<Node> nodes;
  private final List<Entry> entries = new ArrayList<>();
  private final Duration rowDelay;
  private final String overlayAction;

  /** Creates a page; ids are {@code e1}, {@code e2}, ... in document order. */
  public FakePage(String title, List<Node> nodes) {
    this(title, nodes, Duration.ZERO, null);
  }

  /**
   * Creates a page with two behaviours a real site has.
   *
   * @param rowDelay how long after loading the table rows appear; zero for at once
   * @param overlayAction the path under which the forms that stay usable while an overlay (a cookie
   *     banner) covers the page sit ({@code /cookies} for {@code /cookies/all}), or null for no
   *     overlay
   */
  public FakePage(String title, List<Node> nodes, Duration rowDelay, String overlayAction) {
    this.rowDelay = rowDelay;
    this.overlayAction = overlayAction;
    this.title = title;
    this.nodes = List.copyOf(nodes);
    walk(this.nodes, null);
  }

  private void walk(List<Node> level, Form form) {
    for (Node node : level) {
      if (node instanceof Form f) {
        walk(f.children(), f);
      } else {
        entries.add(new Entry("e" + (entries.size() + 1), node, form));
      }
    }
  }

  /** How long after loading the table rows appear. */
  public Duration rowDelay() {
    return rowDelay;
  }

  /** The path of the forms that work while an overlay covers the page, or null. */
  public String overlayAction() {
    return overlayAction;
  }

  /** The page title. */
  public String title() {
    return title;
  }

  /** The top-level nodes. */
  public List<Node> nodes() {
    return nodes;
  }

  /** Every element in document order. */
  public List<Entry> entries() {
    return entries;
  }

  /** Finds an element by id. */
  public Entry entry(String id) {
    return entries.stream()
        .filter(e -> e.id().equals(id))
        .findFirst()
        .orElseThrow(() -> new BrowserException("no such element"));
  }

  /**
   * The elements as a driver reports them.
   *
   * @param typed values typed or chosen since the page loaded, by element id
   */
  public List<PageElement> elements(Map<String, String> typed) {
    var out = new ArrayList<PageElement>();
    for (Entry e : entries) {
      String id = e.id();
      out.add(
          switch (e.node()) {
            case Heading h -> PageElement.of(id, "heading", h.text());
            case Text t -> PageElement.of(id, t.status() ? "status" : "text", t.text());
            case Link l -> PageElement.of(id, "link", l.name());
            case Button b ->
                new PageElement(id, "button", b.name(), "", true, b.commit(), List.of());
            case Field f ->
                new PageElement(
                    id,
                    f.secret() ? "password" : "textbox",
                    f.label(),
                    typed.getOrDefault(id, f.value()),
                    true,
                    false,
                    List.of());
            case Choice c ->
                new PageElement(
                    id,
                    "combobox",
                    c.label(),
                    typed.getOrDefault(id, c.selected()),
                    true,
                    false,
                    c.options());
            case Row r -> PageElement.of(id, "row", String.join(" | ", r.cells()));
            case Form f -> throw new IllegalStateException("forms are not entries");
          });
    }
    return out;
  }
}
