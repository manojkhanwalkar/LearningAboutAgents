package com.learning.agents.ingest;

import com.learning.agents.ingest.ParsedDocument.Kind;
import com.learning.agents.ingest.ParsedDocument.Section;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Markdown: optional front matter (title, author, date), sections by heading (a {@code #} inside a
 * fenced code block is not a heading) and a count of tables.
 */
public final class MarkdownExtractor implements Extractor {

  private static final int MAX_FRONT_MATTER_LINES = 20;

  @Override
  public ParsedDocument extract(String name, byte[] bytes, Limits limits) {
    List<String> lines = new String(bytes, StandardCharsets.UTF_8).lines().toList();
    String title = "";
    String author = "";
    String date = "";
    int start = 0;
    if (!lines.isEmpty() && lines.get(0).strip().equals("---")) {
      int end = 1;
      while (end < lines.size()
          && end <= MAX_FRONT_MATTER_LINES
          && !lines.get(end).strip().equals("---")) {
        end++;
      }
      if (end < lines.size() && lines.get(end).strip().equals("---")) {
        for (String line : lines.subList(1, end)) {
          int colon = line.indexOf(':');
          if (colon > 0) {
            String key = line.substring(0, colon).strip().toLowerCase(Locale.ROOT);
            String value = Text.flattenAndCap(line.substring(colon + 1), 120);
            switch (key) {
              case "title" -> title = value;
              case "author" -> author = value;
              case "date" -> date = value;
              default -> {}
            }
          }
        }
        start = end + 1;
      }
    }
    var sections = new ArrayList<Section>();
    var current = new StringBuilder();
    String heading = "Preamble";
    boolean fenced = false;
    int tables = 0;
    for (int i = start; i < lines.size(); i++) {
      String line = lines.get(i);
      String trimmed = line.strip();
      if (trimmed.startsWith("```")) {
        fenced = !fenced;
      }
      if (!fenced && line.startsWith("#")) {
        flush(sections, heading, current);
        heading = Text.flattenAndCap(line.replaceFirst("^#+\\s*", ""), 120);
        if (title.isEmpty() && line.startsWith("# ")) {
          title = heading;
        }
        continue;
      }
      if (!fenced
          && trimmed.startsWith("|")
          && i + 1 < lines.size()
          && isSeparator(lines.get(i + 1))) {
        tables++;
      }
      current.append(line).append('\n');
    }
    flush(sections, heading, current);
    return new ParsedDocument(
        name, Kind.MARKDOWN, title, author, date, 0, sections, tables, List.of());
  }

  private static boolean isSeparator(String line) {
    String trimmed = line.strip();
    return trimmed.contains("-")
        && trimmed.chars().allMatch(c -> c == '|' || c == '-' || c == ':' || c == ' ');
  }

  private static void flush(List<Section> sections, String heading, StringBuilder text) {
    String body = text.toString().strip();
    if (!body.isEmpty()) {
      sections.add(new Section(heading, 0, body));
    }
    text.setLength(0);
  }
}
