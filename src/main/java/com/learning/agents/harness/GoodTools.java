package com.learning.agents.harness;

import com.learning.agents.harness.WorkspaceFiles.Kind;
import com.learning.agents.harness.WorkspaceFiles.ToolFailure;
import com.learning.agents.harness.core.Tool;
import com.learning.agents.harness.core.Tool.Param;
import com.learning.agents.harness.core.ToolRegistry;
import com.learning.agents.llm.PromptText;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Tool set B, designed for a model: three tools with one job each ({@code search_files}, {@code
 * read_file}, {@code replace_in_file}), descriptions that say when to use the tool and give an
 * example, named arguments, absolute paths, errors that say what went wrong and what to try, and
 * output that is bounded on every path.
 *
 * <p><b>Absolute means absolute inside the workspace.</b> The workspace is a temporary directory;
 * its real path is shown to the model in the task and in every example. A path must start with it.
 * A relative path, a path elsewhere, {@code ..} out of the root and any path through a symbolic
 * link are refused with a message that says so (see {@link WorkspaceFiles}).
 *
 * <p><b>Bounds.</b> Every result is at most {@value #MAX_OUTPUT_CHARS} chars, which is under the
 * loop's own cap, so the loop never has to cut it. {@code search_files} shows at most {@value
 * #MAX_MATCHES} matches of at most {@value #MAX_LINE_CHARS} chars each; {@code read_file} shows at
 * most {@value #MAX_LINES} numbered lines of at most {@value #MAX_LINE_CHARS} chars; a file over
 * {@value WorkspaceFiles#MAX_FILE_BYTES} bytes is refused. Lines end at {@code \n}, {@code \r\n} or
 * {@code \r}; other line separators are shown as spaces.
 *
 * <p><b>Matching.</b> The search pattern and {@code old} are literal text, case-sensitive: there is
 * no regular expression, so no pattern can make a search slow. Matches of {@code old} are counted
 * without overlap, left to right ({@code aa} in {@code aaa} is 1 match).
 */
final class GoodTools {

  /** The most chars any result has. */
  static final int MAX_OUTPUT_CHARS = 900;

  /** The most matches {@code search_files} lists. */
  static final int MAX_MATCHES = 10;

  /** The most lines {@code read_file} shows, and its default. */
  static final int MAX_LINES = 40;

  /** The longest line shown; longer lines are cut and marked. */
  static final int MAX_LINE_CHARS = 100;

  private static final int FOOTER_RESERVE = 130;
  private static final String CUT_MARK = " [line cut]";
  private static final String HARD_CUT = "\n[output cut at " + MAX_OUTPUT_CHARS + " chars]";

  private final WorkspaceFiles files;

  private GoodTools(WorkspaceFiles files) {
    this.files = files;
  }

  /** Builds the registry of set B over {@code files}. */
  static ToolRegistry registry(WorkspaceFiles files) {
    var tools = new GoodTools(files);
    String root = files.root().toString();
    return ToolRegistry.of(
        List.of(
            new Tool(
                "search_files",
                "Use this first, to find which files contain some text. Searches every UTF-8 text"
                    + " file at or under an absolute path for the literal text (not a regex,"
                    + " case-sensitive) and lists up to "
                    + MAX_MATCHES
                    + " matches as path:line: text. Example: {\"pattern\": \"timeout = 30\","
                    + " \"path\": \""
                    + root
                    + "\"}",
                List.of(
                    new Param("pattern", Tool.Type.STRING, true),
                    new Param("path", Tool.Type.STRING, true)),
                Tool.Tier.READ,
                tools::search),
            new Tool(
                "read_file",
                "Use this to see a file before you edit it. Shows numbered lines of one UTF-8 text"
                    + " file at an absolute path; offset is the first line (default 1) and limit"
                    + " the most lines (default and maximum "
                    + MAX_LINES
                    + "). Example: {\"path\": \""
                    + root
                    + "/tasks.md\", \"offset\": 1, \"limit\": 20}",
                List.of(
                    new Param("path", Tool.Type.STRING, true),
                    new Param("offset", Tool.Type.INTEGER, false),
                    new Param("limit", Tool.Type.INTEGER, false)),
                Tool.Tier.READ,
                tools::read),
            new Tool(
                "replace_in_file",
                "Use this to change text in one file. Replaces old with new, but only when old"
                    + " occurs exactly once in the file at absolute path; otherwise it changes"
                    + " nothing and says why. Call it once per file. Example: {\"path\": \""
                    + root
                    + "/tasks.md\", \"old\": \"Run the tests\", \"new\": \"Run all tests\"}",
                List.of(
                    new Param("path", Tool.Type.STRING, true),
                    new Param("old", Tool.Type.STRING, true),
                    new Param("new", Tool.Type.STRING, true)),
                Tool.Tier.WRITE,
                tools::replace)));
  }

  /** Cuts a result to the hard cap and says so; applied to every result and error. */
  static String bound(String text) {
    if (text.length() <= MAX_OUTPUT_CHARS) {
      return text;
    }
    return PromptText.truncate(text, MAX_OUTPUT_CHARS - HARD_CUT.length()) + HARD_CUT;
  }

  private static String line(String text) {
    String clean = WorkspaceFiles.clean(text);
    return clean.length() <= MAX_LINE_CHARS
        ? clean
        : PromptText.truncate(clean, MAX_LINE_CHARS) + CUT_MARK;
  }

  private String search(Map<String, Object> args) throws Exception {
    try {
      return bound(doSearch((String) args.get("pattern"), (String) args.get("path")));
    } catch (ToolFailure e) {
      throw new ToolFailure(bound(e.getMessage()));
    }
  }

  private String doSearch(String pattern, String pathText) throws ToolFailure {
    if (pattern.isEmpty()) {
      throw new ToolFailure(
          "pattern is empty, which would match every line. Give the text to look for, for example"
              + " \"timeout = 30\".");
    }
    Path start = files.resolveAbsolute(pathText, Kind.EITHER);
    var matches = new ArrayList<String>();
    int total = 0;
    int searched = 0;
    int skipped = 0;
    var listing = files.files(start);
    for (Path file : listing.files()) {
      List<String> lines;
      try {
        lines = files.read(file, false).text().lines().toList();
      } catch (ToolFailure e) {
        skipped++;
        continue;
      }
      searched++;
      for (int i = 0; i < lines.size(); i++) {
        if (lines.get(i).contains(pattern)) {
          total++;
          if (matches.size() < MAX_MATCHES) {
            matches.add(file + ":" + (i + 1) + ": " + line(lines.get(i).strip()));
          }
        }
      }
    }
    String why =
        skipped == 0 ? "" : ": over 20000 bytes or not UTF-8 text, so not searched";
    String where =
        "under " + start + " (" + searched + " files searched, " + skipped + " skipped" + why + ")";
    if (!listing.complete()) {
      where += " " + WorkspaceFiles.INCOMPLETE;
    }
    if (total == 0) {
      return "0 matches for '"
          + WorkspaceFiles.echo(pattern)
          + "' "
          + where
          + ". The search is literal and case-sensitive; try a shorter pattern.";
    }
    var sb = new StringBuilder();
    sb.append(total).append(total == 1 ? " match " : " matches ").append(where).append(":\n");
    int shown = 0;
    for (String m : matches) {
      if (sb.length() + m.length() + 1 > MAX_OUTPUT_CHARS - FOOTER_RESERVE) {
        break;
      }
      sb.append(m).append('\n');
      shown++;
    }
    if (shown < total) {
      sb.append(
          String.format(
              Locale.ROOT,
              "[showing %d of %d matches; use a longer pattern or a narrower path to see the"
                  + " rest]",
              shown,
              total));
    }
    return sb.toString().stripTrailing();
  }

  private String read(Map<String, Object> args) throws Exception {
    try {
      return bound(
          doRead((String) args.get("path"), (Long) args.get("offset"), (Long) args.get("limit")));
    } catch (ToolFailure e) {
      throw new ToolFailure(bound(e.getMessage()));
    }
  }

  private String doRead(String pathText, Long offsetArg, Long limitArg) throws ToolFailure {
    long offset = offsetArg == null ? 1 : offsetArg;
    long limit = limitArg == null ? MAX_LINES : limitArg;
    if (offset < 1) {
      throw new ToolFailure(
          "offset must be 1 or more because lines are numbered from 1; got "
              + offset
              + ". Use offset=1 for the start of the file.");
    }
    if (limit < 1) {
      throw new ToolFailure(
          "limit must be 1 or more; got " + limit + ". Use limit=" + MAX_LINES + " for a page.");
    }
    Path file = files.resolveAbsolute(pathText, Kind.FILE);
    List<String> lines = files.read(file, false).text().lines().toList();
    if (lines.isEmpty()) {
      return file + " is empty (0 lines).";
    }
    if (offset > lines.size()) {
      throw new ToolFailure(
          "offset "
              + offset
              + " is past the end; the file has "
              + lines.size()
              + " lines. Use offset=1 to read from the start.");
    }
    long wanted = Math.min(limit, MAX_LINES);
    var sb = new StringBuilder();
    int first = (int) offset;
    int next = first;
    String reduced = limit > MAX_LINES ? " (limit reduced to " + MAX_LINES + ")" : "";
    // the header and footer at their longest, so the body never pushes the footer past the cap
    int room =
        MAX_OUTPUT_CHARS
            - header(file, lines.size(), lines.size(), lines.size(), reduced).length()
            - footer(lines.size(), lines.size()).length();
    while (next <= lines.size() && next - first < wanted) {
      String text = next + ": " + line(lines.get(next - 1)) + "\n";
      if (sb.length() + text.length() > room) {
        break;
      }
      sb.append(text);
      next++;
    }
    String footer = next <= lines.size() ? footer(lines.size() - next + 1, next) : "";
    return (header(file, first, next - 1, lines.size(), reduced) + sb + footer).stripTrailing();
  }

  private static String header(Path file, int first, int last, int total, String reduced) {
    return String.format(
        Locale.ROOT, "%s lines %d-%d of %d%s:\n", file, first, last, total, reduced);
  }

  private static String footer(int more, int offset) {
    return String.format(
        Locale.ROOT, "[%d more lines; call again with offset=%d]", more, offset);
  }

  private String replace(Map<String, Object> args) throws Exception {
    try {
      return bound(
          doReplace((String) args.get("path"), (String) args.get("old"), (String) args.get("new")));
    } catch (ToolFailure e) {
      throw new ToolFailure(bound(e.getMessage()));
    }
  }

  private String doReplace(String pathText, String old, String replacement) throws ToolFailure {
    if (old.isEmpty()) {
      throw new ToolFailure(
          "old is empty, which matches everywhere. Give the exact text to replace; use read_file"
              + " to copy it.");
    }
    if (old.equals(replacement)) {
      throw new ToolFailure("old and new are identical, so nothing would change.");
    }
    Path file = files.resolveAbsolute(pathText, Kind.FILE);
    String text = files.read(file, false).text();
    String name = file.getFileName().toString();
    int count = countMatches(text, old);
    if (count == 0) {
      throw new ToolFailure(
          "No match for '"
              + WorkspaceFiles.echo(old)
              + "' in "
              + name
              + "; "
              + similarLine(text, old));
    }
    if (count > 1) {
      throw new ToolFailure(
          "old matches "
              + count
              + " times in "
              + name
              + " (counted without overlap), and this tool changes only a single match. Make old"
              + " longer, with some of the text around it, so it matches once.");
    }
    String updated = text.replace(old, replacement);
    if (WorkspaceFiles.utf8Size(updated) > WorkspaceFiles.MAX_FILE_BYTES) {
      throw new ToolFailure(
          "the edit would make "
              + name
              + " longer than "
              + WorkspaceFiles.MAX_FILE_BYTES
              + " bytes, so nothing was changed.");
    }
    try {
      files.writeAtomically(file, updated);
    } catch (IOException e) {
      throw new ToolFailure("the file could not be written; nothing was changed.");
    }
    return "Replaced 1 match in " + file + ".";
  }

  /**
   * Counts matches of {@code old} in {@code text}, left to right, without overlap.
   *
   * @throws IllegalArgumentException if {@code old} is empty, which would match at every index and
   *     never end the scan
   */
  static int countMatches(String text, String old) {
    if (old.isEmpty()) {
      throw new IllegalArgumentException("old must not be empty");
    }
    int count = 0;
    int from = 0;
    while (true) {
      int at = text.indexOf(old, from);
      if (at < 0) {
        return count;
      }
      count++;
      from = at + old.length();
    }
  }

  /** Points at the line that equals {@code old} once white space is ignored, if there is one. */
  private static String similarLine(String text, String old) {
    String squeezed = old.replaceAll("\\s+", "");
    List<String> lines = text.lines().toList();
    if (!squeezed.isEmpty()) {
      for (int i = 0; i < lines.size(); i++) {
        if (lines.get(i).replaceAll("\\s+", "").contains(squeezed)) {
          return "line " + (i + 1) + " has: " + line(lines.get(i).strip());
        }
      }
    }
    return "no line looks similar. Use read_file to see the exact text, or search_files to find"
        + " the right file.";
  }
}
