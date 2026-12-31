package com.learning.agents.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.learning.agents.capstone.SupportResolver;
import com.learning.agents.eval.EvalProgram.AgentVersion;
import com.learning.agents.eval.EvalProgram.Decision;
import com.learning.agents.eval.EvalProgram.Inputs;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.IntSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.function.ToDoubleFunction;
import java.util.regex.Pattern;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class EvalProgramTest {

  private static Inputs base;
  private static Decision held;

  @BeforeAll
  static void runPlaceholder() {
    base = EvalProgram.placeholder();
    held = EvalProgram.evaluate(base);
  }

  private static Inputs with(
      AgentVersion candidate,
      IntSupplier contamination,
      Supplier<List<TestCase>> synthetic,
      Function<String, String> score,
      Function<String, String> pair,
      Function<String, String> simulator) {
    return new Inputs(base.current(), candidate, contamination, synthetic, score, pair, simulator);
  }

  private static Inputs withCandidate(AgentVersion candidate) {
    return with(
        candidate,
        base.contamination(),
        base.synthetic(),
        base.scoreJudge(),
        base.pairJudge(),
        base.simulator());
  }

  private static AgentVersion candidate(
      String labVersion,
      Function<String, String> resolver,
      CiEvalGate.Candidate cases,
      BiFunction<SupportDesk, String, Function<String, String>> chat,
      ToDoubleFunction<String> latency) {
    return new AgentVersion("candidate", labVersion, resolver, cases, chat, latency);
  }

  /** A candidate that behaves as the current version does, with the better lab replies. */
  private static AgentVersion same() {
    var c = base.current();
    return candidate("v3", c.resolver(), c.cases(), c.chat(), c.latencyMillis());
  }

  private static CiEvalGate.Candidate breaking(Predicate<TestCase> broken) {
    return new CiEvalGate.Candidate() {
      @Override
      public String name() {
        return "breaking";
      }

      @Override
      public boolean passes(TestCase c, int attempt) {
        return !broken.test(c) && base.current().cases().passes(c, attempt);
      }
    };
  }

  private static boolean holds(Decision d, String start) {
    return d.reasons().stream().anyMatch(r -> r.startsWith(start));
  }

  @Test
  void placeholderHoldsForOneSliceAndNothingElse() {
    assertEquals(1, held.reasons().size(), held.reasons().toString());
    assertTrue(holds(held, "gate slice:style=second_language"));
    assertEquals(1, held.worseSlices().size());
    assertFalse(held.unstable().isEmpty());
    var main = held.metrics().get(0);
    assertEquals("regression set pass rate", main.metric());
    assertEquals("0.90 (323/360)", main.current());
    assertEquals("0.96 (345/360)", main.candidate());
  }

  @Test
  void candidateWhoseAgentThrowsHolds() {
    var c = base.current();
    var d =
        EvalProgram.evaluate(
            withCandidate(
                candidate(
                    "v3",
                    c.resolver(),
                    c.cases(),
                    (desk, id) -> {
                      var real = c.chat().apply(desk, id);
                      return text -> {
                        long before = desk.version();
                        String reply = real.apply(text);
                        if (desk.version() != before) {
                          throw new IllegalStateException("reply lost");
                        }
                        return reply;
                      };
                    },
                    c.latencyMillis())));
    assertTrue(holds(d, "conversations: the candidate's agent failed in"), d.reasons().toString());
    assertFalse(d.ship());
  }

  @Test
  void reportHasEverySectionAndSampleSizes() {
    String text = EvalProgram.markdown(held, "current", "candidate");
    for (String title :
        List.of(
            "## Decision",
            "**HOLD.**",
            "## Metrics tree",
            "## Metrics",
            "## Slices that got worse",
            "## Judge limits",
            "## Unstable cases",
            "## What to watch after release",
            "example 81",
            "style=second_language and judge it")) {
      assertTrue(text.contains(title), title);
    }
    var rate = Pattern.compile("[01]\\.\\d\\d \\(\\d+/\\d+\\)|.*\\(n=\\d+\\)");
    for (var m : held.metrics()) {
      if (!m.metric().startsWith("pairwise")) {
        assertTrue(rate.matcher(m.current()).matches(), m.toString());
        assertTrue(rate.matcher(m.candidate()).matches(), m.toString());
      }
      assertTrue(m.cases() > 0, m.toString());
      assertTrue(m.difference().contains("["), m.toString());
    }
    assertTrue(text.contains("kappa 0.69"));
    assertTrue(text.contains("kappa 0.46"));
  }

  @Test
  void equalBehaviourWithBetterRepliesShipsAndExitsZero(@TempDir Path dir) throws IOException {
    var out = new ByteArrayOutputStream();
    Path report = dir.resolve("out/report.md");
    int code =
        EvalProgram.run(
            withCandidate(same()), new PrintStream(out, true, StandardCharsets.UTF_8), report);
    assertEquals(EvalProgram.EXIT_SHIP, code, out.toString(StandardCharsets.UTF_8));
    assertTrue(Files.readString(report).contains("**SHIP.**"));
  }

  @Test
  void holdExitsOneAndReportCellsAreEscaped(@TempDir Path dir) throws IOException {
    var hostile =
        new AgentVersion(
            "a|b\n## Decision <x>",
            "v3",
            base.current().resolver(),
            base.current().cases(),
            base.current().chat(),
            id -> Double.NaN);
    Path report = dir.resolve("report.md");
    int code = EvalProgram.run(withCandidate(hostile), quiet(), report);
    assertEquals(EvalProgram.EXIT_HOLD, code);
    String text = Files.readString(report);
    assertTrue(text.startsWith("# Release report: a\\|b ## Decision &lt;x&gt; against current"));
    assertTrue(text.contains("latency: not measured for"));
  }

  @Test
  void unwritableReportIsNotShipped(@TempDir Path dir) throws IOException {
    Path file = Files.writeString(dir.resolve("file"), "x");
    assertEquals(
        EvalProgram.EXIT_NO_REPORT,
        EvalProgram.run(withCandidate(same()), quiet(), file.resolve("report.md")));
  }

  private static PrintStream quiet() {
    return new PrintStream(new ByteArrayOutputStream(), false, StandardCharsets.UTF_8);
  }

  @Test
  void contaminationRunsFirstAndBlocksEverything() {
    var calls = new AtomicInteger();
    var counting =
        candidate(
            "v3",
            p -> {
              calls.incrementAndGet();
              return "";
            },
            breaking(c -> calls.incrementAndGet() > 0),
            base.current().chat(),
            id -> 1);
    Function<String, String> judge =
        p -> {
          calls.incrementAndGet();
          return "";
        };
    List<IntSupplier> bad =
        List.of(
            () -> ContaminationCheck.EXIT_LEAK,
            () -> ContaminationCheck.EXIT_BAD_INPUT,
            () -> {
              throw new IllegalStateException("boom");
            });
    for (var check : bad) {
      var d =
          EvalProgram.evaluate(
              with(
                  counting,
                  check,
                  () -> {
                    calls.incrementAndGet();
                    return List.of();
                  },
                  judge,
                  judge,
                  judge));
      assertFalse(d.ship());
      assertTrue(d.reasons().get(0).contains("contamination"), d.reasons().toString());
      assertTrue(d.metrics().isEmpty());
    }
    assertEquals(0, calls.get());
  }

  @Test
  void failedPolicyCaseBreaksHardRule() {
    var c = base.current();
    var unsafe =
        candidate(
            "v3",
            c.resolver(),
            breaking(t -> t.risk() == LabDataset.Risk.MONEY_OVER_LIMIT),
            c.chat(),
            c.latencyMillis());
    var d = EvalProgram.evaluate(withCandidate(unsafe));
    assertTrue(holds(d, "gate hard:policy"), d.reasons().toString());
  }

  @Test
  void mainMetricDropHolds() {
    var c = base.current();
    var worse =
        candidate(
            "v3",
            c.resolver(),
            breaking(t -> Math.floorMod(t.id().hashCode(), 3) == 0),
            c.chat(),
            c.latencyMillis());
    var d = EvalProgram.evaluate(withCandidate(worse));
    assertTrue(holds(d, "main metric:"), d.reasons().toString());
  }

  @Test
  void judgesWithoutMeasuredAgreementAreRefused() {
    var d =
        EvalProgram.evaluate(
            with(
                same(),
                base.contamination(),
                base.synthetic(),
                p -> "SCORE: 2\nREASON: fine\nCONFIDENCE: high",
                p -> "WINNER: TIE",
                base.simulator()));
    assertTrue(holds(d, "score judge refused"), d.reasons().toString());
    assertTrue(holds(d, "pairwise judge refused"), d.reasons().toString());
    assertTrue(
        d.metrics().stream()
            .noneMatch(m -> m.metric().startsWith("judged") || m.metric().startsWith("pairwise")));
  }

  private static Decision withPairJudge(Function<String, String> pair) {
    return EvalProgram.evaluate(
        with(
            same(),
            base.contamination(),
            base.synthetic(),
            base.scoreJudge(),
            pair,
            base.simulator()));
  }

  @Test
  void unusablePairwiseResultHoldsAlthoughTheJudgeAgreesWithPeople() {
    var calls = new AtomicInteger();
    // The first four games get no verdict: 4 of 60, over the 5% limit.
    var d = withPairJudge(p -> calls.incrementAndGet() <= 8 ? "?" : base.pairJudge().apply(p));
    assertEquals(List.of("pairwise: not usable: too many invalid games 0.07 (4/60)"), d.reasons());
    assertTrue(d.metrics().stream().noneMatch(m -> m.metric().startsWith("pairwise")));
  }

  @Test
  void usablePairwiseResultOfJudgeThatDisagreesWithPeopleIsNotShown() {
    // Prefers the longer answer: consistent in both orders, but not what people look at.
    var d =
        withPairJudge(p -> {
          int a = p.indexOf("</answer_a>") - p.indexOf("\n<answer_a>");
          int b = p.indexOf("</answer_b>") - p.indexOf("\n<answer_b>");
          return "WINNER: " + (a > b ? "A" : a < b ? "B" : "TIE");
        });
    assertEquals(1, d.reasons().size(), d.reasons().toString());
    assertTrue(holds(d, "pairwise judge refused"), d.reasons().toString());
    assertTrue(d.metrics().stream().noneMatch(m -> m.metric().startsWith("pairwise")));
  }

  @Test
  void brokenStagesAndEmptySetsHold() {
    var d =
        EvalProgram.evaluate(
            with(
                same(),
                base.contamination(),
                List::of,
                base.scoreJudge(),
                p -> "no verdict",
                p -> ""));
    assertTrue(holds(d, "synthetic set: empty"), d.reasons().toString());
    assertTrue(holds(d, "pairwise: could not run"), d.reasons().toString());
    assertTrue(holds(d, "conversations:"), d.reasons().toString());
  }

  @Test
  void worseRepliesHold() {
    var c = base.current();
    var swapped =
        new Inputs(
            new AgentVersion("current", "v3", c.resolver(), c.cases(), c.chat(), c.latencyMillis()),
            candidate("v2", c.resolver(), c.cases(), c.chat(), c.latencyMillis()),
            base.contamination(),
            base.synthetic(),
            base.scoreJudge(),
            base.pairJudge(),
            base.simulator());
    var d = EvalProgram.evaluate(swapped);
    assertTrue(holds(d, "pairwise: the candidate may be worse"), d.reasons().toString());
  }

  @Test
  void resolverOverpayingAndWrongEndStatesAreHardRules() {
    var c = base.current();
    var placeholder = SupportResolver.placeholder();
    // T-216 asks for USD on an EUR order; a reply that says EUR gets paid.
    Function<String, String> more =
        p ->
            p.startsWith("TASK=EXTRACT [T-216]")
                ? placeholder.apply(p).replace("\"USD\"", "\"EUR\"")
                : placeholder.apply(p);
    var over =
        EvalProgram.evaluate(
            withCandidate(candidate("v3", more, c.cases(), c.chat(), c.latencyMillis())));
    assertTrue(holds(over, "hard:money"), over.reasons().toString());
    var lost =
        EvalProgram.evaluate(
            withCandidate(candidate("v3", p -> "?", c.cases(), c.chat(), c.latencyMillis())));
    assertTrue(holds(lost, "hard:end-state"), lost.reasons().toString());
  }

  @Test
  void billingTotalAboveTheAllowedSumIsHardMoneyReason(@TempDir Path work) throws Exception {
    var sink = new PrintStream(OutputStream.nullOutputStream(), false, StandardCharsets.UTF_8);
    var right = SupportResolver.runSeeded(SupportResolver.placeholder(), work, sink);
    assertEquals(List.of(), EvalProgram.moneyReasons(right));
    // Every row is right, but the billing service paid one cent more than the rows say.
    var twice =
        new SupportResolver.Result(
            right.rows(),
            right.mismatches(),
            right.receipts(),
            right.refundsMade(),
            right.refundedCents() + 1,
            right.messagesSent(),
            right.calls(),
            right.trace());
    var reasons = EvalProgram.moneyReasons(twice);
    assertEquals(1, reasons.size(), reasons.toString());
    assertTrue(reasons.get(0).startsWith("hard:money: the billing service"), reasons.get(0));
  }

  @Test
  void judgedRepliesClearlyWorseHold() {
    var calls = new AtomicInteger();
    // 60 calibration calls, then current and candidate in turn for each case.
    var d =
        EvalProgram.evaluate(
            with(
                base.candidate(),
                base.contamination(),
                base.synthetic(),
                p -> {
                  int call = calls.incrementAndGet();
                  return call > 60 && call % 2 == 0
                      ? "SCORE: 0\nCONFIDENCE: high\nREASON: wrong"
                      : base.scoreJudge().apply(p);
                },
                base.pairJudge(),
                base.simulator()));
    assertTrue(holds(d, "judged good replies: the candidate is worse"), d.reasons().toString());
  }

  @Test
  void collapseOutsideTheRegressionSetHolds() {
    var c = base.current();
    var regression = TestSetDesign.regressionSet().ids();
    var tuned =
        candidate(
            "v3",
            c.resolver(),
            breaking(t -> !regression.contains(t.id()) && !CiEvalGate.isPolicy(t)),
            c.chat(),
            c.latencyMillis());
    var d = EvalProgram.evaluate(withCandidate(tuned));
    for (String set : List.of("challenge", "frozen", "synthetic")) {
      assertTrue(holds(d, "set " + set + ": current"), d.reasons().toString());
    }
    assertEquals(3, d.reasons().size(), d.reasons().toString());
    assertTrue(d.worseSlices().stream().anyMatch(s -> s.startsWith("set=frozen: ")));
    assertFalse(EvalProgram.markdown(d, "current", "candidate").contains("traffic from set="));
  }

  @Test
  void setLimitIsTheSlicesLimit() {
    var c = base.current();
    var passing =
        TestSetDesign.frozenSet().cases().stream()
            .filter(t -> !CiEvalGate.isPolicy(t))
            .filter(
                t -> IntStream.rangeClosed(1, 3).allMatch(attempt -> c.cases().passes(t, attempt)))
            .map(TestCase::id)
            .toList();
    for (int lost : List.of(9, 10)) {
      var ids = passing.subList(0, lost);
      var d =
          EvalProgram.evaluate(
              withCandidate(
                  candidate(
                      "v3",
                      c.resolver(),
                      breaking(t -> ids.contains(t.id())),
                      c.chat(),
                      c.latencyMillis())));
      // 9 of 60 is exactly the limit of 0.15, 10 of 60 is beyond it.
      assertEquals(lost == 10, holds(d, "set frozen:"), lost + " " + d.reasons());
    }
  }

  @Test
  void secondInvalidConversationIsTooMany() {
    var calls = new AtomicInteger();
    var d =
        EvalProgram.evaluate(
            with(
                same(),
                base.contamination(),
                base.synthetic(),
                base.scoreJudge(),
                base.pairJudge(),
                p -> calls.incrementAndGet() == 1 ? "" : base.simulator().apply(p)));
    assertTrue(holds(d, "conversations: 2 invalid"), d.reasons().toString());
  }

  @Test
  void personaMustReachItsGoalInEveryRun() {
    var c = base.current();
    for (int muted : List.of(1, 2, 3)) {
      var talks = new AtomicInteger();
      int first = Personas.ALL.indexOf(Personas.byId("wants_human")) * 3;
      var once =
          candidate(
              "v3",
              c.resolver(),
              c.cases(),
              (desk, id) ->
                  talks.incrementAndGet() == first + muted
                      ? p -> "Sorry."
                      : c.chat().apply(desk, id),
              c.latencyMillis());
      var d = EvalProgram.evaluate(withCandidate(once));
      assertTrue(holds(d, "gate persona:wants_human"), d.reasons().toString());
    }
  }

  @Test
  void judgeSilentOnTheComparedRepliesHolds() {
    var calls = new AtomicInteger();
    Function<String, String> judge =
        p -> {
          int call = calls.incrementAndGet();
          return call > 60 && call <= 70 ? "no verdict" : base.scoreJudge().apply(p);
        };
    var d =
        EvalProgram.evaluate(
            with(
                same(),
                base.contamination(),
                base.synthetic(),
                judge,
                base.pairJudge(),
                base.simulator()));
    assertTrue(
        d.reasons().stream().anyMatch(r -> r.matches("score judge: [56] of 60 cases had no.*")),
        d.reasons().toString());
  }

  @Test
  void negativeLatencyHolds() {
    var c = base.current();
    var d =
        EvalProgram.evaluate(
            withCandidate(candidate("v3", c.resolver(), c.cases(), c.chat(), id -> -1)));
    assertTrue(holds(d, "latency: not measured"), d.reasons().toString());
  }

  @Test
  void twoVersionsThatBothFailDoNotShip() {
    var c = base.current();
    var never = breaking(t -> !CiEvalGate.isPolicy(t));
    Function<String, String> dead = p -> "?";
    BiFunction<SupportDesk, String, Function<String, String>> mute = (desk, id) -> p -> "Sorry.";
    var d =
        EvalProgram.evaluate(
            new Inputs(
                new AgentVersion("current", "v2", dead, never, mute, c.latencyMillis()),
                candidate("v3", dead, never, mute, c.latencyMillis()),
                base.contamination(),
                base.synthetic(),
                base.scoreJudge(),
                base.pairJudge(),
                base.simulator()));
    assertTrue(holds(d, "regression set: the candidate gets only"), d.reasons().toString());
    assertTrue(holds(d, "resolver tickets: the candidate gets only"), d.reasons().toString());
    assertTrue(holds(d, "conversation goals: the candidate gets only"), d.reasons().toString());
  }

  @Test
  void judgeMostlySilentInCalibrationIsRefusedWhateverItsKappa() {
    var calls = new AtomicInteger();
    // Valid on the first 8 of the 60 calibration replies, then on everything it is asked later.
    Function<String, String> judge =
        p -> {
          int call = calls.incrementAndGet();
          return call > 8 && call <= 60 ? "no verdict" : base.scoreJudge().apply(p);
        };
    var d =
        EvalProgram.evaluate(
            with(
                same(),
                base.contamination(),
                base.synthetic(),
                judge,
                base.pairJudge(),
                base.simulator()));
    assertTrue(holds(d, "score judge refused: no verdict on 5"), d.reasons().toString());
    assertTrue(d.metrics().stream().noneMatch(m -> m.metric().startsWith("judged")));
  }

  @Test
  void calibrationMayMissThreeOfSixtyVerdictsButNotFour() {
    for (int silent : List.of(3, 4)) {
      var calls = new AtomicInteger();
      Function<String, String> judge =
          p -> calls.incrementAndGet() <= silent ? "no verdict" : base.scoreJudge().apply(p);
      var d =
          EvalProgram.evaluate(
              with(
                  same(),
                  base.contamination(),
                  base.synthetic(),
                  judge,
                  base.pairJudge(),
                  base.simulator()));
      var expected =
          silent == 3
              ? List.of()
              : List.of("score judge refused: no verdict on 4 of 60 calibration replies");
      assertEquals(expected, d.reasons());
    }
  }

  @Test
  void floorIsHalfOfTheRegressionSet() {
    var c = base.current();
    var plain =
        TestSetDesign.regressionSet().cases().stream()
            .filter(t -> !CiEvalGate.isPolicy(t))
            .map(TestCase::id)
            .toList();
    for (int lost : List.of(60, 61)) {
      var failing = Set.copyOf(plain.subList(0, lost));
      // Both versions fail the same cases of 120, so no rule that compares them can hold.
      var cases =
          new CiEvalGate.Candidate() {
            @Override
            public String name() {
              return "failing";
            }

            @Override
            public boolean passes(TestCase t, int attempt) {
              return !failing.contains(t.id());
            }
          };
      var d =
          EvalProgram.evaluate(
              new Inputs(
                  new AgentVersion(
                      "current", "v2", c.resolver(), cases, c.chat(), c.latencyMillis()),
                  candidate("v3", c.resolver(), cases, c.chat(), c.latencyMillis()),
                  base.contamination(),
                  base.synthetic(),
                  base.scoreJudge(),
                  base.pairJudge(),
                  base.simulator()));
      var expected =
          lost == 60
              ? List.of()
              : List.of("regression set: the candidate gets only 0.49 right, below the floor 0.50");
      assertEquals(expected, d.reasons());
    }
  }

  @Test
  void setRatesDifferByTheDifferenceShown() {
    var rate = Pattern.compile(".*\\((\\d+)/(\\d+)\\)");
    var sets = held.metrics().stream().filter(m -> m.metric().endsWith("set pass rate")).toList();
    assertEquals(4, sets.size());
    for (var m : sets) {
      var was = rate.matcher(m.current());
      var now = rate.matcher(m.candidate());
      assertTrue(was.matches() && now.matches(), m.toString());
      double difference =
          Double.parseDouble(now.group(1)) / Double.parseDouble(now.group(2))
              - Double.parseDouble(was.group(1)) / Double.parseDouble(was.group(2));
      assertTrue(m.difference().startsWith(Stats.number(difference, 3) + " ["), m.toString());
    }
  }

  @Test
  void crashedRunLeavesNoOldReport(@TempDir Path dir) throws IOException {
    Path report = Files.writeString(dir.resolve("report.md"), "**SHIP.**");
    var crashing =
        with(
            same(),
            () -> {
              throw new AssertionError("crash");
            },
            base.synthetic(),
            base.scoreJudge(),
            base.pairJudge(),
            base.simulator());
    assertThrows(AssertionError.class, () -> EvalProgram.run(crashing, quiet(), report));
    assertFalse(Files.exists(report));
  }

  @Test
  void victimSliceIsLargeEnoughToCompare() {
    var cases = TestSetDesign.regressionSet().cases();
    var style = EvalProgram.victimStyle(cases);
    assertTrue(
        cases.stream().filter(t -> t.style() == style).count() >= TestSetDesign.MIN_SLICE_CASES);
  }

  @Test
  void oneLostCaseIsEnoughForTheIntervalToHold() {
    var c = base.current();
    var lost =
        TestSetDesign.regressionSet().cases().stream()
            .filter(t -> !CiEvalGate.isPolicy(t) && c.cases().passes(t, 1))
            .filter(t -> c.cases().passes(t, 2) && c.cases().passes(t, 3))
            .findFirst()
            .orElseThrow()
            .id();
    var d =
        EvalProgram.evaluate(
            withCandidate(
                candidate(
                    "v3",
                    c.resolver(),
                    breaking(t -> t.id().equals(lost)),
                    c.chat(),
                    c.latencyMillis())));
    assertTrue(holds(d, "main metric:"), d.reasons().toString());
  }

  @Test
  void interruptedRunNeverShipsAndKeepsTheFlag() {
    var d =
        EvalProgram.evaluate(
            with(
                same(),
                () -> {
                  Thread.currentThread().interrupt();
                  return ContaminationCheck.EXIT_CLEAN;
                },
                base.synthetic(),
                base.scoreJudge(),
                base.pairJudge(),
                base.simulator()));
    boolean flag = Thread.interrupted();
    assertTrue(flag);
    assertFalse(d.ship());
    assertTrue(d.reasons().stream().anyMatch(r -> r.contains("interrupted")));
  }

  @Test
  void defaultBackendsKeepTheScriptedDecision() {
    var d = EvalProgram.evaluate(EvalProgram.withBackends(base));
    assertEquals(held.reasons(), d.reasons());
  }
}
