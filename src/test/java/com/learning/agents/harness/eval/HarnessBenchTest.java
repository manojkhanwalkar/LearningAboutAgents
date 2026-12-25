package com.learning.agents.harness.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.learning.agents.MainRunner;
import com.learning.agents.harness.core.Hook;
import com.learning.agents.harness.core.HookedLoop;
import com.learning.agents.harness.core.Tool;
import com.learning.agents.harness.core.ToolRegistry;
import com.learning.agents.harness.eval.BenchResults.RunResult;
import com.learning.agents.harness.eval.BenchResults.Status;
import com.learning.agents.harness.eval.HarnessBench.Config;
import com.learning.agents.harness.eval.HarnessBench.Feature;
import com.learning.agents.harness.eval.HarnessBench.ModelFactory;
import com.learning.agents.harness.eval.HarnessBench.Plan;
import com.learning.agents.harness.eval.HarnessBench.Report;
import com.learning.agents.llm.ScriptedLlm;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class HarnessBenchTest {

  private static final ModelFactory SCRIPTED =
      (env, seed, trial, config) ->
          BenchModel.create(env.name(), env.script().get(), seed, trial, config);

  private static Plan plan(int trials, int maxCalls, int maxRuns, Duration timeout) {
    return new Plan(
        HarnessBench.standardConfigs(),
        HarnessBench.standardEnvironments(),
        List.of(11L, 12L),
        trials,
        maxCalls,
        maxRuns,
        timeout);
  }

  private static Report scripted(int maxCalls, int maxRuns) {
    return HarnessBench.run(
        plan(2, maxCalls, maxRuns, Duration.ofSeconds(60)), SCRIPTED, null, System::nanoTime);
  }

  @Test
  void theCountersAddUp() {
    var results = scripted(4, 16).results();

    assertEquals(5 * 3 * 2 * 2, results.runs().size());
    int runs = 0;
    int successes = 0;
    for (Config c : results.configs()) {
      var s = results.summary(c.name());
      assertEquals(3 * 2 * 2, s.runs());
      assertEquals(6, s.tasks());
      assertTrue(s.tasksAll() <= s.tasksAny() && s.tasksAny() <= s.tasks());
      assertTrue(s.successes() >= s.tasksAny());
      runs += s.runs();
      successes += s.successes();
    }
    assertEquals(results.runs().size(), runs);
    assertEquals(results.runs().stream().filter(RunResult::success).count(), successes);
  }

  @Test
  void parallelRunsGiveTheSameResultsAsSerialRun() {
    var parallel = scripted(4, 16).results();
    var serial = scripted(1, 1).results();

    assertEquals(serial, parallel);
    assertEquals(parallel, scripted(3, 5).results());
  }

  @Test
  void runSucceedsExactlyWhenTheScriptedModelIsDrawnCapable() {
    for (RunResult r : scripted(4, 16).results().runs()) {
      var features =
          HarnessBench.standardConfigs().stream()
              .filter(c -> c.name().equals(r.config()))
              .findFirst()
              .orElseThrow()
              .features();
      boolean capable =
          BenchModel.draw(r.environment(), r.seed(), r.trial()) < BenchModel.successRate(features);

      assertEquals(Status.OK, r.status());
      assertEquals(capable, r.success(), r.config() + " " + r.task() + " trial " + r.trial());
      assertEquals(0, r.toolErrors(), r.config() + " " + r.task());
      if (r.config().equals("base") && !capable) {
        assertEquals(1, r.toolRuns(), "gives up after its first tool call: " + r.task());
      }
    }
  }

  @Test
  void moreFeaturesSucceedOnSupersetOfTheRuns() {
    var results = scripted(4, 16).results();
    int base = results.summary("base").successes();
    int all = results.summary("all").successes();

    assertTrue(all >= results.summary("+verify").successes());
    assertTrue(results.summary("+verify").successes() >= base);
    assertTrue(all > base);
  }

  @Test
  void blockedFinishIsFollowedByValidCheckSoNoRunIsReleasedUnchecked() {
    var results = scripted(4, 16).results();

    for (String config : List.of("+verify", "all")) {
      for (RunResult r : results.runs()) {
        if (r.config().equals(config)) {
          assertEquals("FINAL_ANSWER", r.stop(), config + " " + r.task() + " trial " + r.trial());
        }
      }
    }
  }

  @Test
  void theDrawIsFixedPerRunAndTheRateIsCapped() {
    assertEquals(BenchModel.draw("bug-fix", 11, 2), BenchModel.draw("bug-fix", 11, 2), 0.0);
    assertTrue(BenchModel.draw("bug-fix", 11, 2) != BenchModel.draw("bug-fix", 11, 3));
    for (int t = 0; t < 50; t++) {
      double d = BenchModel.draw("scheduling", 14, t);
      assertTrue(d >= 0.0 && d < 1.0);
    }
    assertEquals(0.40, BenchModel.successRate(Set.of()), 1e-12);
    assertEquals(0.85, BenchModel.successRate(Set.of(Feature.values())), 1e-12);
    assertEquals(0.50, BenchModel.successRate(Set.of(Feature.SHAPING)), 1e-12);
  }

  @Test
  void throwingRunIsFailureAndTheOthersAreKept() {
    ModelFactory flaky =
        (env, seed, trial, config) -> {
          if (env.name().equals("scheduling") && seed == 11 && trial == 0) {
            return prompt -> {
              throw new IllegalStateException("model down");
            };
          }
          return SCRIPTED.create(env, seed, trial, config);
        };

    var results =
        HarnessBench.run(plan(2, 4, 16, Duration.ofSeconds(60)), flaky, null, System::nanoTime)
            .results();

    var failed = results.runs().stream().filter(r -> r.status() != Status.OK).toList();
    assertEquals(5, failed.size(), "one per configuration");
    assertTrue(failed.stream().allMatch(r -> r.status() == Status.FAILED && !r.success()));
    assertTrue(failed.stream().allMatch(r -> r.stop().equals("IllegalStateException")));
    assertEquals(60, results.runs().size());
    assertEquals(55, results.runs().stream().filter(r -> r.status() == Status.OK).count());
    assertEquals(
        5,
        results.summary("base").failedRuns()
            + results.summary("all").failedRuns()
            + results.summary("+todo").failedRuns()
            + results.summary("+verify").failedRuns()
            + results.summary("+shaping").failedRuns());
    String table = HarnessBench.format(results, 0);
    assertTrue(table.contains("FAILED RUN base scheduling/11 trial 0: FAILED"), table);
    assertTrue(table.contains("runs that failed or timed out: 5"), table);
  }

  @Test
  void runThatTimesOutIsCancelledCountedAsFailureAndTheOthersFinish() {
    var never = new CountDownLatch(1);
    ModelFactory stuck =
        (env, seed, trial, config) -> {
          if (env.name().equals("bug-fix") && seed == 12 && trial == 1) {
            return prompt -> {
              try {
                never.await();
              } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("cancelled");
              }
              return "FINAL: x";
            };
          }
          return SCRIPTED.create(env, seed, trial, config);
        };

    var results =
        HarnessBench.run(plan(2, 16, 16, Duration.ofSeconds(3)), stuck, null, System::nanoTime)
            .results();

    var timedOut = results.runs().stream().filter(r -> r.status() == Status.TIMED_OUT).toList();
    assertEquals(5, timedOut.size());
    assertTrue(timedOut.stream().noneMatch(RunResult::success));
    assertTrue(timedOut.stream().allMatch(r -> r.stop().equals("TIMED_OUT")));
    assertEquals(55, results.runs().stream().filter(r -> r.status() == Status.OK).count());
  }

  @Test
  void runThatIgnoresTheInterruptIsAbandonedAndDoesNotHangTheBench() {
    var release = new CountDownLatch(1);
    ModelFactory deaf =
        (env, seed, trial, config) -> {
          if (trial == 0) {
            return prompt -> {
              while (true) {
                try {
                  if (release.await(1, TimeUnit.DAYS)) {
                    return "FINAL: late";
                  }
                } catch (InterruptedException e) {
                  Thread.onSpinWait(); // a call that ignores the interrupt
                }
              }
            };
          }
          return SCRIPTED.create(env, seed, trial, config);
        };
    var plan =
        new Plan(
            List.of(new Config("base", Set.of())),
            List.of(HarnessBench.standardEnvironments().get(2)),
            List.of(11L),
            2,
            4,
            4,
            Duration.ofMillis(300));

    try {
      var results =
          assertTimeoutPreemptively(
              Duration.ofSeconds(20),
              () -> HarnessBench.run(plan, deaf, null, System::nanoTime).results());

      assertEquals(Status.TIMED_OUT, results.runs().get(0).status());
      assertEquals(Status.OK, results.runs().get(1).status());
    } finally {
      release.countDown();
    }
  }

  @Test
  void interruptedBenchCountsEveryRunAsFailureAndLeavesTheFlagSet() throws Exception {
    var started = new CountDownLatch(1);
    var never = new CountDownLatch(1);
    ModelFactory blocking =
        (env, seed, trial, config) ->
            prompt -> {
              started.countDown();
              try {
                never.await();
              } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("cancelled");
              }
              return "FINAL: x";
            };
    var plan =
        new Plan(
            List.of(new Config("base", Set.of())),
            List.of(HarnessBench.standardEnvironments().get(2)),
            List.of(11L),
            3,
            1,
            1,
            Duration.ofSeconds(60));
    Thread caller = Thread.currentThread();
    var interrupter =
        Thread.ofVirtual()
            .start(
                () -> {
                  try {
                    started.await();
                  } catch (InterruptedException e) {
                    return;
                  }
                  caller.interrupt();
                });

    BenchResults results;
    try {
      results = HarnessBench.run(plan, blocking, null, System::nanoTime).results();
      assertTrue(Thread.currentThread().isInterrupted(), "the flag stays set");
    } finally {
      Thread.interrupted();
      interrupter.join();
    }

    assertEquals(plan.runCount(), results.runs().size(), "no run is dropped");
    for (RunResult r : results.runs()) {
      assertEquals(Status.FAILED, r.status());
      assertEquals("interrupted", r.stop());
    }
    assertEquals(List.of(0, 1, 2), results.runs().stream().map(RunResult::trial).toList());
  }

  @Test
  void theCapOnConcurrentModelCallsIsRespected() {
    for (int cap : new int[] {1, 3}) {
      var inFlight = new AtomicInteger();
      var peak = new AtomicInteger();
      ModelFactory counting =
          (env, seed, trial, config) -> {
            Function<String, String> inner = SCRIPTED.create(env, seed, trial, config);
            return prompt -> {
              int now = inFlight.incrementAndGet();
              peak.accumulateAndGet(now, Math::max);
              for (int i = 0; i < 200; i++) {
                Thread.onSpinWait();
              }
              try {
                return inner.apply(prompt);
              } finally {
                inFlight.decrementAndGet();
              }
            };
          };

      HarnessBench.run(plan(2, cap, 16, Duration.ofSeconds(60)), counting, null, System::nanoTime);

      assertTrue(peak.get() >= 1);
      assertTrue(peak.get() <= cap, "peak " + peak.get() + " with cap " + cap);
      assertEquals(0, inFlight.get());
    }
  }

  @Test
  void tracePerRunHoldsOnlyEventsAndSizes(@TempDir Path dir) throws IOException {
    Path traces = dir.resolve("traces");
    var report =
        HarnessBench.run(
            plan(1, 4, 16, Duration.ofSeconds(60)), SCRIPTED, traces, System::nanoTime);

    assertEquals(0, report.traceFailures());
    try (var files = Files.list(traces)) {
      var names = files.map(p -> p.getFileName().toString()).sorted().toList();
      assertEquals(report.results().runs().size(), names.size());
      assertTrue(names.contains("run-0000-base-bug-fix-s11-t0.jsonl"), names.toString());
      assertTrue(names.stream().anyMatch(n -> n.contains("-_shaping-")), names.toString());
      assertTrue(
          names.stream()
              .allMatch(n -> n.matches("run-\\d{4}-[A-Za-z0-9_-]+-[a-z-]+-s\\d+-t\\d\\.jsonl")));
    }
    String all = Files.readString(traces.resolve("run-0000-base-bug-fix-s11-t0.jsonl"));
    var lines = all.lines().toList();
    assertTrue(lines.get(0).contains("\"kind\":\"TURN_STARTED\""), all);
    assertTrue(lines.get(lines.size() - 1).contains("\"kind\":\"STOPPED\""), all);
    assertTrue(lines.stream().allMatch(l -> l.startsWith("{\"seq\":")), all);
    assertFalse(all.contains("task"), "no text of the task");
  }

  @Test
  void theTodoAndVerifyFeaturesReallyRun(@TempDir Path dir) throws IOException {
    var configs = HarnessBench.standardConfigs();
    var one =
        new Plan(
            configs,
            List.of(HarnessBench.standardEnvironments().get(2)),
            List.of(11L),
            4,
            4,
            16,
            Duration.ofSeconds(60));
    var results = HarnessBench.run(one, SCRIPTED, dir, System::nanoTime).results();
    var base = results.summary("base");
    var todo = results.summary("+todo");
    assertEquals(base.runs(), todo.runs());
    assertEquals(base.turns() + base.runs(), todo.turns(), "the plan costs one turn per run");
    assertEquals(0, results.summary("all").toolErrors());
    long todoCalls = 0;
    long allCalls = 0;
    try (var files = Files.list(dir)) {
      for (Path f : files.toList()) {
        String name = f.getFileName().toString();
        long calls = Files.readString(f).lines().filter(l -> l.contains("\"todo_write\"")).count();
        todoCalls += name.contains("-_todo-") ? calls : 0;
        allCalls += name.contains("-all-") ? calls : 0;
        if (name.contains("-base-") || name.contains("-_verify-")) {
          assertEquals(0, calls, name);
        }
      }
    }
    assertEquals(0, todoCalls, "TodoLoop's built-in todo_write is not a registry tool");
    assertEquals(4 * 2, allCalls, "one todo_write per run, a call and a return line");
  }

  @Test
  void traceThatCannotBeWrittenIsCountedAndTheResultsSurvive(@TempDir Path dir) throws IOException {
    Path blocker = dir.resolve("not-a-directory");
    Files.writeString(blocker, "x");

    var report =
        HarnessBench.run(
            plan(1, 4, 16, Duration.ofSeconds(60)), SCRIPTED, blocker, System::nanoTime);

    assertEquals(report.results().runs().size(), report.traceFailures());
    assertEquals(30, report.results().runs().size());
  }

  @Test
  void configurationNamesAreCheckedAndFileNamesSanitized() {
    assertThrows(IllegalArgumentException.class, () -> new Config("../evil", Set.of()));
    assertThrows(IllegalArgumentException.class, () -> new Config("", Set.of()));
    assertThrows(IllegalArgumentException.class, () -> new Config("a b", Set.of()));
    assertThrows(IllegalArgumentException.class, () -> new Config("x".repeat(25), Set.of()));
    assertThrows(IllegalArgumentException.class, () -> new Config(null, Set.of()));
    assertEquals("_a_b", new Config("+a.b", Set.of()).fileSafeName());
  }

  @Test
  void traceNameCannotLeaveItsDirectory(@TempDir Path dir) throws IOException {
    var env = new HarnessBench.EnvSpec("../../etc", BugFixEnvironment::new, () -> p -> "");
    var spec = new HarnessBench.Spec(7, new Config("base", Set.of()), env, 1, 0);

    Path file = HarnessBench.writeTrace(dir, spec, List.of());

    assertEquals(dir.toAbsolutePath().normalize(), file.getParent());
    assertEquals("run-0007-base-______etc-s1-t0.jsonl", file.getFileName().toString());
  }

  @Test
  void thePlanRejectsEmptyOrNonPositiveSettings() {
    var configs = HarnessBench.standardConfigs();
    var envs = HarnessBench.standardEnvironments();
    var ok = Duration.ofSeconds(1);

    assertThrows(
        IllegalArgumentException.class, () -> new Plan(List.of(), envs, List.of(1L), 1, 1, 1, ok));
    assertThrows(
        IllegalArgumentException.class,
        () -> new Plan(configs, List.of(), List.of(1L), 1, 1, 1, ok));
    assertThrows(
        IllegalArgumentException.class, () -> new Plan(configs, envs, List.of(), 1, 1, 1, ok));
    assertThrows(
        IllegalArgumentException.class, () -> new Plan(configs, envs, List.of(1L), 0, 1, 1, ok));
    assertThrows(
        IllegalArgumentException.class, () -> new Plan(configs, envs, List.of(1L), 1, 0, 1, ok));
    assertThrows(
        IllegalArgumentException.class, () -> new Plan(configs, envs, List.of(1L), 1, 1, 0, ok));
    assertThrows(
        IllegalArgumentException.class,
        () -> new Plan(configs, envs, List.of(1L), 1, 1, 1, Duration.ZERO));
    assertThrows(
        IllegalArgumentException.class,
        () -> new Plan(configs, envs, List.of(1L), 1, 1, 1, Duration.ofSeconds(-1)));
    assertEquals(5 * 3 * 4 * 4, plan(4, 1, 1, ok).runCount() * 2);
  }

  // ---- the comparison and the overlap warning ------------------------------------------------

  private static BenchResults twoConfigs(int baseWins, int otherWins) {
    var runs = new ArrayList<RunResult>();
    for (int i = 0; i < 48; i++) {
      runs.add(BenchResultsTest.run("base", "bug-fix", i / 4, i % 4, i < baseWins));
      runs.add(BenchResultsTest.run("other", "bug-fix", i / 4, i % 4, i < otherWins));
    }
    return new BenchResults(
        1,
        4,
        List.of(),
        List.of(new Config("base", Set.of()), new Config("other", Set.of(Feature.TODO))),
        runs);
  }

  @Test
  void overlappingIntervalsWarnAndNameTheirPair() {
    var results = twoConfigs(24, 25);

    var warnings = HarnessBench.overlapWarnings(results);

    assertEquals(1, warnings.size());
    assertTrue(warnings.get(0).startsWith("WARNING: pass@1 intervals overlap for base ["));
    assertTrue(warnings.get(0).contains(" and other ["), warnings.get(0));
    assertTrue(warnings.get(0).endsWith("not distinguishable"), warnings.get(0));
  }

  @Test
  void separatedIntervalsDoNotWarn() {
    assertEquals(List.of(), HarnessBench.overlapWarnings(twoConfigs(4, 44)));
  }

  @Test
  void theComparisonTableNeverClaimsAnEffectWhenIntervalsOverlap() {
    String close = HarnessBench.format(twoConfigs(24, 25), 0);
    assertTrue(close.contains("25/48 (52%)        +2.1 points"), close);
    assertTrue(close.contains("not distinguishable from base"), close);
    assertFalse(close.contains("do not overlap"), close);

    String far = HarnessBench.format(twoConfigs(4, 44), 2);
    assertTrue(far.contains("+83.3 points"), far);
    assertTrue(far.contains("intervals do not overlap"), far);
    assertFalse(far.contains("WARNING"), far);
    assertTrue(far.contains("traces not written: 2"), far);
    assertTrue(far.contains("2 configurations x 12 tasks x 4 trials = 96 runs"), far);
  }

  // ---- the verify feature ---------------------------------------------------------------------

  private static ToolRegistry changeAndCheck() {
    return ToolRegistry.of(
        List.of(
            new Tool("change", "changes", List.of(), Tool.Tier.WRITE, a -> "changed"),
            new Tool("submit", "submits", List.of(), Tool.Tier.WRITE, a -> "submitted"),
            new Tool("check", "checks", List.of(), Tool.Tier.READ, a -> "checked")));
  }

  private static HookedLoop.Result runVerified(List<String> replies) {
    var registry = changeAndCheck();
    var iterator = replies.iterator();
    return new HookedLoop(
            p -> iterator.hasNext() ? iterator.next() : "FINAL: out of replies",
            registry,
            HarnessBench.verifyHooks(registry),
            e -> {})
        .run("task");
  }

  @Test
  void finishAfterChangeWithoutCheckIsBlockedOnce() {
    var r = runVerified(List.of("TOOL: change {}", "FINAL: done", "TOOL: check {}", "FINAL: done"));

    assertEquals(HookedLoop.Stop.FINAL_ANSWER, r.stop());
    assertEquals(1, r.stopBlocks());
    assertEquals(4, r.turns());
  }

  @Test
  void checkAfterTheChangeAllowsTheFinishAndSubmitIsNotChange() {
    var checked = runVerified(List.of("TOOL: change {}", "TOOL: check {}", "FINAL: done"));
    var submitted =
        runVerified(List.of("TOOL: change {}", "TOOL: check {}", "TOOL: submit {}", "FINAL: done"));
    var untouched = runVerified(List.of("FINAL: nothing to do"));

    for (var r : List.of(checked, submitted, untouched)) {
      assertEquals(HookedLoop.Stop.FINAL_ANSWER, r.stop());
      assertEquals(0, r.stopBlocks());
    }
  }

  @Test
  void secondChangeNeedsFreshCheck() {
    var r =
        runVerified(
            List.of(
                "TOOL: change {}",
                "TOOL: check {}",
                "TOOL: change {}",
                "FINAL: done",
                "TOOL: check {}",
                "FINAL: done"));

    assertEquals(1, r.stopBlocks());
    assertEquals(HookedLoop.Stop.FINAL_ANSWER, r.stop());
  }

  @Test
  void todoWriteIsNotCheckOfTheChange() {
    var registry =
        ToolRegistry.of(
            List.of(
                new Tool("change", "changes", List.of(), Tool.Tier.WRITE, a -> "changed"),
                new Tool("todo_write", "plans", List.of(), Tool.Tier.READ, a -> "planned")));
    var replies =
        List.of("TOOL: change {}", "TOOL: todo_write {}", "FINAL: done", "FINAL: done").iterator();

    var r =
        new HookedLoop(
                p -> replies.next(), registry, HarnessBench.verifyHooks(registry), e -> {})
            .run("task");

    assertEquals(1, r.stopBlocks());
  }

  @Test
  void badTodoPlansUnderAllAreCountedToolErrors() {
    var replies =
        List.of(
            "TOOL: todo_write {\"plan\": \"no status here\"}",
            "TOOL: todo_write {\"plan\": \"someday:read the task\"}",
            "TOOL: todo_write {\"plan\": \"in_progress:one;in_progress:two\"}",
            "TOOL: todo_write {\"plan\": \"in_progress:read the task;pending:make the change\"}",
            "FINAL: I could not finish this task.");
    ModelFactory planner =
        (env, seed, trial, config) -> {
          var next = new AtomicInteger();
          return prompt -> replies.get(Math.min(next.getAndIncrement(), replies.size() - 1));
        };
    var plan =
        new Plan(
            List.of(new Config("all", EnumSet.allOf(Feature.class))),
            List.of(HarnessBench.standardEnvironments().get(2)),
            List.of(11L),
            1,
            1,
            1,
            Duration.ofSeconds(30));

    RunResult r = HarnessBench.run(plan, planner, null, System::nanoTime).results().runs().get(0);

    assertEquals(Status.OK, r.status());
    assertEquals(4, r.toolRuns());
    assertEquals(3, r.toolErrors(), "no colon, unknown status, rejected list");
    assertEquals(5, r.turns());
    assertFalse(r.success());
  }

  @Test
  void failedRunsAreListedUpToTheCapAndAllCounted() {
    var runs = new ArrayList<RunResult>();
    for (int t = 0; t < 8; t++) {
      runs.add(
          new RunResult("base", "bug-fix", 1, t, Status.TIMED_OUT, false, 0, 0, 0, 0, "TIMED_OUT"));
    }
    var results = new BenchResults(1, 8, List.of(1L), List.of(new Config("base", Set.of())), runs);

    String table = HarnessBench.format(results, 0);

    assertEquals(5, table.lines().filter(l -> l.startsWith("FAILED RUN ")).count(), table);
    assertTrue(table.contains("runs that failed or timed out: 8"), table);
    assertFalse(table.contains("traces not written"), table);
  }

  @Test
  void theHooksAreFreshPerCall() {
    var registry = changeAndCheck();
    List<Hook> a = HarnessBench.verifyHooks(registry);
    List<Hook> b = HarnessBench.verifyHooks(registry);
    assertEquals(2, a.size());
    assertNotSame(a.get(0), b.get(0));
  }

  @Test
  void scriptedModelWithNoScriptStillAnswers() {
    var model =
        BenchModel.create(
            "scheduling",
            ScriptedLlm.create().otherwise("FINAL: x"),
            1,
            0,
            new Config("c", Set.of()));
    assertEquals("FINAL: x", model.apply("hello"));
  }

  @Test
  void runThatPassesSomeChecksButNotAllIsNotSuccess() {
    var env = HarnessBench.standardEnvironments().get(1);
    ModelFactory oneRefundOnly =
        (e, seed, trial, c) -> {
          Function<String, String> script = e.script().get();
          return prompt ->
              (prompt.length() - prompt.replace("<result>", "").length()) / "<result>".length() >= 2
                  ? "FINAL: done"
                  : script.apply(prompt);
        };
    var plan =
        new Plan(
            List.of(new Config("base", Set.of())),
            List.of(env),
            List.of(11L),
            2,
            2,
            2,
            Duration.ofSeconds(30));

    var results = HarnessBench.run(plan, oneRefundOnly, null, System::nanoTime).results();

    assertEquals(2, results.runs().size());
    assertTrue(results.runs().stream().noneMatch(RunResult::success));
    assertTrue(results.runs().stream().allMatch(r -> r.status() == Status.OK));
  }

  @Test
  void theOllamaBackendSharesOneModelAcrossRunsWithoutCallingIt() {
    ModelFactory real = HarnessBench.ollamaModels();
    var env = HarnessBench.standardEnvironments().get(0);
    var base = HarnessBench.standardConfigs().get(0);

    assertSame(real.create(env, 11, 0, base), real.create(env, 12, 3, base));
  }

  @Test
  void mainPrintsTheTablesAndWritesTheFiles() throws Exception {
    String out = MainRunner.run(HarnessBench::main);

    assertTrue(out.contains("5 configurations x 12 tasks x 4 trials = 240 runs"), out);
    assertTrue(out.contains("pass^4"), out);
    assertTrue(out.contains("Against base"), out);
    assertTrue(out.contains("runs that failed or timed out: 0"), out);
    var results = BenchResults.read(Path.of("target", "bench", "results.json"));
    assertEquals(240, results.runs().size());
    assertEquals(HarnessBench.SEEDS, results.seeds());
  }
}
