package com.learning.agents.coding;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.learning.agents.harness.core.WorkspaceTests;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GitWorkflowAgentTest {

  @TempDir Path tmp;

  private static final TestRunner BROKEN_FAILS =
      root -> {
        boolean broken;
        try {
          broken = Files.readString(root.resolve("src/Amounts.java")).contains("BROKEN");
        } catch (java.io.IOException e) {
          throw new java.io.UncheckedIOException(e);
        }
        return broken ? CodingFixture.FAILING.run(root) : CodingFixture.PASSING.run(root);
      };

  private GitWorkflowAgent.Result run(CodingFixture f, Function<String, String> llm)
      throws Exception {
    return new GitWorkflowAgent(llm)
        .run(f.repo, f.tools, () -> CodingSeed.teammateCommit(f.bare, tmp.resolve("teammate")));
  }

  private static Function<String, String> wrap(
      Function<String, String> inner, Function<String, String> override) {
    return prompt -> {
      String replaced = override.apply(prompt);
      return replaced != null ? replaced : inner.apply(prompt);
    };
  }

  @Test
  void theWholeWorkflowEndsInPullRequestWithEvidence() throws Exception {
    try (var f = new CodingFixture(tmp, CodingFixture.PASSING)) {
      var result = run(f, GitWorkflowAgent.placeholder());
      assertEquals("", result.stoppedBecause());
      assertTrue(result.pushed());
      assertEquals(1, result.pullNumber());
      assertEquals(1, result.resolutionDiffs().size());
      var pull = f.host.pull(1);
      assertEquals(GitWorkflowAgent.BRANCH, pull.get("head"));
      assertEquals("main", pull.get("base"));
      assertEquals(f.host.branchSha(GitWorkflowAgent.BRANCH), pull.get("head_sha"));
      String body = (String) pull.get("body");
      assertTrue(body.contains(f.tools.pushedTests().evidence()));
      assertEquals(
          List.of(
              "Add checks for parseAmount validation",
              "Validate the input of parseAmount",
              "Trim spaces around amounts",
              "Seed the workspace"),
          f.repo.log(10).stream().map(l -> l.substring(8)).toList());
      assertEquals(1, f.host.pushCount());
      // main on the host is still the teammate's commit: the agent never moved it.
      assertEquals(f.repo.remoteSha("main"), f.host.branchSha("main"));
      String merged = Files.readString(f.work.resolve("src/Amounts.java"));
      assertTrue(merged.contains("trim()") && merged.contains("matches("));
      assertTrue(
          result.timeline().stream()
              .anyMatch(l -> l.contains("conflict in src/Amounts.java resolved")));
    }
  }

  @Test
  void theChecksFailOnTheOldCodeAndPassOnTheValidatedCodeForReal() throws Exception {
    Path bare = tmp.resolve("r.git");
    CodingSeed.seed(
        bare,
        List.<String[]>of(new String[] {GitWorkflowAgent.CHECKS, GitWorkflowAgent.CHECK_FILE}));
    Path old = tmp.resolve("old");
    try (var git =
        org.eclipse.jgit.api.Git.cloneRepository()
            .setURI(bare.toString())
            .setDirectory(old.toFile())
            .call()) {
      var before = WorkspaceTests.run(old, Duration.ofSeconds(60));
      assertFalse(before.passed());
      assertTrue(
          before.failures().contains("parseAmount(\"12.5\") is 1250 cents"), before.toString());
      Files.writeString(old.resolve("src/Amounts.java"), GitWorkflowAgent.VALIDATED);
      var after = WorkspaceTests.run(old, Duration.ofSeconds(60));
      assertTrue(after.passed(), after.toString());
      Files.writeString(old.resolve("src/Amounts.java"), GitWorkflowAgent.MERGED);
      assertTrue(WorkspaceTests.run(old, Duration.ofSeconds(60)).passed());
    }
  }

  @Test
  void theScriptedRunPrintsEveryPartForReal() throws Exception {
    var out = new ByteArrayOutputStream();
    PrintStream saved = System.out;
    System.setOut(new PrintStream(out, true, StandardCharsets.UTF_8));
    try {
      GitWorkflowAgent.main(new String[0]);
    } finally {
      System.setOut(saved);
    }
    String text = out.toString(StandardCharsets.UTF_8);
    assertTrue(text.contains("1. What the agent did"), text);
    assertTrue(text.contains("conflict in src/Amounts.java resolved and checked"), text);
    assertTrue(text.contains("PASSED"), text);
    assertTrue(text.contains("protected branch main"), text);
    assertTrue(text.contains("\"head\":\"feature/validate-parse-amount\""), text);
    assertFalse(text.contains("stopped:"), text);
  }

  @Test
  void whenTheTestsFailAfterTheEditNothingIsCommittedOrPushed() throws Exception {
    try (var f = new CodingFixture(tmp, CodingFixture.FAILING)) {
      var result = run(f, GitWorkflowAgent.placeholder());
      assertFalse(result.pushed());
      assertTrue(result.stoppedBecause().contains("the tests fail after editing src/Amounts.java"));
      assertEquals(0, f.host.pushCount());
      assertEquals(f.repo.remoteSha("main"), f.repo.headSha());
      assertNull(f.host.branchSha(GitWorkflowAgent.BRANCH));
    }
  }

  @Test
  void modelThatClaimsPassingTestsIsAskedAgainWithTheReasons() throws Exception {
    try (var f = new CodingFixture(tmp, CodingFixture.PASSING)) {
      var prompts = new ArrayList<String>();
      var liar =
          wrap(
              GitWorkflowAgent.placeholder(),
              p -> {
                if (p.contains("WRITE COMMIT MESSAGE")) {
                  prompts.add(p);
                  return prompts.size() == 1
                      ? "SUBJECT: " + "s".repeat(80) + "\nBODY: Done."
                      : null;
                }
                return null;
              });
      var result = run(f, liar);
      assertTrue(result.pushed(), result.stoppedBecause());
      assertTrue(prompts.get(1).contains("Your last draft was refused: the subject is over 72"));
      assertTrue(prompts.get(1).contains("it must contain this line exactly"));
    }
  }

  @Test
  void draftThatNeverPassesStopsTheRunBeforeTheCommit() throws Exception {
    try (var f = new CodingFixture(tmp, CodingFixture.PASSING)) {
      var result =
          run(
              f,
              wrap(
                  GitWorkflowAgent.placeholder(),
                  p ->
                      p.contains("WRITE COMMIT MESSAGE")
                          ? "SUBJECT: Fine\nBODY: No evidence."
                          : null));
      assertFalse(result.pushed());
      assertEquals(
          "no commit message passed the checks for src/Amounts.java", result.stoppedBecause());
      assertEquals(f.repo.remoteSha("main"), f.repo.headSha());
      assertEquals(0, f.host.pushCount());
    }
  }

  @Test
  void replyWithoutFileStopsTheRun() throws Exception {
    try (var f = new CodingFixture(tmp, CodingFixture.PASSING)) {
      var result =
          run(
              f,
              wrap(
                  GitWorkflowAgent.placeholder(),
                  p -> p.contains("EDIT FILE") ? "I would rather not." : null));
      assertEquals(
          "the model did not return usable content for src/Amounts.java", result.stoppedBecause());
      assertTrue(f.repo.clean());
    }
  }

  @Test
  void anOversizeFileReplyStopsTheRun() throws Exception {
    try (var f = new CodingFixture(tmp, CodingFixture.PASSING)) {
      var huge = "CONTENT:\n" + "x".repeat(21_000);
      var result =
          run(
              f,
              wrap(
                  GitWorkflowAgent.placeholder(),
                  p -> p.contains("EDIT FILE: src/Amounts.java") ? huge : null));
      assertEquals(
          "the model did not return usable content for src/Amounts.java", result.stoppedBecause());
    }
  }

  @Test
  void conflictMarkerInResolutionIsRefusedThenFixedOnTheSecondTry() throws Exception {
    try (var f = new CodingFixture(tmp, CodingFixture.PASSING)) {
      var calls = new ArrayList<String>();
      var llm =
          wrap(
              GitWorkflowAgent.placeholder(),
              p -> {
                if (p.contains("RESOLVE CONFLICT")) {
                  calls.add(p);
                  return calls.size() == 1 ? "CONTENT:\n<<<<<<< HEAD\nclass Amounts {}\n" : null;
                }
                return null;
              });
      var result = run(f, llm);
      assertTrue(result.pushed(), result.stoppedBecause());
      assertEquals(2, calls.size());
      assertTrue(
          calls
              .get(1)
              .contains(
                  "Your last resolution was refused: refused: the resolution still has conflict"
                      + " markers"));
      // The conflicted text reached the model escaped and fenced.
      assertTrue(calls.get(0).contains("<conflicted>"));
      assertTrue(calls.get(0).contains("&lt;&lt;&lt;&lt;&lt;&lt;&lt;"));
      assertFalse(calls.get(0).contains("<<<<<<<"));
    }
  }

  @Test
  void resolutionThatNeverPassesAbortsTheRebaseAndPushesNothing() throws Exception {
    try (var f = new CodingFixture(tmp, CodingFixture.PASSING)) {
      var result =
          run(
              f,
              wrap(
                  GitWorkflowAgent.placeholder(),
                  p -> p.contains("RESOLVE CONFLICT") ? "CONTENT:\n=======\nx\n" : null));
      assertFalse(result.pushed());
      assertTrue(
          result.stoppedBecause().contains("the conflict in src/Amounts.java was not resolved"));
      assertTrue(result.stoppedBecause().contains("nothing was pushed"));
      assertFalse(f.repo.rebasing());
      assertEquals(0, f.host.pushCount());
      assertNull(f.host.branchSha(GitWorkflowAgent.BRANCH));
    }
  }

  @Test
  void resolutionThatBreaksTheTestsAbortsTheRebase() throws Exception {
    try (var f = new CodingFixture(tmp, BROKEN_FAILS)) {
      var result =
          run(
              f,
              wrap(
                  GitWorkflowAgent.placeholder(),
                  p ->
                      p.contains("RESOLVE CONFLICT")
                          ? "CONTENT:\nclass Amounts { /* BROKEN */ }\n"
                          : null));
      assertFalse(result.pushed());
      assertTrue(result.stoppedBecause().startsWith("the tests fail with the conflict resolution"));
      assertFalse(f.repo.rebasing());
      assertEquals(0, f.host.pushCount());
    }
  }

  @Test
  void pullRequestTextThatNeverPassesStopsAfterThePush() throws Exception {
    try (var f = new CodingFixture(tmp, CodingFixture.PASSING)) {
      var result =
          run(
              f,
              wrap(
                  GitWorkflowAgent.placeholder(),
                  p -> p.contains("WRITE PULL REQUEST") ? "TITLE: Fine\nBODY: Tests pass." : null));
      assertTrue(result.pushed());
      assertEquals("no pull request text passed the checks", result.stoppedBecause());
      assertEquals(0, result.pullNumber());
      assertNotNull(f.host.branchSha(GitWorkflowAgent.BRANCH));
    }
  }

  @Test
  void branchThatExistsStopsTheRunAtOnce() throws Exception {
    try (var f = new CodingFixture(tmp, CodingFixture.PASSING)) {
      f.repo.createBranch(GitWorkflowAgent.BRANCH);
      var result = run(f, GitWorkflowAgent.placeholder());
      assertTrue(result.stoppedBecause().contains("refused:"));
      assertEquals(1, result.timeline().size());
    }
  }

  @Test
  void fileRepliesLoseTheirFenceAndAreCapped() {
    assertEquals("a\nb\n", GitWorkflowAgent.fileFrom("CONTENT:\n```java\na\nb\n```"));
    assertEquals("a\n", GitWorkflowAgent.fileFrom("Here you go.\nCONTENT: a"));
    assertNull(GitWorkflowAgent.fileFrom("no label"));
    assertNull(GitWorkflowAgent.fileFrom("CONTENT:\n   "));
    assertNull(GitWorkflowAgent.fileFrom("CONTENT:\n" + "x".repeat(20_001)));
  }

  @Test
  void untrustedTextIsFlattenedCappedEscapedAndFenced() {
    String fenced = Untrusted.fence("diff", "a<b>&c" + (char) 7 + "\r\nline", 100);
    assertEquals("<diff>\na&lt;b&gt;&amp;c  \nline\n</diff>", fenced);
    String cut = Untrusted.fence("x", "y".repeat(50), 10);
    assertTrue(cut.contains("yyyyyyyyyy\n[cut at 10 chars]"));
    assertEquals("", Untrusted.flatten(null));
  }

  @Test
  void theOtherwiseReplyIsHarmless() {
    assertEquals("I cannot help with that.", GitWorkflowAgent.placeholder().apply("anything"));
  }

  @Test
  void repositoryErrorDuringFetchKeepsTheTimeline() throws Exception {
    try (var f = new CodingFixture(tmp, CodingFixture.PASSING)) {
      var result =
          new GitWorkflowAgent(GitWorkflowAgent.placeholder())
              .run(
                  f.repo,
                  f.tools,
                  () -> {
                    try {
                      Files.createDirectories(f.work.resolve(".git/hooks"));
                      Files.writeString(f.work.resolve(".git/hooks/post-checkout"), "x");
                    } catch (java.io.IOException e) {
                      throw new java.io.UncheckedIOException(e);
                    }
                  });
      assertEquals(
          "stopped by an error: refused: the repository has hook files", result.stoppedBecause());
      assertFalse(result.pushed());
      assertTrue(result.timeline().size() > 2);
    }
  }
}
