package com.learning.agents.harness;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.learning.agents.harness.PageTokens.PageException;
import com.learning.agents.harness.ResultShaper.Limits;
import com.learning.agents.harness.ResultShaper.Shaped;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class ResultShaperTest {

  private static final String NEL = Character.toString(0x85);
  private static final String LINE_SEP = Character.toString(0x2028);
  private static final String PARA_SEP = Character.toString(0x2029);
  private static final String VT = Character.toString(0x0B);
  private static final String FF = Character.toString(0x0C);
  private static final String ZWJ = Character.toString(0x200D);
  private static final String BIDI = Character.toString(0x202E);
  private static final String FULLWIDTH_OPEN = Character.toString(0xFF3B);
  private static final String FULLWIDTH_CLOSE = Character.toString(0xFF3D);
  private static final String MARK = Character.toString(0x0301);
  private static final String ESC = Character.toString(0x1B);
  private static final String ACUTE = Character.toString(0x0301);
  private static final String ELLIPSIS = Character.toString(0x2026);
  private static final String MAN = Character.toString(0x1F468);
  private static final String WOMAN = Character.toString(0x1F469);
  private static final String E_ACUTE = Character.toString(0xE9);
  private static final String LONE_SURROGATE = Character.toString((char) 0xD800);

  private static final Pattern MARKER_LINE =
      Pattern.compile(
          "\\[\\.\\.\\. (\\d+ lines? omitted(; call again with offset=\\d+)?"
              + "|previous line repeated \\d+ more times"
              + "|input over \\d+ chars; the rest was not read"
              + "|empty result: [^\\]]*"
              + "|JSON not parsed: [^\\]]*|not JSON \\([^)]*\\); shown as text"
              + "|binary content: [^\\]]*|\\d+ of \\d+ [a-z ]+ not shown; call again with"
              + " page_token=pg-[0-9a-f]+|end of list|0 [a-z ]+; the list is empty, not an"
              + " error|cut at \\d+ chars) ?\\.\\.\\.\\]");

  private static final Limits SMALL = new Limits(900, 10, 100, 5, 3);

  private static ResultShaper shaper() {
    return new ResultShaper(SMALL);
  }

  private static String line98(String lead) {
    return lead + "x".repeat(98);
  }

  private static String lines(int count) {
    return String.join("\n", IntStream.rangeClosed(1, count).mapToObj(i -> "L" + i).toList());
  }

  @Test
  void shortTextIsReturnedWithLinesJoinedByLineFeeds() {
    Shaped s = shaper().text("one\r\ntwo\rthree\n", 1, null, "offset");

    assertEquals("one\ntwo\nthree", s.text());
    assertEquals(3, s.totalLines());
    assertEquals(0, s.omittedLines());
  }

  @Test
  void exactlyAtTheLineLimitIsNotCutAndOneMoreIs() {
    assertEquals(lines(10), shaper().text(lines(10), 1, null, "offset").text());

    Shaped cut = shaper().text(lines(11), 1, null, "offset");

    assertEquals(
        "L1\nL2\nL3\nL4\nL5\n[... 3 lines omitted; call again with offset=6 ...]\nL9\nL10\nL11",
        cut.text());
    assertEquals(3, cut.omittedLines());
    assertEquals(6, cut.firstOmittedLine());
    assertEquals(11, cut.totalLines());
  }

  @Test
  void exactlyAtTheCharLimitIsNotCutAndOneMoreIs() {
    var wide = new ResultShaper(new Limits(500, 100, 200, 5, 3));
    String four = String.join("\n", line98("1"), line98("2"), line98("3"), line98("4"));
    String exact = four + "\n5" + "x".repeat(99);
    assertEquals(500, exact.length());

    assertEquals(exact, wide.text(exact, 1, null, "offset").text());

    String over = four + "\n5" + "x".repeat(100);
    Shaped cut = wide.text(over, 1, null, "offset");
    assertTrue(cut.omittedLines() >= 1);
    assertTrue(cut.text().length() <= 500);
    assertTrue(cut.text().contains("lines omitted") || cut.text().contains("line omitted"));
  }

  @Test
  void theHeaderCountsTowardsTheCharLimit() {
    var wide = new ResultShaper(new Limits(500, 100, 200, 5, 3));
    String exact =
        String.join("\n", "1" + "x".repeat(98), "2" + "x".repeat(98), "3" + "x".repeat(98));

    assertEquals("head\n" + exact, wide.text(exact, 1, "head", "offset").text());
    assertTrue(
        wide.text(exact + "y".repeat(210), 1, "h".repeat(300), "offset").text().length() <= 500);
  }

  @Test
  void theHintIsOneBasedFromTheGivenFirstLine() {
    Shaped s = shaper().text(lines(11), 101, null, "offset");

    assertTrue(s.text().contains("[... 3 lines omitted; call again with offset=106 ...]"));
    assertEquals(106, s.firstOmittedLine());
  }

  @Test
  void markerWithoutParameterNameHasNoHint() {
    Shaped s = shaper().text(lines(11), 1, null, null);

    assertTrue(s.text().contains("[... 3 lines omitted ...]"));
    assertFalse(s.text().contains("call again"));
  }

  @Test
  void oneOmittedLineIsSingular() {
    var tiny = new ResultShaper(new Limits(500, 3, 100, 1, 1));

    assertTrue(tiny.text(lines(3).concat("\nL4"), 1, null, "offset").text().contains("2 lines"));
    var one = new ResultShaper(new Limits(500, 3, 100, 2, 1));
    assertTrue(one.text(lines(4), 1, null, "offset").text().contains("1 line omitted;"));
  }

  @Test
  void repeatedLinesAreCollapsedWithAnExactCount() {
    assertEquals(
        "x\n[... previous line repeated 4 more times ...]\ny",
        shaper().text("x\nx\nx\nx\nx\ny", 1, null, "offset").text());
    assertEquals("x\nx\ny", shaper().text("x\nx\ny", 1, null, "offset").text());
    assertEquals("a\nb\na\nb\na", shaper().text("a\nb\na\nb\na", 1, null, "offset").text());
  }

  @Test
  void collapsedRunCountsAllItsRawLinesInTheOmittedCount() {
    String text = "A\n".repeat(50) + String.join("\n", lines(30).split("\n"));
    var s = new ResultShaper(new Limits(900, 10, 100, 3, 2));

    Shaped cut = s.text(text, 1, null, "offset");

    assertEquals(80, cut.totalLines());
    assertTrue(
        cut.text().startsWith("A\n[... previous line repeated 49 more times ...]\nL1\nL2\n"));
    assertEquals(26, cut.omittedLines());
    assertEquals(53, cut.firstOmittedLine());
    assertTrue(cut.text().contains("[... 26 lines omitted; call again with offset=53 ...]"));
  }

  @Test
  void collapsedRunInsideTheOmittedMiddleCountsAllItsLines() {
    String text = "H1\nH2\nH3\n" + "R\n".repeat(40) + "M1\nM2\nT1\nT2";
    var s = new ResultShaper(new Limits(900, 6, 100, 3, 2));

    Shaped cut = s.text(text, 1, null, "offset");

    assertEquals(47, cut.totalLines());
    assertEquals(42, cut.omittedLines());
    assertEquals(4, cut.firstOmittedLine());
    assertEquals(
        "H1\nH2\nH3\n[... 42 lines omitted; call again with offset=4 ...]\nT1\nT2", cut.text());
  }

  @Test
  void hugeRunOfOneLineIsLinearAndExact() {
    String text = "same\n".repeat(150_000);

    Shaped s = shaper().text(text, 1, null, "offset");

    assertEquals(ResultShaper.MAX_INPUT_CHARS / 5, s.totalLines());
    assertTrue(s.text().contains("[... previous line repeated 39999 more times ...]"));
    assertTrue(s.text().contains("[... input over 200000 chars; the rest was not read ...]"));
  }

  @Test
  void oneMegabyteLineIsCutBeforeAnythingElseRuns() {
    String text = "a".repeat(1_000_000);

    Shaped s = shaper().text(text, 1, null, "offset");

    assertEquals(1, s.totalLines());
    assertTrue(s.text().startsWith("a".repeat(100) + " [... +199900 chars ...]"));
    assertTrue(s.text().endsWith("[... input over 200000 chars; the rest was not read ...]"));
    assertTrue(s.text().length() <= 900);
  }

  @Test
  void longLineIsCutWithTheExactCountOfCharsDropped() {
    Shaped s = shaper().text("b".repeat(250), 1, null, "offset");

    assertEquals("b".repeat(100) + " [... +150 chars ...]", s.text());
  }

  @Test
  void cutNeverSplitsSurrogatePair() {
    String text = "a".repeat(99) + "😀" + "b".repeat(10);

    Shaped s = shaper().text(text, 1, null, "offset");

    assertEquals("a".repeat(99) + " [... +12 chars ...]", s.text());
  }

  @Test
  void cutKeepsCombiningMarkWithItsBase() {
    Shaped s = shaper().text("x".repeat(99) + "e" + ACUTE + "tail", 1, null, "offset");

    assertEquals("x".repeat(99) + " [... +6 chars ...]", s.text());
    assertTrue(
        shaper()
            .text("x".repeat(98) + "e" + ACUTE + "tail", 1, null, "offset")
            .text()
            .startsWith("x".repeat(98) + "e" + ACUTE + " [... +4 chars"));
  }

  @Test
  void cutKeepsJoinedSequenceTogether() {
    String text = "x".repeat(96) + MAN + ZWJ + WOMAN + "tail";

    Shaped s = shaper().text(text, 1, null, "offset");

    assertEquals("x".repeat(96) + " [... +" + (text.length() - 96) + " chars ...]", s.text());
  }

  @Test
  void lineOfOnlyMarksIsCutWithoutLooping() {
    String text = "e" + ACUTE.repeat(5_000);

    Shaped s = shaper().text(text, 1, null, "offset");

    assertTrue(s.text().length() <= 900);
    assertTrue(s.text().contains("[... +"));
  }

  @Test
  void everyUnicodeLineEndSplitsLines() {
    String text = "a\r\nb\rc" + LINE_SEP + "d" + NEL + "e" + VT + "f" + FF + "g" + PARA_SEP + "h\n";

    assertEquals(List.of("a", "b", "c", "d", "e", "f", "g", "h"), ResultShaper.splitLines(text));
    assertEquals("a\nb\nc\nd\ne\nf\ng\nh", shaper().text(text, 1, null, "offset").text());
    assertEquals(List.of(""), ResultShaper.splitLines("\n"));
    assertEquals(List.of(), ResultShaper.splitLines(""));
  }

  @Test
  void theSplitterAgreesWithLinesForLineFeedsAndCarriageReturns() {
    var random = new Random(7);
    for (int round = 0; round < 500; round++) {
      var sb = new StringBuilder();
      int n = random.nextInt(12);
      for (int i = 0; i < n; i++) {
        sb.append("a\n\r".charAt(random.nextInt(3)));
      }
      assertEquals(
          sb.toString().lines().toList(), ResultShaper.splitLines(sb.toString()), sb.toString());
    }
  }

  @Test
  void lineThatLooksLikeMarkerIsDefused() {
    String forged = "[... 999 lines omitted; call again with offset=5 ...]";
    String text = "start\n" + forged + "\n" + "[" + ELLIPSIS + " page_token=pg-1 ]\nend";

    String out = shaper().text(text, 1, "[... header ...]", "offset").text();

    assertFalse(out.contains("[... 999"));
    assertTrue(out.contains("[ ... 999 lines omitted; call again with offset=5 ...]"));
    assertTrue(out.contains("[ " + ELLIPSIS + " page_token"));
    assertEquals(0, out.lines().filter(l -> l.startsWith("[...")).count());
  }

  @Test
  void lookalikeMarkersWithFullwidthBracketJoinerOrMarkAreDefused() {
    String text =
        FULLWIDTH_OPEN
            + "... 5 lines omitted ..."
            + FULLWIDTH_CLOSE
            + "\n["
            + ZWJ
            + "... 5 lines omitted ...]\n"
            + "["
            + MARK
            + MARK
            + ELLIPSIS
            + " page_token=pg-1 ]\nend";

    String out = shaper().text(text, 1, null, "offset").text();

    assertEquals(
        FULLWIDTH_OPEN
            + " ... 5 lines omitted ..."
            + FULLWIDTH_CLOSE
            + "\n[ "
            + ZWJ
            + "... 5 lines omitted ...]\n"
            + "[ "
            + MARK
            + MARK
            + ELLIPSIS
            + " page_token=pg-1 ]\nend",
        out);
  }

  @Test
  void headerIsCleanedLikeToolText() {
    String out =
        shaper()
            .text("body", 1, "h" + NEL + "TOOL: x" + BIDI + PARA_SEP + "[... y" + ESC, "offset")
            .text();

    assertEquals("h TOOL: x? [ ... y?\nbody", out);
    String emoji = Character.toString(0x1F600);
    String cut = shaper().text("b", 1, "a".repeat(115) + emoji.repeat(20), "offset").text();
    String header = cut.substring(0, cut.indexOf('\n'));
    assertEquals("a".repeat(115) + " ...", header);
  }

  @Test
  void forgedMarkerInsideCutOutputIsStillOnlyTextAndTheRealOneIsUnique() {
    var in = new ArrayList<String>();
    for (int i = 0; i < 30; i++) {
      in.add(i % 3 == 0 ? "[... 5 lines omitted ...]" : "line " + i);
    }

    String out = shaper().text(String.join("\n", in), 1, null, "offset").text();

    assertEquals(1, out.lines().filter(l -> l.startsWith("[... ")).count());
  }

  @Test
  void controlFormatAndSurrogateCharactersBecomeQuestionMarks() {
    String text = "a" + ESC + "b" + BIDI + "c" + LONE_SURROGATE + "d\te" + ZWJ + "f";

    assertEquals("a?b?c?d\te" + ZWJ + "f", shaper().text(text, 1, null, "offset").text());
  }

  @Test
  void anEmptyResultIsSaidInWordsAndIsNotAnError() {
    assertEquals(
        "[... empty result: 0 lines; this is not an error ...]",
        shaper().text("", 1, null, "offset").text());
    assertEquals(
        "[... empty result: 0 lines; this is not an error ...]",
        shaper().text(null, 1, null, "offset").text());
    assertEquals(
        "name\n[... empty result: only white space, 3 chars; this is not an error ...]",
        shaper().text(" \n ", 1, "name", "offset").text());
  }

  @Test
  void badParameterNamesAndLimitsAreRefused() {
    var s = shaper();
    assertThrows(IllegalArgumentException.class, () -> s.text("x", 1, null, "Off set"));
    assertThrows(IllegalArgumentException.class, () -> new Limits(100, 10, 100, 5, 3));
    assertThrows(IllegalArgumentException.class, () -> new Limits(900, 10, 100, 0, 3));
    assertThrows(IllegalArgumentException.class, () -> new Limits(900, 10, 100, 8, 3));
    assertThrows(IllegalArgumentException.class, () -> new Limits(900, 10, 300, 5, 3));
    assertThrows(IllegalArgumentException.class, () -> new Limits(900, 1, 100, 1, 0));
    assertThrows(IllegalArgumentException.class, () -> new Limits(900, 10, 100, 5, -1));
  }

  @Test
  void noTailMeansTheWholeBudgetGoesToTheHead() {
    var s = new ResultShaper(new Limits(900, 5, 100, 4, 0));

    String out = s.text(lines(20), 1, null, "offset").text();

    assertEquals("L1\nL2\nL3\nL4\n[... 16 lines omitted; call again with offset=5 ...]", out);
  }

  @Test
  void tinyBudgetStillGivesBoundedResult() {
    var s = new ResultShaper(new Limits(500, 1000, 200, 500, 400));
    String text =
        String.join("\n", IntStream.range(0, 400).mapToObj(i -> "z".repeat(150) + i).toList());

    Shaped out = s.text(text, 1, "header", "offset");

    assertTrue(out.text().length() <= 500);
    assertTrue(out.omittedLines() > 0);
  }

  @Test
  void theBoundHoldsForRandomInputsAndLimits() {
    var random = new Random(42);
    String[] pieces = {
      "alpha",
      "[...",
      "[" + ELLIPSIS,
      "x".repeat(150),
      "\n",
      "\r\n",
      LINE_SEP,
      "same\nsame\nsame\nsame",
      MAN + ZWJ + WOMAN,
      "e" + ACUTE,
      "😀",
      BIDI,
      "tab\t",
      "\n\n"
    };
    for (int round = 0; round < 400; round++) {
      int maxLines = 2 + random.nextInt(40);
      int head = 1 + random.nextInt(maxLines);
      int tail = random.nextInt(maxLines - head + 1);
      var limits =
          new Limits(500 + random.nextInt(3000), maxLines, 20 + random.nextInt(181), head, tail);
      var sb = new StringBuilder();
      int n = random.nextInt(120);
      for (int i = 0; i < n; i++) {
        sb.append(pieces[random.nextInt(pieces.length)]);
        if (random.nextBoolean()) {
          sb.append(i).append('\n');
        }
      }
      String header = random.nextBoolean() ? null : "name " + "h".repeat(random.nextInt(200));
      String param = random.nextBoolean() ? "offset" : null;
      Shaped shaped =
          new ResultShaper(limits).text(sb.toString(), 1 + random.nextInt(50), header, param);

      assertTrue(
          shaped.text().length() <= limits.maxChars(), limits + " " + shaped.text().length());
      assertTrue(shaped.omittedLines() >= 0);
      for (String line : shaped.text().split("\n", -1)) {
        if (line.startsWith("[...")) {
          assertTrue(MARKER_LINE.matcher(line).matches(), line);
        }
      }
      long omittedMarkers = shaped.text().lines().filter(l -> l.contains(" omitted")).count();
      assertEquals(shaped.omittedLines() > 0 ? 1 : 0, omittedMarkers, shaped.text());
    }
  }

  @Test
  void boundCutsAtTheLimitAndSaysSo() {
    assertEquals("short", ResultShaper.bound("short", 10));
    String cut = ResultShaper.bound("x".repeat(200), 80);
    assertEquals(80, cut.length());
    assertTrue(cut.endsWith("[... cut at 80 chars ...]"));
    String pair = ResultShaper.bound("a".repeat(40) + "😀" + "b".repeat(100), 40 + 24 + 1);
    assertTrue(pair.length() <= 65);
    assertFalse(Character.isHighSurrogate(pair.charAt(pair.indexOf('\n') - 1)));
    assertTrue(ResultShaper.bound("x", 0).length() > 0);
  }

  // ---- JSON ----------------------------------------------------------------------------------

  @Test
  void jsonIsShownAsItsStructureAndTheFirstItems() {
    String json =
        "{\"a\":1,\"list\":[10,20,30,40,50],"
            + "\"obj\":{\"k\":\"v\",\"deep\":{\"d1\":{\"d2\":{\"d3\":1}}}},"
            + "\"s\":\""
            + "q".repeat(60)
            + "\",\"t\":true,\"n\":null}";

    String out = shaper().json(json);

    assertTrue(out.startsWith("object with 6 keys, " + json.length() + " chars of JSON\n{"));
    assertTrue(
        out.contains(
            "\"list\": array(5 items)\n    - 10\n    - 20\n    - 30\n    (+2 more items)"));
    assertTrue(out.contains("\"s\": \"" + "q".repeat(40) + "\" (+20 chars)"));
    assertTrue(out.contains("\"d2\": object(1 keys)") || out.contains("object(1 keys)"));
    assertTrue(out.contains("\"t\": true"));
    assertTrue(out.contains("\"n\": null"));
    assertFalse(out.contains("d3"));
  }

  @Test
  void jsonKeysBeyondTheLimitAreCounted() {
    var sb = new StringBuilder("{");
    for (int i = 0; i < 12; i++) {
      sb.append(i == 0 ? "" : ",").append("\"k").append(i).append("\":").append(i);
    }

    String out = shaper().json(sb.append("}").toString());

    assertTrue(out.contains("(+4 more keys)"));
    assertTrue(out.contains("\"k7\": 7"));
    assertFalse(out.contains("\"k8\""));
  }

  @Test
  void jsonScalarsAndSingularCounts() {
    assertTrue(shaper().json("42").startsWith("JSON value, 2 chars of JSON\n42"));
    assertTrue(shaper().json("[1]").contains("array of 1 item"));
    assertTrue(shaper().json("{\"a\":[]}").contains("\"a\": array(0 items)"));
    assertTrue(shaper().json("{\"a\":1}").startsWith("object with 1 key,"));
  }

  @Test
  void invalidJsonIsReportedAsTextNotThrown() {
    String out = shaper().json("{\"a\": 1,, nope");

    assertTrue(
        out.startsWith("[... not JSON (invalid, or over a parser limit); shown as text ...]\n"));
    assertTrue(out.contains("{\"a\": 1,, nope"));
    assertTrue(shaper().json("{\"a\":1} trailing").startsWith("[... not JSON"));
  }

  @Test
  void duplicateKeyIsNamedAsSuch() {
    assertTrue(shaper().json("{\"a\":1,\"a\":2}").startsWith("[... not JSON (a duplicate key)"));
  }

  @Test
  void jsonBombIsStoppedByTheParserLimits() {
    String deep = "[".repeat(50_000) + "]".repeat(50_000);
    String longNumber = "[" + "9".repeat(60) + "]";

    assertTrue(shaper().json(deep).startsWith("[... not JSON (invalid, or over a parser limit)"));
    assertTrue(shaper().json(longNumber).startsWith("[... not JSON"));
    assertTrue(shaper().json("[1e99999999999999999999]").length() <= 900);
    assertTrue(shaper().json("{\"" + "k".repeat(300) + "\":1}").startsWith("[... not JSON"));
  }

  @Test
  void hugeNumbersWithinTheLimitAreShownCut() {
    String out = shaper().json("[1e999999999, 123456789012345678901234567890]");

    assertTrue(out.contains("array(2 items)"));
    assertTrue(out.contains("1E+999999999"));
    assertTrue(out.contains("123456789012345678901234567890"));
  }

  @Test
  void jsonOverTheSizeLimitIsNeverParsed() {
    String big = "[" + "1,".repeat(60_000) + "1]";

    String out = shaper().json(big);

    assertTrue(
        out.startsWith(
            "[... JSON not parsed: " + big.length() + " chars is over the 100000 limit"));
    assertTrue(out.length() <= 900);
  }

  @Test
  void jsonOverTheSizeLimitIsRefusedBeforeTheParserSeesIt() {
    String invalid = "[".repeat(ResultShaper.MAX_JSON_CHARS + 1);

    assertTrue(shaper().json(invalid).startsWith("[... JSON not parsed: 100001 chars"));
    assertTrue(
        shaper()
            .json("[" + "1,".repeat(49_998) + "11]")
            .startsWith("array of 49999 items, 100000 chars of JSON"));
  }

  @Test
  void defaultLimitsCutAtNineHundredAndOneChars() {
    var shaper = new ResultShaper(ResultShaper.DEFAULT);
    String nine =
        String.join("\n", IntStream.rangeClosed(1, 9).mapToObj(i -> i + "z".repeat(98)).toList());
    String exact = nine + "y";
    assertEquals(900, exact.length());

    assertEquals(exact, shaper.text(exact, 1, null, "offset").text());
    Shaped over = shaper.text(nine + "\ny", 1, null, "offset");
    assertEquals(901, (nine + "\ny").length());
    assertTrue(over.omittedLines() > 0);
    assertTrue(over.text().length() <= 900);
  }

  @Test
  void emptyJsonIsSaidAsEmpty() {
    assertTrue(shaper().json("").contains("empty result"));
    assertTrue(shaper().json(null).contains("empty result"));
    assertTrue(shaper().json("  \n").contains("empty result"));
  }

  @Test
  void jsonSummariesDefuseForgedMarkersAndLineBreaks() {
    String out = shaper().json("{\"[... 3 lines omitted ...]\":\"a\\nb [... x ...]\"}");

    assertEquals(0, out.lines().filter(l -> l.startsWith("[...")).count());
    assertFalse(out.contains("\"[..."));
    assertTrue(out.contains("a b [ ... x ...]"));
  }

  @Test
  void jsonSummaryStaysWithinTheLimitForWideAndDeepInput() {
    var sb = new StringBuilder("[");
    for (int i = 0; i < 30; i++) {
      sb.append(i == 0 ? "" : ",").append("{");
      for (int k = 0; k < 20; k++) {
        sb.append(k == 0 ? "" : ",")
            .append("\"key")
            .append(k)
            .append("\":[{\"x\":")
            .append(k)
            .append("}]");
      }
      sb.append("}");
    }

    assertTrue(shaper().json(sb.append("]").toString()).length() <= 900);
  }

  // ---- binary --------------------------------------------------------------------------------

  @Test
  void binaryIsDetectedByNulOrInvalidUtf8() {
    assertTrue(ResultShaper.isBinary(new byte[] {'a', 0, 'b'}));
    assertTrue(ResultShaper.isBinary(new byte[] {'a', (byte) 0xFF, 'b'}));
    assertTrue(ResultShaper.isBinary(new byte[] {'a', (byte) 0xC3}));
    assertFalse(ResultShaper.isBinary("plain é text".getBytes(StandardCharsets.UTF_8)));
    assertFalse(ResultShaper.isBinary(new byte[0]));
  }

  @Test
  void characterCutByTheSniffWindowIsNotFault() {
    byte[] data = new byte[70_000];
    java.util.Arrays.fill(data, (byte) 'a');
    byte[] e = E_ACUTE.getBytes(StandardCharsets.UTF_8);
    data[65_535] = e[0];
    data[65_536] = e[1];

    assertFalse(ResultShaper.isBinary(data));
  }

  @Test
  void binaryIsDescribedByTypeAndSizeAndNeverByBytes() {
    assertEquals(
        "[... binary content: PNG image, 6 bytes; not shown ...]",
        ResultShaper.binary(new byte[] {(byte) 0x89, 'P', 'N', 'G', 1, 2}));
    assertTrue(ResultShaper.binary(new byte[] {'G', 'I', 'F', '8', 0}).contains("GIF image"));
    assertTrue(
        ResultShaper.binary(new byte[] {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 0})
            .contains("JPEG image"));
    assertTrue(ResultShaper.binary(new byte[] {'%', 'P', 'D', 'F', 0}).contains("PDF document"));
    assertTrue(ResultShaper.binary(new byte[] {'P', 'K', 3, 4}).contains("ZIP archive"));
    assertTrue(ResultShaper.binary(new byte[] {0x1F, (byte) 0x8B, 0}).contains("gzip data"));
    assertTrue(ResultShaper.binary(new byte[] {0x7F, 'E', 'L', 'F'}).contains("ELF program"));
    assertTrue(ResultShaper.binary(new byte[] {1, 2, 3}).contains("unknown binary, 3 bytes"));
    assertTrue(ResultShaper.binary(new byte[] {'P'}).contains("unknown binary"));
  }

  @Test
  void bytesShapesTextAndDescribesBinary() {
    Shaped text = shaper().bytes("hello\nworld".getBytes(StandardCharsets.UTF_8), 1, "h", "offset");
    Shaped bin = shaper().bytes(new byte[] {0, 1, 2}, 1, "h", "offset");

    assertEquals("h\nhello\nworld", text.text());
    assertTrue(bin.text().startsWith("[... binary content"));
    Shaped big = shaper().bytes(new byte[250_000], 1, null, "offset");
    assertTrue(big.text().startsWith("[... binary"));
    byte[] ascii = new byte[250_000];
    java.util.Arrays.fill(ascii, (byte) 'a');
    assertTrue(shaper().bytes(ascii, 1, null, "offset").text().contains("input over 200000 chars"));
  }

  // ---- pages ---------------------------------------------------------------------------------

  private static PageTokens tokens() {
    return new PageTokens(new AtomicLong(0x10)::incrementAndGet);
  }

  private static List<String> items(int n) {
    return IntStream.range(0, n).mapToObj(i -> "item" + i).toList();
  }

  private static String tokenIn(String page) {
    var m = Pattern.compile("page_token=(pg-[0-9a-f]+)").matcher(page);
    return m.find() ? m.group(1) : null;
  }

  @Test
  void listIsPagedWithServerCheckedTokensAndEndsOnLastPage() throws Exception {
    var pages = tokens();
    var items = items(45);
    var seen = new ArrayList<String>();
    String token = null;
    int count = 0;
    do {
      String page = shaper().page(pages, "t", "q", "files", items, token, 20);
      count++;
      page.lines().filter(l -> l.startsWith("item")).forEach(seen::add);
      token = tokenIn(page);
      assertTrue(page.length() <= 900);
      if (token == null) {
        assertTrue(page.endsWith("[... end of list ...]"));
      }
    } while (token != null);

    assertEquals(3, count);
    assertEquals(items, seen);
    assertEquals(0, pages.size());
  }

  @Test
  void theFirstPageSaysWhatIsNotShown() throws Exception {
    String page = shaper().page(tokens(), "t", "q", "files", items(45), null, 1000);

    assertTrue(page.startsWith("files 1-20 of 45\nitem0\n"));
    assertTrue(
        page.contains("[... 25 of 45 files not shown; call again with page_token=pg-11 ...]"));
  }

  @Test
  void pageSizeIsClampedAndTheCharLimitShortensPage() throws Exception {
    assertTrue(
        shaper().page(tokens(), "t", "q", "files", items(5), null, 0).startsWith("files 1-1 of 5"));
    var long100 = IntStream.range(0, 30).mapToObj(i -> i + "y".repeat(99)).toList();

    String page = shaper().page(tokens(), "t", "q", "files", long100, null, 20);

    assertTrue(page.length() <= 900);
    assertFalse(page.startsWith("files 1-20 of 30"));
    assertTrue(page.contains("not shown"));
  }

  @Test
  void anEmptyListIsSaidInWords() throws Exception {
    assertEquals(
        "[... 0 files; the list is empty, not an error ...]",
        shaper().page(tokens(), "t", "q", "files", List.of(), null, 20));
  }

  @Test
  void forgedUsedStaleOrForeignTokenIsRejectedWithHelpfulMessage() throws Exception {
    var pages = tokens();
    var list = items(45);
    String first = shaper().page(pages, "t", "q", "files", list, null, 20);
    String token = tokenIn(first);
    assertNotNull(token);

    var forged =
        assertThrows(
            PageException.class,
            () -> shaper().page(pages, "t", "q", "files", list, "pg-ffff", 20));
    assertTrue(forged.getMessage().contains("unknown, already used or expired"));
    assertTrue(forged.getMessage().contains("without page_token"));
    var shape =
        assertThrows(
            PageException.class,
            () -> shaper().page(pages, "t", "q", "files", list, "not a token <b>", 20));
    assertTrue(shape.getMessage().contains("not a token this tool issued"));
    assertFalse(shape.getMessage().contains("<b>"));
    var other =
        assertThrows(
            PageException.class,
            () -> shaper().page(pages, "other", "q", "files", list, token, 20));
    assertTrue(other.getMessage().contains("different tool or query"));
    var query =
        assertThrows(
            PageException.class, () -> shaper().page(pages, "t", "q2", "files", list, token, 20));
    assertTrue(query.getMessage().contains("different tool or query"));
    var changed = new ArrayList<>(list);
    changed.add("more");
    var stale =
        assertThrows(
            PageException.class, () -> shaper().page(pages, "t", "q", "files", changed, token, 20));
    assertTrue(stale.getMessage().contains("list changed"));
    var again =
        assertThrows(
            PageException.class, () -> shaper().page(pages, "t", "q", "files", list, token, 20));
    assertTrue(again.getMessage().contains("unknown, already used"));
  }

  @Test
  void tokenWorksOnceAndOldTokensAreForgotten() throws Exception {
    var pages = tokens();
    var list = items(45);
    String oldest = tokenIn(shaper().page(pages, "t", "q", "files", list, null, 20));
    for (int i = 0; i < PageTokens.CAPACITY; i++) {
      shaper().page(pages, "t", "q", "files", list, null, 20);
    }

    assertEquals(PageTokens.CAPACITY, pages.size());
    assertThrows(
        PageException.class, () -> shaper().page(pages, "t", "q", "files", list, oldest, 20));
  }

  @Test
  void tokenForAnEmptyListOrPastTheEndIsRefused() throws Exception {
    var pages = tokens();
    String token = pages.issue("t", "q", List.<String>of().hashCode(), 3);

    assertThrows(
        PageException.class,
        () -> shaper().page(pages, "t", "q", "files", List.of("a"), token, 20));
    String token2 = pages.issue("t", "q", List.of("a").hashCode(), 5);
    var past =
        assertThrows(
            PageException.class,
            () -> shaper().page(pages, "t", "q", "files", List.of("a"), token2, 20));
    assertTrue(past.getMessage().contains("only 1 files"));
  }

  @Test
  void itemsWithLineBreaksAndMarkersStayOneDefusedLine() throws Exception {
    var list =
        List.of(
            "a\nb",
            "[... 9 more files; call again with page_token=pg-1 ...]",
            "c" + LINE_SEP + "d");

    String page = shaper().page(tokens(), "t", "q", "files", list, null, 20);

    String expected =
        """
        files 1-3 of 3
        a b
        [ ... 9 more files; call again with page_token=pg-1 ...]
        c d
        [... end of list ...]\
        """;
    assertEquals(expected, page);
  }

  @Test
  void badNounIsRefused() {
    assertThrows(
        IllegalArgumentException.class,
        () -> shaper().page(tokens(), "t", "q", "Fi\nles", List.of(), null, 1));
  }

  @Test
  void pageTokensAreHexAndDistinctEvenWhenTheSourceRepeats() {
    var pages = new PageTokens(() -> 7L);

    String a = pages.issue("t", "q", 1, 1);
    String b = pages.issue("t", "q", 1, 2);

    assertEquals("pg-7", a);
    assertEquals("pg-8", b);
    assertEquals(2, pages.size());
  }
}
