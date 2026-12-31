package com.learning.agents.harness;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * One configured subagent, read from a definition file (chapter 85): a frontmatter block between
 * two {@code ---} lines, then the prompt.
 *
 * <pre>{@code
 * ---
 * name: explorer
 * description: Lists and reads project files and reports where things are.
 * tools: read_file, list_dir
 * max_turns: 5
 * model: default
 * ---
 * You are the explorer subagent. ...
 * }</pre>
 *
 * <p><b>A definition is untrusted text.</b> Parsing is strict and bounded: the file is at most
 * {@value #MAX_FILE_CHARS} chars and {@value #MAX_LINES} lines, a frontmatter line at most {@value
 * #MAX_LINE_CHARS} chars, a file has at most {@value #MAX_FIELDS} fields, the prompt at most
 * {@value #MAX_PROMPT_CHARS} chars and a directory at most {@value #MAX_AGENTS} files. Control
 * characters (other than line breaks and tabs) and {@code U+2028}/{@code U+2029} are refused. A
 * duplicate key, an unknown key, a missing {@code name}, {@code description} or {@code tools}, a
 * name that does not fold to {@code [a-z0-9-]{1,32}} (NFKC, lower case), a {@code tools} entry that
 * the parent does not have, a {@code max_turns} that is not 1 to 4 digits, a {@code model} outside
 * the allowed list, an empty prompt and a duplicate name (after folding) are all errors. {@code
 * max_turns} above {@value #HARD_MAX_TURNS} is <em>clamped</em> to it. An error is a {@link
 * DefinitionException} whose message is fixed text: it never contains a byte of the file.
 *
 * <p>The description and the prompt are kept as written. Whoever shows the description to a model
 * must escape, flatten, cut and fence it (the orchestrator does).
 *
 * @param name the folded name
 * @param description what the agent is for, as written
 * @param tools the tool names it may use, a subset of the parent's, in file order
 * @param maxTurns its model-call budget, 1 to {@value #HARD_MAX_TURNS}
 * @param model an allowed model name
 * @param prompt the body, which becomes the start of the subagent's task
 */
public record AgentDefinition(
    String name,
    String description,
    List<String> tools,
    int maxTurns,
    String model,
    String prompt) {

  /** The longest definition file. */
  public static final int MAX_FILE_CHARS = 4_000;

  /** The most lines in a definition file. */
  public static final int MAX_LINES = 60;

  /** The longest frontmatter line. */
  public static final int MAX_LINE_CHARS = 300;

  /** The most frontmatter fields. */
  public static final int MAX_FIELDS = 5;

  /** The longest prompt. */
  public static final int MAX_PROMPT_CHARS = 600;

  /** The most definitions loaded together. */
  public static final int MAX_AGENTS = 12;

  /** The largest {@code max_turns}; a bigger one is clamped to this. */
  public static final int HARD_MAX_TURNS = 8;

  /** The {@code max_turns} used when a file has none. */
  public static final int DEFAULT_MAX_TURNS = 4;

  /** The model names a definition may use; {@code default} means {@code OLLAMA_MODEL}. */
  public static final Set<String> ALLOWED_MODELS =
      Set.of("default", "llama3.1", "qwen3", "gemma3", "mistral");

  /** The definitions shipped as classpath resources, in the order they are listed to the lead. */
  static final List<String> RESOURCES = List.of("explorer", "implementer", "reviewer");

  private static final Pattern NAME = Pattern.compile("[a-z0-9-]{1,32}");
  private static final Pattern DIGITS = Pattern.compile("[0-9]{1,4}");
  private static final Set<String> KEYS =
      Set.of("name", "description", "tools", "max_turns", "model");
  private static final String FENCE = "---";
  private static final int MAX_TOOLS = 8;

  /** Why a definition was refused; each has one fixed message. */
  public enum Problem {
    /** Over the size limits. */
    TOO_LONG("a definition file is too long"),
    /** A control character or a Unicode line separator, or bytes that are not UTF-8. */
    BAD_CHARACTERS("a definition file has characters that are not allowed"),
    /** No opening or closing {@code ---} line. */
    NO_FRONTMATTER("a definition file needs a frontmatter block between two --- lines"),
    /** A frontmatter line that is not {@code key: value}. */
    BAD_LINE("a frontmatter line is not 'key: value'"),
    /** A key that is not one of the five known ones. */
    UNKNOWN_KEY("a frontmatter key is not known"),
    /** A key written twice. */
    DUPLICATE_KEY("a frontmatter key is written twice"),
    /** More than {@value AgentDefinition#MAX_FIELDS} fields. */
    TOO_MANY_FIELDS("a definition has too many fields"),
    /** {@code name}, {@code description} or {@code tools} is missing or empty. */
    MISSING_FIELD("a definition needs a name, a description and tools"),
    /** The name does not fold to lower-case letters, digits and hyphens. */
    BAD_NAME("an agent name must be 1 to 32 characters of a-z, 0-9 and -"),
    /** The tools are empty, repeated or too many. */
    BAD_TOOLS("the tools must be a comma-separated list of different names"),
    /** A tool the parent agent does not have. */
    TOOL_NOT_ALLOWED("a definition lists a tool that its parent does not have"),
    /** {@code max_turns} is not a whole number from 1 to 9999. */
    BAD_MAX_TURNS("max_turns must be a whole number of at least 1"),
    /** The model is not in the allowed list. */
    BAD_MODEL("the model is not in the allowed list"),
    /** The body is empty or over its limit. */
    BAD_PROMPT("the prompt must be between 1 and 600 characters"),
    /** Two definitions share a name after folding. */
    DUPLICATE_NAME("two definitions have the same name"),
    /** More than {@value AgentDefinition#MAX_AGENTS} definitions. */
    TOO_MANY_AGENTS("there are too many definitions"),
    /** A file could not be read. */
    UNREADABLE("a definition file could not be read");

    private final String message;

    Problem(String message) {
      this.message = message;
    }

    String message() {
      return message;
    }
  }

  /** A definition that was refused; the message is fixed text and holds nothing from the file. */
  public static final class DefinitionException extends IllegalArgumentException {
    private static final long serialVersionUID = 1L;

    private final Problem problem;

    DefinitionException(Problem problem) {
      super(problem.message());
      this.problem = problem;
    }

    /** Returns why the definition was refused. */
    public Problem problem() {
      return problem;
    }
  }

  /**
   * Checks what {@link #parse} guarantees, so a definition built in code cannot skip it: a folded
   * name of {@code [a-z0-9-]{1,32}} (the orchestrator matches the verdict agent and writes the name
   * into the lead's prompt as it is), one to eight different tools (copied), a {@code maxTurns}
   * from 1 to {@value #HARD_MAX_TURNS}, no missing text and a prompt that is not blank and has at
   * most {@value #MAX_PROMPT_CHARS} chars. The model allow-list is a {@link
   * #parse} argument and is checked there.
   *
   * @throws DefinitionException on any problem
   */
  public AgentDefinition {
    if (description == null || model == null || prompt == null) {
      throw new DefinitionException(Problem.MISSING_FIELD);
    }
    if (name == null || !NAME.matcher(name).matches()) {
      throw new DefinitionException(Problem.BAD_NAME);
    }
    if (tools == null
        || tools.isEmpty()
        || tools.size() > MAX_TOOLS
        || new HashSet<>(tools).size() != tools.size()) {
      throw new DefinitionException(Problem.BAD_TOOLS);
    }
    if (maxTurns < 1 || maxTurns > HARD_MAX_TURNS) {
      throw new DefinitionException(Problem.BAD_MAX_TURNS);
    }
    // A longer prompt would push the subagent's task past the loop's cut.
    if (prompt.isBlank() || prompt.length() > MAX_PROMPT_CHARS) {
      throw new DefinitionException(Problem.BAD_PROMPT);
    }
    tools = List.copyOf(tools);
  }

  /** Folds a name the way definitions and requests are matched: NFKC, trimmed, lower case. */
  public static String fold(String name) {
    return Normalizer.normalize(name, Normalizer.Form.NFKC).strip().toLowerCase(Locale.ROOT);
  }

  /**
   * Parses one definition file.
   *
   * @param text the file's text
   * @param parentTools the tool names the parent agent has
   * @param allowedModels the model names a definition may use
   * @throws DefinitionException on any problem
   */
  public static AgentDefinition parse(
      String text, Set<String> parentTools, Set<String> allowedModels) {
    if (text == null || text.length() > MAX_FILE_CHARS) {
      throw new DefinitionException(Problem.TOO_LONG);
    }
    checkCharacters(text);
    List<String> lines = text.lines().toList();
    if (lines.size() > MAX_LINES) {
      throw new DefinitionException(Problem.TOO_LONG);
    }
    if (lines.isEmpty() || !lines.get(0).equals(FENCE)) {
      throw new DefinitionException(Problem.NO_FRONTMATTER);
    }
    int close = 1;
    while (close < lines.size() && !lines.get(close).equals(FENCE)) {
      close++;
    }
    if (close >= lines.size()) {
      throw new DefinitionException(Problem.NO_FRONTMATTER);
    }
    var fields = fields(lines.subList(1, close));
    String name = fold(required(fields, "name"));
    if (!NAME.matcher(name).matches()) {
      throw new DefinitionException(Problem.BAD_NAME);
    }
    String description = required(fields, "description");
    List<String> tools = tools(required(fields, "tools"), parentTools);
    String model = fields.getOrDefault("model", "default");
    if (!allowedModels.contains(model)) {
      throw new DefinitionException(Problem.BAD_MODEL);
    }
    String prompt = String.join("\n", lines.subList(close + 1, lines.size())).strip();
    if (prompt.isEmpty() || prompt.length() > MAX_PROMPT_CHARS) {
      throw new DefinitionException(Problem.BAD_PROMPT);
    }
    return new AgentDefinition(
        name, description, tools, maxTurns(fields.get("max_turns")), model, prompt);
  }

  private static void checkCharacters(String text) {
    for (int i = 0; i < text.length(); i++) {
      char c = text.charAt(i);
      boolean ok = c == '\n' || c == '\r' || c == '\t';
      if (!ok && (Character.isISOControl(c) || c == 0x2028 || c == 0x2029)) {
        throw new DefinitionException(Problem.BAD_CHARACTERS);
      }
    }
  }

  private static Map<String, String> fields(List<String> lines) {
    var fields = new LinkedHashMap<String, String>();
    for (String line : lines) {
      if (line.length() > MAX_LINE_CHARS) {
        throw new DefinitionException(Problem.TOO_LONG);
      }
      int colon = line.indexOf(':');
      if (colon <= 0) {
        throw new DefinitionException(Problem.BAD_LINE);
      }
      if (fields.size() >= MAX_FIELDS) {
        throw new DefinitionException(Problem.TOO_MANY_FIELDS);
      }
      String key = line.substring(0, colon).strip();
      if (!KEYS.contains(key)) {
        throw new DefinitionException(Problem.UNKNOWN_KEY);
      }
      if (fields.put(key, line.substring(colon + 1).strip()) != null) {
        throw new DefinitionException(Problem.DUPLICATE_KEY);
      }
    }
    return fields;
  }

  private static String required(Map<String, String> fields, String key) {
    String value = fields.get(key);
    if (value == null || value.isEmpty()) {
      throw new DefinitionException(Problem.MISSING_FIELD);
    }
    return value;
  }

  private static List<String> tools(String value, Set<String> parentTools) {
    var tools = new ArrayList<String>();
    int start = 0;
    while (start <= value.length()) {
      int comma = value.indexOf(',', start);
      int end = comma < 0 ? value.length() : comma;
      String tool = value.substring(start, end).strip();
      if (tool.isEmpty() || tools.contains(tool) || tools.size() >= MAX_TOOLS) {
        throw new DefinitionException(Problem.BAD_TOOLS);
      }
      if (!parentTools.contains(tool)) {
        throw new DefinitionException(Problem.TOOL_NOT_ALLOWED);
      }
      tools.add(tool);
      start = end + 1;
    }
    return List.copyOf(tools);
  }

  private static int maxTurns(String value) {
    if (value == null) {
      return DEFAULT_MAX_TURNS;
    }
    if (!DIGITS.matcher(value).matches() || Integer.parseInt(value) < 1) {
      throw new DefinitionException(Problem.BAD_MAX_TURNS);
    }
    return Math.min(Integer.parseInt(value), HARD_MAX_TURNS);
  }

  /**
   * Parses several files together: at most {@value #MAX_AGENTS}, and names unique after folding.
   *
   * @throws DefinitionException on any problem in any file
   */
  public static List<AgentDefinition> parseAll(
      List<String> texts, Set<String> parentTools, Set<String> allowedModels) {
    if (texts.size() > MAX_AGENTS) {
      throw new DefinitionException(Problem.TOO_MANY_AGENTS);
    }
    var seen = new HashSet<String>();
    var out = new ArrayList<AgentDefinition>();
    for (String text : texts) {
      AgentDefinition def = parse(text, parentTools, allowedModels);
      if (!seen.add(def.name())) {
        throw new DefinitionException(Problem.DUPLICATE_NAME);
      }
      out.add(def);
    }
    return List.copyOf(out);
  }

  /** Loads the shipped definitions (explorer, implementer, reviewer) from the classpath. */
  public static List<AgentDefinition> fromResources(Set<String> parentTools) {
    var texts = new ArrayList<String>();
    for (String name : RESOURCES) {
      try (InputStream in =
          AgentDefinition.class.getResourceAsStream("/harness/agents/" + name + ".md")) {
        if (in == null) {
          throw new DefinitionException(Problem.UNREADABLE);
        }
        texts.add(decode(in.readNBytes(MAX_FILE_CHARS * 4 + 1)));
      } catch (IOException e) {
        throw new DefinitionException(Problem.UNREADABLE);
      }
    }
    return parseAll(texts, parentTools, ALLOWED_MODELS);
  }

  /**
   * Loads {@code *.md} files from a directory such as {@code .agent/agents} in a workspace. Only
   * regular files (links are not followed) are read, in name order, each at most {@value
   * #MAX_FILE_CHARS} chars.
   *
   * @throws DefinitionException on any problem, including more than {@value #MAX_AGENTS} files
   */
  public static List<AgentDefinition> fromDirectory(Path dir, Set<String> parentTools) {
    List<Path> files;
    try (Stream<Path> stream = Files.list(dir)) {
      files =
          stream
              .filter(p -> p.getFileName().toString().endsWith(".md"))
              .filter(p -> Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS))
              .sorted()
              .limit(MAX_AGENTS + 1L)
              .toList();
    } catch (IOException | UncheckedIOException e) {
      throw new DefinitionException(Problem.UNREADABLE);
    }
    var texts = new ArrayList<String>();
    for (Path file : files) {
      try (InputStream in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
        texts.add(decode(in.readNBytes(MAX_FILE_CHARS * 4 + 1)));
      } catch (IOException e) {
        throw new DefinitionException(Problem.UNREADABLE);
      }
    }
    return parseAll(texts, parentTools, ALLOWED_MODELS);
  }

  private static String decode(byte[] bytes) {
    try {
      return StandardCharsets.UTF_8
          .newDecoder()
          .onMalformedInput(CodingErrorAction.REPORT)
          .onUnmappableCharacter(CodingErrorAction.REPORT)
          .decode(ByteBuffer.wrap(bytes))
          .toString();
    } catch (CharacterCodingException e) {
      throw new DefinitionException(Problem.BAD_CHARACTERS);
    }
  }

  /** The tool names as a set, for the subset check. */
  Set<String> toolSet() {
    return new LinkedHashSet<>(tools);
  }
}
