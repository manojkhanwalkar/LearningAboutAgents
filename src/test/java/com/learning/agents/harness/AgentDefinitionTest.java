package com.learning.agents.harness;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.learning.agents.harness.AgentDefinition.DefinitionException;
import com.learning.agents.harness.AgentDefinition.Problem;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AgentDefinitionTest {

  private static final Set<String> PARENT = Set.of("read_file", "list_dir", "write_file");
  private static final Set<String> MODELS = AgentDefinition.ALLOWED_MODELS;
  private static final String MARKER = "SECRET-MARKER-9921";

  @TempDir Path tmp;

  private static String file(String... lines) {
    return String.join("\n", lines) + "\n";
  }

  private static String valid(String extra) {
    var lines =
        new java.util.ArrayList<>(
            List.of(
                "---", "name: scout", "description: Looks around.", "tools: read_file, list_dir"));
    if (!extra.isEmpty()) {
      lines.addAll(extra.lines().toList());
    }
    lines.addAll(List.of("---", "You are the scout subagent."));
    return file(lines.toArray(String[]::new));
  }

  private static DefinitionException refused(String text) {
    return assertThrows(
        DefinitionException.class, () -> AgentDefinition.parse(text, PARENT, MODELS));
  }

  private static void assertProblem(Problem expected, String text) {
    var e = refused(text);
    assertEquals(expected, e.problem());
    assertFalse(e.getMessage().contains(MARKER), "a message never echoes the file");
  }

  @Test
  void validDefinitionIsRead() {
    var def = AgentDefinition.parse(valid("max_turns: 3\nmodel: qwen3"), PARENT, MODELS);
    assertEquals("scout", def.name());
    assertEquals("Looks around.", def.description());
    assertEquals(List.of("read_file", "list_dir"), def.tools());
    assertEquals(3, def.maxTurns());
    assertEquals("qwen3", def.model());
    assertEquals("You are the scout subagent.", def.prompt());
  }

  @Test
  void turnsAndModelHaveDefaultsAndTurnsAreClamped() {
    var def = AgentDefinition.parse(valid("max_turns: 4"), PARENT, MODELS);
    assertEquals("default", def.model());
    assertEquals(4, def.maxTurns());
    String noTurns = file("---", "name: a", "description: d", "tools: list_dir", "---", "p");
    assertEquals(
        AgentDefinition.DEFAULT_MAX_TURNS,
        AgentDefinition.parse(noTurns, PARENT, MODELS).maxTurns());
    assertEquals(
        AgentDefinition.HARD_MAX_TURNS,
        AgentDefinition.parse(valid("max_turns: 9999"), PARENT, MODELS).maxTurns());
    assertEquals(
        AgentDefinition.HARD_MAX_TURNS,
        AgentDefinition.parse(valid("max_turns: 8"), PARENT, MODELS).maxTurns());
    assertEquals(7, AgentDefinition.parse(valid("max_turns: 7"), PARENT, MODELS).maxTurns());
  }

  @Test
  void badMaxTurnsAreRefused() {
    for (String bad : List.of("0", "-1", "x", "", "99999", "1.5", "4 4")) {
      assertProblem(Problem.BAD_MAX_TURNS, valid("max_turns: " + bad + MARKER.substring(0, 0)));
    }
  }

  @Test
  void frontmatterErrorsAreRefusedWithFixedMessages() {
    assertProblem(Problem.NO_FRONTMATTER, "name: a\n" + MARKER);
    assertProblem(Problem.NO_FRONTMATTER, "");
    assertProblem(Problem.NO_FRONTMATTER, "--- \nname: a\n---\np " + MARKER);
    assertProblem(
        Problem.NO_FRONTMATTER, "---\nname: a\ndescription: d\ntools: list_dir\n" + MARKER);
    assertProblem(Problem.BAD_LINE, valid(MARKER));
    assertProblem(
        Problem.BAD_LINE,
        file("---", "name: a", "", "description: d", "tools: list_dir", "---", "p"));
    assertProblem(Problem.UNKNOWN_KEY, valid("colour: " + MARKER));
    assertProblem(Problem.DUPLICATE_KEY, valid("name: other" + MARKER));
    assertProblem(Problem.TOO_MANY_FIELDS, valid("model: default\nmax_turns: 2\nname: x" + MARKER));
  }

  @Test
  void requiredFieldsAndNamesAreChecked() {
    assertProblem(
        Problem.MISSING_FIELD, file("---", "description: d", "tools: list_dir", "---", MARKER));
    assertProblem(Problem.MISSING_FIELD, file("---", "name: a", "tools: list_dir", "---", MARKER));
    assertProblem(Problem.MISSING_FIELD, file("---", "name: a", "description: d", "---", MARKER));
    assertProblem(
        Problem.MISSING_FIELD,
        file("---", "name:   ", "description: d", "tools: list_dir", "---", MARKER));
    for (String bad :
        List.of(
            "bad name",
            "under_score",
            "a/b",
            "x".repeat(33),
            "na" + Character.toString(0xEF) + "ve")) {
      assertProblem(
          Problem.BAD_NAME,
          file("---", "name: " + bad, "description: d", "tools: list_dir", "---", MARKER));
    }
  }

  @Test
  void toolsMustBeSubsetOfTheParents() {
    assertProblem(
        Problem.TOOL_NOT_ALLOWED,
        file("---", "name: a", "description: d", "tools: read_file, run_tests", "---", MARKER));
    assertProblem(
        Problem.BAD_TOOLS,
        file("---", "name: a", "description: d", "tools: read_file,,list_dir", "---", MARKER));
    assertProblem(
        Problem.BAD_TOOLS,
        file("---", "name: a", "description: d", "tools: read_file, read_file", "---", MARKER));
    assertProblem(
        Problem.BAD_TOOLS,
        file("---", "name: a", "description: d", "tools: read_file,", "---", MARKER));
  }

  @Test
  void modelPromptAndSizeAreChecked() {
    assertProblem(Problem.BAD_MODEL, valid("model: " + MARKER));
    assertProblem(
        Problem.BAD_PROMPT, file("---", "name: a", "description: d", "tools: list_dir", "---", ""));
    assertProblem(
        Problem.BAD_PROMPT,
        file(
            "---",
            "name: a",
            "description: d",
            "tools: list_dir",
            "---",
            "p".repeat(AgentDefinition.MAX_PROMPT_CHARS + 1)));
    assertProblem(
        Problem.TOO_LONG, valid("description: " + "x".repeat(AgentDefinition.MAX_LINE_CHARS)));
    assertProblem(Problem.TOO_LONG, "x".repeat(AgentDefinition.MAX_FILE_CHARS + 1));
    assertProblem(Problem.TOO_LONG, valid("") + "\n".repeat(AgentDefinition.MAX_LINES));
    assertThrows(DefinitionException.class, () -> AgentDefinition.parse(null, PARENT, MODELS));
    var promptAtLimit =
        file(
            "---",
            "name: a",
            "description: d",
            "tools: list_dir",
            "---",
            "p".repeat(AgentDefinition.MAX_PROMPT_CHARS));
    assertEquals(
        AgentDefinition.MAX_PROMPT_CHARS,
        AgentDefinition.parse(promptAtLimit, PARENT, MODELS).prompt().length());
  }

  @Test
  void controlCharactersAndLineSeparatorsAreRefused() {
    for (int c : new int[] {0, 7, 0x1b, 0x85, 0x2028, 0x2029}) {
      assertProblem(
          Problem.BAD_CHARACTERS, valid("model: default") + Character.toString(c) + MARKER);
    }
    assertEquals("scout", AgentDefinition.parse(valid("model: default\t"), PARENT, MODELS).name());
  }

  @Test
  void namesFoldAndMustBeUniqueAfterFolding() {
    String fullWidth = new String(new int[] {0xFF33, 0xFF23, 0xFF2F, 0xFF35, 0xFF34}, 0, 5);
    assertEquals("SCOUT".toLowerCase(java.util.Locale.ROOT), AgentDefinition.fold(fullWidth));
    var def =
        AgentDefinition.parse(
            file("---", "name: " + fullWidth, "description: d", "tools: list_dir", "---", "p"),
            PARENT,
            MODELS);
    assertEquals("scout", def.name());
    String upper = file("---", "name: Scout", "description: d", "tools: list_dir", "---", "p");
    var e =
        assertThrows(
            DefinitionException.class,
            () -> AgentDefinition.parseAll(List.of(valid(""), upper), PARENT, MODELS));
    assertEquals(Problem.DUPLICATE_NAME, e.problem());
  }

  @Test
  void tooManyDefinitionsAreRefused() {
    var many = java.util.Collections.nCopies(AgentDefinition.MAX_AGENTS + 1, valid(""));
    assertEquals(
        Problem.TOO_MANY_AGENTS,
        assertThrows(
                DefinitionException.class, () -> AgentDefinition.parseAll(many, PARENT, MODELS))
            .problem());
  }

  @Test
  void theShippedDefinitionsLoad() {
    var parent = Set.of("read_file", "list_dir", "write_file", "run_tests");
    var defs = AgentDefinition.fromResources(parent);
    assertEquals(
        List.of("explorer", "implementer", "reviewer"),
        defs.stream().map(AgentDefinition::name).toList());
    assertEquals(Set.of("read_file", "list_dir"), defs.get(0).toolSet());
    assertTrue(defs.get(1).tools().contains("write_file"));
    assertFalse(defs.get(2).tools().contains("write_file"));
    assertThrows(DefinitionException.class, () -> AgentDefinition.fromResources(PARENT));
  }

  @Test
  void definitionsLoadFromDirectory() throws IOException {
    Path dir = Files.createDirectories(tmp.resolve(".agent/agents"));
    Files.writeString(dir.resolve("b.md"), valid("").replace("scout", "bravo"));
    Files.writeString(dir.resolve("a.md"), valid("").replace("scout", "alpha"));
    Files.writeString(dir.resolve("notes.txt"), "ignored " + MARKER);
    Files.createDirectory(dir.resolve("sub.md"));
    var defs = AgentDefinition.fromDirectory(dir, PARENT);
    assertEquals(List.of("alpha", "bravo"), defs.stream().map(AgentDefinition::name).toList());
  }

  @Test
  void directoryDoesNotFollowLinksAndRefusesBadFiles() throws IOException {
    Path dir = Files.createDirectories(tmp.resolve("agents"));
    Path outside = Files.writeString(tmp.resolve("outside.md"), valid(""));
    try {
      Files.createSymbolicLink(dir.resolve("link.md"), outside);
    } catch (IOException | UnsupportedOperationException e) {
      assumeTrue(false, "no symbolic links here");
    }
    assertEquals(List.of(), AgentDefinition.fromDirectory(dir, PARENT));
    Files.write(dir.resolve("bad.md"), new byte[] {(byte) 0xC3, (byte) 0x28});
    assertEquals(
        Problem.BAD_CHARACTERS,
        assertThrows(DefinitionException.class, () -> AgentDefinition.fromDirectory(dir, PARENT))
            .problem());
    assertEquals(
        Problem.UNREADABLE,
        assertThrows(
                DefinitionException.class,
                () -> AgentDefinition.fromDirectory(tmp.resolve("missing"), PARENT))
            .problem());
  }

  @Test
  void bigFileInDirectoryIsRefused() throws IOException {
    Path dir = Files.createDirectories(tmp.resolve("big"));
    Files.write(
        dir.resolve("big.md"),
        "x".repeat(AgentDefinition.MAX_FILE_CHARS * 4 + 10).getBytes(StandardCharsets.UTF_8));
    assertEquals(
        Problem.TOO_LONG,
        assertThrows(DefinitionException.class, () -> AgentDefinition.fromDirectory(dir, PARENT))
            .problem());
  }

  @Test
  void moreThanEightToolsAreRefused() {
    var nine = new java.util.LinkedHashSet<String>();
    for (int i = 1; i <= 9; i++) {
      nine.add("t" + i);
    }
    String eight = String.join(", ", List.copyOf(nine).subList(0, 8));
    String body = file("---", "name: a", "description: d", "tools: " + eight, "---", "p");
    assertEquals(8, AgentDefinition.parse(body, nine, MODELS).tools().size());
    var e =
        assertThrows(
            DefinitionException.class,
            () ->
                AgentDefinition.parse(
                    file("---", "name: a", "description: d", "tools: " + String.join(", ", nine))
                        + file("---", "p"),
                    nine,
                    MODELS));
    assertEquals(Problem.BAD_TOOLS, e.problem());
  }

  @Test
  void exactlyTheMostDefinitionsLoad() {
    var texts = new java.util.ArrayList<String>();
    for (int i = 0; i < AgentDefinition.MAX_AGENTS; i++) {
      texts.add(valid("").replace("scout", "agent-" + i));
    }
    assertEquals(
        AgentDefinition.MAX_AGENTS, AgentDefinition.parseAll(texts, PARENT, MODELS).size());
  }

  @Test
  void definitionBuiltInCodeCannotHaveBlankOrOverLongPrompt() {
    var tools = List.of("read_file");
    for (String prompt : List.of(" ", "p".repeat(AgentDefinition.MAX_PROMPT_CHARS + 1))) {
      var e =
          assertThrows(
              AgentDefinition.DefinitionException.class,
              () -> new AgentDefinition("a", "d", tools, 3, "default", prompt));
      assertEquals(AgentDefinition.Problem.BAD_PROMPT, e.problem());
    }
    new AgentDefinition(
        "a", "d", tools, 3, "default", "p".repeat(AgentDefinition.MAX_PROMPT_CHARS));
  }

  @Test
  void theRecordKeepsTheParsedInvariants() {
    var tools = List.of("read_file");
    for (String bad : List.of("Reviewer", "reviewer ", "a\"b", "")) {
      assertEquals(
          Problem.BAD_NAME,
          assertThrows(
                  DefinitionException.class,
                  () -> new AgentDefinition(bad, "d", tools, 3, "default", "p"))
              .problem(),
          bad);
    }
    for (int turns : new int[] {0, -1, AgentDefinition.HARD_MAX_TURNS + 1}) {
      assertEquals(
          Problem.BAD_MAX_TURNS,
          assertThrows(
                  DefinitionException.class,
                  () -> new AgentDefinition("a", "d", tools, turns, "default", "p"))
              .problem());
    }
    assertEquals(
        Problem.BAD_TOOLS,
        assertThrows(
                DefinitionException.class,
                () -> new AgentDefinition("a", "d", List.of(), 3, "default", "p"))
            .problem());
    assertEquals(
        Problem.MISSING_FIELD,
        assertThrows(
                DefinitionException.class,
                () -> new AgentDefinition("a", null, tools, 3, "default", "p"))
            .problem());
    var mutable = new java.util.ArrayList<>(tools);
    var def = new AgentDefinition("a", "d", mutable, 3, "default", "p");
    mutable.add("write_file");
    assertEquals(tools, def.tools(), "the tools are copied");
  }
}
