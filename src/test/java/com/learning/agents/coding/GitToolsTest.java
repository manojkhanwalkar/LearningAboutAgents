package com.learning.agents.coding;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GitToolsTest {

  @TempDir Path tmp;

  private static String goodMessage(GitTools tools) {
    return "Change a file\n\nBody.\n" + tools.lastTests().evidence();
  }

  private static void edit(CodingFixture f, String path, String content) {
    assertTrue(f.tools.call("write_file", Map.of("path", path, "content", content)).ok());
  }

  @Test
  void theRegistryOffersTheNineTools() throws Exception {
    try (var f = new CodingFixture(tmp, CodingFixture.PASSING)) {
      assertEquals(
          List.of(
              "git_status",
              "git_diff",
              "create_branch",
              "commit",
              "push",
              "create_pull_request",
              "read_file",
              "write_file",
              "run_tests"),
          f.tools.registry().names());
      assertFalse(f.tools.call("nope", Map.of()).ok());
      assertEquals("unknown tool", f.tools.callJson("nope", "{}").text());
    }
  }

  @Test
  void statusDiffAndFileToolsWork() throws Exception {
    try (var f = new CodingFixture(tmp, CodingFixture.PASSING)) {
      assertEquals("no changes", f.tools.call("git_diff", Map.of()).text());
      assertTrue(f.tools.call("git_status", Map.of()).text().contains("clean"));
      assertTrue(
          f.tools
              .call("read_file", Map.of("path", "src/Amounts.java"))
              .text()
              .contains("parseAmount"));
      edit(f, "src/Amounts.java", "class Amounts {}\n");
      assertTrue(f.tools.call("git_diff", Map.of()).text().contains("+class Amounts {}"));
      assertFalse(f.tools.call("read_file", Map.of("path", "src/Missing.java")).ok());
      assertFalse(f.tools.call("read_file", Map.of()).ok());
    }
  }

  @Test
  void longFileIsCutWhenRead() throws Exception {
    try (var f = new CodingFixture(tmp, CodingFixture.PASSING)) {
      edit(f, "notes.txt", "x".repeat(GitTools.MAX_READ_CHARS + 50));
      String text = f.tools.call("read_file", Map.of("path", "notes.txt")).text();
      assertTrue(text.endsWith("[cut at " + GitTools.MAX_READ_CHARS + " chars]"));
    }
  }

  @Test
  void theRepositorysOwnFilesAndTestsAreOffLimits() throws Exception {
    try (var f = new CodingFixture(tmp, CodingFixture.PASSING)) {
      for (String path :
          List.of(
              ".git/config",
              ".git/hooks/pre-commit",
              ".gitattributes",
              "src/.GITmodules",
              ".gitignore")) {
        var result = f.tools.call("write_file", Map.of("path", path, "content", "x"));
        assertFalse(result.ok(), path);
        assertTrue(result.text().contains(".git"), result.text());
        assertFalse(f.tools.call("read_file", Map.of("path", path)).ok());
      }
      var tests = f.tools.call("write_file", Map.of("path", "tests/Tests.java", "content", "x"));
      assertFalse(tests.ok());
      assertFalse(
          f.tools.call("write_file", Map.of("path", "../outside.txt", "content", "x")).ok());
      assertFalse(Files.exists(tmp.resolve("outside.txt")));
    }
  }

  @Test
  void commitNeedsTestRunOfTheExactFilesAndCheckedMessage() throws Exception {
    try (var f = new CodingFixture(tmp, CodingFixture.PASSING)) {
      f.tools.call("create_branch", Map.of("name", "feature/x"));
      edit(f, "a.txt", "a");
      var early =
          f.tools.call("commit", Map.of("message", "Change a file\n\nBody.\nTests: made up"));
      assertFalse(early.ok());
      assertTrue(early.text().contains("run the tests first"));
      f.tools.runTests();
      var wrong = f.tools.call("commit", Map.of("message", "Change a file\n\nTests passed."));
      assertFalse(wrong.ok());
      assertTrue(wrong.text().startsWith("refused: commit message: it must contain this line"));
      // Changing a file after the run makes the run stale.
      edit(f, "a.txt", "b");
      assertTrue(
          f.tools
              .call("commit", Map.of("message", goodMessage(f.tools)))
              .text()
              .contains("run the tests first"));
      f.tools.runTests();
      var ok = f.tools.call("commit", Map.of("message", goodMessage(f.tools)));
      assertTrue(ok.ok(), ok.text());
      assertTrue(ok.text().startsWith("committed "));
      assertTrue(f.repo.clean());
    }
  }

  @Test
  void commitAfterFailedRunMustNotClaimSuccess() throws Exception {
    try (var f = new CodingFixture(tmp, CodingFixture.FAILING)) {
      f.tools.call("create_branch", Map.of("name", "feature/x"));
      edit(f, "a.txt", "a");
      f.tools.runTests();
      String evidence = f.tools.lastTests().evidence();
      var lie = f.tools.call("commit", Map.of("message", "Fix it\n\nAll tests pass.\n" + evidence));
      assertTrue(lie.text().contains("it says the tests pass, but the real run failed"));
      var honest =
          f.tools.call("commit", Map.of("message", "WIP\n\nOne check still fails.\n" + evidence));
      assertTrue(honest.ok(), honest.text());
    }
  }

  @Test
  void nothingIsPushedWhileTheTestsFail() throws Exception {
    try (var f = new CodingFixture(tmp, CodingFixture.FAILING)) {
      f.tools.call("create_branch", Map.of("name", "feature/x"));
      edit(f, "a.txt", "a");
      f.tools.runTests();
      f.tools.call("commit", Map.of("message", "WIP\n\nRed.\n" + f.tools.lastTests().evidence()));
      var push = f.tools.call("push", Map.of("branch", "feature/x"));
      assertFalse(push.ok());
      assertTrue(push.text().contains("the tests fail, so nothing was pushed"), push.text());
      assertNull(f.host.branchSha("feature/x"));
      assertEquals(0, f.host.pushCount());
    }
  }

  private static void assertNull(Object o) {
    org.junit.jupiter.api.Assertions.assertNull(o);
  }

  @Test
  void pushNeedsCleanTreeTheCurrentBranchAndNoRebase() throws Exception {
    try (var f = new CodingFixture(tmp, CodingFixture.PASSING)) {
      f.tools.call("create_branch", Map.of("name", "feature/x"));
      edit(f, "a.txt", "a");
      var dirty = f.tools.call("push", Map.of("branch", "feature/x"));
      assertEquals("refused: uncommitted changes: commit them first", dirty.text());
      var other = f.tools.call("push", Map.of("branch", "main"));
      assertEquals("refused: only the current branch can be pushed", other.text());
    }
  }

  @Test
  void pushToMainIsRefusedByTheHostAndTheToolSaysSo() throws Exception {
    try (var f = new CodingFixture(tmp, CodingFixture.PASSING)) {
      f.tools.call("create_branch", Map.of("name", "feature/x"));
      edit(f, "a.txt", "a");
      f.tools.runTests();
      f.tools.call("commit", Map.of("message", goodMessage(f.tools)));
      var refused = f.tools.call("push", Map.of("branch", "feature/x", "to", "main"));
      assertFalse(refused.ok());
      assertEquals(
          "refused: the host refused the push: protected branch main: open a pull request instead"
              + " of pushing",
          refused.text());
      // Nothing was recorded as pushed, so a pull request is not possible yet.
      var pull = f.tools.call("create_pull_request", Map.of("title", "T", "body", "B"));
      assertEquals("refused: push the branch at its current commit first", pull.text());
    }
  }

  @Test
  void pullRequestNeedsThePushedCommitAndTheEvidence() throws Exception {
    try (var f = new CodingFixture(tmp, CodingFixture.PASSING)) {
      f.tools.call("create_branch", Map.of("name", "feature/x"));
      edit(f, "a.txt", "a");
      f.tools.runTests();
      f.tools.call("commit", Map.of("message", goodMessage(f.tools)));
      var push = f.tools.call("push", Map.of("branch", "feature/x"));
      assertTrue(push.ok(), push.text());
      assertNotNull(f.tools.pushedTests());
      var noEvidence =
          f.tools.call("create_pull_request", Map.of("title", "T", "body", "Tests pass."));
      assertTrue(
          noEvidence.text().startsWith("refused: pull request text: it must contain this line"));
      String body = "What changed.\n" + f.tools.pushedTests().evidence();
      var opened = f.tools.call("create_pull_request", Map.of("title", "A title", "body", body));
      assertEquals("opened pull request #1", opened.text());
      assertEquals(1, f.tools.pullNumber());
      assertEquals(body, f.host.pull(1).get("body"));
      // A new commit not yet pushed makes the next pull request attempt refuse.
      edit(f, "b.txt", "b");
      f.tools.runTests();
      f.tools.call("commit", Map.of("message", goodMessage(f.tools)));
      assertEquals(
          "refused: push the branch at its current commit first",
          f.tools.call("create_pull_request", Map.of("title", "T", "body", body)).text());
    }
  }

  @Test
  void jsonArgumentsAreValidatedAgainstTheSchema() throws Exception {
    try (var f = new CodingFixture(tmp, CodingFixture.PASSING)) {
      assertTrue(f.tools.callJson("create_branch", "{\"name\":\"feature/x\"}").ok());
      var tooLong =
          f.tools.callJson(
              "write_file", "{\"path\":\"a.txt\",\"content\":\"" + "x".repeat(600) + "\"}");
      assertFalse(tooLong.ok());
      assertFalse(f.tools.callJson("create_branch", "{\"nam\":\"x\"}").ok());
      assertTrue(f.tools.callJson("run_tests", "{}").text().startsWith("Tests: "));
      assertEquals(
          "refused: bad arguments", f.tools.call("create_branch", Map.of("name", 5)).text());
    }
  }

  @Test
  void conflictResolutionsAreValidatedInCode() throws Exception {
    try (var f = new CodingFixture(tmp, CodingFixture.PASSING)) {
      assertEquals(
          "refused: that file is not conflicted",
          f.tools.resolveConflict("src/Amounts.java", "x").text());
      f.tools.call("create_branch", Map.of("name", "feature/x"));
      edit(f, "src/Amounts.java", GitWorkflowAgent.VALIDATED);
      f.tools.runTests();
      f.tools.call("commit", Map.of("message", goodMessage(f.tools)));
      CodingSeed.teammateCommit(f.bare, tmp.resolve("teammate"));
      f.repo.fetch();
      assertFalse(f.repo.rebaseOnto("main").done());
      assertEquals(
          "refused: that file is not conflicted", f.tools.resolveConflict("tasks.md", "x").text());
      assertTrue(f.tools.resolveConflict(".git/config", "x").text().contains(".git"));
      assertTrue(f.tools.resolveConflict("src/Amounts.java", "  ").text().contains("empty"));
      assertTrue(
          f.tools
              .resolveConflict("src/Amounts.java", "x".repeat(GitTools.MAX_RESOLVED_CHARS + 1))
              .text()
              .contains("over"));
      for (String marker : List.of("<<<<<<< HEAD", "=======", ">>>>>>> abc")) {
        var left = f.tools.resolveConflict("src/Amounts.java", "class A {}\n" + marker + "\n");
        assertEquals("refused: the resolution still has conflict markers", left.text(), marker);
      }
      var ok = f.tools.resolveConflict("src/Amounts.java", GitWorkflowAgent.MERGED);
      assertTrue(ok.ok(), ok.text());
      assertTrue(ok.text().contains("trim"), ok.text());
      assertNotEquals("", ok.text());
      assertTrue(f.repo.conflicts().isEmpty());
    }
  }

  @Test
  void theDigestIgnoresGitAndTracksContent() throws Exception {
    try (var f = new CodingFixture(tmp, CodingFixture.PASSING)) {
      String before = GitTools.digest(f.work);
      Files.writeString(f.work.resolve(".git/marker"), "x");
      assertEquals(before, GitTools.digest(f.work));
      Files.writeString(f.work.resolve("a.txt"), "x");
      assertNotEquals(before, GitTools.digest(f.work));
    }
  }
}
