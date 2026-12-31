package com.learning.agents.context;

import com.learning.agents.llm.LlmProvider;
import com.learning.agents.llm.PromptText;
import com.learning.agents.llm.Replies;
import com.learning.agents.llm.ScriptedLlm;
import com.learning.agents.ops.ObservedLlm;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Skills with progressive disclosure. The agent carries five skills but its first prompt holds only
 * each skill's name and one-line description. The model loads a skill's full instructions when it
 * decides it needs them ({@code LOAD:}) and reads a skill's extra files on demand ({@code READ:}),
 * so a prompt pays only for what the task uses.
 *
 * <pre>
 *   level 1: name + description of every skill   (always in the prompt)
 *   level 2: LOAD: name       -> that skill's SKILL.md body
 *   level 3: READ: name/file  -> one file from that skill's own folder
 *   FINAL: answer             -> done (or MAX_STEPS)
 * </pre>
 *
 * <p>Not thread-safe, and one agent serves one task: the skills it loaded and the text it added
 * stay in its prompt for the rest of its life.
 */
public class SkillsAgent {

  private static final Logger log = LoggerFactory.getLogger(SkillsAgent.class);

  static final int MAX_STEPS = 6;
  static final int MAX_LOADS = 3;

  /** The most characters a READ returns, so one large file can't flood the prompt. */
  static final int MAX_FILE_CHARS = 4000;

  /** The most characters of a model-written name or path echoed back in an error. */
  static final int MAX_ECHO_CHARS = 80;

  /** Where the skills live on the classpath; {@code index.txt} lists their folder names. */
  static final String ROOT = "skills/";

  static final String DEFAULT_TASK =
      "Write an incident report for yesterday's 40-minute checkout outage caused by an expired TLS"
          + " certificate.";

  /**
   * A skill's file name: letters, digits, dots, dashes and underscores, not starting with a dot.
   */
  private static final Pattern FILE_NAME = Pattern.compile("[A-Za-z0-9_-][A-Za-z0-9._-]{0,63}");

  /** One skill: the frontmatter's name and description, and the instructions below it. */
  record Skill(String name, String description, String body) {}

  /** One step as printed: the reply's action and the prompt size against inlining everything. */
  record Step(int number, String action, int promptTokens, int allInlinedTokens) {}

  /** The answer (or a note that the step limit was hit), whether it finished, and every step. */
  record Result(String answer, boolean finished, List<Step> steps) {}

  private final Function<String, String> llm;
  private final Map<String, Skill> skills;
  private final Function<String, Optional<String>> files;

  private final List<String> loaded = new ArrayList<>();
  private final List<String> context = new ArrayList<>();

  /**
   * Creates an agent over {@code skills}; {@code files} returns a resource's text by its path (such
   * as {@code skills/incident-report/template.md}), or empty if there is none.
   */
  SkillsAgent(
      Function<String, String> llm, List<Skill> skills, Function<String, Optional<String>> files) {
    this.llm = llm;
    var byName = new LinkedHashMap<String, Skill>();
    skills.forEach(s -> byName.put(s.name(), s));
    this.skills = byName;
    this.files = files;
  }

  /** Runs the task until {@code FINAL:} or {@link #MAX_STEPS}. */
  Result run(String task) {
    var steps = new ArrayList<Step>();
    int allInlined = ObservedLlm.estimateTokens(prompt(task) + allBodies());
    for (int step = 1; step <= MAX_STEPS; step++) {
      String prompt = prompt(task);
      String reply = llm.apply(prompt);
      int tokens = ObservedLlm.estimateTokens(prompt);
      // Whichever label comes first decides: a FINAL: written after an action is invented.
      String next = Replies.fromFirstLabel(reply, "LOAD:", "READ:", "FINAL:");
      Optional<String> answer =
          Replies.startsWith(next, "FINAL:") ? Replies.after(next, "FINAL:") : Optional.empty();
      if (answer.isPresent()) {
        steps.add(new Step(step, "FINAL", tokens, allInlined));
        return new Result(answer.get(), true, steps);
      }
      steps.add(new Step(step, act(reply), tokens, allInlined));
    }
    return new Result("(stopped after " + MAX_STEPS + " steps without FINAL:)", false, steps);
  }

  /** Applies a {@code LOAD:} or {@code READ:} reply, or records why the reply was not usable. */
  private String act(String reply) {
    Optional<String> load = Replies.lineAfter(reply, "LOAD:");
    if (load.isPresent()) {
      String name = load.get().strip();
      context.add(load(name));
      return "LOAD: " + name;
    }
    Optional<String> read = Replies.lineAfter(reply, "READ:");
    if (read.isPresent()) {
      String path = read.get().strip();
      context.add(read(path));
      return "READ: " + path;
    }
    context.add("ERROR: reply had no LOAD:, READ: or FINAL: line; try again");
    return "(no action)";
  }

  /**
   * Loads a skill's body once, fenced in a {@code <skill>} tag, and returns the text to add to the
   * prompt. A repeat is a no-op note, an unknown name gets the valid ones, and loads beyond {@link
   * #MAX_LOADS} are refused.
   */
  String load(String name) {
    Skill skill = skills.get(name);
    if (skill == null) {
      return "ERROR: no skill named '"
          + echo(name)
          + "'. Valid names: "
          + String.join(", ", skills.keySet());
    }
    if (loaded.contains(name)) {
      return "NOTE: skill " + name + " is already loaded above.";
    }
    if (loaded.size() >= MAX_LOADS) {
      return "ERROR: at most " + MAX_LOADS + " skills per task; answer with what is loaded.";
    }
    loaded.add(name);
    return "<skill name=\"%s\">\n%s\n</skill>".formatted(name, PromptText.escape(skill.body()));
  }

  /**
   * Reads {@code skill/file} from that skill's own folder only, once that skill is loaded, and
   * returns the file fenced in a {@code <file>} tag and cut at {@link #MAX_FILE_CHARS}. Paths with
   * {@code ..}, absolute paths, nested folders and other skills' files are refused, and the
   * returned error tells the model why.
   */
  String read(String path) {
    int slash = path.indexOf('/');
    if (slash <= 0) {
      return "ERROR: READ takes skill-name/file, for example incident-report/template.md";
    }
    String skill = path.substring(0, slash);
    String file = path.substring(slash + 1);
    if (!skills.containsKey(skill) || !FILE_NAME.matcher(file).matches() || file.contains("..")) {
      return "ERROR: refused to read '"
          + echo(path)
          + "': only a file directly inside a skill's own folder can be read.";
    }
    if (!loaded.contains(skill)) {
      return "ERROR: LOAD: " + skill + " before reading its files.";
    }
    return files
        .apply(ROOT + skill + "/" + file)
        .map(text ->
            text.length() > MAX_FILE_CHARS
                ? PromptText.escape(PromptText.truncate(text, MAX_FILE_CHARS))
                    + "\n[cut at "
                    + MAX_FILE_CHARS
                    + " characters]"
                : PromptText.escape(text))
        .map(text -> "<file path=\"%s/%s\">\n%s\n</file>".formatted(skill, file, text))
        .orElse("ERROR: " + skill + " has no file named " + PromptText.escape(file));
  }

  /** Escapes model-written text for an error message and cuts it to {@link #MAX_ECHO_CHARS}. */
  private static String echo(String text) {
    return PromptText.escape(
        text.length() > MAX_ECHO_CHARS ? PromptText.truncate(text, MAX_ECHO_CHARS) + "..." : text);
  }

  /** Builds the prompt: every skill's description, the protocol, then what was loaded or read. */
  String prompt(String task) {
    String catalog =
        skills.values().stream()
            .map(s -> "- " + s.name() + ": " + PromptText.escape(s.description()))
            .collect(Collectors.joining("\n"));
    return String.format(
        Locale.ROOT,
        """
        You are an assistant with skills. Only each skill's description is shown; load a skill's
        full instructions when the task needs them, and read its files when the instructions say to.
        Skills:
        %s
        Reply with exactly one line, one of:
        LOAD: skill-name
        READ: skill-name/file
        FINAL: your answer (it may continue on the following lines)
        Task: <task>%s</task>
        Loaded so far:
        %s
        Your next reply:\
        """,
        catalog,
        PromptText.escape(task),
        context.isEmpty() ? "(nothing)" : String.join("\n", context));
  }

  private String allBodies() {
    return skills.values().stream().map(Skill::body).collect(Collectors.joining("\n"));
  }

  /**
   * Parses a SKILL.md: frontmatter between two {@code ---} lines with {@code name:} and {@code
   * description:}, then the body. Empty when the frontmatter or either field is missing.
   */
  static Optional<Skill> parse(String text) {
    var lines = text.replace("\r\n", "\n").lines().toList();
    if (lines.isEmpty() || !lines.getFirst().strip().equals("---")) {
      return Optional.empty();
    }
    int end = -1;
    for (int i = 1; i < lines.size(); i++) {
      if (lines.get(i).strip().equals("---")) {
        end = i;
        break;
      }
    }
    if (end < 0) {
      return Optional.empty();
    }
    String name = null;
    String description = null;
    for (String line : lines.subList(1, end)) {
      int colon = line.indexOf(':');
      if (colon < 0) {
        continue;
      }
      String key = line.substring(0, colon).strip();
      String value = line.substring(colon + 1).strip();
      if (key.equals("name")) {
        name = value;
      } else if (key.equals("description")) {
        description = value;
      }
    }
    if (name == null || name.isEmpty() || description == null || description.isEmpty()) {
      return Optional.empty();
    }
    String body = String.join("\n", lines.subList(end + 1, lines.size())).strip();
    return Optional.of(new Skill(name, description, body));
  }

  /**
   * Loads every skill listed in {@code skills/index.txt}; a skill whose frontmatter has no name or
   * description, whose name is not its folder's name, or which is listed twice is skipped with a
   * warning. Keying skills by folder keeps {@code READ} inside the folder of the skill it names.
   */
  static List<Skill> loadSkills(Function<String, Optional<String>> files) {
    var skills = new ArrayList<Skill>();
    String index = files.apply(ROOT + "index.txt").orElse("");
    var names = new HashSet<String>();
    for (String folder : index.lines().map(String::strip).filter(l -> !l.isEmpty()).toList()) {
      if (!FILE_NAME.matcher(folder).matches() || !names.add(folder)) {
        log.warn("Skipping skill folder '{}': not a plain folder name, or listed twice", folder);
        continue;
      }
      var skill = files.apply(ROOT + folder + "/SKILL.md").flatMap(SkillsAgent::parse);
      if (skill.isEmpty()) {
        log.warn("Skipping skill '{}': SKILL.md is missing or has no name and description", folder);
      } else if (!skill.get().name().equals(folder)) {
        log.warn("Skipping skill '{}': its frontmatter name is not the folder's name", folder);
      } else {
        skills.add(skill.get());
      }
    }
    return skills;
  }

  /**
   * Reads a UTF-8 resource from the classpath, or empty if there is none.
   *
   * @throws UncheckedIOException if the resource exists but can't be read
   */
  static Optional<String> classpath(String path) {
    try (InputStream in = SkillsAgent.class.getClassLoader().getResourceAsStream(path)) {
      return in == null
          ? Optional.empty()
          : Optional.of(new String(in.readAllBytes(), StandardCharsets.UTF_8));
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /**
   * Canned replies: load the incident-report skill, read its template once the body says to, then
   * answer in the template's headings.
   */
  static ScriptedLlm placeholder() {
    return ScriptedLlm.create()
        .when("<file path=\"incident-report/template.md\">", FINAL_REPORT)
        .when("<skill name=\"incident-report\">", "READ: incident-report/template.md")
        .otherwise("LOAD: incident-report");
  }

  private static final String FINAL_REPORT =
      """
      FINAL: # Incident: checkout unavailable for 40 minutes

      ## Summary
      Checkout failed for 40 minutes yesterday because the payment gateway's TLS certificate expired.
      Every checkout attempt in that window failed.

      ## Timeline (UTC)
      - 02:00 certificate expires; checkout requests start failing
      - 02:12 alert fires on the checkout error rate
      - 02:31 expired certificate identified
      - 02:40 renewed certificate deployed; checkout recovers

      ## Impact
      40 minutes of failed checkouts; all customers who tried to pay were affected.

      ## Root cause
      The certificate was renewed by hand and no automated renewal or expiry alert existed.

      ## Follow-ups
      - Automate certificate renewal (owner: platform team, due: in 2 weeks)
      - Alert 14 days before any certificate expires (owner: SRE, due: in 1 week)\
      """;

  /** Runs the task and prints each step's prompt size next to inlining every skill. */
  public static void main(String[] args) {
    String task = args.length > 0 ? String.join(" ", args) : DEFAULT_TASK;
    var skills = loadSkills(SkillsAgent::classpath);
    var agent = new SkillsAgent(LlmProvider.resolve(placeholder()), skills, SkillsAgent::classpath);
    System.out.println(
        "Skills: "
            + skills.stream().map(Skill::name).collect(Collectors.joining(", "))
            + " (only their descriptions are in the first prompt)");
    var result = agent.run(task);
    for (var step : result.steps()) {
      System.out.printf(
          Locale.ROOT,
          "step %d  %-36s prompt ~%,d tokens (all %d skills inlined: ~%,d)%n",
          step.number(),
          step.action(),
          step.promptTokens(),
          skills.size(),
          step.allInlinedTokens());
    }
    System.out.println();
    System.out.println(result.answer());
  }
}
