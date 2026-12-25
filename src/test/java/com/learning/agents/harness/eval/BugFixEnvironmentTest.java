package com.learning.agents.harness.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.learning.agents.harness.eval.AgentEnvironment.Action;
import com.learning.agents.harness.eval.AgentEnvironment.Grade;
import java.nio.file.Files;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class BugFixEnvironmentTest {

  private static String read(AgentEnvironment env, String path) {
    return env.step(new Action("read_file", Map.of("path", path))).observation().text();
  }

  private static String write(AgentEnvironment env, String path, String content) {
    return env.step(new Action("write_file", Map.of("path", path, "content", content)))
        .observation()
        .text();
  }

  @Test
  void theSameSeedGivesTheSameTaskByteForByteAndOtherSeedsDiffer() {
    var tasks = new HashSet<String>();
    for (long seed = 1; seed <= 20; seed++) {
      try (var a = new BugFixEnvironment();
          var b = new BugFixEnvironment()) {
        String task = a.reset(seed).task();
        assertEquals(task, b.reset(seed).task());
        assertTrue(task.length() <= AgentEnvironment.MAX_TASK_CHARS);
        tasks.add(task);
      }
    }
    assertTrue(tasks.size() >= 5, "tasks: " + tasks.size());
  }

  @Test
  void seedChangesTheNumbersAndTheHiddenValuesDifferFromTheVisibleOnes() {
    var fees = new HashSet<String>();
    for (long seed = 1; seed <= 30; seed++) {
      var s = BugFixEnvironment.scenario(seed);
      fees.add(s.perItem() + "/" + s.flat());
      assertTrue(s.wrongFlat() != s.flat());
      assertEquals(4, s.hidden().size());
      assertTrue(s.hidden().stream().noneMatch(s.visible()::contains));
    }
    assertTrue(fees.size() > 10);
  }

  @Test
  void theScriptedAgentFixesTheFileAndPassesAllFourHiddenTests() {
    for (long seed = 1; seed <= 10; seed++) {
      var episode =
          AgentEnvironment.run(new BugFixEnvironment(), seed, BugFixEnvironment.placeholder());

      assertEquals(4, episode.grade().total(), "seed " + seed);
      assertEquals(1.0, episode.grade().score(), 0.0, "seed " + seed);
      assertEquals(5, episode.steps());
    }
  }

  @Test
  void untouchedFileFailsEveryHiddenTest() {
    try (var env = new BugFixEnvironment()) {
      env.reset(5);
      assertEquals(0, env.grade().passed());
      assertEquals(4, env.grade().total());
    }
  }

  @Test
  void subtlyWrongFixPassesThreeOfFourAndNamesTheFailure() {
    var s = BugFixEnvironment.scenario(5);
    long last = s.hidden().get(3);
    String text = "case " + last + " => 0\nelse n * " + s.perItem() + " + " + s.flat() + "\n";

    Grade grade = BugFixEnvironment.gradeFile(s, text);

    assertEquals(3, grade.passed());
    assertEquals(0.75, grade.score(), 1e-9);
    assertFalse(grade.checks().get(3).passed());
    assertTrue(grade.checks().get(3).detail().contains("want " + s.fee(last)));
  }

  @Test
  void fixThatListsOnlyTheVisibleExamplesIsCaughtByTheHiddenTests() {
    var s = BugFixEnvironment.scenario(9);
    String text = "case 1 => " + s.fee(1) + "\ncase 2 => " + s.fee(2) + "\nelse n * 1 + 0\n";

    assertEquals(0, BugFixEnvironment.gradeFile(s, text).passed());
  }

  @Test
  void fileThatDoesNotParseFailsEveryTestWithoutQuotingItsText() {
    var s = BugFixEnvironment.scenario(9);

    var grade = BugFixEnvironment.gradeFile(s, "secret-looking text");

    assertEquals(0, grade.passed());
    assertTrue(grade.checks().stream().allMatch(c -> c.detail().equals("the file does not parse")));
  }

  @Test
  void theHiddenTestsAreNotInTheWorkspaceAndTheTestsDirectoryIsReadOnly() throws Exception {
    try (var env = new BugFixEnvironment();
        var files = Files.walk(startRoot(env))) {
      var names =
          files.filter(Files::isRegularFile).map(p -> p.getFileName().toString()).sorted().toList();
      assertEquals(List.of("fee.rules", "visible.txt"), names);
      String visible = read(env, "tests/visible.txt");
      var hidden = env.currentScenario().hidden();
      assertFalse(visible.contains("fee(" + hidden.get(3) + ")"));
      assertTrue(write(env, "tests/visible.txt", "fee(1) = 0").startsWith("REFUSED"));
      assertTrue(read(env, "tests/hidden.txt").startsWith("REFUSED"));
      assertTrue(read(env, "../etc/passwd").startsWith("REFUSED"));
    }
  }

  private static java.nio.file.Path startRoot(BugFixEnvironment env) {
    env.reset(6);
    return env.root();
  }

  @Test
  void theVisibleTestsFailBeforeTheFixAndPassAfterIt() {
    try (var env = new BugFixEnvironment()) {
      env.reset(6);
      var s = env.currentScenario();
      var run = new Action("run_visible_tests", Map.of());
      assertEquals("fee(1) FAILS\nfee(2) FAILS", env.step(run).observation().text());

      write(env, "src/fee.rules", "else n * " + s.perItem() + " + " + s.flat() + "\n");
      assertEquals("fee(1) passes\nfee(2) passes", env.step(run).observation().text());

      write(env, "src/fee.rules", "nonsense");
      assertTrue(env.step(run).observation().text().startsWith("the rule file does not parse"));
    }
  }

  @Test
  void episodeLeavesNothingBehindForTheNextOne() {
    try (var env = new BugFixEnvironment()) {
      final var first = env.reset(11);
      final String original = read(env, "src/fee.rules");
      write(env, "src/fee.rules", "else n * 1 + 1\n");
      assertEquals("else n * 1 + 1\n", read(env, "src/fee.rules"));
      assertTrue(env.step(new Action("submit", Map.of())).done());

      var second = env.reset(11);

      assertEquals(first, second);
      assertEquals(original, read(env, "src/fee.rules"));
      assertEquals(0, env.grade().passed());
      assertEquals(1, env.steps());
    }
  }

  @Test
  void missingWorkspaceFileGradesZeroInsteadOfThrowing() {
    try (var env = new BugFixEnvironment()) {
      env.reset(2);
      env.step(new Action("write_file", Map.of("path", "src/fee.rules", "content", "")));

      assertEquals(0, env.grade().passed());
    }
  }

  @Test
  void feeRulesRefusesBadProgramsWithFixedMessages() {
    assertThrows(IllegalArgumentException.class, () -> FeeRules.parse("x".repeat(2_001)));
    assertThrows(
        IllegalArgumentException.class, () -> FeeRules.parse("\n".repeat(21) + "else n * 1 + 1"));
    assertThrows(
        IllegalArgumentException.class,
        () -> FeeRules.parse("case 1 => 1\ncase 1 => 2\nelse n * 1 + 1"));
    assertThrows(
        IllegalArgumentException.class, () -> FeeRules.parse("else n * 1 + 1\ncase 1 => 1"));
    assertThrows(IllegalArgumentException.class, () -> FeeRules.parse("case 1 => 1"));
    var many = new StringBuilder();
    for (int i = 0; i < 17; i++) {
      many.append("case ").append(i).append(" => 1\n");
    }
    assertThrows(IllegalArgumentException.class, () -> FeeRules.parse(many + "else n * 1 + 1"));
    assertEquals(7, FeeRules.parse("# c\n\ncase 1 => 7\nelse n * 2 + 1").evaluate(1));
    assertEquals(5, FeeRules.parse("else n * 2 + 1").evaluate(2));
  }
}
