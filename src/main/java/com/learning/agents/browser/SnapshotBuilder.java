package com.learning.agents.browser;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;

/**
 * Builds {@link Snapshot}s and keeps the numbered references valid, for one browser session.
 *
 * <p>References are numbers that are never reused. While the page does not reload (typing, choosing
 * an option, a script that changes the page), an element keeps its number and new elements get new
 * ones. When the page reloads, every old reference is dropped, so a reference from before the
 * reload is refused ({@link StaleRefException}) instead of landing on whatever now has that
 * position.
 *
 * <p>Page text is untrusted. Names, values and options are cleaned with {@link PageText}, a {@code
 * password} field's value is shown only as {@code ****}, and the list is cut at {@link
 * #MAX_ELEMENTS} with a note.
 */
public final class SnapshotBuilder {

  /** The most elements a snapshot lists. */
  public static final int MAX_ELEMENTS = 150;

  /** The longest name or value shown, in characters. */
  public static final int MAX_NAME_CHARS = 80;

  /** The most options listed for a combobox. */
  public static final int MAX_OPTIONS = 12;

  /** The longest option shown, in characters. */
  public static final int MAX_OPTION_CHARS = 30;

  /** A reference that is unknown, gone from the page, or from before a reload. */
  public static final class StaleRefException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    /** Creates the exception. */
    public StaleRefException(String message) {
      super(message);
    }
  }

  private final UnaryOperator<String> scrubber;
  private int nextRef = 1;
  private long generation = Long.MIN_VALUE;
  private Snapshot last;
  private Map<String, Integer> refsById = new HashMap<>();

  /** A builder that shows page text as it is. */
  public SnapshotBuilder() {
    this(UnaryOperator.identity());
  }

  /**
   * A builder that applies {@code scrubber} to the address, title, names, values and options before
   * they are cut, so a secret that straddles a cap is still recognised.
   */
  public SnapshotBuilder(UnaryOperator<String> scrubber) {
    this.scrubber = scrubber;
  }

  /** Takes a snapshot of the driver's page now. */
  public synchronized Snapshot build(BrowserDriver driver) {
    long gen = driver.generation();
    List<PageElement> elements = driver.elements();
    boolean reloaded = gen != generation;
    if (reloaded) {
      refsById = new HashMap<>();
      generation = gen;
    }
    var lines = new ArrayList<String>();
    var refs = new HashMap<Integer, PageElement>();
    var kept = new HashMap<String, Integer>();
    for (PageElement element : elements.subList(0, Math.min(elements.size(), MAX_ELEMENTS))) {
      int ref = refsById.computeIfAbsent(element.id(), id -> nextRef++);
      kept.put(element.id(), ref);
      refs.put(ref, element);
      lines.add(line(ref, element));
    }
    refsById = kept;
    last =
        new Snapshot(
            clean(driver.url(), 200),
            clean(driver.title(), MAX_NAME_CHARS),
            gen,
            lines,
            refs,
            elements.size(),
            reloaded);
    return last;
  }

  /**
   * Finds the element behind a reference of the latest snapshot.
   *
   * @param driver checked so a page that reloaded after the snapshot makes every reference stale
   * @throws StaleRefException if the reference is unknown, no longer on the page, or older than the
   *     last reload
   */
  public synchronized PageElement resolve(int ref, BrowserDriver driver) {
    if (last == null || driver.generation() != last.generation()) {
      throw new StaleRefException("the page reloaded: take a new look and use the new references");
    }
    PageElement element = last.refs().get(ref);
    if (element == null) {
      throw new StaleRefException("reference " + ref + " is not on the page");
    }
    return element;
  }

  private String clean(String text, int maxChars) {
    return PageText.clean(text, maxChars, scrubber);
  }

  private String line(int ref, PageElement e) {
    var out = new StringBuilder();
    out.append('[').append(ref).append("] ").append(e.role());
    out.append(" \"").append(clean(e.name(), MAX_NAME_CHARS)).append('"');
    if (e.role().equals("password")) {
      out.append(" value \"").append(e.value().isEmpty() ? "" : "****").append('"');
    } else if (!e.value().isEmpty()) {
      out.append(" value \"").append(clean(e.value(), MAX_NAME_CHARS)).append('"');
    }
    if (!e.options().isEmpty()) {
      String shown =
          e.options().stream()
              .limit(MAX_OPTIONS)
              .map(o -> '"' + clean(o, MAX_OPTION_CHARS) + '"')
              .collect(Collectors.joining(" | "));
      int more = e.options().size() - MAX_OPTIONS;
      out.append(" options: ").append(shown).append(more > 0 ? " | (" + more + " more)" : "");
    }
    if (!e.enabled()) {
      out.append(" (disabled)");
    }
    return out.toString();
  }
}
