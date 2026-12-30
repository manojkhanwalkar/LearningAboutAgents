package com.learning.agents.ingest;

import com.learning.agents.ingest.ParsedDocument.Kind;
import com.learning.agents.ingest.ParsedDocument.Section;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * HTML read as text: tags are stripped, {@code script}, {@code style} and comments are dropped with
 * their content, headings start sections and table cells become {@code |} separated rows. Nothing
 * is fetched and nothing runs: links are not followed and scripts are never evaluated.
 */
public final class HtmlExtractor implements Extractor {

  private static final Set<String> BLOCKS =
      Set.of("p", "div", "br", "li", "ul", "ol", "tr", "table", "section", "article", "pre");
  private static final Set<String> HEADINGS = Set.of("h1", "h2", "h3", "h4", "h5", "h6");

  /** A block tag after this much heading or title text means its end tag is missing. */
  private static final int MAX_HEADING_CHARS = 200;

  @Override
  public ParsedDocument extract(String name, byte[] bytes, Limits limits) {
    String html = new String(bytes, StandardCharsets.UTF_8);
    var sections = new ArrayList<Section>();
    var text = new StringBuilder();
    var titleText = new StringBuilder();
    String heading = "Body";
    String author = "";
    String date = "";
    int tables = 0;
    boolean inTitle = false;
    boolean inHeading = false;
    String open = "";
    var issues = new ArrayList<String>();
    var headingText = new StringBuilder();
    int i = 0;
    while (i < html.length()) {
      char c = html.charAt(i);
      if (c != '<' || !startsTag(html, i)) {
        var target = inTitle ? titleText : inHeading ? headingText : text;
        target.append(c);
        i++;
        continue;
      }
      if (html.startsWith("<!--", i)) {
        int end = html.indexOf("-->", i + 4);
        i = end < 0 ? html.length() : end + 3;
        continue;
      }
      int close = html.indexOf('>', i);
      if (close < 0) {
        break;
      }
      String raw = html.substring(i + 1, close);
      String tag = raw.toLowerCase(Locale.ROOT);
      String tagName = tagName(tag);
      i = close + 1;
      boolean heads = HEADINGS.contains(tagName);
      boolean block = BLOCKS.contains(tagName.replace("/", ""));
      // An unclosed title or heading would swallow the text: put it back in the section.
      if (inHeading && (heads || (block && headingText.length() > MAX_HEADING_CHARS))) {
        inHeading = unclosed(open, headingText, text, issues);
      }
      if (inTitle && (heads || (block && titleText.length() > MAX_HEADING_CHARS))) {
        inTitle = unclosed("title", titleText, text, issues);
      }
      if (tagName.equals("script") || tagName.equals("style")) {
        int end = indexOfIgnoreCase(html, "</" + tagName, i);
        int endClose = end < 0 ? -1 : html.indexOf('>', end);
        i = endClose < 0 ? html.length() : endClose + 1;
      } else if (tagName.equals("title")) {
        inTitle = true;
      } else if (tagName.equals("/title")) {
        inTitle = false;
      } else if (HEADINGS.contains(tagName)) {
        flush(sections, heading, text);
        inHeading = true;
        open = tagName;
        headingText.setLength(0);
      } else if (tagName.startsWith("/") && HEADINGS.contains(tagName.substring(1))) {
        inHeading = false;
        heading = Text.flattenAndCap(decode(headingText.toString()), 120);
      } else if (tagName.equals("meta")) {
        String metaName = attribute(raw, "name").toLowerCase(Locale.ROOT);
        if (metaName.equals("author")) {
          author = Text.flattenAndCap(decode(attribute(raw, "content")), 120);
        } else if (metaName.equals("date")) {
          date = Text.flattenAndCap(decode(attribute(raw, "content")), 40);
        }
      } else if (tagName.equals("td") || tagName.equals("th")) {
        text.append(" | ");
      } else if (tagName.equals("table")) {
        tables++;
        text.append('\n');
      } else if (BLOCKS.contains(tagName) || BLOCKS.contains(tagName.replace("/", ""))) {
        text.append('\n');
      }
    }
    if (inHeading) {
      unclosed(open, headingText, text, issues);
    }
    if (inTitle) {
      unclosed("title", titleText, text, issues);
    }
    flush(sections, heading, text);
    String title = Text.flattenAndCap(decode(titleText.toString()), 120);
    return new ParsedDocument(name, Kind.HTML, title, author, date, 0, sections, tables, issues);
  }

  /** Moves a heading or title that never ended into the text; returns false (no longer inside). */
  private static boolean unclosed(
      String tag, StringBuilder held, StringBuilder text, List<String> issues) {
    text.append(held);
    held.setLength(0);
    issues.add("unclosed " + tag);
    return false;
  }

  /** A {@code <} starts a tag only before a letter, {@code /} or {@code !}; else it is text. */
  private static boolean startsTag(String html, int at) {
    if (at + 1 >= html.length()) {
      return false;
    }
    char next = html.charAt(at + 1);
    return Character.isLetter(next) || next == '/' || next == '!';
  }

  private static int indexOfIgnoreCase(String text, String needle, int from) {
    for (int at = from; at + needle.length() <= text.length(); at++) {
      if (text.regionMatches(true, at, needle, 0, needle.length())) {
        return at;
      }
    }
    return -1;
  }

  private static String tagName(String tag) {
    int end = 0;
    while (end < tag.length()
        && (Character.isLetterOrDigit(tag.charAt(end)) || (end == 0 && tag.charAt(0) == '/'))) {
      end++;
    }
    return tag.substring(0, end);
  }

  /** The value of {@code name="..."} in a tag, or an empty string. Case of the value is kept. */
  private static String attribute(String tag, String name) {
    int at = indexOfIgnoreCase(tag, name + "=", 0);
    if (at < 0) {
      return "";
    }
    int from = at + name.length() + 1;
    if (from >= tag.length()) {
      return "";
    }
    char quote = tag.charAt(from);
    if (quote != '"' && quote != '\'') {
      return "";
    }
    int end = tag.indexOf(quote, from + 1);
    return end < 0 ? "" : tag.substring(from + 1, end);
  }

  private static void flush(List<Section> sections, String heading, StringBuilder text) {
    var out = new StringBuilder();
    for (String line : decode(text.toString()).lines().toList()) {
      String flat = Text.flatten(line);
      if (!flat.isEmpty()) {
        out.append(flat).append('\n');
      }
    }
    if (!out.isEmpty()) {
      sections.add(new Section(heading, 0, out.toString().strip()));
    }
    text.setLength(0);
  }

  private static String decode(String text) {
    return text.replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&nbsp;", " ")
        .replace("&amp;", "&");
  }
}
