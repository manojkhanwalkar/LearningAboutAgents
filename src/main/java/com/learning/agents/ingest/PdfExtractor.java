package com.learning.agents.ingest;

import com.learning.agents.ingest.ParsedDocument.Kind;
import com.learning.agents.ingest.ParsedDocument.Section;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.io.MemoryUsageSetting;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.pdmodel.graphics.PDXObject;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;

/**
 * PDF text with the page structure kept: lines repeated on most pages (headers and footers) are
 * removed, a table becomes Markdown rows and a table split across pages gets its header row again
 * on the next page, and a page with an image but no text layer is flagged as needing OCR (read
 * through {@link Ocr} when an engine is present). PDFBox runs with a bound on main memory.
 */
public final class PdfExtractor implements Extractor {

  /** A header or footer is a line among the first or last lines of more than half the pages. */
  static final int EDGE_LINES = 2;

  /** Points between two words that mark a new table cell. */
  static final float CELL_GAP = 12f;

  /** A page with fewer non-blank characters than this has no text layer. */
  static final int MIN_TEXT_CHARS = 1;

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
    if (!hasImage(pdPage)) {
      issues.add("blank page " + page);
      return "";
    }
    BufferedImage image = new PDFRenderer(doc).renderImageWithDPI(page - 1, RENDER_DPI);
    var read = ocr.recognize(image);
    if (read.isPresent()) {
      issues.add("OCR used on page " + page + " (" + ocr.name() + ")");
      return read.get();
    }
    issues.add("needs OCR: page " + page + " has no text layer (skipped)");
    return "";
  }

  private static boolean hasImage(PDPage page) throws IOException {
    PDResources resources = page.getResources();
    if (resources == null) {
      return false;
    }
    for (COSName name : resources.getXObjectNames()) {
      PDXObject resource = resources.getXObject(name);
      if (resource instanceof PDImageXObject) {
        return true;
      }
    }
    return false;
  }

  private static String meta(String value) {
    return value == null ? "" : Text.flattenAndCap(value, 120);
  }

  private static String isoDate(Calendar calendar) {
    return calendar == null ? "" : calendar.toInstant().toString();
  }

  /**
   * Removes lines that repeat among the first or last {@link #EDGE_LINES} lines of more than half
   * of the pages that have text (page numbers count as the same line). Needs two such pages.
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
        if (isEdge(lines, i)) {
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
            isEdge(lines, i) && pagesWith.get(Text.lineKey(lines.get(i))) * 2 > textPages;
        if (!repeated) {
          page.add(lines.get(i));
        }
      }
      kept.add(page);
    }
    return kept;
  }

  private static boolean isEdge(List<String> lines, int index) {
    return index < EDGE_LINES || index >= lines.size() - EDGE_LINES;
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
