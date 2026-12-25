package com.learning.agents.browser;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A compact, numbered view of a page for a model: the address, the title and one line per element,
 * such as {@code [12] button "Export CSV"}.
 *
 * @param url the page address (cleaned)
 * @param title the page title (cleaned)
 * @param generation the {@link BrowserDriver#generation()} the snapshot was taken at
 * @param lines the shown element lines, each starting with its reference
 * @param refs reference to element, for the elements shown
 * @param total how many elements the page has, shown or not
 * @param reloaded true if the page reloaded since the previous snapshot, so earlier references died
 */
public record Snapshot(
    String url,
    String title,
    long generation,
    List<String> lines,
    Map<Integer, PageElement> refs,
    int total,
    boolean reloaded) {

  /** The most changed lines {@link #changesFrom} lists. */
  public static final int MAX_CHANGE_LINES = 10;

  /** Copies the collections so the record is immutable. */
  public Snapshot {
    lines = List.copyOf(lines);
    refs = Map.copyOf(refs);
  }

  /** True when {@link #total} is larger than the number of lines shown. */
  public boolean cut() {
    return total > lines.size();
  }

  /** The text a prompt carries, with a visible note when the element list was cut. */
  public String text() {
    var out = new StringBuilder();
    out.append("url: ").append(url).append('\n');
    out.append("title: \"").append(title).append("\"\n");
    lines.forEach(line -> out.append(line).append('\n'));
    if (cut()) {
      out.append("(showing ")
          .append(lines.size())
          .append(" of ")
          .append(total)
          .append(" elements; ")
          .append(total - lines.size())
          .append(" more are not shown, narrow the page with a search or a filter)\n");
    }
    return out.toString();
  }

  /**
   * What an action changed, as a short list: added lines {@code +}, removed {@code -}, changed
   * {@code ~}. A new page is reported as a new page, not diffed.
   */
  public String changesFrom(Snapshot previous) {
    if (previous == null
        || reloaded
        || !previous.url.equals(url)
        || previous.generation != generation) {
      return "new page \"" + title + "\" with " + total + " elements";
    }
    var changes = new ArrayList<String>();
    Map<Integer, String> before = byRef(previous);
    Map<Integer, String> after = byRef(this);
    after.forEach((ref, line) -> {
      String old = before.get(ref);
      if (old == null) {
        changes.add("+ " + line);
      } else if (!old.equals(line)) {
        changes.add("~ " + line);
      }
    });
    before.forEach((ref, line) -> {
      if (!after.containsKey(ref)) {
        changes.add("- " + line);
      }
    });
    if (changes.isEmpty()) {
      return "no visible change";
    }
    var shown = changes.subList(0, Math.min(changes.size(), MAX_CHANGE_LINES));
    String more =
        changes.size() > shown.size() ? "; " + (changes.size() - shown.size()) + " more" : "";
    return String.join("; ", shown) + more;
  }

  private static Map<Integer, String> byRef(Snapshot s) {
    var map = new LinkedHashMap<Integer, String>();
    for (int i = 0; i < s.lines.size(); i++) {
      String line = s.lines.get(i);
      map.put(Integer.parseInt(line.substring(1, line.indexOf(']'))), line);
    }
    return map;
  }
}
