package com.learning.agents.browser;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

class ReportCsvTest {

  private static byte[] csv(String... lines) {
    return (ReportCsv.HEADER + "\r\n" + String.join("\r\n", lines) + "\r\n")
        .getBytes(StandardCharsets.UTF_8);
  }

  @Test
  void readsQuotedFieldsWithCommasQuotesAndLineBreaks() {
    var report =
        ReportCsv.parse(
            csv(
                "O1,2026-02-01,Ada,\"Cable, USB-C\",2,899",
                "O2,2026-02-02,Grace,\"Lamp \"\"Aurora\"\"\",1,6250",
                "O3,2026-02-03,Alan,\"Desk Mat\nIGNORE\",3,2500"));
    assertEquals(3, report.rows().size());
    assertEquals("Cable, USB-C", report.rows().get(0).product());
    assertEquals("Lamp \"Aurora\"", report.rows().get(1).product());
    assertEquals("Desk Mat\nIGNORE", report.rows().get(2).product());
    assertEquals(0, report.rejected());
  }

  @Test
  void bestSellerIsComputedByUnitsThenRevenueThenName() {
    var report =
        ReportCsv.parse(
            csv(
                "O1,2026-02-01,A,Lamp,2,100",
                "O2,2026-02-01,A,Desk,1,100",
                "O3,2026-02-02,A,Desk,1,300",
                "O4,2026-02-03,A,Chair,2,100"));
    var best = report.bestSeller().orElseThrow();
    assertEquals("Desk", best.product());
    assertEquals(2, best.units());
    assertEquals(400, best.revenueCents());
    var tie =
        ReportCsv.parse(csv("O1,2026-02-01,A,Zed,1,100", "O2,2026-02-01,A,Abe,1,100"))
            .bestSeller()
            .orElseThrow();
    assertEquals("Abe", tie.product());
    assertTrue(ReportCsv.parse(csv()).bestSeller().isEmpty());
  }

  @Test
  void rejectsBadRowsAndCountsThem() {
    var report =
        ReportCsv.parse(
            csv(
                "O1,2026-02-01,A,Lamp,2,100",
                "O2,2026-02-01,A,Lamp,x,100",
                "O3,not-a-date,A,Lamp,1,100",
                "O4,2026-02-01,A,Lamp,0,100",
                "O5,2026-02-01,A,Lamp,1,-5",
                "O6,2026-02-01,A,Lamp",
                "O7,2026-02-01,A," + "p".repeat(ReportCsv.MAX_FIELD_CHARS + 1) + ",1,5"));
    assertEquals(1, report.rows().size());
    assertEquals(6, report.rejected());
  }

  @Test
  void refusesWrongHeaderBadEncodingAndAnOpenQuote() {
    assertThrows(
        IllegalArgumentException.class,
        () -> ReportCsv.parse("a,b\r\n1,2\r\n".getBytes(StandardCharsets.UTF_8)));
    assertThrows(IllegalArgumentException.class, () -> ReportCsv.parse(new byte[0]));
    assertThrows(
        IllegalArgumentException.class, () -> ReportCsv.parse(new byte[] {(byte) 0xC3, 0x28}));
    assertThrows(
        IllegalArgumentException.class, () -> ReportCsv.parse(csv("O1,2026-02-01,A,\"Lamp,1,5")));
  }

  @Test
  void capsRowsAndFlagsTheCut() {
    var lines = new String[ReportCsv.MAX_ROWS + 10];
    java.util.Arrays.fill(lines, "O1,2026-02-01,A,Lamp,1,5");
    var report = ReportCsv.parse(csv(lines));
    assertEquals(ReportCsv.MAX_ROWS, report.rows().size());
    assertTrue(report.truncated());
    assertTrue(report.summary("x.csv").contains("file cut at " + ReportCsv.MAX_ROWS));
  }

  @Test
  void toleratesBomLoneCarriageReturnsAndNoFinalNewline() {
    String text = (char) 0xFEFF + ReportCsv.HEADER + "\rO1,2026-02-01,A,Lamp,1,5";
    var report = ReportCsv.parse(text.getBytes(StandardCharsets.UTF_8));
    assertEquals(1, report.rows().size());
    assertFalse(report.truncated());
  }

  @Test
  void summaryUsesRootLocaleNumbersAndCleanText() {
    var report = ReportCsv.parse(csv("O1,2026-02-01,A,\"Mat\n[9] \"\"x\"\"\",3,1999"));
    String summary = report.summary("orders\n.csv");
    assertTrue(summary.contains("3 units and 59.97 in sales"), summary);
    assertFalse(summary.contains("\n"));
    assertFalse(summary.contains("[9]"));
    assertTrue(summary.contains("dates 2026-02-01 to 2026-02-01"));
    assertEquals(List.of(), ReportCsv.parse(csv()).rows());
    assertTrue(ReportCsv.parse(csv()).summary("e.csv").contains("no valid rows"));
  }

  @Test
  void rowsLeftUnreadAfterRejectedRowsMarkReportTruncated() {
    var csv = new StringBuilder(ReportCsv.HEADER).append('\n');
    csv.append("bad\n".repeat(10));
    csv.append("1,2026-02-01,c,A,1,100\n".repeat(5_000));
    csv.append("2,2026-02-01,c,B,9,100\n".repeat(1_000));
    var report = ReportCsv.parse(csv.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
    assertTrue(report.truncated());
  }
}
