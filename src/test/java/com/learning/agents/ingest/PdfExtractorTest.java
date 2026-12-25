package com.learning.agents.ingest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.learning.agents.ingest.ParsedDocument.Section;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PdfExtractorTest {

  @TempDir Path dir;
  private final PdfExtractor extractor = new PdfExtractor(Ocr.absent());

  @BeforeEach
  void generate() throws IOException {
    SampleFiles.generate(dir);
  }

  private ParsedDocument read(String name, PdfExtractor pdf, Limits limits) throws IOException {
    return pdf.extract(name, Files.readAllBytes(dir.resolve(name)), limits);
  }

  private ParsedDocument read(String name) throws IOException {
    return read(name, extractor, Limits.defaults());
  }

  @Test
  void repeatedHeadersAndFootersAreRemoved() throws IOException {
    var doc = read("annual-report.pdf");
    assertFalse(doc.text().contains(SampleFiles.HEADER));
    assertFalse(doc.text().contains("Confidential"));
    assertTrue(doc.text().contains("Support volume grew"));
    assertEquals(3, doc.pages());
  }

  @Test
  void splitTableKeepsItsHeaderOnTheNextPage() throws IOException {
    var doc = read("annual-report.pdf");
    Section page1 = doc.sections().get(0);
    Section page2 = doc.sections().get(1);
    assertTrue(page1.text().contains("| Region | Tickets | Resolved | Backlog |"));
    assertTrue(page1.text().contains("| West | 120 | 110 | 10 |"));
    assertTrue(page2.text().startsWith("| Region | Tickets | Resolved | Backlog |"), page2.text());
    assertTrue(page2.text().contains("| South | 64 | 60 | 4 |"));
    assertTrue(page2.text().contains("| Central | 45 | 44 | 1 |"));
    assertEquals(1, doc.tables());
    assertEquals(2, page2.page());
  }

  @Test
  void repeatedHeaderRowIsNotDuplicated() {
    var pages = List.of(List.of("A\tB", "1\t2"), List.of("A\tB", "3\t4"), List.of("plain text"));
    var built = PdfExtractor.sections(pages);
    assertEquals(1, built.tables());
    assertEquals("| A | B |\n| --- | --- |\n| 3 | 4 |", built.sections().get(1).text());
  }

  @Test
  void singleTabbedLineIsPlainText() {
    var built = PdfExtractor.sections(List.of(List.of("left\tright", "next line")));
    assertEquals(0, built.tables());
    assertEquals("left right\nnext line", built.sections().get(0).text());
  }

  @Test
  void tableDoesNotContinueAcrossAnInterveningTextPage() {
    var pages = List.of(List.of("A\tB", "1\t2"), List.of("text", "x\ty"), List.of("x\ty", "z\tw"));
    var built = PdfExtractor.sections(pages);
    assertEquals(3, built.sections().size());
    assertEquals(2, built.tables());
  }

  @Test
  void lineIsRepeatedOnlyWhenItIsOnMoreThanHalfOfThePages() {
    var four =
        List.of(
            List.of("Head 1", "body a", "foot", "x1"),
            List.of("Head 2", "body b", "foot", "x2"),
            List.of("other", "body c", "foot", "y"),
            List.of("different", "body d", "z", "w"));
    var kept = PdfExtractor.removeRepeated(four);
    assertFalse(kept.get(0).contains("foot"));
    assertTrue(kept.get(0).contains("Head 1"));
    var half =
        List.of(
            List.of("Head 1", "t", "foot", "x1"),
            List.of("Head 2", "t", "foot", "x2"),
            List.of("o1", "t", "p", "q"),
            List.of("o2", "t", "p2", "q2"));
    assertTrue(PdfExtractor.removeRepeated(half).get(0).contains("foot"));
  }

  @Test
  void onlyEdgeLinesAreRemovedAndOnePageIsLeftAlone() {
    var pages =
        List.of(List.of("a1", "a2", "same", "a4", "a5"), List.of("b1", "b2", "same", "b4", "b5"));
    assertTrue(PdfExtractor.removeRepeated(pages).get(0).contains("same"));
    var one = List.of(List.of("h", "text", "f"));
    assertEquals(one, PdfExtractor.removeRepeated(one));
  }

  @Test
  void twoColumnTextKeepsEachColumnTogether() throws IOException {
    String text = read("two-column.pdf").text();
    assertTrue(text.indexOf("Left column sentence 3") < text.indexOf("Right column sentence 1"));
    assertEquals(0, read("two-column.pdf").tables());
  }

  @Test
  void anImageOnlyPageIsFlaggedNotIndexedAsEmptyText() throws IOException {
    var doc = read("scan.pdf");
    assertTrue(doc.sections().isEmpty());
    assertEquals(1, doc.pages());
    assertTrue(doc.issues().get(0).startsWith("needs OCR"), doc.issues().toString());
  }

  @Test
  void ocrTextIsUsedWhenAnEngineIsPresent() throws IOException {
    var ocr =
        new Ocr() {
          @Override
          public Optional<String> recognize(BufferedImage image) {
            assertTrue(image.getWidth() > 0);
            return Optional.of("Scanned words");
          }

          @Override
          public String name() {
            return "fake";
          }
        };
    var doc = read("scan.pdf", new PdfExtractor(ocr), Limits.defaults());
    assertEquals("Scanned words", doc.text());
    assertEquals("OCR used on page 1 (fake)", doc.issues().get(0));
  }

  @Test
  void blankPageIsReportedAsBlankNotAsNeedingOcr() throws IOException {
    var out = dir.resolve("blank.pdf");
    try (var doc = new PDDocument()) {
      doc.addPage(new PDPage());
      doc.save(out.toFile());
    }
    var doc = extractor.extract("blank.pdf", Files.readAllBytes(out), Limits.defaults());
    assertEquals(List.of("blank page 1"), doc.issues());
  }

  @Test
  void metadataIsKept() throws IOException {
    var doc = read("annual-report.pdf");
    assertEquals("Quarterly Operations Report", doc.title());
    assertEquals("Operations Team", doc.author());
    assertEquals("2026-01-15T09:00:00Z", doc.date());
  }

  @Test
  void thePageCapStopsReading() throws IOException {
    var doc =
        read("annual-report.pdf", extractor, new Limits(2_000_000, 2, 200_000, 100, 16_000_000));
    assertEquals(2, doc.pages());
    assertEquals("page cap: read 2 of 3 pages", doc.issues().get(0));
    assertFalse(doc.text().contains("second shift"));
  }

  @Test
  void theCharacterCapStopsReading() throws IOException {
    var doc = read("annual-report.pdf", extractor, new Limits(2_000_000, 50, 150, 100, 16_000_000));
    assertTrue(doc.issues().stream().anyMatch(i -> i.startsWith("character cap")));
    assertTrue(doc.pages() < 3);
  }

  @Test
  void bytesThatAreNotPdfAreRefused() {
    byte[] junk = "%PDF-1.7 this is not a real pdf".getBytes(StandardCharsets.UTF_8);
    assertThrows(IOException.class, () -> extractor.extract("x.pdf", junk, Limits.defaults()));
  }
}
