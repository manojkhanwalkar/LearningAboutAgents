package com.learning.agents.harness;

import com.learning.agents.harness.WorkspaceFiles.Kind;
import com.learning.agents.harness.WorkspaceFiles.ToolFailure;
import com.learning.agents.harness.core.Tool;
import com.learning.agents.harness.core.Tool.Param;
import com.learning.agents.harness.core.ToolRegistry;
import com.learning.agents.llm.PromptText;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/**
 * Tool set A, designed badly on purpose: one generic tool, {@code run(cmd)}, with a one-line
 * description that lists nothing, positional arguments, paths relative to a root the model is not
 * told, errors that are only a number (such as {@code ERR 2} for "wrong usage" and for "no such
 * file" alike), and silence on success, on "no match" and on a replacement that changed nothing.
 *
 * <p><b>It never starts a process.</b> {@code run} is a small interpreter of four commands over the
 * workspace copy, written in Java: {@code grep PATTERN PATH}, {@code cat PATH}, {@code ls PATH} and
 * {@code sed OLD NEW FILE} (a replacement of every occurrence of the literal text OLD in one file).
 * Words are separated by white space; a double-quoted word may hold spaces; there are no flags, no
 * pipes, no variables, no redirects and no escapes. Everything else, including {@code grep -r}, is
 * {@code ERR 2}. Paths go through the same {@link WorkspaceFiles} boundary as set B (the root,
 * links, size and encoding checks), so being badly designed does not make set A unsafe.
 *
 * <p><b>Output size.</b> It looks unbounded to the model (no match count, no line cap, no notice),
 * but memory is protected: a result never exceeds {@value #HARD_OUTPUT_CHARS} chars here, and the
 * agent loop then cuts what the model sees to its own cap (1000 chars) with a marker. The real cap
 * is the loop's.
 */
final class BadTools {

  /** The most chars any command returns, a memory guard rather than a design choice. */
  static final int HARD_OUTPUT_CHARS = 100_000;

  /** The most words in one command. */
  static final int MAX_WORDS = 8;

  private final WorkspaceFiles files;

  private BadTools(WorkspaceFiles files) {
    this.files = files;
  }

  /** Builds the registry of set A over {@code files}. */
  static ToolRegistry registry(WorkspaceFiles files) {
    var tools = new BadTools(files);
    return ToolRegistry.of(
        List.of(
            new Tool(
                "run",
                "Runs a command.",
                List.of(new Param("cmd", Tool.Type.STRING, true)),
                Tool.Tier.WRITE,
                args -> tools.run((String) args.get("cmd")))));
  }

  /** Splits a command into words; a double-quoted word keeps its spaces. */
  static List<String> words(String cmd) throws ToolFailure {
    var out = new ArrayList<String>();
    var word = new StringBuilder();
    boolean quoted = false;
    boolean open = false;
    for (int i = 0; i < cmd.length(); i++) {
      char c = cmd.charAt(i);
      if (c == '"') {
        quoted = !quoted;
        open = true;
      } else if (Character.isWhitespace(c) && !quoted) {
        if (open) {
          out.add(word.toString());
          word.setLength(0);
          open = false;
        }
      } else {
        word.append(c);
        open = true;
      }
    }
    if (quoted) {
      throw new ToolFailure("ERR 2");
    }
    if (open) {
      out.add(word.toString());
    }
    if (out.isEmpty() || out.size() > MAX_WORDS) {
      throw new ToolFailure("ERR 2");
    }
    return out;
  }

  private String run(String cmd) throws Exception {
    List<String> w = words(cmd);
    String out =
        switch (w.get(0)) {
          case "grep" -> grep(w);
          case "cat" -> cat(w);
          case "ls" -> ls(w);
          case "sed" -> sed(w);
          default -> throw new ToolFailure("ERR 2");
        };
    return PromptText.truncate(out, HARD_OUTPUT_CHARS);
  }

  private String grep(List<String> w) throws ToolFailure {
    if (w.size() != 3 || w.get(1).isEmpty()) {
      throw new ToolFailure("ERR 2");
    }
    Path start = files.resolveRelative(w.get(2), Kind.EITHER);
    var sb = new StringBuilder();
    for (Path file : files.files(start).files()) {
      List<String> lines;
      try {
        lines = files.read(file, true).text().lines().toList();
      } catch (ToolFailure e) {
        continue;
      }
      for (int i = 0; i < lines.size() && sb.length() < HARD_OUTPUT_CHARS; i++) {
        if (lines.get(i).contains(w.get(1))) {
          sb.append(files.root().relativize(file))
              .append(':')
              .append(i + 1)
              .append(':')
              .append(WorkspaceFiles.clean(lines.get(i)))
              .append('\n');
        }
      }
    }
    return sb.toString();
  }

  private String cat(List<String> w) throws ToolFailure {
    if (w.size() != 2) {
      throw new ToolFailure("ERR 2");
    }
    return WorkspaceFiles.clean(
        files.read(files.resolveRelative(w.get(1), Kind.FILE), true).text(), true);
  }

  private String ls(List<String> w) throws ToolFailure {
    if (w.size() != 2) {
      throw new ToolFailure("ERR 2");
    }
    Path dir = files.resolveRelative(w.get(1), Kind.DIRECTORY);
    var names = new ArrayList<String>();
    try (Stream<Path> entries = Files.list(dir)) {
      entries
          .limit(WorkspaceFiles.MAX_FILES)
          .forEach(p ->
              names.add(
                  WorkspaceFiles.clean(p.getFileName().toString())
                      + (Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS) ? "/" : "")));
    } catch (IOException e) {
      throw new ToolFailure("ERR 5");
    }
    names.sort(null);
    return String.join("\n", names);
  }

  private String sed(List<String> w) throws ToolFailure {
    if (w.size() != 4 || w.get(1).isEmpty()) {
      throw new ToolFailure("ERR 2");
    }
    Path file = files.resolveRelative(w.get(3), Kind.FILE);
    String text = files.read(file, true).text();
    String updated = text.replace(w.get(1), w.get(2));
    if (WorkspaceFiles.utf8Size(updated) > WorkspaceFiles.MAX_FILE_BYTES) {
      throw new ToolFailure("ERR 27");
    }
    if (!updated.equals(text)) {
      try {
        files.writeAtomically(file, updated);
      } catch (IOException e) {
        throw new ToolFailure("ERR 5");
      }
    }
    return "";
  }
}
