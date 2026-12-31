package com.learning.agents.ingest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.learning.agents.ingest.ParsedDocument.Section;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.zip.DeflaterOutputStream;
import org.apache.pdfbox.cos.COSArray;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.filter.FilterFactory;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.common.PDStream;
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory;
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

  @Test
  void tableRowsAtPageEdgesAreNotTakenForFooters() {
    var pages =
        List.of(
            List.of("Report", "2021\t5\t6", "Page 1"),
            List.of("Report", "2022\t7\t8", "Page 2"),
            List.of("Report", "2023\t9\t1", "Page 3"));
    var kept = PdfExtractor.removeRepeated(pages);
    assertEquals(
        List.of(List.of("2021\t5\t6"), List.of("2022\t7\t8"), List.of("2023\t9\t1")), kept);
  }

  /** A one-page PDF of {@code size} points square holding only a small image. */
  private static byte[] imagePage(float size) throws IOException {
    try (var doc = new PDDocument()) {
      var page = new PDPage(new PDRectangle(size, size));
      doc.addPage(page);
      var image = new BufferedImage(4, 4, BufferedImage.TYPE_INT_RGB);
      try (var cs = new PDPageContentStream(doc, page)) {
        cs.drawImage(LosslessFactory.createFromImage(doc, image), 0, 0, 40, 40);
      }
      var out = new ByteArrayOutputStream();
      doc.save(out);
      return out.toByteArray();
    }
  }

  @Test
  void pagesAreFlaggedWithoutRenderingWhenNoEngineIsPresent() throws IOException {
    var unavailable =
        new Ocr() {
          @Override
          public Optional<String> recognize(BufferedImage image) {
            throw new AssertionError("rendered without an OCR engine");
          }

          @Override
          public String name() {
            return "off";
          }

          @Override
          public boolean available() {
            return false;
          }
        };
    var doc = new PdfExtractor(unavailable).extract("p.pdf", imagePage(14_400), Limits.defaults());
    assertTrue(doc.issues().get(0).startsWith("needs OCR"), doc.issues().toString());
  }

  @Test
  void hugePageIsRenderedWithinThePixelCap() throws IOException {
    var sizes = new java.util.ArrayList<Long>();
    var ocr =
        new Ocr() {
          @Override
          public Optional<String> recognize(BufferedImage image) {
            sizes.add((long) image.getWidth() * image.getHeight());
            return Optional.empty();
          }

          @Override
          public String name() {
            return "fake";
          }
        };
    new PdfExtractor(ocr).extract("p.pdf", imagePage(14_400), Limits.defaults());
    assertEquals(1, sizes.size());
    assertTrue(sizes.get(0) <= PdfExtractor.MAX_RENDER_PIXELS, sizes.toString());
    assertEquals(150 / 72f, PdfExtractor.renderScale(612, 792), 1e-6);
    assertEquals(0f, PdfExtractor.renderScale(0, 792));
  }

  @Test
  void fileWhoseStreamsDecodeToTooMuchIsRefused() throws IOException {
    byte[] bytes;
    try (var doc = new PDDocument()) {
      var page = new PDPage();
      doc.addPage(page);
      var stream = new PDStream(doc);
      try (var out = stream.createOutputStream(COSName.FLATE_DECODE)) {
        byte[] spaces = new byte[1 << 20];
        java.util.Arrays.fill(spaces, (byte) ' ');
        for (long written = 0;
            written <= PdfExtractor.MAX_DECODED_BYTES;
            written += spaces.length) {
          out.write(spaces);
        }
      }
      page.setContents(stream);
      var out = new ByteArrayOutputStream();
      doc.save(out);
      bytes = out.toByteArray();
    }
    assertTrue(bytes.length < Limits.defaults().maxFileBytes());
    var doc = extractor.extract("bomb.pdf", bytes, Limits.defaults());
    assertNotNull(doc);
    assertEquals(0, doc.characters());
    assertTrue(doc.issues().get(0).startsWith("refused: streams decode"), doc.issues().toString());
  }

  /** More spaces than the decoded cap, as one-page content behind the given filters. */
  private static byte[] bombPage(COSName... filters) throws IOException {
    var zipped = new ByteArrayOutputStream();
    boolean runLength = filters[filters.length - 1].equals(COSName.RUN_LENGTH_DECODE);
    boolean ascii = filters[0].equals(COSName.ASCII85_DECODE);
    try (var out = new DeflaterOutputStream(zipped)) {
      // Run length: a count byte of 129 repeats the next byte 128 times.
      byte[] chunk = new byte[1 << 20];
      for (int i = 0; i < chunk.length; i++) {
        chunk[i] = runLength && i % 2 == 0 ? (byte) 129 : (byte) ' ';
      }
      long expands = runLength ? 64 : 1;
      for (long n = 0; n <= PdfExtractor.MAX_DECODED_BYTES; n += chunk.length * expands) {
        out.write(chunk);
      }
    }
    byte[] data = zipped.toByteArray();
    if (ascii) {
      var encoded = new ByteArrayOutputStream();
      FilterFactory.INSTANCE
          .getFilter(COSName.ASCII85_DECODE)
          .encode(new ByteArrayInputStream(data), encoded, new COSDictionary(), 0);
      data = encoded.toByteArray();
    }
    try (var doc = new PDDocument()) {
      var page = new PDPage();
      doc.addPage(page);
      var stream = new PDStream(doc);
      try (var out = stream.getCOSObject().createRawOutputStream()) {
        out.write(data);
      }
      var chain = new COSArray();
      for (COSName filter : filters) {
        chain.add(filter);
      }
      stream.getCOSObject().setItem(COSName.FILTER, chain);
      page.setContents(stream);
      var saved = new ByteArrayOutputStream();
      doc.save(saved);
      return saved.toByteArray();
    }
  }

  private String firstIssue(byte[] bytes) throws IOException {
    var issues = extractor.extract("bomb.pdf", bytes, Limits.defaults()).issues();
    return issues.isEmpty() ? "" : issues.get(0);
  }

  @Test
  void filterChainThatCannotBeMeasuredIsRefused() throws IOException {
    String issue = firstIssue(bombPage(COSName.FLATE_DECODE, COSName.RUN_LENGTH_DECODE));
    assertTrue(issue.startsWith("refused: unsupported stream filter"), issue);
  }

  @Test
  void bombBehindAsciiLayerIsMeasured() throws IOException {
    String issue = firstIssue(bombPage(COSName.ASCII85_DECODE, COSName.FLATE_DECODE));
    assertTrue(issue.startsWith("refused: streams decode"), issue);
  }

  @Test
  void crossReferenceStreamBombIsRefusedBeforeParsing() throws IOException {
    for (String claim : new String[] {"", " /Subtype /Image"}) {
      String issue = firstIssue(crossReferenceBomb(claim));
      assertTrue(issue.startsWith("refused: streams decode"), claim + issue);
    }
  }

  /** A file whose cross-reference stream is a bomb; {@code claim} is added to its dictionary. */
  private static byte[] crossReferenceBomb(String claim) throws IOException {
    var file = new ByteArrayOutputStream();
    write(file, "%PDF-1.7\n");
    int catalog = file.size();
    write(file, "1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n");
    int pages = file.size();
    write(file, "2 0 obj\n<< /Type /Pages /Kids [] /Count 0 >>\nendobj\n");
    final int xref = file.size();
    var zipped = new ByteArrayOutputStream();
    try (var out = new DeflaterOutputStream(zipped)) {
      // The stream leaves itself out of the table, so only the parser ever sees it.
      var table = java.nio.ByteBuffer.allocate(3 * 7);
      for (int offset : new int[] {0, catalog, pages}) {
        table.put((byte) (offset == 0 ? 0 : 1)).putInt(offset).putShort((short) 0);
      }
      out.write(table.array());
      byte[] zeros = new byte[1 << 20];
      for (long n = 0; n <= PdfExtractor.MAX_DECODED_BYTES; n += zeros.length) {
        out.write(zeros);
      }
    }
    write(
        file,
        "3 0 obj\n<< /Type /XRef"
            + claim
            + " /Size 3 /W [1 4 2] /Root 1 0 R /Filter /FlateDecode /Length "
            + zipped.size()
            + " >>\nstream\n");
    zipped.writeTo(file);
    write(file, "\nendstream\nendobj\nstartxref\n" + xref + "\n%%EOF\n");
    return file.toByteArray();
  }

  @Test
  void hostileKeywordsAreScannedInLinearTime() {
    byte[] digits =
        ("1".repeat(100_000) + "stream\nx".repeat(1_000)).getBytes(StandardCharsets.ISO_8859_1);
    byte[] keywords = "stream\nx".repeat(250_000).getBytes(StandardCharsets.ISO_8859_1);
    assertTimeoutPreemptively(
        Duration.ofSeconds(8),
        () -> assertFalse(PdfExtractor.rawDecodedBytesOver(digits, 1 << 20)));
    assertTimeoutPreemptively(
        Duration.ofSeconds(8),
        () -> assertFalse(PdfExtractor.rawDecodedBytesOver(keywords, 1 << 20)));
  }

  private static void write(ByteArrayOutputStream out, String text) {
    out.writeBytes(text.getBytes(StandardCharsets.US_ASCII));
  }

  @Test
  void bodiesThatOverlapAndGiveNoOutputAreRefused() {
    // Each keyword starts a stored block that holds the next keyword; the tail is empty blocks.
    var file = new ByteArrayOutputStream();
    for (int i = 0; i < 200; i++) {
      write(file, "stream\nx.");
      file.writeBytes(new byte[] {0, 9, 0, (byte) ~9, (byte) 0xff});
    }
    write(file, "stream\nx.");
    for (int i = 0; i < 400_000; i++) {
      file.writeBytes(new byte[] {0, 0, 0, (byte) 0xff, (byte) 0xff});
    }
    assertTimeoutPreemptively(
        Duration.ofSeconds(8),
        () -> assertTrue(PdfExtractor.rawDecodedBytesOver(file.toByteArray(), 1 << 24)));
  }

  @Test
  void crossReferenceBombThatFakesItsStartOrAnImageIsRefused() throws Exception {
    byte[] plain = crossReferenceBomb("");
    String text = new String(plain, StandardCharsets.ISO_8859_1);
    int body = text.indexOf("stream\n") + "stream\n".length();
    byte[] spaces = plain.clone();
    spaces[body - 1] = '\r';
    spaces[body] = ' ';
    spaces[body + 1] = ' ';
    assertTrue(PdfExtractor.rawDecodedBytesOver(spaces, PdfExtractor.MAX_DECODED_BYTES));
    byte[] claim = crossReferenceBomb(" /X (9 0 obj /Subtype /Image)");
    assertTrue(PdfExtractor.rawDecodedBytesOver(claim, PdfExtractor.MAX_DECODED_BYTES));
    // A keyword inside the string hides the type, so the claim is believed, up to the image limit.
    byte[] hidden = crossReferenceBomb(" /X (stream 9 0 obj /Subtype /Image)");
    assertFalse(PdfExtractor.rawDecodedBytesOver(hidden, PdfExtractor.MAX_DECODED_BYTES));
    assertTrue(PdfExtractor.rawDecodedBytesOver(hidden, PdfExtractor.MAX_DECODED_BYTES / 8));
  }

  @Test
  void crossReferenceBombWithWrongHeaderIsRefused() throws Exception {
    byte[] bomb = crossReferenceBomb("");
    int body =
        new String(bomb, StandardCharsets.ISO_8859_1).indexOf("stream\n") + "stream\n".length();
    bomb[body] = 0;
    assertTrue(firstIssue(bomb).startsWith("refused: streams decode"));
  }
}
