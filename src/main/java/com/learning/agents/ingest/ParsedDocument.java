package com.learning.agents.ingest;

import java.util.List;
import java.util.stream.Collectors;

/**
 * What an {@link Extractor} makes of one file: sections that keep the structure (headings and page
 * numbers), the number of tables found, metadata, and the issues met on the way.
 *
 * @param source the file name
 * @param kind the detected format
 * @param title the title, or an empty string when the file has none
 * @param author the author or sender, or an empty string
 * @param date an ISO-8601 instant, or an empty string when the file has none or it did not parse
 * @param pages the number of pages read (0 for formats without pages)
 * @param sections the text in reading order; tables are Markdown rows
 * @param tables the number of tables (a table split across pages counts once)
 * @param issues what could not be handled, such as pages that need OCR
 */
public record ParsedDocument(
    String source,
    Kind kind,
    String title,
    String author,
    String date,
    int pages,
    List<Section> sections,
    int tables,
    List<String> issues) {

  /** The formats the pipeline can extract. */
  public enum Kind {
    PDF,
    EMAIL,
    MARKDOWN,
    HTML
  }

  /**
   * One part of a document.
   *
   * @param heading the heading, or a label such as {@code Page 2}
   * @param page the page number, or 0 when the format has no pages
   * @param text the section text
   */
  public record Section(String heading, int page, String text) {}

  /** Copies the lists so the record is immutable. */
  public ParsedDocument {
    sections = List.copyOf(sections);
    issues = List.copyOf(issues);
  }

  /** All the section text, joined by blank lines. */
  public String text() {
    return sections.stream().map(Section::text).collect(Collectors.joining("\n\n"));
  }

  /** The number of characters in {@link #text()} sections (without the joining blank lines). */
  public int characters() {
    return sections.stream().mapToInt(s -> s.text().length()).sum();
  }

  /** A copy with another title. */
  public ParsedDocument withTitle(String newTitle) {
    return new ParsedDocument(
        source, kind, newTitle, author, date, pages, sections, tables, issues);
  }

  /** A copy with other sections. */
  public ParsedDocument withSections(List<Section> newSections) {
    return new ParsedDocument(
        source, kind, title, author, date, pages, newSections, tables, issues);
  }

  /** A copy with one more issue. */
  public ParsedDocument withIssue(String issue) {
    var all = new java.util.ArrayList<>(issues);
    all.add(issue);
    return new ParsedDocument(source, kind, title, author, date, pages, sections, tables, all);
  }
}
