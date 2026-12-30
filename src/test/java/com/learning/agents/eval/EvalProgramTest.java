package com.learning.agents.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.learning.agents.capstone.SupportResolver;
import com.learning.agents.eval.EvalProgram.AgentVersion;
import com.learning.agents.eval.EvalProgram.Decision;
import com.learning.agents.eval.EvalProgram.Inputs;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.IntSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.function.ToDoubleFunction;
import java.util.regex.Pattern;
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
    assertEquals("0.89 (107/120)", main.current());
    assertEquals("0.96 (115/120)", main.candidate());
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
    // T-219 asks for more than is left on its order; a smaller amount gets paid.
    Function<String, String> more =
        p ->
            p.startsWith("TASK=EXTRACT [T-219]")
                ? placeholder.apply(p).replace("\"amount_cents\":1500", "\"amount_cents\":500")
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
