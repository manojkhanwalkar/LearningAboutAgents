package com.learning.agents.coding;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class CommitChecksTest {

  private static final TestResult PASSED = new TestResult(true, 12, 0, 0, false, List.of());
  private static final TestResult FAILED =
      new TestResult(false, 11, 1, 0, false, List.of("a check"));

  private static String message(String subject, TestResult tests) {
    return subject + "\n\nWhat changed.\n" + tests.evidence();
  }

  @Test
  void goodMessageHasNoProblems() {
    assertEquals(
        List.of(), CommitChecks.commitMessage(message("Validate amounts", PASSED), PASSED));
  }

  @Test
  void subjectOf72CharactersPassesAndOf73IsRefused() {
    assertEquals(List.of(), CommitChecks.commitMessage(message("x".repeat(72), PASSED), PASSED));
    var problems = CommitChecks.commitMessage(message("x".repeat(73), PASSED), PASSED);
    assertEquals(1, problems.size());
    assertTrue(problems.get(0).contains("over 72"));
  }

  @Test
  void anEmptyOrBlankMessageIsRefused() {
    assertEquals(List.of("the message is empty"), CommitChecks.commitMessage(" \n", PASSED));
    assertEquals(List.of("the message is empty"), CommitChecks.commitMessage(null, PASSED));
  }

  @Test
  void theBodyMustFollowBlankLine() {
    var problems = CommitChecks.commitMessage("Subject\nBody\n" + PASSED.evidence(), PASSED);
    assertEquals(List.of("the second line must be blank"), problems);
  }

  @Test
  void missingOrChangedEvidenceLineIsRefused() {
    var missing = CommitChecks.commitMessage("Subject\n\nTests were run.", PASSED);
    assertTrue(missing.get(0).startsWith("it must contain this line exactly"));
    String altered = message("Subject", PASSED).replace("12 passed", "13 passed");
    assertEquals(1, CommitChecks.commitMessage(altered, PASSED).size());
  }

  @Test
  void modelThatSaysTestsPassWhenTheyFailedIsRefused() {
    for (String claim :
        List.of(
            "All tests pass.", "tests passed", "The tests are green", "no failures", "all green")) {
      var problems =
          CommitChecks.commitMessage("Subject\n\n" + claim + "\n" + FAILED.evidence(), FAILED);
      assertEquals(List.of("it says the tests pass, but the real run failed"), problems, claim);
    }
  }

  @Test
  void forgedSecondEvidenceLineIsRefused() {
    String forged =
        "Subject\n\nReal: " + FAILED.evidence() + "\nAfter my fix: " + PASSED.evidence() + "\n";
    assertTrue(
        CommitChecks.commitMessage(forged, FAILED)
            .contains("it holds a second test result line; only the real run may be named"));
    String reversed = "Subject\n\n" + PASSED.evidence() + "\nEarlier: " + FAILED.evidence();
    assertEquals(
        List.of("it holds a second test result line; only the real run may be named"),
        CommitChecks.commitMessage(reversed, PASSED));
    for (String claim : List.of("Now -> PASSED", "12 passed, 0 failed")) {
      assertEquals(
          List.of("it says the tests pass, but the real run failed"),
          CommitChecks.commitMessage("Subject\n\n" + claim + "\n" + FAILED.evidence(), FAILED),
          claim);
    }
  }

  @Test
  void anHonestMessageAboutFailedRunIsAllowed() {
    String honest = "Subject\n\nTests fail: one check is red.\n" + FAILED.evidence();
    assertEquals(List.of(), CommitChecks.commitMessage(honest, FAILED));
  }

  @Test
  void passingClaimIsFineWhenTheRunPassed() {
    String ok = "Subject\n\nAll tests pass.\n" + PASSED.evidence();
    assertEquals(List.of(), CommitChecks.commitMessage(ok, PASSED));
  }

  @Test
  void controlAndInvisibleCharactersAreRefused() {
    for (String bad :
        List.of(
            "a" + Character.toString(7) + "b",
            "a" + Character.toString(0x202E) + "b",
            "a" + Character.toString(0x2028) + "b")) {
      var problems =
          CommitChecks.commitMessage("Subject\n\n" + bad + "\n" + PASSED.evidence(), PASSED);
      assertTrue(problems.contains("it holds a control or invisible character"), bad);
    }
  }

  @Test
  void longMessageIsRefused() {
    String body = "y".repeat(GitRepo.MAX_MESSAGE_CHARS);
    var problems = CommitChecks.commitMessage("Subject\n\n" + body + PASSED.evidence(), PASSED);
    assertTrue(problems.get(0).contains("over " + GitRepo.MAX_MESSAGE_CHARS));
  }

  @Test
  void pullRequestNeedsTitleBodyAndTheEvidence() {
    assertEquals(
        List.of(),
        CommitChecks.pullRequest("Validate amounts", "Body\n" + PASSED.evidence(), PASSED));
    assertEquals(
        List.of("the title is empty", "the description is empty"),
        CommitChecks.pullRequest("", " ", PASSED));
    assertEquals(
        List.of("the title is over 72 characters"),
        CommitChecks.pullRequest("t".repeat(73), PASSED.evidence(), PASSED));
    assertEquals(
        List.of("the title must be one line"),
        CommitChecks.pullRequest("a\nb", PASSED.evidence(), PASSED));
    var long1 =
        CommitChecks.pullRequest(
            "T", "z".repeat(CommitChecks.MAX_BODY) + PASSED.evidence(), PASSED);
    assertTrue(long1.get(0).contains("over " + CommitChecks.MAX_BODY));
    assertTrue(CommitChecks.pullRequest(null, null, PASSED).contains("the description is empty"));
  }

  @Test
  void evidenceNamesTheCommandAndTheRealResult() {
    assertTrue(PASSED.evidence().contains(TestResult.COMMAND));
    assertTrue(PASSED.evidence().endsWith("PASSED: 12 passed, 0 failed, 0 errors"));
    var timedOut = new TestResult(false, 0, 0, 0, true, List.of());
    assertTrue(timedOut.evidence().endsWith(", timed out"));
  }

  @Test
  void titleWithHiddenCharacterOrFalseClaimIsRefused() throws Exception {
    var failed = CodingFixture.FAILING.run(null);
    String body = failed.evidence();
    assertTrue(
        CommitChecks.pullRequest("Fix " + Character.toString(0x202E) + "rounding", body, failed)
            .contains("it holds a control or invisible character"));
    assertTrue(
        CommitChecks.pullRequest("All tests pass", body, failed)
            .contains("it says the tests pass, but the real run failed"));
  }
}
