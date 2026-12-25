package com.learning.agents.browser;

import java.util.List;

/**
 * One thing on a page, as a {@link BrowserDriver} reports it. The text fields come from the page
 * and are untrusted: {@link SnapshotBuilder} cleans and caps them before they reach a prompt.
 *
 * @param id the driver's handle for the element, stable until the page reloads
 * @param role {@code heading}, {@code text}, {@code status}, {@code link}, {@code button}, {@code
 *     textbox}, {@code password}, {@code combobox} or {@code row}
 * @param name the visible or accessible name
 * @param value the current value of a field; the shown value of a {@code password} field is masked
 *     whatever the driver reports
 * @param enabled false for a disabled control
 * @param commit true for a button that finishes a multi-step action (the last form step)
 * @param options the choices of a {@code combobox}, else empty
 */
public record PageElement(
    String id,
    String role,
    String name,
    String value,
    boolean enabled,
    boolean commit,
    List<String> options) {

  /** Copies the options so the record is immutable. */
  public PageElement {
    options = List.copyOf(options);
  }

  /** A read-only element with no value. */
  public static PageElement of(String id, String role, String name) {
    return new PageElement(id, role, name, "", true, false, List.of());
  }

  /** True for roles a model may click, type into or select from. */
  public boolean actionable() {
    return switch (role) {
      case "link", "button", "textbox", "password", "combobox" -> true;
      default -> false;
    };
  }
}
