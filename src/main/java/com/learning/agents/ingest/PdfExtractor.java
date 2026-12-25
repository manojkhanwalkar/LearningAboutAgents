package com.learning.agents.ingest;

import com.learning.agents.ingest.ParsedDocument.Kind;
import com.learning.agents.ingest.ParsedDocument.Section;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.zip.InflaterInputStream;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.COSArray;
import org.apache.pdfbox.cos.COSBase;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.cos.COSObject;
import org.apache.pdfbox.cos.COSObjectKey;
import org.apache.pdfbox.cos.COSStream;
import org.apache.pdfbox.io.MemoryUsageSetting;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.graphics.PDXObject;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.apache.pdfbox.rendering.ImageType;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;

/**
 * PDF text with the page structure kept: lines repeated on most pages (headers and footers) are
 * removed, a table becomes Markdown rows and a table split across pages gets its header row again
 * on the next page, and a page with an image but no text layer is flagged as needing OCR (read
 * through {@link Ocr} when an engine is present). A file whose streams decode to more than {@link
 * #MAX_DECODED_BYTES} is refused, and a page is rendered for OCR only when an engine is present and
 * only within {@link #MAX_RENDER_PIXELS}.
 */
public final class PdfExtractor implements Extractor {

  /** A header or footer is a line among the first or last lines of more than half the pages. */
  static final int EDGE_LINES = 2;

  /** Points between two words that mark a new table cell. */
  static final float CELL_GAP = 12f;

  /** A page with fewer non-blank characters than this has no text layer. */
  static final int MIN_TEXT_CHARS = 1;

  /** The most pixels in a page rendered for OCR, and in one image on such a page. */
  static final long MAX_RENDER_PIXELS = 25_000_000L;

  /**
   * The most bytes all non-image streams of one file may decode to, so a small compressed file
   * cannot expand into minutes of parsing. Images are decoded only when a page is rendered.
   */
  static final long MAX_DECODED_BYTES = 64L * 1024 * 1024;

  private static final Pattern CELL_SPLIT = Pattern.compile("\\s*\\t\\s*");
  private static final int RENDER_DPI = 150;

  private final Ocr ocr;

  /** Uses {@code ocr} for pages without a text layer. */
  public PdfExtractor(Ocr ocr) {
    this.ocr = ocr;
  }

  @Override
  public ParsedDocument extract(String name, byte[] bytes, Limits limits) throws IOException {
    var memory = MemoryUsageSetting.setupMainMemoryOnly(limits.pdfMemoryBytes());
    try (PDDocument doc = Loader.loadPDF(bytes, "", null, null, memory.streamCache)) {
      var issues = new ArrayList<String>();
      if (decodedBytesOver(doc, MAX_DECODED_BYTES)) {
        issues.add("refused: streams decode to over " + MAX_DECODED_BYTES + " bytes");
        return new ParsedDocument(name, Kind.PDF, "", "", "", 0, List.of(), 0, issues);
      }
      int total = doc.getNumberOfPages();
      int count = Math.min(total, limits.maxPages());
      if (count < total) {
        issues.add("page cap: read " + count + " of " + total + " pages");
      }
      var stripper = new GridStripper();
      List<List<String>> pageLines = new ArrayList<>();
      int chars = 0;
      for (int page = 1; page <= count; page++) {
        stripper.setStartPage(page);
        stripper.setEndPage(page);
        String text = stripper.getText(doc);
        if (text.strip().length() < MIN_TEXT_CHARS) {
          text = pageWithoutText(doc, page, issues);
        }
        chars += text.length();
        if (chars > limits.maxChars()) {
          issues.add("character cap: stopped at page " + page);
          break;
        }
        pageLines.add(text.lines().map(String::stripTrailing).filter(l -> !l.isBlank()).toList());
      }
      var sections = sections(removeRepeated(pageLines));
      return new ParsedDocument(
          name,
          Kind.PDF,
          meta(doc.getDocumentInformation().getTitle()),
          meta(doc.getDocumentInformation().getAuthor()),
          isoDate(doc.getDocumentInformation().getCreationDate()),
          pageLines.size(),
          sections.sections(),
          sections.tables(),
          issues);
    }
  }

  /** Text for a page with no text layer: from OCR if available, else empty with an issue. */
  private String pageWithoutText(PDDocument doc, int page, List<String> issues) throws IOException {
    PDPage pdPage = doc.getPage(page - 1);
    long imagePixels = largestImage(pdPage);
    if (imagePixels < 0) {
      issues.add("blank page " + page);
      return "";
    }
    if (!ocr.available()) {
      issues.add("needs OCR: page " + page + " has no text layer (skipped)");
      return "";
    }
    PDRectangle box = pdPage.getCropBox();
    float scale = renderScale(box.getWidth(), box.getHeight());
    if (imagePixels > MAX_RENDER_PIXELS || scale <= 0) {
      issues.add("needs OCR: page " + page + " is too large to render (skipped)");
      return "";
    }
    BufferedImage image = new PDFRenderer(doc).renderImage(page - 1, scale, ImageType.GRAY);
    var read = ocr.recognize(image);
    if (read.isPresent()) {
      issues.add("OCR used on page " + page + " (" + ocr.name() + ")");
      return read.get();
    }
    issues.add("needs OCR: page " + page + " has no text layer (skipped)");
    return "";
  }

  /** The pixels of the page's largest image, or -1 when it has none. */
  private static long largestImage(PDPage page) throws IOException {
    PDResources resources = page.getResources();
    long largest = -1;
    if (resources == null) {
      return largest;
    }
    for (COSName name : resources.getXObjectNames()) {
      PDXObject resource = resources.getXObject(name);
      if (resource instanceof PDImageXObject image) {
        largest = Math.max(largest, (long) image.getWidth() * image.getHeight());
      }
    }
    return largest;
  }

  /**
   * The render scale for a page of {@code width} by {@code height} points: {@code RENDER_DPI}, or
   * less so the image stays within {@link #MAX_RENDER_PIXELS}; 0 for a page with no area.
   */
  static float renderScale(float width, float height) {
    if (!(width > 0) || !(height > 0)) {
      return 0;
    }
    double scale = RENDER_DPI / 72.0;
    double pixels = width * scale * height * scale;
    if (pixels > MAX_RENDER_PIXELS) {
      scale = Math.sqrt(MAX_RENDER_PIXELS / ((double) width * height));
    }
    return (float) scale;
  }

  /**
   * Whether the file's non-image streams decode to more than {@code cap} bytes in all. Each stream
   * is read once, however many pages use it. A {@code FlateDecode} stream is inflated here in
   * chunks (PDFBox's own decoder buffers the whole result in memory, so it cannot be used to
   * measure a bomb); a stream with no filter counts its length; other filters are left to PDFBox. A
   * stream that fails to inflate counts what it gave.
   */
  static boolean decodedBytesOver(PDDocument doc, long cap) {
    long total = 0;
    byte[] buffer = new byte[8192];
    for (COSObjectKey key : List.copyOf(doc.getDocument().getXrefTable().keySet())) {
      COSObject object = doc.getDocument().getObjectFromPool(key);
      COSBase base = object == null ? null : object.getObject();
      if (!(base instanceof COSStream stream)
          || COSName.IMAGE.equals(stream.getCOSName(COSName.SUBTYPE))) {
        continue;
      }
      COSBase filters = stream.getFilters();
      if (filters == null) {
        total += Math.max(0, stream.getLength());
      } else if (isFlateOnly(filters)) {
        try (InputStream in = new InflaterInputStream(stream.createRawInputStream())) {
          int read;
          while (total <= cap && (read = in.read(buffer, 0, buffer.length)) > 0) {
            total += read;
          }
        } catch (IOException e) {
          // A broken stream is left to the text extraction, which reports it.
        }
      }
      if (total > cap) {
        return true;
      }
    }
    return false;
  }

  private static boolean isFlateOnly(COSBase filters) {
    if (filters instanceof COSArray array) {
      return array.size() == 1 && COSName.FLATE_DECODE.equals(array.getObject(0));
    }
    return COSName.FLATE_DECODE.equals(filters);
  }

  private static String meta(String value) {
    return value == null ? "" : Text.flattenAndCap(value, 120);
  }

  private static String isoDate(Calendar calendar) {
    return calendar == null ? "" : calendar.toInstant().toString();
  }

  /**
   * Removes lines that repeat among the first or last {@link #EDGE_LINES} lines of more than half
   * of the pages that have text (page numbers count as the same line). Needs two such pages. Table
   * rows (lines with a cell gap) are kept.
   */
  static List<List<String>> removeRepeated(List<List<String>> pages) {
    long textPages = pages.stream().filter(p -> !p.isEmpty()).count();
    if (textPages < 2) {
      return pages;
    }
    Map<String, Integer> pagesWith = new HashMap<>();
    for (var lines : pages) {
      Set<String> keys = new HashSet<>();
      for (int i = 0; i < lines.size(); i++) {
        if (isCandidate(lines, i)) {
          keys.add(Text.lineKey(lines.get(i)));
        }
      }
      keys.forEach(key -> pagesWith.merge(key, 1, Integer::sum));
    }
    List<List<String>> kept = new ArrayList<>();
    for (var lines : pages) {
      var page = new ArrayList<String>();
      for (int i = 0; i < lines.size(); i++) {
        boolean repeated =
            isCandidate(lines, i) && pagesWith.get(Text.lineKey(lines.get(i))) * 2 > textPages;
        if (!repeated) {
          page.add(lines.get(i));
        }
      }
      kept.add(page);
    }
    return kept;
  }

  /**
   * An edge line that is not a table row: rows like {@code 2024\t120\t110} fold to the same key on
   * every page, so they are never taken for headers or footers.
   */
  private static boolean isCandidate(List<String> lines, int index) {
    boolean edge = index < EDGE_LINES || index >= lines.size() - EDGE_LINES;
    return edge && lines.get(index).indexOf('\t') < 0;
  }

  /** The sections of a document and how many tables they hold. */
  record Built(List<Section> sections, int tables) {}

  /** Builds one section per page, turning runs of tab-separated lines into Markdown tables. */
  static Built sections(List<List<String>> pages) {
    var sections = new ArrayList<Section>();
    int tables = 0;
    List<String> openHeader = null;
    for (int p = 0; p < pages.size(); p++) {
      var lines = pages.get(p);
      var out = new StringBuilder();
      int i = 0;
      boolean first = true;
      while (i < lines.size()) {
        int end = i;
        while (end < lines.size() && lines.get(end).indexOf('\t') >= 0) {
          end++;
        }
        boolean continued = first && openHeader != null && end > i;
        if (end - i >= 2 || continued) {
          List<List<String>> rows = new ArrayList<>();
          for (int r = i; r < end; r++) {
            rows.add(cells(lines.get(r)));
          }
          List<String> header;
          if (continued) {
            header = openHeader;
            if (Text.lineKey(String.join(" ", rows.get(0)))
                .equals(Text.lineKey(String.join(" ", header)))) {
              rows.remove(0);
            }
          } else {
            header = rows.remove(0);
            tables++;
          }
          appendTable(out, header, rows);
          openHeader = end == lines.size() ? header : null;
          i = end;
        } else {
          int stop = Math.max(end, i + 1);
          for (int r = i; r < stop; r++) {
            out.append(lines.get(r).replace('\t', ' ').strip()).append('\n');
          }
          openHeader = null;
          i = stop;
        }
        first = false;
      }
      if (lines.isEmpty()) {
        openHeader = null;
      }
      if (!out.isEmpty()) {
        sections.add(new Section("Page " + (p + 1), p + 1, out.toString().strip()));
      }
    }
    return new Built(sections, tables);
  }

  private static List<String> cells(String line) {
    return new ArrayList<>(List.of(CELL_SPLIT.split(line.strip(), -1)));
  }

  private static void appendTable(StringBuilder out, List<String> header, List<List<String>> rows) {
    appendRow(out, header, header.size());
    out.append("|").append(" --- |".repeat(header.size())).append('\n');
    for (var row : rows) {
      appendRow(out, row, header.size());
    }
  }

  private static void appendRow(StringBuilder out, List<String> row, int width) {
    out.append('|');
    for (int c = 0; c < width; c++) {
      String cell = c < row.size() ? row.get(c).replace("|", "\\|") : "";
      out.append(' ').append(cell).append(" |");
    }
    out.append('\n');
  }

  /** A text stripper that marks a wide gap between words on one line with a tab. */
  private static final class GridStripper extends PDFTextStripper {
    private float lastEnd;
    private float lastY = Float.NaN;

    GridStripper() throws IOException {
      super();
    }

    @Override
    protected void writeString(String text, List<TextPosition> positions) throws IOException {
      String prefix = "";
      if (!positions.isEmpty()) {
        TextPosition first = positions.get(0);
        TextPosition last = positions.get(positions.size() - 1);
        boolean sameLine = !Float.isNaN(lastY) && Math.abs(first.getYDirAdj() - lastY) < 2f;
        if (sameLine && first.getXDirAdj() - lastEnd > CELL_GAP) {
          prefix = "\t";
        }
        lastEnd = last.getXDirAdj() + last.getWidthDirAdj();
        lastY = first.getYDirAdj();
      }
      super.writeString(prefix + text, positions);
    }
  }
}
