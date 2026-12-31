package com.learning.agents.harness;

import com.learning.agents.harness.PageTokens.PageException;
import com.learning.agents.harness.WorkspaceFiles.Kind;
import com.learning.agents.harness.WorkspaceFiles.ToolFailure;
import com.learning.agents.harness.core.Tool;
import com.learning.agents.harness.core.Tool.Param;
import com.learning.agents.harness.core.ToolRegistry;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * Three tools that return large results, with shaping off or on: {@code read_log} (a log, windowed
 * by line), {@code api_get} (a JSON API stub) and {@code list_files} (a paged file lister).
 *
 * <p><b>Safe by construction.</b> The logs and the API are in-memory data given to the registry:
 * there is no network and no process. The lister reads names and sizes under one {@link
 * WorkspaceFiles} root, resolves the directory argument through it (absolute paths inside the root
 * only, no link followed) and never opens a file's content.
 *
 * <p><b>Raw mode</b> returns what the data holds: the whole window of a log, the JSON text, every
 * file name (an empty list is an empty string). <b>Shaped mode</b> passes the same data through
 * {@link ResultShaper} and then {@link ResultShaper#bound} as a last resort, so no result is over
 * the shaper's {@code maxChars}. The tools' behaviour (arguments, errors) is the same in both
 * modes, so only the result changes.
 *
 * <p><b>The offset is real.</b> {@code read_log}'s {@code offset} is the 1-based number of the
 * first line to read and {@code limit} the most lines; the shaped result's hint ({@code offset=N})
 * uses exactly this meaning.
 */
final class ShapedTools {

  /** Raw results or shaped results. */
  enum Mode {
    RAW,
    SHAPED
  }

  /** The data behind the tools: log name to bytes, endpoint to JSON text. */
  record Data(Map<String, byte[]> logs, Map<String, String> api) {

    /** Copies the maps (sorted by name, so messages are stable). */
    public Data {
      logs = new TreeMap<>(logs);
      api = new TreeMap<>(api);
    }
  }

  private final Mode mode;
  private final Data data;
  private final WorkspaceFiles files;
  private final ResultShaper shaper;
  private final PageTokens tokens;

  private ShapedTools(
      Mode mode, Data data, WorkspaceFiles files, ResultShaper shaper, PageTokens tokens) {
    this.mode = mode;
    this.data = data;
    this.files = files;
    this.shaper = shaper;
    this.tokens = tokens;
  }

  /** Builds the registry. {@code shaper} and {@code tokens} are used only in shaped mode. */
  static ToolRegistry registry(
      Mode mode, Data data, WorkspaceFiles files, ResultShaper shaper, PageTokens tokens) {
    var t = new ShapedTools(mode, data, files, shaper, tokens);
    return ToolRegistry.of(
        List.of(
            new Tool(
                "read_log",
                "Reads lines of a log. offset is the first line to read (1 is the first line) and"
                    + " limit the most lines; leave both out for the whole log. The logs are "
                    + data.logs().keySet()
                    + ". Example: {\"name\": \"app.log\", \"offset\": 1}",
                List.of(
                    new Param("name", Tool.Type.STRING, true),
                    new Param("offset", Tool.Type.INTEGER, false),
                    new Param("limit", Tool.Type.INTEGER, false)),
                Tool.Tier.READ,
                t::readLog),
            new Tool(
                "api_get",
                "Calls the stub API and returns its JSON. The endpoints are "
                    + data.api().keySet()
                    + ". Example: {\"endpoint\": \"/orders\"}",
                List.of(new Param("endpoint", Tool.Type.STRING, true)),
                Tool.Tier.READ,
                t::apiGet),
            new Tool(
                "list_files",
                "Lists the files under an absolute directory with their sizes. page_size is the"
                    + " most items per page; page_token (from the last page) continues a list."
                    + " Example: {\"dir\": \"<the workspace root>\", \"page_size\": 10}",
                List.of(
                    new Param("dir", Tool.Type.STRING, true),
                    new Param("page_token", Tool.Type.STRING, false),
                    new Param("page_size", Tool.Type.INTEGER, false)),
                Tool.Tier.READ,
                t::listFiles)));
  }

  private String finish(String result) {
    return mode == Mode.SHAPED ? ResultShaper.bound(result, shaper.limits().maxChars()) : result;
  }

  private String readLog(Map<String, Object> args) throws Exception {
    String name = (String) args.get("name");
    byte[] bytes = data.logs().get(name);
    if (bytes == null) {
      throw new ToolFailure(
          "no log named '"
              + WorkspaceFiles.echo(name)
              + "'. The logs are "
              + data.logs().keySet()
              + ".");
    }
    long offset = args.get("offset") == null ? 1 : (Long) args.get("offset");
    long limit = args.get("limit") == null ? Long.MAX_VALUE : (Long) args.get("limit");
    if (offset < 1) {
      throw new ToolFailure(
          "offset must be 1 or more because lines are numbered from 1; got " + offset + ".");
    }
    if (limit < 1) {
      throw new ToolFailure("limit must be 1 or more; got " + limit + ".");
    }
    if (mode == Mode.SHAPED && ResultShaper.isBinary(bytes)) {
      return finish(ResultShaper.binary(bytes));
    }
    List<String> lines = ResultShaper.splitLines(new String(bytes, StandardCharsets.UTF_8));
    int total = lines.size();
    if (total > 0 && offset > total) {
      throw new ToolFailure(
          "offset "
              + offset
              + " is past the end; the log has "
              + total
              + " lines. Use offset=1 to read from the start.");
    }
    int from = total == 0 ? 0 : (int) offset - 1;
    int to = (int) Math.min(total, from + Math.min(limit, total));
    String window = String.join("\n", lines.subList(from, to));
    if (to > from && lines.get(to - 1).isEmpty()) {
      // A last empty line needs its own line end, or the shaper would count one line fewer than
      // the header says.
      window += "\n";
    }
    if (mode == Mode.RAW) {
      return window;
    }
    String header =
        total == 0
            ? name
            : String.format(Locale.ROOT, "%s lines %d-%d of %d", name, from + 1, to, total);
    return finish(shaper.text(window, from + 1, header, "offset").text());
  }

  private String apiGet(Map<String, Object> args) throws Exception {
    String endpoint = (String) args.get("endpoint");
    String json = data.api().get(endpoint);
    if (json == null) {
      throw new ToolFailure(
          "no endpoint '"
              + WorkspaceFiles.echo(endpoint)
              + "'. The endpoints are "
              + data.api().keySet()
              + ".");
    }
    return mode == Mode.RAW ? json : finish(shaper.json(json));
  }

  private String listFiles(Map<String, Object> args) throws Exception {
    Path dir = files.resolveAbsolute((String) args.get("dir"), Kind.DIRECTORY);
    var items = new ArrayList<String>();
    var listing = files.files(dir);
    String note = listing.complete() ? "" : "\n" + WorkspaceFiles.INCOMPLETE;
    for (Path p : listing.files()) {
      items.add(files.root().relativize(p) + " (" + size(p) + " bytes)");
    }
    if (mode == Mode.RAW) {
      return String.join("\n", items) + note;
    }
    long size =
        args.get("page_size") == null ? ResultShaper.MAX_PAGE_ITEMS : (Long) args.get("page_size");
    String token = (String) args.get("page_token");
    var limits = shaper.limits();
    var pages = // leaves room for the note
        new ResultShaper(
            new ResultShaper.Limits(
                limits.maxChars() - note.length(),
                limits.maxLines(),
                limits.maxLineChars(),
                limits.headLines(),
                limits.tailLines()));
    try {
      return finish(
              pages.page(
                  tokens,
                  "list_files",
                  dir.toString(),
                  "files",
                  items,
                  token,
                  (int) Math.max(1, Math.min(size, ResultShaper.MAX_PAGE_ITEMS))))
          + note;
    } catch (PageException e) {
      throw new ToolFailure(e.getMessage());
    }
  }

  private static String size(Path p) {
    try {
      return Long.toString(Files.size(p));
    } catch (IOException e) {
      return "?";
    }
  }
}
