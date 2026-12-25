package com.learning.agents.harness;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.learning.agents.harness.PageTokens.PageException;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CoderResult;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Shapes what a tool returns before it reaches the model's context (chapter 76). A raw result goes
 * straight into the prompt; a shaped one is bounded, says what was left out and how to get it, and
 * cannot be mistaken for something else.
 *
 * <p><b>The rules.</b>
 *
 * <ul>
 *   <li><b>Head and tail</b> ({@link #text}): a text that is too long keeps its first and last
 *       lines and one marker line between them, {@code [... 840 lines omitted; call again with
 *       offset=120 ...]}. The count is exact: raw lines omitted, never negative. The offset is the
 *       <em>1-based number of the first omitted raw line</em>, counted from the line number the
 *       caller says the text starts at, so a tool that honours {@code offset} the same way reads
 *       exactly the omitted region (a test follows the hints to the end and checks that every line
 *       was shown once).
 *   <li><b>Exactly at the limit</b>: a result is cut when it has <em>more than</em> {@code
 *       maxLines} lines <em>or more than</em> {@code maxChars} chars, whichever is hit first; one
 *       line or one char over cuts, exactly at the limit does not. The chars are those of the
 *       rendered text (after collapse, cleaning and the per-line cut), including the header line.
 *   <li><b>Repeats</b>: a run of {@value #MIN_COLLAPSE} or more identical <em>consecutive</em>
 *       lines becomes the line and {@code [... previous line repeated N more times ...]}, with N
 *       exact; shorter runs stay as they are. The count is linear in the text (each line is
 *       compared with the one before it).
 *   <li><b>Long lines</b> are cut to {@code maxLineChars} chars at a code point boundary that also
 *       keeps combining marks, variation selectors and joiners with their base, and end in {@code
 *       [... +N chars ...]} with N the exact count of chars dropped. A cut line cannot be read
 *       again: this is information the model never gets.
 *   <li><b>Lists</b> ({@link #page}): at most {@value #MAX_PAGE_ITEMS} items and as many as fit the
 *       char limit, then {@code [... 37 more files; call again with page_token=... ...]}. The token
 *       is server-side state ({@link PageTokens}), not a value the model can build.
 *   <li><b>JSON</b> ({@link #json}): the key structure and the first {@value #SUMMARY_ITEMS} items
 *       of each array; input over {@value #MAX_JSON_CHARS} chars is never parsed. Text that is not
 *       JSON is reported as such and shown as text.
 *   <li><b>Binary</b> ({@link #binary}): a type and a size, never a byte.
 *   <li><b>Empty</b>: {@code 0 lines} or {@code 0 files} said in words, with "not an error", so it
 *       is neither silence nor a failure (a failure is an exception, which the loop reports
 *       differently).
 * </ul>
 *
 * <p><b>Unforgeable markers.</b> Every marker this class writes starts with {@code [...}, and no
 * other text can: wherever tool output (or a header) holds {@code [...} or {@code […}, also with
 * the fullwidth bracket {@code ［} or with joiners or combining marks between the bracket and the
 * dots, a space is put after the bracket ({@code [ ...}), so a log line cannot pretend that lines
 * were omitted or that a page token follows. Control characters (except tab), format characters
 * (bidirectional overrides, zero-width characters; the joiner U+200D is kept) and lone surrogates
 * become {@code ?}. Page tokens are checked by the server, so a token written in a result does
 * nothing. The shaped text is still untrusted: the loop fences and escapes it like any result.
 *
 * <p><b>Lines.</b> A line ends at LF, CR LF, CR, VT, FF, NEL (U+0085), U+2028 or U+2029, the same
 * set {@code harness.core.ReplyParser} (package-private, so not reused) treats as line breaks.
 * Shaped text joins lines with LF and has no other line end, headers included.
 *
 * <p><b>Bounds.</b> A shaped text is at most {@code maxChars} chars, with the header and footers
 * counted; random inputs and limits test this. At most {@value #MAX_INPUT_CHARS} chars of input are
 * read (say so: {@code [... input over 200000 chars ...]}), so a one-megabyte line is cut before
 * anything else runs. Tokens are estimated with {@code ObservedLlm.estimateTokens} by the callers.
 *
 * <p><b>What shaping cannot do.</b> It can hide what the model needed: the middle of a log, the
 * eleventh item of a list, the end of a long line. The marker says that something is missing; the
 * model still has to ask for it.
 */
final class ResultShaper {

  /** The most chars of input that are read. */
  static final int MAX_INPUT_CHARS = 200_000;

  /** The most chars of JSON text that are parsed. */
  static final int MAX_JSON_CHARS = 100_000;

  /** The shortest run of identical lines that is collapsed. */
  static final int MIN_COLLAPSE = 3;

  /** The most items one page lists. */
  static final int MAX_PAGE_ITEMS = 20;

  /** The items of each array a JSON summary shows. */
  static final int SUMMARY_ITEMS = 3;

  /** The keys of each object a JSON summary shows. */
  static final int SUMMARY_KEYS = 8;

  /** The lines a JSON summary may have before it is cut. */
  static final int SUMMARY_LINES = 60;

  /** The deepest level of a JSON summary that is expanded. */
  static final int SUMMARY_DEPTH = 3;

  /** The longest string or key a JSON summary shows. */
  static final int SUMMARY_STRING_CHARS = 40;

  /** The longest header line. */
  static final int MAX_HEADER_CHARS = 120;

  /** The longest parameter name in a hint. */
  static final int MAX_PARAM_CHARS = 16;

  private static final int MARKER_RESERVE = 100;
  private static final int FOOTER_RESERVE = 100;
  private static final int SNIFF_BYTES = 65_536;
  private static final Pattern NOUN = Pattern.compile("[a-z ]{1,20}");
  private static final Pattern PARAM = Pattern.compile("[a-z_]{1,16}");

  private static final ObjectMapper JSON =
      new ObjectMapper(
              JsonFactory.builder()
                  .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
                  .streamReadConstraints(
                      StreamReadConstraints.builder()
                          .maxNestingDepth(20)
                          .maxStringLength(MAX_JSON_CHARS)
                          .maxNumberLength(40)
                          .maxNameLength(200)
                          .build())
                  .build())
          .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
          .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);

  /**
   * The limits of one shaper.
   *
   * @param maxChars the most chars a shaped result has (500 to 100000)
   * @param maxLines the most lines shown whole (2 to 1000)
   * @param maxLineChars the most chars of one line (20 to 200)
   * @param headLines the most lines kept from the start of a cut text
   * @param tailLines the most lines kept from its end
   */
  record Limits(int maxChars, int maxLines, int maxLineChars, int headLines, int tailLines) {

    /** Checks the ranges. */
    Limits {
      if (maxChars < 500
          || maxChars > 100_000
          || maxLines < 2
          || maxLines > 1_000
          || maxLineChars < 20
          || maxLineChars > 200
          || headLines < 1
          || tailLines < 0
          || headLines + tailLines > maxLines) {
        throw new IllegalArgumentException("limits out of range");
      }
    }
  }

  /** The defaults: 900 chars (under the loop's 1000), 24 lines, 100 chars a line. */
  static final Limits DEFAULT = new Limits(900, 24, 100, 12, 4);

  /**
   * A shaped text and what was left out of it.
   *
   * @param text the shaped text
   * @param totalLines raw lines read
   * @param omittedLines raw lines left out between head and tail
   * @param firstOmittedLine the number of the first omitted line (0 when none)
   */
  record Shaped(String text, int totalLines, int omittedLines, long firstOmittedLine) {}

  private final Limits limits;

  /** Creates a shaper with {@code limits}. */
  ResultShaper(Limits limits) {
    this.limits = limits;
  }

  /** Returns the limits. */
  Limits limits() {
    return limits;
  }

  // ---- lines ---------------------------------------------------------------------------------

  /** Returns whether {@code c} ends a line. */
  static boolean isTerminator(char c) {
    return c == '\n'
        || c == '\r'
        || c == 0x0B
        || c == 0x0C
        || c == 0x85
        || c == 0x2028
        || c == 0x2029;
  }

  /** Splits {@code text} into lines the way the shaper counts them. */
  static List<String> splitLines(String text) {
    var out = new ArrayList<String>();
    int i = 0;
    int n = text.length();
    while (i < n) {
      int j = i;
      while (j < n && !isTerminator(text.charAt(j))) {
        j++;
      }
      out.add(text.substring(i, j));
      i = (j + 1 < n && text.charAt(j) == '\r' && text.charAt(j + 1) == '\n') ? j + 2 : j + 1;
    }
    return out;
  }

  /** One line of the input, or a run of identical ones: {@code [start, end)} and line numbers. */
  private record Unit(int start, int end, int first, int count) {}

  private static List<Unit> units(String s, int end) {
    var runs = new ArrayList<int[]>();
    int i = 0;
    int lineNo = 0;
    while (i < end) {
      int j = i;
      while (j < end && !isTerminator(s.charAt(j))) {
        j++;
      }
      int[] last = runs.isEmpty() ? null : runs.get(runs.size() - 1);
      if (last != null && last[1] - last[0] == j - i && s.regionMatches(last[0], s, i, j - i)) {
        last[3]++;
      } else {
        runs.add(new int[] {i, j, lineNo, 1});
      }
      lineNo++;
      i = (j + 1 < end && s.charAt(j) == '\r' && s.charAt(j + 1) == '\n') ? j + 2 : j + 1;
    }
    var units = new ArrayList<Unit>();
    for (int[] r : runs) {
      if (r[3] >= MIN_COLLAPSE) {
        units.add(new Unit(r[0], r[1], r[2], r[3]));
      } else {
        for (int k = 0; k < r[3]; k++) {
          units.add(new Unit(r[0], r[1], r[2] + k, 1));
        }
      }
    }
    return units;
  }

  // ---- text ----------------------------------------------------------------------------------

  /**
   * Shapes a text.
   *
   * @param raw the tool's text (may be {@code null}, which counts as empty)
   * @param firstLine the 1-based number of the text's first line in the thing it was read from
   * @param header a one-line label shown first (cleaned and cut), or {@code null}
   * @param param the name of the argument that takes a line number, for the hint ({@code offset}),
   *     or {@code null} when the tool has none, in which case the marker has no hint
   */
  Shaped text(String raw, int firstLine, String header, String param) {
    return shape(raw, firstLine, header == null ? null : headerLine(header), param, false);
  }

  /**
   * The header as one cleaned line: line ends (NEL and U+2028 included) become spaces, other
   * control and format characters {@code ?}, markers are defused as in tool text, and it is cut to
   * {@value #MAX_HEADER_CHARS} chars.
   */
  private static String headerLine(String header) {
    String one = oneLine(header);
    var sb = new StringBuilder(MAX_HEADER_CHARS + 8);
    for (int k = 0; k < one.length() && sb.length() <= MAX_HEADER_CHARS; ) {
      int cp = one.codePointAt(k);
      sb.append(startsMarker(one, k, cp) ? Character.toString(cp) + " " : cleanCodePoint(cp));
      k += Character.charCount(cp);
    }
    if (sb.length() <= MAX_HEADER_CHARS) {
      return sb.toString();
    }
    int cut = MAX_HEADER_CHARS - 4;
    if (Character.isHighSurrogate(sb.charAt(cut - 1))) {
      cut--;
    }
    return sb.substring(0, cut) + " ...";
  }

  private Shaped shape(String raw, int firstLine, String header, String param, boolean alreadyCut) {
    if (param != null && !PARAM.matcher(param).matches()) {
      throw new IllegalArgumentException("bad parameter name");
    }
    String s = raw == null ? "" : raw;
    boolean inputCut = alreadyCut || s.length() > MAX_INPUT_CHARS;
    int end = Math.min(s.length(), MAX_INPUT_CHARS);
    if (end > 0 && s.length() > MAX_INPUT_CHARS && Character.isHighSurrogate(s.charAt(end - 1))) {
      end--;
    }
    String head = header == null ? "" : header + "\n";
    if (isBlank(s, end)) {
      String why =
          end == 0
              ? "0 lines"
              : String.format(Locale.ROOT, "only white space, %d chars", s.length());
      return new Shaped(
          head + "[... empty result: " + why + "; this is not an error ...]", 0, 0, 0);
    }
    List<Unit> units = units(s, end);
    int body = limits.maxChars() - head.length() - (inputCut ? FOOTER_RESERVE : 0);
    int n = units.size();
    int total = 0;
    for (Unit u : units) {
      total += u.count();
    }
    String notice =
        inputCut
            ? "\n[... input over " + MAX_INPUT_CHARS + " chars; the rest was not read ...]"
            : "";
    if (n <= limits.maxLines()) {
      var all = new ArrayList<String>();
      int used = 0;
      for (Unit u : units) {
        String r = render(s, u);
        used += r.length() + 1;
        all.add(r);
        if (used - 1 > body) {
          break;
        }
      }
      if (used - 1 <= body) {
        return new Shaped(head + String.join("\n", all) + notice, total, 0, 0);
      }
    }
    int budget = body - MARKER_RESERVE;
    int headBudget =
        limits.tailLines() == 0
            ? budget
            : (int)
                ((long) budget * limits.headLines() / (limits.headLines() + limits.tailLines()));
    var headParts = new ArrayList<String>();
    int used = 0;
    while (headParts.size() < Math.min(n, limits.headLines())) {
      String r = render(s, units.get(headParts.size()));
      if (used + r.length() + 1 > headBudget) {
        break;
      }
      used += r.length() + 1;
      headParts.add(r);
    }
    int h = headParts.size();
    var tailParts = new ArrayList<String>();
    int usedTail = 0;
    while (tailParts.size() < limits.tailLines() && n - 1 - tailParts.size() >= h) {
      String r = render(s, units.get(n - 1 - tailParts.size()));
      if (usedTail + r.length() + 1 > budget - used) {
        break;
      }
      usedTail += r.length() + 1;
      tailParts.add(r);
    }
    int t = tailParts.size();
    int omitted = 0;
    for (int k = h; k < n - t; k++) {
      omitted += units.get(k).count();
    }
    long firstOmitted = (long) firstLine + units.get(h).first();
    String marker =
        "[... "
            + omitted
            + (omitted == 1 ? " line" : " lines")
            + " omitted"
            + (param == null ? "" : "; call again with " + param + "=" + firstOmitted)
            + " ...]";
    var out = new ArrayList<String>(headParts);
    out.add(marker);
    for (int k = t - 1; k >= 0; k--) {
      out.add(tailParts.get(k));
    }
    return new Shaped(head + String.join("\n", out) + notice, total, omitted, firstOmitted);
  }

  private static boolean isBlank(String s, int end) {
    for (int i = 0; i < end; i++) {
      if (!Character.isWhitespace(s.charAt(i)) && !Character.isSpaceChar(s.charAt(i))) {
        return false;
      }
    }
    return true;
  }

  private String render(String s, Unit u) {
    String line = display(s, u.start(), u.end());
    return u.count() > 1
        ? line + "\n[... previous line repeated " + (u.count() - 1) + " more times ...]"
        : line;
  }

  /** The display form of {@code s[i, j)}: cleaned, escaped and cut to {@code maxLineChars}. */
  private String display(String s, int i, int j) {
    int cap = limits.maxLineChars();
    int p = i;
    int shown = 0;
    while (p < j) {
      int cp = s.codePointAt(p);
      int w = startsMarker(s, p, cp) ? 2 : Character.charCount(cp);
      if (shown + w > cap) {
        break;
      }
      shown += w;
      p += Character.charCount(cp);
    }
    if (p < j) {
      while (p > i && (isExtender(s.codePointAt(p)) || s.codePointBefore(p) == 0x200D)) {
        p -= Character.charCount(s.codePointBefore(p));
      }
    }
    var sb = new StringBuilder(cap + 24);
    for (int k = i; k < p; ) {
      int cp = s.codePointAt(k);
      sb.append(startsMarker(s, k, cp) ? Character.toString(cp) + " " : cleanCodePoint(cp));
      k += Character.charCount(cp);
    }
    if (p < j) {
      sb.append(" [... +").append(j - p).append(" chars ...]");
    }
    return sb.toString();
  }

  /**
   * Returns whether {@code cp} at {@code at} is a bracket ({@code [} or the fullwidth {@code ［})
   * that, after any joiners and combining marks (which a reader does not see), is followed by
   * {@code ...} or {@code …}: text that would look like a marker.
   */
  private static boolean startsMarker(String s, int at, int cp) {
    if (cp != '[' && cp != 0xFF3B) {
      return false;
    }
    int k = at + 1;
    while (k < s.length() && isExtender(s.codePointAt(k))) {
      k += Character.charCount(s.codePointAt(k));
    }
    return s.startsWith("...", k) || s.startsWith("…", k);
  }

  private static String cleanCodePoint(int cp) {
    boolean bad =
        (Character.isISOControl(cp) && cp != '\t')
            || (cp >= 0xD800 && cp <= 0xDFFF)
            || (Character.getType(cp) == Character.FORMAT && cp != 0x200D);
    return bad ? "?" : Character.toString(cp);
  }

  private static boolean isExtender(int cp) {
    int type = Character.getType(cp);
    return type == Character.NON_SPACING_MARK
        || type == Character.ENCLOSING_MARK
        || type == Character.COMBINING_SPACING_MARK
        || cp == 0x200D;
  }

  /** Cuts {@code text} to {@code max} chars, with a marker when it was longer; for last resorts. */
  static String bound(String text, int max) {
    if (text.length() <= max) {
      return text;
    }
    String mark = "\n[... cut at " + max + " chars ...]";
    int p = Math.max(0, max - mark.length());
    if (p > 0 && Character.isHighSurrogate(text.charAt(p - 1))) {
      p--;
    }
    return text.substring(0, p) + mark;
  }

  // ---- lists ---------------------------------------------------------------------------------

  /**
   * Shapes one page of a list.
   *
   * @param tokens the store that issues and checks tokens
   * @param tool the tool's name, which a token is tied to
   * @param query what was asked for (a directory, say), which a token is also tied to
   * @param noun the plural noun of the items, for the counts ({@code files})
   * @param items every item, each a single line of text
   * @param pageToken the token from the last page, or {@code null} for the first
   * @param pageSize the items wanted; clamped to 1 to {@value #MAX_PAGE_ITEMS}
   * @throws PageException if the token is not accepted
   */
  String page(
      PageTokens tokens,
      String tool,
      String query,
      String noun,
      List<String> items,
      String pageToken,
      int pageSize)
      throws PageException {
    if (!NOUN.matcher(noun).matches()) {
      throw new IllegalArgumentException("bad noun");
    }
    long fingerprint = items.hashCode();
    int start = 0;
    if (pageToken != null && !pageToken.isEmpty()) {
      start = tokens.redeem(pageToken, tool, query, fingerprint).next();
    }
    int total = items.size();
    if (total == 0) {
      return "[... 0 " + noun + "; the list is empty, not an error ...]";
    }
    if (start >= total) {
      throw new PageException(
          "the list has only " + total + " " + noun + ". Call again without page_token.");
    }
    int size = Math.max(1, Math.min(pageSize, MAX_PAGE_ITEMS));
    int budget = limits.maxChars() - MAX_HEADER_CHARS - FOOTER_RESERVE - 2;
    var lines = new ArrayList<String>();
    int used = 0;
    int next = start;
    while (next < total && lines.size() < size) {
      String item = oneLine(items.get(next));
      String line = display(item, 0, item.length());
      if (used + line.length() + 1 > budget && !lines.isEmpty()) {
        break;
      }
      used += line.length() + 1;
      lines.add(line);
      next++;
    }
    String label = headerLine(noun);
    String header =
        String.format(Locale.ROOT, "%s %d-%d of %d", label, start + 1, start + lines.size(), total);
    String footer =
        next < total
            ? "[... "
                + (total - next)
                + " of "
                + total
                + " "
                + label
                + " not shown; call again with page_token="
                + tokens.issue(tool, query, fingerprint, next)
                + " ...]"
            : "[... end of list ...]";
    return header + "\n" + String.join("\n", lines) + "\n" + footer;
  }

  private static String oneLine(String item) {
    var sb = new StringBuilder(item.length());
    for (int i = 0; i < item.length(); i++) {
      char c = item.charAt(i);
      sb.append(isTerminator(c) ? ' ' : c);
    }
    return sb.toString();
  }

  // ---- JSON ----------------------------------------------------------------------------------

  /**
   * Shapes JSON text into its key structure and the first items of each array.
   *
   * <p>Text over {@value #MAX_JSON_CHARS} chars is not parsed at all. Text that is not valid JSON,
   * has a duplicate key, nests more than 20 deep or holds a number of more than 40 chars is
   * reported as such, with a fixed reason, and shown as text.
   */
  String json(String raw) {
    if (raw == null || raw.isBlank()) {
      return "[... empty result: 0 chars of JSON; this is not an error ...]";
    }
    if (raw.length() > MAX_JSON_CHARS) {
      String note =
          "[... JSON not parsed: "
              + raw.length()
              + " chars is over the "
              + MAX_JSON_CHARS
              + " limit; shown as text ...]";
      return shape(raw.substring(0, MAX_JSON_CHARS), 1, note, null, false).text();
    }
    JsonNode root;
    try {
      root = JSON.readTree(raw);
    } catch (com.fasterxml.jackson.core.JsonProcessingException | RuntimeException e) {
      String reason =
          String.valueOf(e.getMessage()).contains("Duplicate field")
              ? "a duplicate key"
              : "invalid, or over a parser limit";
      return shape(raw, 1, "[... not JSON (" + reason + "); shown as text ...]", null, false)
          .text();
    }
    if (root == null || root.isMissingNode()) {
      return "[... empty result: no JSON value; this is not an error ...]";
    }
    var sb = new StringBuilder();
    sb.append(kind(root)).append(", ").append(raw.length()).append(" chars of JSON\n");
    describe(root, 0, 0, sb);
    return new ResultShaper(
            new Limits(limits.maxChars(), SUMMARY_LINES, limits.maxLineChars(), 40, 8))
        .shape(sb.toString(), 1, null, null, false)
        .text();
  }

  private static String kind(JsonNode n) {
    if (n.isObject()) {
      return "object with " + n.size() + (n.size() == 1 ? " key" : " keys");
    }
    if (n.isArray()) {
      return "array of " + n.size() + (n.size() == 1 ? " item" : " items");
    }
    return "JSON value";
  }

  private void describe(JsonNode n, int depth, int indent, StringBuilder sb) {
    String pad = " ".repeat(indent);
    if (n.isObject()) {
      if (depth >= SUMMARY_DEPTH) {
        sb.append("object(").append(n.size()).append(" keys)");
        return;
      }
      sb.append('{');
      Iterator<String> names = n.fieldNames();
      int shown = 0;
      while (names.hasNext() && shown < SUMMARY_KEYS) {
        String key = names.next();
        sb.append('\n').append(pad).append("  ").append(quote(key)).append(": ");
        describe(n.get(key), depth + 1, indent + 2, sb);
        shown++;
      }
      if (n.size() > shown) {
        sb.append('\n').append(pad).append("  (+").append(n.size() - shown).append(" more keys)");
      }
      sb.append('\n').append(pad).append('}');
    } else if (n.isArray()) {
      sb.append("array(").append(n.size()).append(n.size() == 1 ? " item)" : " items)");
      if (depth >= SUMMARY_DEPTH) {
        return;
      }
      int shown = Math.min(n.size(), SUMMARY_ITEMS);
      for (int i = 0; i < shown; i++) {
        sb.append('\n').append(pad).append("  - ");
        describe(n.get(i), depth + 1, indent + 4, sb);
      }
      if (n.size() > shown) {
        sb.append('\n').append(pad).append("  (+").append(n.size() - shown).append(" more items)");
      }
    } else if (n.isTextual()) {
      sb.append(quote(n.textValue()));
    } else {
      String v = n.isBigDecimal() ? n.decimalValue().toString() : n.asText();
      sb.append(v.length() <= SUMMARY_STRING_CHARS ? v : v.substring(0, SUMMARY_STRING_CHARS));
    }
  }

  private static String quote(String text) {
    String one = oneLine(text);
    int n = one.codePointCount(0, one.length());
    if (n <= SUMMARY_STRING_CHARS) {
      return "\"" + one.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }
    int cut = one.offsetByCodePoints(0, SUMMARY_STRING_CHARS);
    return "\""
        + one.substring(0, cut).replace("\\", "\\\\").replace("\"", "\\\"")
        + "\" (+"
        + (one.length() - cut)
        + " chars)";
  }

  // ---- binary --------------------------------------------------------------------------------

  /**
   * Returns whether {@code data} is not UTF-8 text: its first {@value #SNIFF_BYTES} bytes hold a
   * NUL byte or are not valid UTF-8. A multi-byte character cut by the end of the sniffed part is
   * not a fault; a NUL or a bad byte after it is shown as text, with the NUL as {@code ?} and the
   * bad byte as U+FFFD.
   */
  static boolean isBinary(byte[] data) {
    int n = Math.min(data.length, SNIFF_BYTES);
    for (int i = 0; i < n; i++) {
      if (data[i] == 0) {
        return true;
      }
    }
    CharsetDecoder dec =
        StandardCharsets.UTF_8
            .newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT);
    CoderResult r =
        dec.decode(
            ByteBuffer.wrap(data, 0, n), CharBuffer.allocate(n + 1), data.length <= SNIFF_BYTES);
    return r.isError();
  }

  /** Describes binary data by type and size; no byte of it is shown. */
  static String binary(byte[] data) {
    return String.format(
        Locale.ROOT, "[... binary content: %s, %d bytes; not shown ...]", type(data), data.length);
  }

  private static String type(byte[] d) {
    if (startsWith(d, 0x89, 'P', 'N', 'G')) {
      return "PNG image";
    }
    if (startsWith(d, 'G', 'I', 'F', '8')) {
      return "GIF image";
    }
    if (startsWith(d, 0xFF, 0xD8, 0xFF)) {
      return "JPEG image";
    }
    if (startsWith(d, '%', 'P', 'D', 'F')) {
      return "PDF document";
    }
    if (startsWith(d, 'P', 'K', 3, 4)) {
      return "ZIP archive";
    }
    if (startsWith(d, 0x1F, 0x8B)) {
      return "gzip data";
    }
    if (startsWith(d, 0x7F, 'E', 'L', 'F')) {
      return "ELF program";
    }
    return "unknown binary";
  }

  private static boolean startsWith(byte[] d, int... magic) {
    if (d.length < magic.length) {
      return false;
    }
    for (int i = 0; i < magic.length; i++) {
      if ((d[i] & 0xFF) != magic[i]) {
        return false;
      }
    }
    return true;
  }

  /**
   * Shapes a result that may be bytes: binary is described, text is shaped like {@link #text}. At
   * most {@value #MAX_INPUT_CHARS} bytes are decoded.
   */
  Shaped bytes(byte[] data, int firstLine, String header, String param) {
    if (isBinary(data)) {
      return new Shaped(binary(data), 0, 0, 0);
    }
    int n = Math.min(data.length, MAX_INPUT_CHARS);
    String decoded = new String(data, 0, n, StandardCharsets.UTF_8);
    return shape(
        decoded, firstLine, header == null ? null : headerLine(header), param, data.length > n);
  }
}
