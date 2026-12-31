package com.learning.agents.harness;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.learning.agents.harness.PermissionRules.Action;
import com.learning.agents.harness.PermissionRules.Loaded;
import com.learning.agents.harness.PermissionRules.Rule;
import com.learning.agents.harness.core.Tool;
import com.learning.agents.harness.core.Tool.Param;
import com.learning.agents.harness.core.ToolRegistry;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class PermissionRulesTest {

  static final ToolRegistry TOOLS =
      ToolRegistry.of(
          List.of(
              tool("read_file", Tool.Tier.READ, new Param("path", Tool.Type.STRING, true)),
              tool(
                  "write_file",
                  Tool.Tier.WRITE,
                  new Param("path", Tool.Type.STRING, true),
                  new Param("content", Tool.Type.STRING, true)),
              tool("run_tests", Tool.Tier.EXECUTE),
              tool("run_command", Tool.Tier.EXECUTE, new Param("command", Tool.Type.STRING, true)),
              tool(
                  "send_note",
                  Tool.Tier.WRITE,
                  new Param("count", Tool.Type.INTEGER, true),
                  new Param("text", Tool.Type.STRING, true))));

  static Tool tool(String name, Tool.Tier tier, Param... params) {
    return new Tool(name, "test tool", List.of(params), tier, args -> "ok");
  }

  private static Loaded parse(String text) {
    return PermissionRules.parse(text, TOOLS);
  }

  private static String onlyProblem(String text) {
    var loaded = parse(text);
    assertEquals(1, loaded.problems().size(), loaded.problems().toString());
    return loaded.problems().get(0).line() + ": " + loaded.problems().get(0).message();
  }

  @Test
  void theValidFileLoadsEveryRuleWithItsLineNumber() {
    var loaded =
        parse(
            """
            # a comment

            deny write_file(.agent/**)
              allow   read_file(**)
            \task\trun_tests(*)
            """);

    assertFalse(loaded.rejected());
    assertEquals(3, loaded.rules().size());
    assertEquals(new Rule(3, Action.DENY, "write_file", ".agent/**"), loaded.rules().get(0));
    assertEquals(new Rule(4, Action.ALLOW, "read_file", "**"), loaded.rules().get(1));
    assertEquals(new Rule(5, Action.ASK, "run_tests", "*"), loaded.rules().get(2));
    assertEquals("deny write_file(.agent/**)", loaded.rules().get(0).text());
  }

  @Test
  void noFileIsNoRulesAndNoProblems() {
    var loaded = parse(null);

    assertTrue(loaded.rules().isEmpty());
    assertFalse(loaded.rejected());
    assertEquals(0, Loaded.none().problems().size());
    assertTrue(parse("").rules().isEmpty());
  }

  @Test
  void theMalformedLineIsReportedWithItsLineNumberAndRejectsTheWholeFile() {
    var loaded =
        parse(
            """
            deny write_file(.agent/**)
            allow read_file(**)
            deny write_file(oops
            allow run_tests(*)
            permit read_file(x)
            """);

    assertTrue(loaded.rejected());
    assertTrue(loaded.rules().isEmpty(), "no rule of a rejected file applies");
    assertEquals(
        List.of(3, 5), loaded.problems().stream().map(PermissionRules.Problem::line).toList());
    assertEquals(
        List.of(
            "line 3: expected: allow|ask|deny tool(pattern), with one pair of parentheses",
            "line 5: a rule starts with allow, ask or deny"),
        loaded.summary());
  }

  @Test
  void theProblemNeverEchoesTheLineOrTheToolOrThePattern() {
    var loaded = parse("deny hostile_tool_name(secret-pattern-text)\npermit TOP-SECRET(x)\n");

    String all = loaded.summary().toString();
    assertFalse(all.contains("hostile"), all);
    assertFalse(all.contains("secret-pattern-text"), all);
    assertFalse(all.contains("TOP-SECRET"), all);
    assertEquals(2, loaded.problems().size());
  }

  @Test
  void keywordsAreLowerCaseAndNeedTheToolInParentheses() {
    assertEquals("1: a rule starts with allow, ask or deny", onlyProblem("DENY write_file(x)"));
    assertEquals("1: a rule starts with allow, ask or deny", onlyProblem("write_file(x)"));
    assertTrue(onlyProblem("deny").startsWith("1: expected"));
    assertTrue(onlyProblem("deny write_file").startsWith("1: expected"));
    assertTrue(onlyProblem("deny (x)").startsWith("1: expected"));
    assertTrue(onlyProblem("deny write_file()x").startsWith("1: expected"));
  }

  @Test
  void theSecondOpeningParenthesisOrAnExtraClosingOneIsMalformed() {
    assertTrue(onlyProblem("deny write_file(a(b))").startsWith("1: expected"));
    assertTrue(onlyProblem("deny write_file(a)b)").startsWith("1: expected"));
    assertTrue(onlyProblem("deny write_file(a))").startsWith("1: expected"));
  }

  @Test
  void theSpaceBetweenTheToolAndTheParenthesisIsMalformed() {
    assertEquals("1: the tool name is not a name", onlyProblem("deny write_file (x)"));
    assertEquals("1: the tool name is not a name", onlyProblem("deny Write_File(x)"));
  }

  @Test
  void lookAlikeParenthesesAndOtherNonAsciiTextAreRefused() {
    String fullwidthOpen = Character.toString(0xFF08);
    String fullwidthClose = Character.toString(0xFF09);
    String message = "1: the line has a character outside printable ASCII";

    assertEquals(message, onlyProblem("deny write_file" + fullwidthOpen + "x" + fullwidthClose));
    assertEquals(message, onlyProblem("deny write_file(caf" + Character.toString(0xE9) + ")"));
    assertEquals(message, onlyProblem("deny write_file(a" + Character.toString(0x200B) + ")"));
    assertEquals(message, onlyProblem("deny write_file(a" + Character.toString(0x2028) + "b)"));
    assertEquals(message, onlyProblem("deny write_file(a" + Character.toString(0x00A0) + "b)"));
    assertEquals(message, onlyProblem("deny write_file(a" + Character.toString(0) + "b)"));
    assertEquals(message, onlyProblem("deny write_file(a" + Character.toString(27) + "b)"));
    assertEquals(message, onlyProblem("deny write_file(a" + Character.toString(0x85) + "b)"));
  }

  @Test
  void anUnknownToolIsReportedBecauseTheMisspeltDenyWouldDenyNothing() {
    assertEquals("1: unknown tool", onlyProblem("deny wirte_file(**)"));
    assertEquals("1: unknown tool", onlyProblem("allow nothing(**)"));
  }

  @Test
  void theStarToolNamesEveryToolWithAnyPattern() {
    var loaded = parse("deny *(secrets/**)\nask *(*)\n");

    assertFalse(loaded.rejected());
    assertEquals("*", loaded.rules().get(0).tool());
  }

  @Test
  void theToolWithNoArgumentTakesAnEmptyPatternOrTheStar() {
    assertFalse(parse("ask run_tests()").rejected());
    assertFalse(parse("ask run_tests(*)").rejected());
    assertEquals(
        "1: this tool has no argument; the pattern must be empty or *",
        onlyProblem("ask run_tests(anything)"));
    assertEquals(
        "1: this tool has no argument; the pattern must be empty or *",
        onlyProblem("ask run_tests(**)"));
  }

  @Test
  void thePathPatternMustAlreadyBeInNormalForm() {
    String message =
        "a path pattern must be a normal relative path: no leading /, \\, ., .. or empty segment,"
            + " no trailing /";
    for (String bad :
        List.of("./src/**", "/src/**", "src/../x", "src//x", "src/", "..", "a\\b", "src/./x")) {
      assertEquals("1: " + message, onlyProblem("deny write_file(" + bad + ")"), bad);
    }
    assertFalse(parse("deny write_file()").rejected());
    assertFalse(parse("deny write_file(src/**/*.java)").rejected());
    assertFalse(parse("deny write_file(.env)").rejected());
  }

  @Test
  void theStarRuleWithPathThatCouldNeverMatchIsProblem() {
    assertTrue(onlyProblem("deny *(./secrets/**)").startsWith("1: a path pattern must be"));
    assertTrue(onlyProblem("ask *(/etc/**)").startsWith("1: a path pattern must be"));
    assertFalse(parse("deny *(secrets/**)").rejected());
  }

  @Test
  void theCommandPatternIsNotCheckedAsThePath() {
    assertFalse(parse("deny run_command(./build.sh *)").rejected());
    assertFalse(parse("deny run_command(git status)").rejected());
    assertFalse(parse("allow send_note(a/../b)").rejected());
  }

  @Test
  void theHashInsideTheRuleIsNotTheComment() {
    var loaded = parse("deny run_command(echo #x)\n");

    assertFalse(loaded.rejected());
    assertEquals("echo #x", loaded.rules().get(0).pattern());
    assertTrue(onlyProblem("deny run_command(x) # trailing").startsWith("1: expected"));
  }

  @Test
  void duplicateRulesAreHarmless() {
    var loaded = parse("deny write_file(a)\ndeny write_file(a)\n");

    assertFalse(loaded.rejected());
    assertEquals(2, loaded.rules().size());
  }

  @Test
  void theLineOverTheLimitIsReported() {
    String longLine = "deny write_file(" + "a".repeat(PermissionRules.MAX_LINE_CHARS) + ")";
    String ok = "deny write_file(" + "a".repeat(PermissionRules.MAX_LINE_CHARS - 17) + ")";

    assertEquals(PermissionRules.MAX_LINE_CHARS, ok.length());
    assertFalse(parse(ok).rejected());
    assertEquals("1: the line is over 200 chars", onlyProblem(longLine));
  }

  @Test
  void linesBeyondTheLimitAreReportedAndNotRead() {
    String rule = "deny write_file(a)\n";
    String atLimit = rule.repeat(PermissionRules.MAX_LINES);

    assertFalse(parse(atLimit).rejected());
    assertEquals(PermissionRules.MAX_LINES, parse(atLimit).rules().size());
    var over = parse(atLimit + rule.repeat(50));
    assertTrue(over.rejected());
    assertEquals(1, over.problems().size(), "reading stops at the first line over the limit");
    assertEquals(201, over.problems().get(0).line());
    assertEquals("line 201: over the 200 line limit; the rest is not read", over.summary().get(0));
  }

  @Test
  void theFileOverTheSizeLimitIsNotReadAtAll() {
    var loaded = parse("#".repeat(PermissionRules.MAX_FILE_CHARS + 1));

    assertTrue(loaded.rejected());
    assertEquals(0, loaded.problems().get(0).line());
    assertEquals("file: the file is over 40200 chars; not read", loaded.summary().get(0));
  }

  @Test
  void theHugeFileIsRejectedWithoutBeingScanned() {
    var loaded = parse("x".repeat(5_000_000));

    assertTrue(loaded.rejected());
    assertEquals(1, loaded.problems().size());
  }

  @Test
  void manyProblemsAreSummarisedWithTheCount() {
    String text =
        IntStream.range(0, 25).mapToObj(i -> "bad line").collect(Collectors.joining("\n"));
    var loaded = parse(text);

    assertEquals(25, loaded.problems().size());
    assertEquals(11, loaded.summary().size());
    assertEquals("and 15 more", loaded.summary().get(10));
    assertEquals("line 10: a rule starts with allow, ask or deny", loaded.summary().get(9));
  }

  @Test
  void normalFormAcceptsRelativePathsOnly() {
    assertTrue(PermissionRules.normalForm(""));
    assertTrue(PermissionRules.normalForm("a/b/*.txt"));
    assertTrue(PermissionRules.normalForm("..."));
    assertFalse(PermissionRules.normalForm("a/"));
    assertFalse(PermissionRules.normalForm("/a"));
  }
}
