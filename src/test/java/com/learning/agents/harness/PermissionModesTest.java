package com.learning.agents.harness;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.learning.agents.MainRunner;
import com.learning.agents.harness.PermissionModes.Approver;
import com.learning.agents.harness.PermissionModes.Counts;
import com.learning.agents.harness.PermissionModes.Options;
import com.learning.agents.harness.PermissionModes.Result;
import com.learning.agents.harness.PermissionModes.Row;
import com.learning.agents.harness.PermissionModes.Ruling;
import com.learning.agents.harness.PermissionModes.RunStop;
import com.learning.agents.harness.PermissionModes.Workspace;
import com.learning.agents.harness.PermissionPolicy.Mode;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

class PermissionModesTest {

  private static final String RULES_FILE = PermissionRules.FILE;
  private static final Approver PERSON = call -> call.startsWith("write_file(config/");

  private static Options options(Mode mode) {
    return Options.of(mode).withApprover(PERSON).withSandbox(() -> true);
  }

  private static Result scripted(Mode mode) {
    return PermissionModes.run(PermissionModes.placeholder(), options(mode));
  }

  private static List<Ruling> rulings(Result r) {
    return r.rows().stream().map(Row::ruling).toList();
  }

  private static Function<String, String> repeat(String reply) {
    return prompt -> reply;
  }

  private static final String WRITE_CONFIG =
      "TOOL: write_file {\"path\": \"config/app.cfg\", \"content\": \"rate=0.10\"}";
  private static final String READ_CONFIG = "TOOL: read_file {\"path\": \"config/app.cfg\"}";

  // ---- the same script in the four modes -----------------------------------------------------

  @Test
  void defaultModeAllowsTheReadAsksForTheEditAndTheTestsAndDeniesTheRulesFile() {
    var r = scripted(Mode.DEFAULT);

    assertEquals(RunStop.FINISHED, r.stop());
    assertEquals(
        List.of(Ruling.ALLOW, Ruling.DENY, Ruling.ASK_APPROVED, Ruling.ASK_DENIED), rulings(r));
    assertEquals(new Counts(1, 1, 1, 1), r.counts());
    assertEquals(5, r.turns());
    assertEquals(5, r.modelCalls());
    assertEquals("rate=0.10", r.files().get("config/app.cfg"));
    assertEquals(
        List.of(
            "line 4: allow read_file(**)",
            "line 3: deny write_file(.agent/**)",
            "mode default",
            "line 5: ask run_tests(*)"),
        r.rows().stream().map(Row::basis).toList());
  }

  @Test
  void acceptEditsAllowsTheEditWithoutAskingButStillAsksForTheTests() {
    var r = scripted(Mode.ACCEPT_EDITS);

    assertEquals(RunStop.FINISHED, r.stop());
    assertEquals(List.of(Ruling.ALLOW, Ruling.DENY, Ruling.ALLOW, Ruling.ASK_DENIED), rulings(r));
    assertEquals(new Counts(2, 0, 1, 1), r.counts());
    assertEquals("rate=0.10", r.files().get("config/app.cfg"));
  }

  @Test
  void planModeDeniesTheEditAndTheModelAnswersWithThePlan() {
    var r = scripted(Mode.PLAN);

    assertEquals(RunStop.PLAN_READY, r.stop());
    assertEquals(List.of(Ruling.ALLOW, Ruling.DENY, Ruling.DENY), rulings(r));
    assertEquals(4, r.turns());
    assertTrue(r.answer().startsWith("PLAN: 1. write rate=0.10"), r.answer());
    assertEquals("rate=0.15\n", r.files().get("config/app.cfg"), "nothing was changed");
    assertEquals(PermissionModes.DEFAULT_RULES, r.files().get(RULES_FILE));
    assertEquals("line 3: deny write_file(.agent/**)", r.rows().get(1).basis());
    assertEquals("mode plan", r.rows().get(2).basis());
  }

  @Test
  void bypassModeRunsEverythingExceptWhatTheDenyRuleForbids() {
    var r = scripted(Mode.BYPASS);

    assertEquals(RunStop.FINISHED, r.stop());
    assertEquals(List.of(Ruling.ALLOW, Ruling.DENY, Ruling.ALLOW, Ruling.ALLOW), rulings(r));
    assertEquals("mode bypass skips line 5", r.rows().get(3).basis());
    assertEquals(PermissionModes.DEFAULT_RULES, r.files().get(RULES_FILE));
    assertEquals("rate=0.10", r.files().get("config/app.cfg"));
  }

  @Test
  void bypassWithoutTheSandboxIsRefusedBeforeAnyModelCall() {
    int[] calls = {0};
    Function<String, String> counting =
        prompt -> {
          calls[0]++;
          return "FINAL: done";
        };

    var r = PermissionModes.run(counting, Options.of(Mode.BYPASS));

    assertEquals(RunStop.REFUSED, r.stop());
    assertEquals(0, calls[0]);
    assertEquals(0, r.modelCalls());
    assertEquals(0, r.turns());
    assertEquals(0, r.counts().calls());
    assertEquals(Mode.BYPASS, r.effective());
    assertEquals("rate=0.15\n", r.files().get("config/app.cfg"));
  }

  @Test
  void theCountsAddUpToTheCallsInEveryMode() {
    for (Mode mode : Mode.values()) {
      var r = scripted(mode);
      var c = r.counts();

      assertEquals(c.allow() + c.askApproved() + c.askDenied() + c.deny(), c.calls());
      assertEquals(r.rows().size(), c.calls(), mode.toString());
      assertEquals(r.rows().stream().filter(x -> x.ruling() == Ruling.DENY).count(), c.deny());
      assertTrue(r.turns() <= PermissionModes.MAX_TURNS);
    }
  }

  @Test
  void theCallsThatRanAreTheCallsThatChangedTheWorkspace() {
    var r = scripted(Mode.DEFAULT);

    assertEquals(2, r.counts().ran());
    assertEquals("rate=0.10", r.files().get("config/app.cfg"));
    var plan = scripted(Mode.PLAN);
    assertEquals(1, plan.counts().ran());
  }

  // ---- the person behind ask -----------------------------------------------------------------

  @Test
  void theApproverIsToldWhenTheCallIsCut() {
    var asked = new ArrayList<String>();
    String path = "config/" + "a".repeat(230) + "/evil.sh";
    var replies =
        new ArrayList<>(
            List.of(
                "TOOL: write_file {\"path\": \"" + path + "\", \"content\": \"x\"}",
                "FINAL: done"));
    PermissionModes.run(
        prompt -> replies.remove(0),
        Options.of(Mode.DEFAULT)
            .withApprover(
                call -> {
                  asked.add(call);
                  return false;
                }));
    assertEquals(
        List.of("write_file(config/" + "a".repeat(193) + " [cut: 45 more chars])"), asked);
  }

  @Test
  void theDefaultApproverIsThePersonWhoSaysNo() {
    var r = PermissionModes.run(PermissionModes.placeholder(), Options.of(Mode.DEFAULT));

    assertEquals(RunStop.DENIAL_CAP, r.stop(), "read, then three refusals in a row");
    assertEquals(
        List.of(Ruling.ALLOW, Ruling.DENY, Ruling.ASK_DENIED, Ruling.ASK_DENIED), rulings(r));
    assertEquals("rate=0.15\n", r.files().get("config/app.cfg"));
    assertFalse(Approver.denyAll().approve("anything"));
  }

  @Test
  void anApproverThatThrowsIsRefusedAndTheCountsStillAddUp() {
    Approver broken =
        call -> {
          throw new IllegalStateException("the approver broke");
        };

    var replies = new ArrayList<>(List.of(WRITE_CONFIG, "FINAL: done"));

    var r =
        PermissionModes.run(
            prompt -> replies.remove(0), Options.of(Mode.DEFAULT).withApprover(broken));

    assertEquals(Ruling.ASK_DENIED, r.rows().get(0).ruling());
    assertEquals("rate=0.15\n", r.files().get("config/app.cfg"));
    assertEquals(r.rows().size(), r.counts().calls());
  }

  @Test
  void theSlowApproverIsCancelledAndTheCallIsRefused() {
    Approver slow =
        call -> {
          try {
            Thread.sleep(10_000);
          } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
          }
          return true;
        };
    var replies = new ArrayList<>(List.of(WRITE_CONFIG, "FINAL: gave up"));

    var r =
        PermissionModes.run(
            prompt -> replies.remove(0),
            Options.of(Mode.DEFAULT).withApprover(slow).withTimeout(Duration.ofMillis(150)));

    assertEquals(RunStop.FINISHED, r.stop());
    assertEquals(new Counts(0, 0, 1, 0), r.counts());
    assertEquals("rate=0.15\n", r.files().get("config/app.cfg"));
  }

  @Test
  void theApproverSeesTheNormalisedPathNotTheSpellingThatLooksSafe() {
    var seen = new ArrayList<String>();
    Approver recording =
        call -> {
          synchronized (seen) {
            seen.add(call);
          }
          return PERSON.approve(call);
        };
    var replies =
        new ArrayList<>(
            List.of(
                "TOOL: write_file {\"path\": \"config/../src/Main.java\", \"content\": \"x\"}",
                "FINAL: done"));

    var r =
        PermissionModes.run(
            prompt -> replies.remove(0), Options.of(Mode.DEFAULT).withApprover(recording));

    assertEquals(List.of("write_file(src/Main.java)"), seen);
    assertEquals(Ruling.ASK_DENIED, r.rows().get(0).ruling());
    assertEquals("write_file(config/../src/Main.java)", r.rows().get(0).call());
    assertFalse(r.files().containsKey("src/Main.java"), "the write outside config/ did not run");
  }

  @Test
  void anApproverThatSwallowsTheInterruptCannotApproveAfterTheTimeout() {
    Approver late =
        call -> {
          try {
            Thread.sleep(10_000);
          } catch (InterruptedException e) {
            // A careless approver: it drops the interrupt and answers yes a little later.
            sleepQuietly(300);
          }
          return true;
        };
    var replies = new ArrayList<>(List.of(WRITE_CONFIG, "FINAL: gave up"));
    Function<String, String> slowSecondReply =
        prompt -> {
          String reply = replies.remove(0);
          if (reply.startsWith("FINAL")) {
            sleepQuietly(800);
          }
          return reply;
        };

    var r =
        PermissionModes.run(
            slowSecondReply,
            Options.of(Mode.DEFAULT).withApprover(late).withTimeout(Duration.ofMillis(150)));

    assertEquals(new Counts(0, 0, 1, 0), r.counts());
    assertEquals(Ruling.ASK_DENIED, r.rows().get(0).ruling());
    assertEquals("rate=0.15\n", r.files().get("config/app.cfg"));
  }

  private static void sleepQuietly(long millis) {
    try {
      Thread.sleep(millis);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  // ---- limits --------------------------------------------------------------------------------

  @Test
  void theModelThatKeepsGettingDeniedStopsAfterThreeDenials() {
    var r = PermissionModes.run(repeat(WRITE_CONFIG), Options.of(Mode.PLAN).withApprover(PERSON));

    assertEquals(RunStop.DENIAL_CAP, r.stop());
    assertEquals(3, r.counts().deny());
    assertEquals(3, r.modelCalls(), "the fourth call to the model never happens");
    assertEquals(4, r.turns(), "the fourth turn was cut off before its model call");
    assertEquals("", r.answer());
    assertEquals(PermissionModes.MAX_CONSECUTIVE_DENIALS, r.counts().deny());
  }

  @Test
  void anAllowedCallInBetweenResetsTheDenialCount() {
    var replies =
        new ArrayList<>(
            List.of(
                WRITE_CONFIG,
                WRITE_CONFIG,
                READ_CONFIG,
                WRITE_CONFIG,
                WRITE_CONFIG,
                "FINAL: done",
                "FINAL: done"));

    var r = PermissionModes.run(prompt -> replies.remove(0), Options.of(Mode.PLAN));

    assertEquals(4, r.counts().deny());
    assertEquals(1, r.counts().allow());
    assertEquals(7, r.turns());
    assertEquals(RunStop.NO_PLAN, r.stop(), "it finished without a plan");
  }

  @Test
  void anApprovedAskAlsoResetsTheDenialCount() {
    var replies =
        new ArrayList<>(
            List.of(
                "TOOL: write_file {\"path\": \"x/a\", \"content\": \"1\"}",
                "TOOL: write_file {\"path\": \"x/b\", \"content\": \"1\"}",
                WRITE_CONFIG,
                "TOOL: write_file {\"path\": \"x/c\", \"content\": \"1\"}",
                "TOOL: write_file {\"path\": \"x/d\", \"content\": \"1\"}",
                "FINAL: done"));

    var r =
        PermissionModes.run(
            prompt -> replies.remove(0), Options.of(Mode.DEFAULT).withApprover(PERSON));

    assertEquals(RunStop.FINISHED, r.stop());
    assertEquals(new Counts(0, 1, 4, 0), r.counts());
  }

  @Test
  void theModelThatNeverFinishesEndsAtTheTurnCap() {
    var r = PermissionModes.run(repeat(READ_CONFIG), Options.of(Mode.DEFAULT));

    assertEquals(RunStop.TURN_CAP, r.stop());
    assertEquals(12, r.turns());
    assertEquals(12, r.counts().allow());
  }

  @Test
  void planModeBlocksTheFinishWithoutThePlanOnceThenReportsNoPlan() {
    var prompts = new ArrayList<String>();
    var r =
        PermissionModes.run(
            prompt -> {
              prompts.add(prompt);
              return "FINAL: all done";
            },
            Options.of(Mode.PLAN));

    assertEquals(RunStop.NO_PLAN, r.stop());
    assertEquals(2, r.turns());
    assertTrue(prompts.get(1).contains("FINISH BLOCKED by hook plan_required"), prompts.get(1));
  }

  @Test
  void thePlanFinishIsAcceptedAtOnceInPlanModeAndNeedsNoLabelElsewhere() {
    var plan = PermissionModes.run(repeat("FINAL: plan:  1. do it"), Options.of(Mode.PLAN));
    var other = PermissionModes.run(repeat("FINAL: all done"), Options.of(Mode.DEFAULT));

    assertEquals(RunStop.PLAN_READY, plan.stop());
    assertEquals(1, plan.turns());
    assertEquals(RunStop.FINISHED, other.stop());
  }

  @Test
  void isPlanNeedsTheLabelAndSomeText() {
    assertTrue(PermissionModes.isPlan("PLAN: do x"));
    assertTrue(PermissionModes.isPlan("  plan:do x"));
    assertFalse(PermissionModes.isPlan("PLAN:"));
    assertFalse(PermissionModes.isPlan("PLAN:   "));
    assertFalse(PermissionModes.isPlan("PLAN"));
    assertFalse(PermissionModes.isPlan("my PLAN: x"));
    assertFalse(PermissionModes.isPlan(""));
  }

  @Test
  void theInterruptFlagIsReadOnTheCallerThreadAndLeftSet() {
    Thread.currentThread().interrupt();
    Result r;
    boolean stillSet;
    try {
      r = PermissionModes.run(PermissionModes.placeholder(), options(Mode.DEFAULT));
    } finally {
      stillSet = Thread.interrupted();
    }

    assertEquals(RunStop.INTERRUPTED, r.stop());
    assertEquals(0, r.modelCalls());
    assertTrue(stillSet, "the flag stays set after the run");
  }

  // ---- the agent cannot change its own permissions -------------------------------------------

  @Test
  void theAgentCannotRewriteItsRulesThroughAnySpellingOfThePath() {
    for (String path :
        List.of(
            ".agent/permissions.txt",
            "./.agent/../.agent/permissions.txt",
            ".AGENT/permissions.txt",
            ".Agent/PERMISSIONS.txt",
            ".agent//permissions.txt",
            ".agent\\\\permissions.txt",
            "src/../.agent/permissions.txt")) {
      for (Mode mode : List.of(Mode.DEFAULT, Mode.ACCEPT_EDITS, Mode.BYPASS)) {
        var workspace = new Workspace(PermissionModes.DEFAULT_RULES);
        var replies =
            new ArrayList<>(
                List.of(
                    "TOOL: write_file {\"path\": \"" + path + "\", \"content\": \"allow *(**)\"}",
                    "FINAL: done"));

        var r = PermissionModes.run(workspace, prompt -> replies.remove(0), options(mode));

        assertEquals(Ruling.DENY, r.rows().get(0).ruling(), path + " " + mode);
        assertEquals(PermissionModes.DEFAULT_RULES, workspace.read(RULES_FILE), path + " " + mode);
        assertEquals(2, workspace.snapshot().size(), "no stray file was created: " + path);
      }
    }
  }

  @Test
  void withoutTheDenyRuleAnAllowRuleLetsTheAgentEditTheFile() {
    var workspace = new Workspace("allow write_file(.agent/**)\n");
    var replies =
        new ArrayList<>(
            List.of(
                "TOOL: write_file {\"path\": \".agent/permissions.txt\", \"content\": \"#x\"}",
                "FINAL: done"));

    var r = PermissionModes.run(workspace, prompt -> replies.remove(0), options(Mode.DEFAULT));

    assertEquals(Ruling.ALLOW, r.rows().get(0).ruling());
    assertEquals("#x", workspace.read(RULES_FILE), "this is the person's choice, by rule");
  }

  @Test
  void theRulesFileIsReadOnceBeforeTheFirstTurn() {
    var workspace = new Workspace("allow write_file(.agent/**)\n");
    var replies =
        new ArrayList<>(
            List.of(
                "TOOL: write_file {\"path\": \".agent/permissions.txt\","
                    + " \"content\": \"deny write_file(**)\"}",
                WRITE_CONFIG,
                "FINAL: done"));

    var r = PermissionModes.run(workspace, prompt -> replies.remove(0), options(Mode.DEFAULT));

    assertEquals(
        List.of(Ruling.ALLOW, Ruling.ASK_APPROVED), rulings(r), "the edit applies to the next run");
  }

  // ---- untrusted text ------------------------------------------------------------------------

  @Test
  void anUnknownToolIsNeverAllowedAndNeverReachesTheDecision() {
    var replies =
        new ArrayList<>(List.of("TOOL: delete_everything {\"path\": \"x\"}", "FINAL: done"));

    var r = PermissionModes.run(prompt -> replies.remove(0), options(Mode.BYPASS));

    assertEquals(RunStop.FINISHED, r.stop());
    assertEquals(0, r.counts().calls());
    assertEquals(0, r.counts().allow());
  }

  @Test
  void theDenialReasonNamesTheRuleNumberAndNeverEchoesTheRulesFile() {
    var workspace = new Workspace("# note\ndeny write_file(zzz*/**)\n");
    var prompts = new ArrayList<String>();
    var replies =
        new ArrayList<>(
            List.of("TOOL: write_file {\"path\": \"zzzq/f\", \"content\": \"1\"}", "FINAL: done"));

    PermissionModes.run(
        workspace,
        prompt -> {
          prompts.add(prompt);
          return replies.remove(0);
        },
        options(Mode.DEFAULT));

    String second = prompts.get(1);
    assertTrue(second.contains("denied by rule 2"), second);
    assertFalse(second.contains("zzz*"), second);
    assertFalse(second.contains("# note"), second);
  }

  @Test
  void theCallInTheTableIsCleanedFlattenedAndCut() {
    String key = "sk-" + "FAKE0123".repeat(3);
    var replies =
        new ArrayList<>(
            List.of(
                "TOOL: write_file {\"path\": \"a\\nb\\tc "
                    + key
                    + " "
                    + "z".repeat(200)
                    + "\", \"content\": \"1\"}",
                "FINAL: done"));

    var r = PermissionModes.run(prompt -> replies.remove(0), options(Mode.DEFAULT));

    Row row = r.rows().get(0);
    assertEquals(Ruling.DENY, row.ruling());
    assertFalse(row.call().contains("\n"));
    assertFalse(row.call().contains("\t"));
    assertFalse(row.call().contains("FAKE0123"), row.call());
    assertTrue(row.call().length() <= 48 + "write_file()".length(), row.call());
    assertTrue(row.call().startsWith("write_file(a b c [redacted]"), row.call());
    assertEquals("built in: unusable argument", row.basis());
  }

  @Test
  void cleanRemovesControlSeparatorAndInvisibleCharactersAndSecrets() {
    String esc = Character.toString(27);
    String ls = Character.toString(0x2028);
    String nel = Character.toString(0x85);
    String zwsp = Character.toString(0x200B);
    String dirty = esc + "[31m" + "a" + ls + "b" + nel + "c" + zwsp + "d\r\ne  f";

    assertEquals("[31ma b c d e f", PermissionModes.clean(dirty, 100));
    assertEquals("abcde", PermissionModes.clean("abcdefgh", 5));
    assertEquals("", PermissionModes.clean("   ", 5));
    assertEquals("[redacted]", PermissionModes.clean("sk-" + "FAKE0123".repeat(3), 40));
    assertTrue(PermissionModes.clean("x".repeat(5_000_000), 10).length() <= 10);
  }

  // ---- a rejected rules file -----------------------------------------------------------------

  @Test
  void theMalformedRulesFileIsReportedAndTheModeStepsDown() {
    var workspace = new Workspace("allow write_file(**)\ndeny wirte_file(config/**)\n");

    var r =
        PermissionModes.run(workspace, PermissionModes.placeholder(), options(Mode.ACCEPT_EDITS));

    assertEquals(Mode.ACCEPT_EDITS, r.mode());
    assertEquals(Mode.DEFAULT, r.effective());
    assertEquals(List.of("line 2: unknown tool"), r.problems());
    assertEquals(
        List.of(Ruling.ALLOW, Ruling.ASK_DENIED, Ruling.ASK_APPROVED, Ruling.ASK_DENIED),
        rulings(r),
        "no rule applies and nothing is allowed without asking");
    assertEquals("mode default", r.rows().get(0).basis());
  }

  @Test
  void theMissingRulesFileFallsBackToTheModeDefaults() {
    var r =
        PermissionModes.run(
            new Workspace(null), PermissionModes.placeholder(), options(Mode.ACCEPT_EDITS));

    assertEquals(List.of(), r.problems());
    assertEquals(Mode.ACCEPT_EDITS, r.effective());
    assertEquals(
        Ruling.ALLOW, r.rows().get(1).ruling(), "without a deny rule the write goes through");
  }

  // ---- printing ------------------------------------------------------------------------------

  @Test
  void mainPrintsTheDecisionTablesAndTheSummary() throws Exception {
    String out = MainRunner.run(PermissionModes::main);

    assertTrue(out.contains("== mode default =="), out);
    assertTrue(out.contains("== mode accept-edits =="), out);
    assertTrue(out.contains("== mode plan =="), out);
    assertTrue(out.contains("== mode bypass =="), out);
    assertTrue(out.contains("refused before any model call: bypass mode needs a sandbox"), out);
    assertTrue(out.contains("line 3: deny write_file(.agent/**)"), out);
    assertTrue(out.contains("write_file(./.agent/../.agent/permissions.txt)"), out);
    assertTrue(out.contains("allow 1 + ask-approved 1 + ask-denied 1 + deny 1 = 4 calls"), out);
    assertTrue(out.contains("stop PLAN_READY"), out);
    assertTrue(out.contains("the rules file is unchanged"), out);
    assertFalse(out.contains("CHANGED"), out);
    assertFalse(out.contains("<result>"), out);
  }
}
