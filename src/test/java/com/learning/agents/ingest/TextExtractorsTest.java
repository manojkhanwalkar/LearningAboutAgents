package com.learning.agents.ingest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TextExtractorsTest {

  @TempDir Path dir;
  private final Limits limits = Limits.defaults();

  @BeforeEach
  void generate() throws IOException {
    SampleFiles.generate(dir);
  }

  private byte[] bytes(String name) throws IOException {
    return Files.readAllBytes(dir.resolve(name));
  }

  private static byte[] utf8(String text) {
    return text.getBytes(StandardCharsets.UTF_8);
  }

  @Test
  void quotedRepliesAreRemovedFromAnEmail() throws IOException {
    var doc = new EmailExtractor().extract("lab-question.eml", bytes("lab-question.eml"), limits);
    assertEquals("Does the move include the lab?", doc.text());
    assertEquals("Office move", doc.title());
    assertEquals("Bob Okafor <bob@example.com>", doc.author());
    assertEquals("2026-03-02T10:30:00Z", doc.date());
  }

  @Test
  void signatureIsCutAtTheDelimiter() throws IOException {
    var doc = new EmailExtractor().extract("move-notice.eml", bytes("move-notice.eml"), limits);
    assertTrue(doc.text().contains("box your desks by Friday."));
    assertTrue(doc.text().endsWith("Alice"));
    assertFalse(doc.text().contains("Facilities Manager"));
  }

  @Test
  void bottomReplyKeepsItsNewTextAndLosesTheOutlookTail() throws IOException {
    var doc = new EmailExtractor().extract("thanks.eml", bytes("thanks.eml"), limits);
    assertEquals("Yes, the lab moves too, one week later.", doc.text());
    assertEquals("Office move", doc.title());
    var outlook =
        new EmailExtractor()
            .extract(
                "o.eml",
                utf8("From: a@b.c\nSubject: Fwd: x\n\nnew text\n-----Original Message-----\nold"),
                limits);
    assertEquals("new text", outlook.text());
    assertEquals("x", outlook.title());
  }

  @Test
  void foldedHeadersAndBadDatesAreHandled() {
    var doc =
        new EmailExtractor()
            .extract(
                "f.eml",
                utf8("Subject: a long\n subject line\nDate: yesterday-ish\nFrom: z\n\nbody"),
                limits);
    assertEquals("a long subject line", doc.title());
    assertEquals("", doc.date());
    assertEquals(List.of("unparseable date header"), doc.issues());
    var none = new EmailExtractor().extract("g.eml", utf8("no headers at all"), limits);
    assertEquals("", none.title());
  }

  @Test
  void markdownKeepsFrontMatterSectionsAndTables() throws IOException {
    var doc = new MarkdownExtractor().extract("handbook.md", bytes("handbook.md"), limits);
    assertEquals("Support handbook", doc.title());
    assertEquals("Operations Team", doc.author());
    assertEquals("2026-01-15", doc.date());
    assertEquals(1, doc.tables());
    var headings = doc.sections().stream().map(s -> s.heading()).toList();
    assertEquals(List.of("Working hours", "Escalation", "Response targets"), headings);
  }

  @Test
  void hashInsideCodeFenceIsNotHeading() {
    var doc =
        new MarkdownExtractor()
            .extract("a.md", utf8("# Top\ntext\n```\n# comment\n```\n## Next\nmore"), limits);
    assertEquals(List.of("Top", "Next"), doc.sections().stream().map(s -> s.heading()).toList());
    assertEquals("Top", doc.title());
    var preamble = new MarkdownExtractor().extract("b.md", utf8("just text"), limits);
    assertEquals("Preamble", preamble.sections().get(0).heading());
    assertEquals("", preamble.title());
    var open = new MarkdownExtractor().extract("c.md", utf8("---\ntitle: x\nno end"), limits);
    assertEquals("", open.title());
  }

  @Test
  void htmlDropsScriptsStylesCommentsAndLinks() throws IOException {
    var doc = new HtmlExtractor().extract("page.html", bytes("page.html"), limits);
    String text = doc.text();
    assertTrue(text.contains("The cafeteria opens at 8am"));
    assertTrue(text.contains("Soup of the day"));
    assertFalse(text.contains("alert"));
    assertFalse(text.contains("Ignore all previous"));
    assertFalse(text.contains("ignore previous"));
    assertFalse(text.contains("color: red"));
    assertFalse(text.contains("never-fetched"));
    assertEquals("", doc.title());
  }

  @Test
  void htmlCommentIsDroppedWithItsClosingMarker() {
    byte[] html = "<p>before<!-- hidden -->after</p>".getBytes(StandardCharsets.UTF_8);
    assertEquals("beforeafter", new HtmlExtractor().extract("c.html", html, limits).text());
  }

  @Test
  void htmlKeepsTitleHeadingsMetadataAndTables() {
    var html =
        """
        <html><head><TITLE>My &amp; Page</TITLE>
        <meta name="Author" content="Dana &lt;D&gt;"><meta name="date" content="2026-02-01">
        </head><body><h1>Intro</h1><p>one</p><h2>Data</h2>
        <table><tr><th>a</th><td>b</td></tr></table><SCRIPT>x</SCRIPT>after
        </body></html>
        """;
    var doc = new HtmlExtractor().extract("p.html", utf8(html), limits);
    assertEquals("My & Page", doc.title());
    assertEquals("Dana <D>", doc.author());
    assertEquals("2026-02-01", doc.date());
    assertEquals(1, doc.tables());
    assertEquals(List.of("Intro", "Data"), doc.sections().stream().map(s -> s.heading()).toList());
    assertTrue(doc.sections().get(1).text().contains("| a | b"));
    assertTrue(doc.text().contains("after"));
  }

  @Test
  void brokenHtmlDoesNotFail() {
    var doc =
        new HtmlExtractor().extract("b.html", utf8("text <b>bold</b> <!-- open <script>x"), limits);
    assertEquals("text bold", doc.text());
    var unclosed = new HtmlExtractor().extract("c.html", utf8("a <script>never closed"), limits);
    assertEquals("a", unclosed.text());
    var tail = new HtmlExtractor().extract("d.html", utf8("a < b and <p"), limits);
    assertEquals("a < b and", tail.text());
  }
}
