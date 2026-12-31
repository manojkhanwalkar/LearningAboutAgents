package com.learning.agents.tools;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.learning.agents.MainRunner;
import com.learning.agents.tools.ToolPermissionsAgent.Tier;
import com.learning.agents.tools.ToolPermissionsAgent.ToolPolicy;
import com.learning.agents.tools.ToolPermissionsAgent.Tracker;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class ToolPermissionsAgentTest {

  private static ToolPolicy policy(Tracker tracker, boolean approve, List<String> asked) {
    return new ToolPolicy(
        tracker,
        effect -> {
          asked.add(effect);
          return approve;
        });
  }

  @Test
  void readCallsRunWithoutApproval() {
    var asked = new ArrayList<String>();
    var policy = policy(new Tracker(false), false, asked);

    String result = policy.call("list_tasks", "Sam");

    assertTrue(result.contains("T-1 Write release notes [done]"));
    assertTrue(asked.isEmpty());
    assertEquals("ran", policy.audit.getFirst().decision());
  }

  @Test
  void retriedWriteWithSameKeyAppliesOnce() {
    var tracker = new Tracker(true);
    var policy = policy(tracker, false, new ArrayList<>());

    String first = policy.call("close_task", "T-1");
    String again = policy.call("close_task", "t-1 ");

    assertEquals("T-1 closed", first);
    assertEquals("T-1 closed", again);
    assertEquals(1, tracker.applied);
    assertEquals("closed", tracker.tasks.get("T-1").status());
    assertEquals("timed out, retried with same key", policy.audit.get(0).decision());
    assertEquals("replayed (same key)", policy.audit.get(1).decision());
  }

  @Test
  void keyAndTaskLookupNormalizeIdsTheSameWay() {
    var tracker = new Tracker(false);
    var policy = policy(tracker, false, new ArrayList<>());

    assertEquals("T-1 closed", policy.call("close_task", "t-1"));
    assertEquals("T-1 closed", policy.call("close_task", "T-1"));
    assertEquals("would set T-1 from done to closed", policy.previews.getFirst());
    assertEquals("closed", tracker.tasks.get("T-1").status());
    assertEquals(1, tracker.applied);
  }

  @Test
  void auditNeverRecordsAnUnknownToolName() {
    var policy = policy(new Tracker(false), true, new ArrayList<>());

    policy.call("SamFixLoginBug", "x");

    assertEquals("(unknown)", policy.audit.getFirst().tool());
    assertFalse(policy.audit.toString().contains("SamFixLoginBug"));
  }

  @Test
  void writesGetDryRunPreview() {
    var policy = policy(new Tracker(false), false, new ArrayList<>());

    policy.call("close_task", "T-2");
    policy.call("close_task", "T-9");

    assertEquals(List.of("would set T-2 from done to closed", "no task T-9"), policy.previews);
  }

  @Test
  void writeLimitDeniesTheSixthWrite() {
    var tracker = new Tracker(false);
    for (int i = 5; i <= 9; i++) {
      tracker.tasks.put(
          "T-" + i, new ToolPermissionsAgent.Task("T-" + i, "Sam", "t", "Q2-launch", "done"));
    }
    var policy = policy(tracker, false, new ArrayList<>());

    for (int i = 1; i <= ToolPermissionsAgent.MAX_WRITES; i++) {
      assertFalse(policy.call("close_task", "T-" + i).startsWith("DENIED"), "write " + i);
    }
    String sixth = policy.call("close_task", "T-6");

    assertTrue(sixth.startsWith("DENIED: this run already made 5 writes"));
    assertEquals("done", tracker.tasks.get("T-6").status());
    assertEquals("T-1 closed", policy.call("close_task", "T-1"), "a replay is not a new write");
  }

  @Test
  void writesToUnknownTasksDoNotUseUpTheLimit() {
    var tracker = new Tracker(false);
    var policy = policy(tracker, false, new ArrayList<>());

    for (int i = 0; i < ToolPermissionsAgent.MAX_WRITES * 2; i++) {
      assertEquals("no task T-9" + i, policy.call("close_task", "T-9" + i));
    }

    assertEquals("T-1 closed", policy.call("close_task", "T-1"));
    assertEquals("refused: dry run found no task", policy.audit.getFirst().decision());
    assertEquals(List.of("close_task:T-1"), List.copyOf(tracker.results.keySet()), "misses unsent");
  }

  @Test
  void destructiveCallRunsWhenApproved() {
    var asked = new ArrayList<String>();
    var tracker = new Tracker(false);

    String result = policy(tracker, true, asked).call("delete_project", "Q1-launch");

    assertEquals("deleted project Q1-launch and its tasks", result);
    assertTrue(asked.getFirst().contains("permanently delete project Q1-launch"));
    assertFalse(tracker.projects.contains("Q1-launch"));
    assertFalse(tracker.tasks.containsKey("T-1"));
  }

  @Test
  void deniedDestructiveCallReachesTheModel() {
    var tracker = new Tracker(false);
    var prompts = new ArrayList<String>();
    var script = ToolPermissionsAgent.placeholder();
    String answer =
        new ToolPermissionsAgent(
                p -> {
                  prompts.add(p);
                  return script.apply(p);
                },
                policy(tracker, false, new ArrayList<>()))
            .run(ToolPermissionsAgent.DEFAULT_REQUEST);

    assertTrue(prompts.getLast().contains("<result>DENIED: a person declined"));
    assertTrue(answer.contains("declined"));
    assertTrue(tracker.projects.contains("Q1-launch"));
  }

  @Test
  void approvedRunClosesFinishedTasksOnceAndDeletesTheProject() {
    var tracker = new Tracker(true);
    String answer =
        new ToolPermissionsAgent(
                ToolPermissionsAgent.placeholder(), policy(tracker, true, new ArrayList<>()))
            .run(ToolPermissionsAgent.DEFAULT_REQUEST);

    assertTrue(answer.contains("deleted the Q1-launch project"));
    assertEquals(2, tracker.applied);
    assertEquals("open", tracker.tasks.get("T-3").status());
  }

  @Test
  void auditHasOneRecordPerCallAndNeverToolText() {
    var tracker = new Tracker(true);
    var policy = policy(tracker, true, new ArrayList<>());
    new ToolPermissionsAgent(ToolPermissionsAgent.placeholder(), policy)
        .run(ToolPermissionsAgent.DEFAULT_REQUEST);

    assertEquals(4, policy.audit.size());
    String audit = policy.audit.toString();
    for (String secret : List.of("Write release notes", "Fix login bug", "T-1 closed", "deleted")) {
      assertFalse(audit.contains(secret), secret);
    }
    assertEquals(Tier.DESTRUCTIVE, policy.audit.getLast().tier());
  }

  @Test
  void unknownToolsAreRefusedAndTiersLiveInCode() {
    var policy = policy(new Tracker(false), true, new ArrayList<>());

    assertEquals("DENIED: unknown tool drop_db", policy.call("drop_db", "all"));
    assertEquals(Optional.empty(), ToolPolicy.tier("drop_db"));
    assertEquals(Optional.of(Tier.WRITE), ToolPolicy.tier("close_task"));
  }

  @Test
  void stopsAtMaxStepsAndReportsBadReplies() {
    var prompts = new ArrayList<String>();
    String answer =
        new ToolPermissionsAgent(
                p -> {
                  prompts.add(p);
                  return "thinking";
                },
                policy(new Tracker(false), false, new ArrayList<>()))
            .run("x");

    assertEquals("(stopped after 10 steps)", answer);
    assertTrue(prompts.get(1).contains("ERROR: reply had no ACTION:"));
  }

  @Test
  void trackerHandlesUnknownOwnersAndProjects() {
    var tracker = new Tracker(false);

    assertEquals("no tasks for Kim", tracker.listTasks(" Kim "));
    assertEquals("no project Q9", tracker.deleteProject("Q9"));
  }

  @Test
  void mainWithNoConsoleAnswerDeniesTheDeletion() throws Exception {
    String out = MainRunner.runWithInput(ToolPermissionsAgent::main, "");

    assertTrue(out.contains("Approve? [y/N]"));
    assertTrue(out.contains("denied by approver"));
    assertTrue(out.contains("timed out, retried with same key"));
    assertTrue(out.contains("Writes applied by the tracker: 2"));
  }

  @Test
  void mainWithYesDeletesTheProject() throws Exception {
    String out = MainRunner.runWithInput(ToolPermissionsAgent::main, "y\n");

    assertTrue(out.contains("approved"));
    assertTrue(out.contains("deleted the Q1-launch project"));
  }

  @Test
  void anActionWrittenBeforeAnInventedFinalStillRuns() {
    var tracker = new Tracker(false);
    var policy = policy(tracker, false, new ArrayList<>());
    var calls = new AtomicInteger();
    var agent =
        new ToolPermissionsAgent(
            p ->
                calls.getAndIncrement() == 0
                    ? "ACTION: close_task(T-1)\nRESULT ...\nFINAL: Closed T-1."
                    : "FINAL: done",
            policy);

    String answer = agent.run("close T-1");

    assertEquals("done", answer);
    assertEquals(1, tracker.applied);
  }
}
