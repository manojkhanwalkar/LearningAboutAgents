package com.learning.agents.browser;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Reads the orders report the site offers for download, in code. The file is untrusted: it is
 * decoded as strict UTF-8, the header must match exactly, quoting follows RFC 4180 (commas, quotes
 * and line breaks inside a quoted field), rows are capped, bad rows are counted and skipped, and
 * the best-selling product is computed here, never by the model.
 */
public final class ReportCsv {

  /** The only header accepted. */
  public static final String HEADER = "order_id,date,customer,product,quantity,unit_price_cents";

  /** The most data rows read; more are dropped and {@link Report#truncated()} is set. */
  public static final int MAX_ROWS = 5000;

  /** The longest field accepted, in characters; a row with a longer one is rejected. */
  public static final int MAX_FIELD_CHARS = 300;

  private static final char BOM = (char) 0xFEFF;
  private static final int MAX_QUANTITY = 10_000;
  private static final long MAX_PRICE_CENTS = 100_000_000L;

  private ReportCsv() {}

  /** One valid order line. */
  public record Row(
      String orderId,
      LocalDate date,
      String customer,
      String product,
      int quantity,
      long unitPriceCents) {}

  /** The product with the most units sold. */
  public record BestSeller(String product, long units, long revenueCents) {}

  /**
   * The rows read from a report.
   *
   * @param rows the valid rows, at most {@link #MAX_ROWS}
   * @param rejected rows skipped for the wrong field count, a bad number or date, or a long field
   * @param truncated true if the file had more rows than were read
   */
  public record Report(List<Row> rows, int rejected, boolean truncated) {

    /** Copies the rows so the record is immutable. */
    public Report {
      rows = List.copyOf(rows);
    }

    /**
     * The product with the most units; ties go to the higher revenue, then the name in alphabetical
     * order, so the answer does not depend on row order.
     */
    public Optional<BestSeller> bestSeller() {
      var units = new HashMap<String, Long>();
      var revenue = new HashMap<String, Long>();
      for (Row row : rows) {
        units.merge(row.product(), (long) row.quantity(), Long::sum);
        revenue.merge(row.product(), row.quantity() * row.unitPriceCents(), Long::sum);
      }
      return units.entrySet().stream()
          .max(
              Comparator.<Map.Entry<String, Long>>comparingLong(Map.Entry::getValue)
                  .thenComparingLong(e -> revenue.get(e.getKey()))
                  .thenComparing(Map.Entry::getKey, Comparator.reverseOrder()))
          .map(e -> new BestSeller(e.getKey(), e.getValue(), revenue.get(e.getKey())));
    }

    /** A one-line summary for the model, built in code from clean text and numbers. */
    public String summary(String fileName) {
      String dates =
          rows.isEmpty()
              ? ""
              : ", dates "
                  + rows.stream().map(Row::date).min(Comparator.naturalOrder()).orElseThrow()
                  + " to "
                  + rows.stream().map(Row::date).max(Comparator.naturalOrder()).orElseThrow();
      String best =
          bestSeller()
              .map(b ->
                  String.format(
                      Locale.ROOT,
                      "best-selling product by units: \"%s\" with %d units and %s in sales",
                      PageText.clean(b.product(), SnapshotBuilder.MAX_NAME_CHARS),
                      b.units(),
                      money(b.revenueCents())))
              .orElse("no valid rows");
      return String.format(
          Locale.ROOT,
          "downloaded %s: %d rows%s (%d rejected%s); %s",
          PageText.clean(fileName, 64),
          rows.size(),
          dates,
          rejected,
          truncated ? ", file cut at " + MAX_ROWS + " rows" : "",
          best);
    }
  }

  /** Formats cents as a decimal amount. */
  static String money(long cents) {
    return String.format(Locale.ROOT, "%d.%02d", cents / 100, cents % 100);
  }

  /**
   * Parses a report.
   *
   * @throws IllegalArgumentException if the bytes are not UTF-8, the header is wrong, or a quote is
   *     never closed
   */
  public static Report parse(byte[] content) {
    String text;
    try {
      text =
          StandardCharsets.UTF_8
              .newDecoder()
              .onMalformedInput(CodingErrorAction.REPORT)
              .onUnmappableCharacter(CodingErrorAction.REPORT)
              .decode(ByteBuffer.wrap(content))
              .toString();
    } catch (CharacterCodingException e) {
      throw new IllegalArgumentException("report is not valid UTF-8");
    }
    if (!text.isEmpty() && text.charAt(0) == BOM) {
      text = text.substring(1);
    }
    Records read = records(text);
    List<List<String>> records = read.records();
    if (records.isEmpty() || !String.join(",", records.get(0)).equals(HEADER)) {
      throw new IllegalArgumentException("report header is not the expected one");
    }
    var rows = new ArrayList<Row>();
    int rejected = 0;
    boolean truncated = read.stopped();
    for (List<String> fields : records.subList(1, records.size())) {
      if (rows.size() >= MAX_ROWS) {
        truncated = true;
        break;
      }
      Row row = row(fields);
      if (row == null) {
        rejected++;
      } else {
        rows.add(row);
      }
    }
    return new Report(rows, rejected, truncated);
  }

  private static Row row(List<String> f) {
    if (f.size() != 6 || f.stream().anyMatch(s -> s.length() > MAX_FIELD_CHARS)) {
      return null;
    }
    try {
      int quantity = Integer.parseInt(f.get(4));
      long price = Long.parseLong(f.get(5));
      if (quantity < 1 || quantity > MAX_QUANTITY || price < 0 || price > MAX_PRICE_CENTS) {
        return null;
      }
      return new Row(f.get(0), LocalDate.parse(f.get(1)), f.get(2), f.get(3), quantity, price);
    } catch (NumberFormatException | DateTimeParseException e) {
      return null;
    }
  }

  /** The records read; {@code stopped} if the text had more after the last one. */
  private record Records(List<List<String>> records, boolean stopped) {}

  /** Splits CSV text into records of fields, reading at most {@link #MAX_ROWS} + 2 records. */
  private static Records records(String text) {
    var records = new ArrayList<List<String>>();
    var fields = new ArrayList<String>();
    var field = new StringBuilder();
    boolean quoted = false;
    int i = 0;
    int n = text.length();
    while (i < n && records.size() <= MAX_ROWS + 1) {
      char c = text.charAt(i);
      if (quoted) {
        if (c == '"' && i + 1 < n && text.charAt(i + 1) == '"') {
          field.append('"');
          i++;
        } else if (c == '"') {
          quoted = false;
        } else {
          field.append(c);
        }
      } else if (c == '"' && field.isEmpty()) {
        quoted = true;
      } else if (c == ',') {
        fields.add(field.toString());
        field.setLength(0);
      } else if (c == '\n' || c == '\r') {
        if (c == '\r' && i + 1 < n && text.charAt(i + 1) == '\n') {
          i++;
        }
        fields.add(field.toString());
        field.setLength(0);
        records.add(fields);
        fields = new ArrayList<>();
      } else {
        field.append(c);
      }
      i++;
    }
    if (quoted && i >= n) {
      throw new IllegalArgumentException("report has a quote that is never closed");
    }
    if (i >= n && (!field.isEmpty() || !fields.isEmpty())) {
      fields.add(field.toString());
      records.add(fields);
    }
    return new Records(records, i < n);
  }
}
