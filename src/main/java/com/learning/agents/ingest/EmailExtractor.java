package com.learning.agents.ingest;

import com.learning.agents.ingest.ParsedDocument.Kind;
import com.learning.agents.ingest.ParsedDocument.Section;
import java.nio.charset.StandardCharsets;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * One email file: the headers are parsed (From, Date, Subject), quoted replies, the "On ... wrote:"
 * line, the signature after {@code -- } and mobile sign-offs are removed, and the thread key is the
 * subject without {@code Re:} and {@code Fwd:}. MIME encodings and attachments are not decoded.
 */
public final class EmailExtractor implements Extractor {

  /** The most header lines read; later ones are skipped and reported. */
  static final int MAX_HEADER_LINES = 500;

  private static final Pattern REPLY_PREFIX =
      Pattern.compile("^(re|fw|fwd)\\s*:\\s*", Pattern.CASE_INSENSITIVE);
  private static final Pattern ATTRIBUTION =
      Pattern.compile("^on .{1,200} wrote:\\s*$", Pattern.CASE_INSENSITIVE);
  private static final Pattern SIGN_OFF =
      Pattern.compile("^sent from my .{0,40}$", Pattern.CASE_INSENSITIVE);

  @Override
  public ParsedDocument extract(String name, byte[] bytes, Limits limits) {
    List<String> lines = new String(bytes, StandardCharsets.UTF_8).lines().toList();
    Map<String, String> headers = new HashMap<>();
    int i = 0;
    String last = null;
    while (i < lines.size() && !lines.get(i).isBlank() && i < MAX_HEADER_LINES) {
      String line = lines.get(i++);
      if ((line.startsWith(" ") || line.startsWith("\t")) && last != null) {
        headers.merge(last, " " + line.strip(), String::concat);
      } else {
        int colon = line.indexOf(':');
        if (colon > 0) {
          last = line.substring(0, colon).strip().toLowerCase(Locale.ROOT);
          headers.putIfAbsent(last, line.substring(colon + 1).strip());
        }
      }
    }
    var issues = new ArrayList<String>();
    int skipped = 0;
    while (i < lines.size() && !lines.get(i).isBlank()) {
      i++;
      skipped++;
    }
    if (skipped > 0) {
      issues.add("header cap: " + skipped + " lines skipped");
    }
    String date = isoDate(headers.getOrDefault("date", ""), issues);
    String from = Text.flattenAndCap(headers.getOrDefault("from", ""), 120);
    String body = body(lines.subList(Math.min(i, lines.size()), lines.size()));
    var sections = new ArrayList<Section>();
    if (!body.isEmpty()) {
      sections.add(
          new Section("Message from " + (from.isEmpty() ? "unknown sender" : from), 0, body));
    }
    return new ParsedDocument(
        name,
        Kind.EMAIL,
        subject(headers.getOrDefault("subject", "")),
        from,
        date,
        0,
        sections,
        0,
        issues);
  }

  /** The subject without reply and forward prefixes, flattened and capped. */
  static String subject(String raw) {
    String subject = Text.flattenAndCap(raw, 200);
    for (int round = 0; round < 5; round++) {
      String stripped = REPLY_PREFIX.matcher(subject).replaceFirst("");
      if (stripped.equals(subject)) {
        break;
      }
      subject = stripped;
    }
    return subject;
  }

  /** The new text of a message: quotes, the attribution line and the signature removed. */
  static String body(List<String> lines) {
    var kept = new ArrayList<String>();
    for (String line : lines) {
      String trimmed = line.strip();
      if (line.equals("-- ") || line.equals("--") || trimmed.equals("-----Original Message-----")) {
        break;
      }
      if (trimmed.startsWith(">")
          || ATTRIBUTION.matcher(trimmed).matches()
          || SIGN_OFF.matcher(trimmed).matches()) {
        continue;
      }
      kept.add(line.stripTrailing());
    }
    return String.join("\n", kept).strip().replaceAll("\n{3,}", "\n\n");
  }

  private static String isoDate(String raw, List<String> issues) {
    if (raw.isBlank()) {
      return "";
    }
    try {
      return ZonedDateTime.parse(raw.strip(), DateTimeFormatter.RFC_1123_DATE_TIME)
          .toInstant()
          .toString();
    } catch (DateTimeParseException e) {
      issues.add("unparseable date header");
      return "";
    }
  }
}
