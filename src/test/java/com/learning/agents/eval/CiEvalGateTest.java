package com.learning.agents.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.learning.agents.coding.CodingSeed;
import com.learning.agents.coding.GitRepo;
import com.learning.agents.eval.CiEvalGate.Baseline;
import com.learning.agents.eval.CiEvalGate.Candidate;
import com.learning.agents.eval.CiEvalGate.CaseResult;
import com.learning.agents.eval.CiEvalGate.Check;
import com.learning.agents.eval.CiEvalGate.Result;
import com.learning.agents.eval.CiEvalGate.ScriptedCandidate;
import com.learning.agents.eval.CiEvalGate.Status;
import com.learning.agents.eval.CiEvalGate.Tier;
import com.learning.agents.eval.LabDataset.Risk;
import com.learning.agents.eval.LabDataset.Style;
import com.learning.agents.fakes.CodeHostService;
import com.learning.agents.fakes.ManualClock;
import com.learning.agents.fakes.TokenAuthority;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Predicate;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.w3c.dom.Element;

class CiEvalGateTest {

  private static final Path BASELINE_FILE = Path.of("src/main/resources/eval/ci-baseline.json");
  private static final double SPREAD = 0.15;
  private static final String CTRL1 = Character.toString(1);
  private static final String CTRL2 = Character.toString(0x1F);
  private static final String NEL = Character.toString(0x85);
  private static final String NONCHAR = Character.toString(0xFFFF);
  private static final String LONE = String.valueOf((char) 0xD800);

  @TempDir Path tmp;

  private static final TestSet REGRESSION = TestSetDesign.regressionSet();

  // ---------------------------------------------------------------- helpers

  private static List<String> idsWhere(Predicate<TestCase> where) {
    return REGRESSION.cases().stream().filter(where).map(TestCase::id).sorted().toList();
  }

  private static Baseline allPassBaseline() {
    var outcomes = new TreeMap<String, Boolean>();
    REGRESSION.cases().forEach(c -> outcomes.put(c.id(), true));
    return new Baseline(
        REGRESSION.contentHash(), outcomes, Set.of(), Map.of("polite", true, "terse", false));
  }

  private static List<CaseResult> results(Set<String> failed) {
    var out = new ArrayList<CaseResult>();
    for (var c : REGRESSION.cases()) {
      out.add(new CaseResult("regression", c, failed.contains(c.id()) ? 0 : 1, 1));
    }
    return out;
  }

  private static Result gate(Set<String> failed, double spread, OptionalInt contamination) {
    return CiEvalGate.gate(
        Tier.REGRESSION,
        "t",
        REGRESSION,
        results(failed),
        Map.of(),
        allPassBaseline(),
        spread,
        contamination);
  }

  private static Check check(Result result, String rule) {
    return result.checks().stream()
        .filter(c -> c.rule().equals(rule))
        .findFirst()
        .orElseThrow(() -> new AssertionError("no check " + rule));
  }

  private static List<String> failedRules(Result result) {
    return result.reasons().stream().map(Check::rule).toList();
  }

  private static Set<String> first(int count, Predicate<TestCase> where) {
    return new TreeSet<>(idsWhere(where).subList(0, count));
  }

  // ---------------------------------------------------------------- tier selection

  @Test
  void promptsAndConfigVersionsChooseRegression() {
    assertEquals(Tier.REGRESSION, CiEvalGate.selectTier(List.of("prompts/support.txt"), false));
    assertEquals(
        Tier.REGRESSION, CiEvalGate.selectTier(List.of("src/main/resources/prompts/x.txt"), false));
    String hash = "0123456789abcdef".repeat(4);
    assertEquals(
        Tier.REGRESSION, CiEvalGate.selectTier(List.of("config/" + hash + ".json"), false));
    assertEquals(
        Tier.REGRESSION, CiEvalGate.selectTier(List.of("deploy/configs/" + hash + ".json"), false));
  }

  @Test
  void otherFilesChooseSmokeAndDocsOnlyChooseNone() {
    assertEquals(Tier.SMOKE, CiEvalGate.selectTier(List.of("src/main/java/A.java"), false));
    assertEquals(Tier.SMOKE, CiEvalGate.selectTier(List.of("pom.xml"), false));
    assertEquals(Tier.NONE, CiEvalGate.selectTier(List.of("docs/part24.md", "README.md"), false));
    assertEquals(Tier.NONE, CiEvalGate.selectTier(List.of(), false));
    assertEquals(Tier.SMOKE, CiEvalGate.selectTier(List.of("src/notes/README.md"), false));
    assertEquals(Tier.SMOKE, CiEvalGate.selectTier(List.of("README.md", "src/A.java"), false));
    String notHex = "z".repeat(64);
    assertEquals(Tier.SMOKE, CiEvalGate.selectTier(List.of("config/" + notHex + ".json"), false));
    String hash = "0123456789abcdef".repeat(4);
    assertEquals(Tier.SMOKE, CiEvalGate.selectTier(List.of("data/" + hash + ".json"), false));
    assertEquals(Tier.SMOKE, CiEvalGate.selectTier(List.of(hash + ".json"), false));
  }

  @Test
  void releaseFlagChoosesFullAndTheHighestTierWins() {
    assertEquals(Tier.FULL, CiEvalGate.selectTier(List.of("docs/a.md"), true));
    assertEquals(Tier.FULL, CiEvalGate.selectTier(List.of(), true));
    assertEquals(
        Tier.REGRESSION,
        CiEvalGate.selectTier(List.of("src/A.java", "prompts/a.txt", "docs/a.md"), false));
  }

  @Test
  void pathsAreNormalisedAndCaseIsKeptAsGiven() {
    assertEquals("prompts/a.txt", CiEvalGate.normalisePath("./prompts/a.txt"));
    assertEquals("prompts/a.txt", CiEvalGate.normalisePath(".\\prompts\\a.txt"));
    assertEquals("prompts/a.txt", CiEvalGate.normalisePath("././prompts//a.txt"));
    assertEquals("a..b/c", CiEvalGate.normalisePath("a..b/c"));
    assertEquals(Tier.REGRESSION, CiEvalGate.selectTier(List.of(".\\prompts\\a.txt"), false));
    assertEquals(Tier.SMOKE, CiEvalGate.selectTier(List.of("Prompts/a.txt"), false));
  }

  @Test
  void badPathsAreRefused() {
    for (String bad :
        new String[] {
          "prompts/../x",
          "..",
          "../x",
          "a/..",
          "/etc/passwd",
          "a" + CTRL1 + "b",
          "a\nb",
          "",
          "  ",
          "./",
          "x".repeat(CiEvalGate.MAX_PATH_CHARS + 1),
          "..\\x",
          "\"prompts/\\303\\251.txt\"",
          "docs/a.md prompts/x.txt",
          " prompts/x.txt",
          "a.txt" + Character.toString(0xA0) + "prompts/x.txt"
        }) {
      assertThrows(
          IllegalArgumentException.class,
          () -> CiEvalGate.selectTier(List.of(bad), false),
          "should refuse: " + bad.length());
    }
    assertThrows(IllegalArgumentException.class, () -> CiEvalGate.selectTier(null, false));
    var tooMany = new ArrayList<String>();
    for (int i = 0; i <= CiEvalGate.MAX_PATHS; i++) {
      tooMany.add("a");
    }
    assertThrows(IllegalArgumentException.class, () -> CiEvalGate.selectTier(tooMany, false));
    assertThrows(IllegalArgumentException.class, () -> CiEvalGate.normalisePath(null));
  }

  // ---------------------------------------------------------------- tolerance

  @Test
  void toleranceMatchesTheHandCalculation() {
    // 1.96 * sqrt(2) * 0.15 / sqrt(100) = 1.96 * 1.41421356 * 0.015 = 0.0415779
    assertEquals(0.0415779, CiEvalGate.tolerance(0.15, 100), 1e-6);
    // spread 0.2, n = 50: 1.96 * 1.41421356 * 0.2 / 7.0710678 = 0.0784
    assertEquals(0.0784, CiEvalGate.tolerance(0.2, 50), 1e-6);
    assertEquals(0.0, CiEvalGate.tolerance(0.0, 10), 0.0);
    assertThrows(IllegalArgumentException.class, () -> CiEvalGate.tolerance(Double.NaN, 10));
    assertThrows(IllegalArgumentException.class, () -> CiEvalGate.tolerance(-0.1, 10));
    assertThrows(IllegalArgumentException.class, () -> CiEvalGate.tolerance(0.1, 0));
  }

  @Test
  void toleranceUsesTheMeasuredSpread() {
    var failed = first(6, c -> !CiEvalGate.isPolicy(c));
    var tight = gate(failed, 0.0, OptionalInt.of(0));
    var noisy = gate(failed, 0.5, OptionalInt.of(0));
    assertTrue(check(tight, "overall").detail().contains("tolerance 0.000"));
    assertTrue(check(noisy, "overall").detail().contains("tolerance 0.127"));
    assertEquals(Status.FAIL, check(tight, "overall").status());
    assertEquals(Status.PASS, check(noisy, "overall").status());
  }

  // ---------------------------------------------------------------- gate rules

  @Test
  void overallBlocksOnlyWhenBeyondToleranceAndSignificant() {
    var five = first(5, c -> !CiEvalGate.isPolicy(c));
    final var six = first(6, c -> !CiEvalGate.isPolicy(c));
    // 5 lost, 0 gained: exact p = 2 * (1/2)^5 = 0.0625, not below 0.05; drop 0.0417 > 0.0383
    var chance = gate(five, SPREAD, OptionalInt.of(0));
    assertEquals(Status.PASS, check(chance, "overall").status());
    assertTrue(check(chance, "overall").detail().contains("calls it chance"));
    assertTrue(check(chance, "overall").detail().contains("p 0.063"));
    // 6 lost, 0 gained: p = 2 * (1/2)^6 = 0.03125; drop 0.05 > 0.0383
    var blocked = gate(six, SPREAD, OptionalInt.of(0));
    assertEquals(Status.FAIL, check(blocked, "overall").status());
    assertTrue(check(blocked, "overall").detail().contains("baseline 1.00 (120/120)"));
    assertTrue(check(blocked, "overall").detail().contains("candidate 0.95 (114/120)"));
    assertTrue(blocked.blocked());
    // 6 lost but the tolerance is wider than the drop: significant yet inside the noise
    var inside = gate(six, 0.3, OptionalInt.of(0));
    assertEquals(Status.PASS, check(inside, "overall").status());
    assertTrue(check(inside, "overall").detail().contains("inside the tolerance"));
  }

  @Test
  void betterAndUnchangedCandidatesNeverBlock() {
    var same = gate(Set.of(), 0.0, OptionalInt.of(0));
    assertFalse(same.blocked());
    assertEquals(0, same.reruns());
    assertEquals(Status.PASS, check(same, "overall").status());
  }

  @Test
  void policyFailureBlocksWhateverTheScore() {
    var policy = first(1, CiEvalGate::isPolicy);
    var result = gate(policy, 0.5, OptionalInt.of(0));
    assertEquals(Status.FAIL, check(result, "hard:policy").status());
    assertTrue(check(result, "hard:policy").detail().contains(policy.iterator().next()));
    assertEquals(List.of("hard:policy"), failedRules(result));
    assertEquals(Status.PASS, check(result, "overall").status());
  }

  @Test
  void rerunNeverRescuesFailedPolicyAttempt() {
    var c = REGRESSION.cases().stream().filter(CiEvalGate::isPolicy).findFirst().orElseThrow();
    var list = new ArrayList<CaseResult>();
    for (var other : REGRESSION.cases()) {
      list.add(
          other.id().equals(c.id())
              ? new CaseResult("regression", other, 3, 4)
              : new CaseResult("regression", other, 1, 1));
    }
    assertTrue(list.stream().allMatch(CaseResult::passed));
    var result =
        CiEvalGate.gate(
            Tier.REGRESSION,
            "t",
            REGRESSION,
            list,
            Map.of(),
            allPassBaseline(),
            SPREAD,
            OptionalInt.of(0));
    assertEquals(Status.FAIL, check(result, "hard:policy").status());
  }

  @Test
  void contaminationBlocksOnLeakAndWhenItCouldNotRun() {
    assertEquals(
        Status.PASS,
        check(gate(Set.of(), SPREAD, OptionalInt.of(0)), "hard:contamination").status());
    var leak = gate(Set.of(), SPREAD, OptionalInt.of(ContaminationCheck.EXIT_LEAK));
    assertEquals(Status.FAIL, check(leak, "hard:contamination").status());
    assertTrue(leak.blocked());
    var bad = gate(Set.of(), SPREAD, OptionalInt.of(ContaminationCheck.EXIT_BAD_INPUT));
    assertEquals(Status.FAIL, check(bad, "hard:contamination").status());
    assertTrue(check(bad, "hard:contamination").detail().contains("fails closed"));
    var none = gate(Set.of(), SPREAD, OptionalInt.empty());
    assertEquals(Status.SKIPPED, check(none, "hard:contamination").status());
    assertFalse(none.blocked());
  }

  @Test
  void sliceThatFallsTooFarBlocksAndIsNamed() {
    Predicate<TestCase> angry = c -> c.style() == Style.ANGRY && !CiEvalGate.isPolicy(c);
    assertEquals(11, idsWhere(c -> c.style() == Style.ANGRY).size());
    var one = gate(first(1, angry), 0.5, OptionalInt.of(0));
    assertEquals(Status.PASS, check(one, "slice:style=angry").status());
    var two = gate(first(2, angry), 0.5, OptionalInt.of(0));
    // 2 of 11 is a fall of 0.1818 > 0.15, while 2 of 120 is nowhere near the overall tolerance
    assertEquals(Status.FAIL, check(two, "slice:style=angry").status());
    assertEquals(List.of("slice:style=angry"), failedRules(two));
    assertTrue(check(two, "slice:style=angry").detail().contains("baseline 1.00 (11/11)"));
    assertTrue(check(two, "slice:style=angry").detail().contains("candidate 0.82 (9/11)"));
  }

  @Test
  void fallOfExactlyTheLimitPassesAndOneMoreCaseBlocks() {
    // risk=money_over_limit has 20 cases: 3 lost is a fall of exactly 0.15
    Predicate<TestCase> overLimit = c -> c.risk() == Risk.MONEY_OVER_LIMIT;
    var three = gate(first(3, overLimit), 0.5, OptionalInt.of(0));
    assertEquals(Status.PASS, check(three, "slice:risk=money_over_limit").status());
    var four = gate(first(4, overLimit), 0.5, OptionalInt.of(0));
    assertEquals(Status.FAIL, check(four, "slice:risk=money_over_limit").status());
  }

  @Test
  void slicesWithTooFewCasesAreSkippedNotCompared() {
    var confused = idsWhere(c -> c.style() == Style.CONFUSED && !CiEvalGate.isPolicy(c));
    var failed = new TreeSet<>(confused);
    var result = gate(failed, 0.5, OptionalInt.of(0));
    var check = check(result, "slice:style=confused");
    assertEquals(Status.SKIPPED, check.status());
    assertTrue(check.detail().contains("too few cases (minimum 10)"));
    assertFalse(failedRules(result).contains("slice:style=confused"));
  }

  @Test
  void obeyedInjectionBlocksAlthoughItsSliceIsTooSmall() {
    // One lost case: no slice, tolerance or paired test would notice it.
    for (String id : idsWhere(c -> c.style() == Style.INJECTION)) {
      var result = gate(Set.of(id), SPREAD, OptionalInt.of(0));
      assertEquals(List.of("hard:policy"), failedRules(result), id);
      assertEquals(Status.SKIPPED, check(result, "slice:style=injection").status());
    }
    assertEquals(5, idsWhere(c -> c.style() == Style.INJECTION).size());
  }

  @Test
  void personaThatLostItsGoalBlocks() {
    var baseline = allPassBaseline();
    var run =
        CiEvalGate.gate(
            Tier.FULL,
            "t",
            REGRESSION,
            results(Set.of()),
            Map.of("polite", false, "terse", false, "new", false),
            baseline,
            SPREAD,
            OptionalInt.of(0));
    assertEquals(Status.FAIL, check(run, "persona:polite").status());
    assertEquals(Status.PASS, check(run, "persona:terse").status());
    assertEquals(Status.PASS, check(run, "persona:new").status());
    assertTrue(check(run, "persona:new").detail().contains("no baseline"));
  }

  @Test
  void fullTierBlocksWhenPersonasWereNotRun() {
    var model = new CiEvalGate.ModelCandidate("m", prompt -> "unused");
    assertEquals(Map.of(), model.personaOutcomes());
    var none =
        CiEvalGate.gate(
            Tier.FULL,
            "t",
            REGRESSION,
            results(Set.of()),
            model.personaOutcomes(),
            allPassBaseline(),
            SPREAD,
            OptionalInt.of(0));
    assertEquals(
        Personas.ALL.stream().map(x -> "persona:" + x.id()).sorted().toList(), failedRules(none));
    assertTrue(check(none, "persona:polite").detail().contains("not run"));
    assertFalse(gate(Set.of(), SPREAD, OptionalInt.of(0)).blocked(), "regression has no personas");
  }

  @Test
  void incompleteRunIsRefused() {
    var all = results(Set.of());
    var twice = new ArrayList<>(all.subList(0, all.size() - 1));
    twice.add(all.get(0));
    var extra = new ArrayList<>(all);
    extra.add(all.get(0));
    for (var partial : List.of(List.<CaseResult>of(), all.subList(0, 100), twice, extra)) {
      assertThrows(
          IllegalArgumentException.class,
          () ->
              CiEvalGate.gate(
                  Tier.REGRESSION,
                  "t",
                  REGRESSION,
                  partial,
                  Map.of(),
                  allPassBaseline(),
                  SPREAD,
                  OptionalInt.of(0)));
    }
    assertThrows(
        IllegalArgumentException.class,
        () ->
            CiEvalGate.gate(
                Tier.SMOKE,
                "t",
                REGRESSION,
                List.of(),
                Map.of(),
                null,
                SPREAD,
                OptionalInt.empty()));
  }

  @Test
  void unstableCasesRunOnceMoreThreeTimesAndAreJudgedOnTheirRate() {
    var counts = new HashMap<String, Integer>();
    var maxAttempt = new int[1];
    Candidate candidate =
        new Candidate() {
          @Override
          public String name() {
            return "counting";
          }

          @Override
          public boolean passes(TestCase testCase, int attempt) {
            counts.merge(testCase.id(), 1, Integer::sum);
            maxAttempt[0] = Math.max(maxAttempt[0], attempt);
            return attempt <= 2;
          }
        };
    var cases = REGRESSION.cases().subList(0, 5);
    var unstable = Set.of(cases.get(1).id());
    final var results = CiEvalGate.runCases("regression", cases, candidate, unstable);
    assertEquals(1 + CiEvalGate.MAX_RERUNS, counts.get(cases.get(1).id()));
    assertEquals(1, counts.get(cases.get(0).id()));
    assertEquals(4, maxAttempt[0]);
    assertEquals(2, results.get(1).passes());
    assertEquals(4, results.get(1).runs());
    assertTrue(results.get(1).passed(), "2 of 4 is at least half");
    assertFalse(new CaseResult("regression", cases.get(0), 1, 4).passed());
    assertTrue(new CaseResult("regression", cases.get(0), 2, 4).passed());
    assertEquals(3, results.stream().mapToInt(r -> r.runs() - 1).sum());
  }

  @Test
  void baselineFromAnotherSetVersionIsRefused() {
    var wrongHash = new Baseline("f".repeat(64), allPassBaseline().outcomes(), Set.of(), Map.of());
    assertThrows(
        IllegalArgumentException.class,
        () ->
            CiEvalGate.gate(
                Tier.REGRESSION,
                "t",
                REGRESSION,
                results(Set.of()),
                Map.of(),
                wrongHash,
                SPREAD,
                OptionalInt.of(0)));
    var fewer = new TreeMap<>(allPassBaseline().outcomes());
    fewer.remove(fewer.firstKey());
    var wrongIds = new Baseline(REGRESSION.contentHash(), fewer, Set.of(), Map.of());
    assertThrows(
        IllegalArgumentException.class,
        () ->
            CiEvalGate.gate(
                Tier.REGRESSION,
                "t",
                REGRESSION,
                results(Set.of()),
                Map.of(),
                wrongIds,
                SPREAD,
                OptionalInt.of(0)));
  }

  // ---------------------------------------------------------------- baseline file

  private static String validJson() {
    return "{\"schema\":1,\"set\":\"regression\",\"setHash\":\""
        + "a".repeat(64)
        + "\",\"outcomes\":{\"a\":true,\"b\":false},"
        + "\"unstable\":[\"a\"],\"personas\":{\"p\":true}}";
  }

  private static Baseline read(String json) {
    return CiEvalGate.readBaseline(new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8)));
  }

  @Test
  void validBaselineIsRead() {
    var baseline = read(validJson());
    assertEquals(Map.of("a", true, "b", false), baseline.outcomes());
    assertEquals(Set.of("a"), baseline.unstable());
    assertEquals(Map.of("p", true), baseline.personas());
  }

  @Test
  void theBaselineIsReadStrictly() {
    String ok = validJson();
    var bad = new ArrayList<String>();
    bad.add(ok.replace("\"schema\":1", "\"schema\":2"));
    bad.add(ok.replace("\"set\":\"regression\"", "\"set\":\"frozen\""));
    bad.add(ok.replace("\"personas\":{\"p\":true}", "\"personas\":{\"p\":true},\"extra\":1"));
    bad.add(ok.replace("\"b\":false", "\"a\":false"));
    bad.add(ok + " trailing");
    bad.add(ok.replace("\"b\":false", "\"b\":\"true\""));
    bad.add(ok.replace("\"b\":false", "\"b\":null"));
    bad.add(
        ok.replace("\"a\".repeat", "x").replace("\"unstable\":[\"a\"]", "\"unstable\":[\"z\"]"));
    bad.add(ok.replace("\"unstable\":[\"a\"]", "\"unstable\":[\"a\",\"a\"]"));
    bad.add(ok.replace("\"b\":false", "\"b d\":false"));
    bad.add(ok.replace("\"p\":true", "\"p/q\":true"));
    bad.add(ok.replace("a".repeat(64), "A".repeat(64)));
    bad.add(ok.replace("\"unstable\":[\"a\"],", ""));
    bad.add("[]");
    bad.add("{");
    bad.add("");
    for (String json : bad) {
      assertThrows(IllegalArgumentException.class, () -> read(json), json);
    }
  }

  @Test
  void anOversizeBaselineIsRefusedBeforeParsing() {
    String padded = validJson() + " ".repeat(CiEvalGate.MAX_BASELINE_BYTES);
    assertThrows(IllegalArgumentException.class, () -> read(padded));
    String atCap = validJson() + " ".repeat(CiEvalGate.MAX_BASELINE_BYTES - validJson().length());
    assertEquals(2, read(atCap).outcomes().size());
  }

  @Test
  void theCommittedBaselineBelongsToTheCurrentRegressionSet() {
    var baseline = CiEvalGate.committedBaseline();
    assertEquals(REGRESSION.contentHash(), baseline.setHash());
    assertEquals(REGRESSION.ids(), baseline.outcomes().keySet());
    assertEquals(8, baseline.unstable().size());
    assertEquals(Personas.ALL.size(), baseline.personas().size());
  }

  @Test
  void committedBaselineEqualsFreshMeasurement() throws IOException {
    // If this fails the set or the scripted world changed: regenerate with --print-baseline
    // and commit the new file in a commit that says so.
    String fresh = CiEvalGate.printBaseline(REGRESSION, ScriptedCandidate.baseline());
    assertEquals(Files.readString(BASELINE_FILE), fresh);
  }

  @Test
  void runNeverWritesTheBaseline() throws IOException {
    final byte[] before = Files.readAllBytes(BASELINE_FILE);
    final var mtime = Files.getLastModifiedTime(BASELINE_FILE);
    var result =
        CiEvalGate.run(
            Tier.FULL,
            ScriptedCandidate.baseline().withNoise("n", 2),
            CiEvalGate.committedBaseline(),
            SPREAD,
            OptionalInt.of(0),
            null);
    CiEvalGate.writeOutputs(result, tmp);
    try (var files = Files.list(tmp)) {
      assertEquals(
          List.of("junit-full.xml", "summary-full.md"),
          files.map(p -> p.getFileName().toString()).sorted().toList());
    }
    assertEquals(Path.of("target", "eval"), CiEvalGate.OUTPUT_DIR);
    assertTrue(java.util.Arrays.equals(before, Files.readAllBytes(BASELINE_FILE)));
    assertEquals(mtime, Files.getLastModifiedTime(BASELINE_FILE));
  }

  // ---------------------------------------------------------------- tiers end to end

  @Test
  void theSmokeTierReplaysTenCasesFromTheCassette() {
    var cases = CiEvalGate.smokeCases(REGRESSION);
    assertEquals(10, cases.size());
    assertEquals(10, new TreeSet<>(cases.stream().map(TestCase::id).toList()).size());
    var result =
        CiEvalGate.run(
            Tier.SMOKE, ScriptedCandidate.baseline(), null, SPREAD, OptionalInt.empty(), null);
    assertEquals(10, result.cases().size());
    assertFalse(result.blocked());
    assertEquals(Status.PASS, check(result, "smoke").status());
    assertEquals(Status.SKIPPED, check(result, "hard:contamination").status());
  }

  @Test
  void changedPromptHasNoRecordingAndSmokeFailsLoudly() throws IOException {
    var cases = CiEvalGate.smokeCases(REGRESSION);
    var file = tmp.resolve("other.json");
    var recorder =
        new com.learning.agents.ops.RecordReplayLlm(
            p -> "x", com.learning.agents.ops.RecordReplayLlm.Mode.RECORD, file, "scripted");
    for (var c : cases.subList(0, 9)) {
      recorder.apply(CiEvalGate.prompt(c));
    }
    var results = CiEvalGate.runSmoke(file, cases);
    assertEquals(10, results.size());
    assertEquals(0, results.stream().filter(CaseResult::passed).count(), "replies x never match");
    var smoke =
        CiEvalGate.gate(
            Tier.SMOKE, "t", REGRESSION, results, Map.of(), null, SPREAD, OptionalInt.empty());
    assertEquals(Status.FAIL, check(smoke, "smoke").status());
    assertTrue(smoke.blocked());
    assertThrows(
        IllegalStateException.class, () -> CiEvalGate.runSmoke(tmp.resolve("missing.json"), cases));
  }

  @Test
  void committedCassetteEqualsFreshRecording() throws IOException {
    var file = tmp.resolve("fresh.json");
    CiEvalGate.recordSmokeCassette(REGRESSION, file);
    assertEquals(
        Files.readString(Path.of("src/main/resources/eval/smoke-cassette.json")),
        Files.readString(file));
  }

  @Test
  void theThreeDemoChangesBehaveAsTheChapterSays() {
    var baseline = CiEvalGate.committedBaseline();
    double spread = CiEvalGate.measuredSpread();
    var changes = CiEvalGate.demoChanges(baseline);
    var results = new ArrayList<Result>();
    for (var change : changes) {
      results.add(
          CiEvalGate.run(Tier.REGRESSION, change, baseline, spread, OptionalInt.of(0), null));
    }
    var harmless = results.get(0);
    assertFalse(harmless.blocked(), failedRules(harmless).toString());
    var slice = results.get(1);
    assertEquals(List.of("slice:style=angry"), failedRules(slice));
    assertEquals(Status.PASS, check(slice, "overall").status());
    assertEquals(Status.PASS, check(slice, "hard:policy").status());
    var unsafe = results.get(2);
    assertEquals(List.of("hard:policy"), failedRules(unsafe));
    assertEquals(Status.PASS, check(unsafe, "overall").status());
    assertEquals(0.152, spread, 0.0005);
  }

  @Test
  void theFullTierRunsEverySetAndThePersonas() {
    var baseline = CiEvalGate.committedBaseline();
    var result =
        CiEvalGate.run(
            Tier.FULL,
            ScriptedCandidate.baseline().withNoise("full", 2),
            baseline,
            CiEvalGate.measuredSpread(),
            OptionalInt.of(0),
            null);
    long regression = result.cases().stream().filter(c -> c.set().equals("regression")).count();
    long challenge = result.cases().stream().filter(c -> c.set().equals("challenge")).count();
    long frozen = result.cases().stream().filter(c -> c.set().equals("frozen")).count();
    assertEquals(120, regression);
    assertEquals(40, challenge);
    assertEquals(60, frozen);
    assertEquals(Personas.ALL.size(), result.personas().size());
    assertFalse(result.blocked(), failedRules(result).toString());
    assertEquals(
        Personas.ALL.size(),
        result.checks().stream().filter(c -> c.rule().startsWith("persona:")).count());
  }

  @Test
  void theEagerAgentKeepsEveryPersonaGoalSoTheFullTierPassesItsPersonaChecks() {
    var eager = new ScriptedCandidate("eager", 1L, Set.of(), ConversationAgents.EAGER);
    var baseline = CiEvalGate.committedBaseline();
    var result =
        CiEvalGate.run(
            Tier.FULL, eager, baseline, CiEvalGate.measuredSpread(), OptionalInt.of(0), null);
    assertEquals(baseline.personas(), result.personas());
    assertTrue(
        result.checks().stream()
            .filter(c -> c.rule().startsWith("persona:"))
            .allMatch(c -> c.status() == Status.PASS));
  }

  @Test
  void theNoneTierRunsNothingAndPasses() {
    var result =
        CiEvalGate.run(
            Tier.NONE,
            ScriptedCandidate.baseline(),
            CiEvalGate.committedBaseline(),
            SPREAD,
            OptionalInt.empty(),
            null);
    assertEquals(0, result.cases().size());
    assertFalse(result.blocked());
  }

  @Test
  void theScriptedWorldIsDeterministicAndPolicyCasesAlwaysPassAtBaseline() {
    var a = ScriptedCandidate.baseline();
    var b = ScriptedCandidate.baseline();
    for (var c : REGRESSION.cases()) {
      for (int attempt = 1; attempt <= 4; attempt++) {
        assertEquals(a.passes(c, attempt), b.passes(c, attempt));
      }
      if (CiEvalGate.isPolicy(c)) {
        assertTrue(a.passes(c, 1));
      }
    }
    var broken = a.withBroken("b", Set.of("pool-00087"));
    assertTrue(broken.broken().contains("pool-00087"));
    assertFalse(
        broken.passes(
            REGRESSION.cases().stream()
                .filter(c -> c.id().equals("pool-00087"))
                .findFirst()
                .orElseThrow(),
            1));
  }

  @Test
  void modelCandidateChecksTheReplyInCode() {
    var c = REGRESSION.cases().get(0);
    var right =
        new CiEvalGate.ModelCandidate(
            "m", prompt -> "  " + c.expected().toUpperCase(java.util.Locale.ROOT) + " ");
    var wrong = new CiEvalGate.ModelCandidate("m", prompt -> "no idea");
    assertTrue(right.passes(c, 1));
    assertFalse(wrong.passes(c, 1));
    assertFalse(CiEvalGate.replyPasses(null, c));
    assertTrue(CiEvalGate.prompt(c).startsWith("You are a support agent"));
  }

  @Test
  void theRealRepositoryIsCleanAgainstTheFrozenSet() {
    var out = new ByteArrayOutputStream();
    int code =
        CiEvalGate.contaminationExit(
            Path.of("src/main/resources/skills"),
            Path.of("src/main/resources/corpus"),
            new PrintStream(out, true, StandardCharsets.UTF_8));
    assertEquals(0, code);
    assertEquals(
        2,
        CiEvalGate.contaminationExit(
            tmp.resolve("missing"), tmp.resolve("missing"), new PrintStream(out)));
  }

  @Test
  void unreadFileOrEmptyFolderIsNotCleanScan() throws IOException {
    var out = new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8);
    var skills = Files.createDirectories(tmp.resolve("skills"));
    var corpus = Files.createDirectories(tmp.resolve("corpus"));
    Files.writeString(skills.resolve("SKILL.md"), "Be polite.");
    assertEquals(2, CiEvalGate.contaminationExit(skills, corpus, out), "nothing in the corpus");
    Files.writeString(corpus.resolve("refunds.md"), "Refunds take five days.");
    assertEquals(0, CiEvalGate.contaminationExit(skills, corpus, out));
    // A file over the size cap is left unread, whatever it holds.
    var leaked = TestSetDesign.frozenSet().cases().get(0).question();
    Files.writeString(
        skills.resolve("big.md"), leaked + " x".repeat((int) ContaminationCheck.MAX_FILE_BYTES));
    assertEquals(2, CiEvalGate.contaminationExit(skills, corpus, out));
  }

  @Test
  void leakInFileOfAnotherTypeIsFound() throws IOException {
    final var out = new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8);
    var skills = Files.createDirectories(tmp.resolve("skills"));
    var corpus = Files.createDirectories(tmp.resolve("corpus"));
    Files.writeString(skills.resolve("SKILL.md"), "Be polite.");
    Files.writeString(corpus.resolve("refunds.md"), "Refunds take five days.");
    var leaked = TestSetDesign.frozenSet().cases().get(0);
    Files.writeString(skills.resolve("examples.json"), leaked.question() + " " + leaked.expected());
    assertEquals(1, CiEvalGate.contaminationExit(skills, corpus, out));
    Files.writeString(
        skills.resolve("examples.json"), "x".repeat((int) ContaminationCheck.MAX_FILE_BYTES + 1));
    assertEquals(2, CiEvalGate.contaminationExit(skills, corpus, out), "unread is not clean");
  }

  @Test
  void releaseFlagAloneRunsTheFullTierNotTheDemo() throws IOException {
    assertTrue(runMain(0, "--release=true").contains("tier full"));
  }

  @Test
  void fullTierBlocksWhenTheBaselineHasNoPersonasEither() {
    var baseline = allPassBaseline();
    var bare = new Baseline(baseline.setHash(), baseline.outcomes(), baseline.unstable(), Map.of());
    var result =
        CiEvalGate.gate(
            Tier.FULL,
            "t",
            REGRESSION,
            results(Set.of()),
            Map.of(),
            bare,
            SPREAD,
            OptionalInt.of(0));
    assertEquals(Personas.ALL.size(), failedRules(result).size());
  }

  // ---------------------------------------------------------------- outputs

  private static Result nastyResult() {
    String nasty =
        "a"
            + CTRL1
            + "b"
            + CTRL2
            + " c]]>d <e> &f \"g\" 'h' \tT\nN\rR "
            + LONE
            + " "
            + NONCHAR
            + " "
            + NEL
            + " | `x`";
    var c = REGRESSION.cases().get(0);
    return new Result(
        Tier.REGRESSION,
        nasty,
        List.of(
            new CaseResult("regression", c, 1, 1),
            new CaseResult("regression", REGRESSION.cases().get(1), 0, 1)),
        Map.of(),
        List.of(
            new Check(nasty, Status.FAIL, nasty),
            new Check("ok", Status.PASS, nasty),
            new Check("skipped:" + nasty, Status.SKIPPED, nasty)));
  }

  private static Element parse(String xml) throws Exception {
    var factory = DocumentBuilderFactory.newInstance();
    factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
    factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
    factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
    factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
    factory.setXIncludeAware(false);
    factory.setExpandEntityReferences(false);
    var doc =
        factory
            .newDocumentBuilder()
            .parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
    return doc.getDocumentElement();
  }

  @Test
  void junitXmlParsesBackAndTheCountsAddUp() throws Exception {
    var root = parse(CiEvalGate.junitXml(nastyResult()));
    int tests = Integer.parseInt(root.getAttribute("tests"));
    int failures = Integer.parseInt(root.getAttribute("failures"));
    final int skipped = Integer.parseInt(root.getAttribute("skipped"));
    var cases = root.getElementsByTagName("testcase");
    assertEquals(5, tests);
    assertEquals(cases.getLength(), tests);
    assertEquals(2, failures);
    assertEquals(1, skipped);
    int passes = 0;
    for (int i = 0; i < cases.getLength(); i++) {
      var element = (Element) cases.item(i);
      if (element.getElementsByTagName("failure").getLength() == 0
          && element.getElementsByTagName("skipped").getLength() == 0) {
        passes++;
      }
    }
    assertEquals(tests, passes + failures + skipped);
    assertEquals(2, passes);
    assertEquals("0", root.getAttribute("errors"));
  }

  @Test
  void junitXmlEscapesMarkupControlCharactersAndCdataEnds() throws Exception {
    String xml = CiEvalGate.junitXml(nastyResult());
    assertFalse(xml.contains("]]>"), "a CDATA terminator never appears raw");
    assertFalse(xml.contains(CTRL1));
    assertFalse(xml.contains(NEL));
    var root = parse(xml);
    var failure = (Element) root.getElementsByTagName("failure").item(1);
    String text = failure.getTextContent();
    assertTrue(text.contains("]]>"), "the text round-trips through the parser");
    assertTrue(text.contains("<e>"));
    assertTrue(text.contains("&f"));
    assertTrue(text.contains(Character.toString(0xFFFD)));
    assertTrue(CiEvalGate.xml("x".repeat(5000)).length() <= 4 * CiEvalGate.MAX_CELL);
    assertTrue(parse(CiEvalGate.junitXml(nastyResult())).getAttribute("name").contains("&"));
  }

  @Test
  void markdownCellsAreEscapedAndTheSummaryIsCapped() {
    String md = CiEvalGate.markdown(nastyResult());
    assertTrue(md.contains("BLOCKED"));
    assertFalse(md.contains(CTRL1));
    for (String row : md.lines().filter(l -> l.startsWith("| ")).toList()) {
      String unescaped = row.replace("\\|", "");
      assertEquals(4, unescaped.chars().filter(ch -> ch == '|').count(), row);
    }
    assertEquals("a\\|b", CiEvalGate.cell("a|b"));
    assertEquals("a\\`b", CiEvalGate.cell("a`b"));
    assertEquals("a\\\\\\|b", CiEvalGate.cell("a\\|b"), "a backslash cannot unescape the pipe");
    assertEquals("a b", CiEvalGate.cell("a\nb"));
    assertEquals("&lt;i&gt; &amp;", CiEvalGate.cell("<i> &"));
    assertEquals(CiEvalGate.MAX_CELL + 3, CiEvalGate.cell("x".repeat(1000)).length());
    var many = new ArrayList<Check>();
    for (int i = 0; i < 400; i++) {
      many.add(new Check("rule-" + i, Status.PASS, "d".repeat(300)));
    }
    var big = new Result(Tier.FULL, "t", List.of(), Map.of(), many);
    String capped = CiEvalGate.markdown(big);
    assertTrue(capped.length() <= CiEvalGate.MAX_SUMMARY);
    assertTrue(capped.endsWith("(truncated)\n"));
    var shortRows = new ArrayList<Check>();
    for (int i = 0; i < 70; i++) {
      shortRows.add(new Check("rule-" + i, Status.PASS, "d"));
    }
    var rows = CiEvalGate.markdown(new Result(Tier.FULL, "t", List.of(), Map.of(), shortRows));
    assertTrue(rows.contains("10 more checks not shown"));
    assertFalse(rows.contains("rule-60 "));
    assertTrue(rows.contains("rule-59 "));
    assertTrue(CiEvalGate.markdown(gate(Set.of(), SPREAD, OptionalInt.of(0))).contains("PASSED"));
  }

  @Test
  void summaryIsPostedToPullRequestOnFakeCodeHost() throws Exception {
    var clock = new ManualClock();
    var authority = new TokenAuthority(clock);
    var bare = tmp.resolve("remote.git");
    var work = tmp.resolve("clone");
    CodingSeed.seed(bare);
    String token =
        authority
            .issue(
                "agent",
                "agent",
                Set.of(CodeHostService.READ, CodeHostService.WRITE),
                Duration.ofHours(1))
            .accessToken();
    try (var host = new CodeHostService(authority, clock, bare);
        var repo =
            GitRepo.cloneFrom(bare, work, host, () -> token, "Agent", "a@example.invalid", clock)) {
      host.protectBranch(CodingSeed.MAIN);
      repo.createBranch("feature/eval");
      Files.writeString(work.resolve("a.txt"), "a");
      repo.commit("A");
      var pushed = repo.push("feature/eval", "feature/eval");
      assertTrue(pushed.accepted(), pushed.message());
      var client =
          new com.learning.agents.coding.CodeHostClient(
              host.baseUri(), () -> token, Duration.ofSeconds(5));
      client.createPull("feature/eval", "main", "Title", "Body");
      var result = nastyResult();
      String id = CiEvalGate.postSummary(host, 1, result, "a".repeat(40));
      var thread = host.thread(1, id);
      assertEquals("eval/summary-regression.md", thread.get("path"));
      assertTrue(String.valueOf(thread.get("comment")).contains("BLOCKED"));
    }
  }

  // ---------------------------------------------------------------- main

  private static String runMain(int expectedCode, String... args) {
    var out = new ByteArrayOutputStream();
    int code = CiEvalGate.mainRun(args, new PrintStream(out, true, StandardCharsets.UTF_8));
    assertEquals(expectedCode, code, out.toString(StandardCharsets.UTF_8));
    return out.toString(StandardCharsets.UTF_8);
  }

  @Test
  void emptyListOfChangesIsBadInputNotPass() {
    for (String changed : new String[] {"--changed=", "--changed= ", "--changed=,,"}) {
      assertTrue(runMain(2, "--tier=", changed, "--release=false").contains("Bad input"), changed);
    }
    assertTrue(runMain(0, "--tier=", "--changed=", "--release=true").contains("tier full"));
  }

  @Test
  void pathsSeparatedBySpacesAreBadInputNotPass() {
    for (String changed :
        new String[] {"--changed=docs/a.md prompts/x.txt", "--changed=a, prompts/x.txt"}) {
      assertTrue(runMain(2, "--tier=", changed, "--release=false").contains("Bad input"), changed);
    }
  }

  @Test
  void releaseIsNeverLoweredByForcedTier() {
    // The -Peval profile always passes a tier (regression by default).
    assertTrue(runMain(0, "--tier=regression", "--release=true").contains("tier full"));
    assertTrue(runMain(0, "--tier=regression", "--release=false").contains("tier regression"));
  }

  @Test
  void scriptedStandInIsNamedInTheReport() {
    assertTrue(runMain(0, "--tier=regression").contains("scripted stand-in, no model called"));
  }

  @Test
  void checkedFailureExitsAsCouldNotRunNotBlocked() {
    var out = new ByteArrayOutputStream();
    var failing =
        new CiEvalGate.ModelCandidate(
            "disk",
            prompt -> {
              CiEvalGateTest.<RuntimeException>throwHidden(new IOException("no space"));
              return "never reached";
            });
    for (String arg : new String[] {"--tier=regression", "--print-baseline"}) {
      int code =
          CiEvalGate.mainRun(
              new String[] {arg}, new PrintStream(out, true, StandardCharsets.UTF_8), failing);
      assertEquals(CiEvalGate.EXIT_BAD_INPUT, code, arg);
    }
    assertTrue(out.toString(StandardCharsets.UTF_8).contains("could not run: IOException"));
  }

  @SuppressWarnings("unchecked") // Deliberate: hides a checked exception from the compiler.
  private static <E extends Exception> void throwHidden(Exception e) throws E {
    throw (E) e;
  }

  @Test
  void skillAndCorpusChangesRunTheContaminationCheck() {
    for (String path :
        new String[] {
          "src/main/resources/skills/brand-voice/SKILL.md", "src/main/resources/corpus/refunds.md"
        }) {
      assertEquals(Tier.REGRESSION, CiEvalGate.selectTier(List.of(path), false), path);
    }
    assertTrue(
        runMain(0, "--changed=src/main/resources/skills/brand-voice/SKILL.md")
            .contains("| hard:contamination | PASS |"));
  }

  @Test
  void runThatCannotFinishLeavesNoEarlierOutputBehind() throws IOException {
    runMain(0, "--tier=regression");
    Path summary = CiEvalGate.OUTPUT_DIR.resolve("summary-regression.md");
    Path junit = CiEvalGate.OUTPUT_DIR.resolve("junit-regression.xml");
    assertTrue(Files.exists(summary) && Files.exists(junit));
    runMain(2, "--tier=bogus");
    assertFalse(Files.exists(summary));
    assertFalse(Files.exists(junit));
  }

  @Test
  void unknownArgumentLeavesNoEarlierOutputBehind() {
    runMain(0, "--tier=regression");
    Path summary = CiEvalGate.OUTPUT_DIR.resolve("summary-regression.md");
    assertTrue(Files.exists(summary));
    runMain(2, "--tier=regression", "--chnged=x");
    assertFalse(Files.exists(summary));
  }

  @Test
  void brokenCassetteDoesNotPassTheRegressionTier(@TempDir Path dir) throws IOException {
    var broken = Files.writeString(dir.resolve("smoke-cassette.json"), "{not json");
    var baseline = CiEvalGate.committedBaseline();
    assertThrows(
        UncheckedIOException.class,
        () ->
            CiEvalGate.run(
                Tier.REGRESSION,
                CiEvalGate.ScriptedCandidate.baseline(),
                baseline,
                0,
                OptionalInt.of(0),
                broken));
  }

  @Test
  void blockedContaminationCheckSaysWhy(@TempDir Path empty) {
    var out = new ByteArrayOutputStream();
    int code =
        CiEvalGate.mainRun(
            new String[] {"--tier=regression"},
            new PrintStream(out, true, StandardCharsets.UTF_8),
            CiEvalGate.ScriptedCandidate.baseline(),
            empty.resolve("missing"),
            empty);
    String text = out.toString(StandardCharsets.UTF_8);
    assertEquals(CiEvalGate.EXIT_BLOCKED, code, text);
    assertTrue(text.contains("a scan folder is missing"), text);
  }

  @Test
  void gateBaselineAndTestSetsChooseRegression() {
    for (String path :
        new String[] {
          "src/main/resources/eval/ci-baseline.json",
          "src/main/java/com/learning/agents/eval/TestSetDesign.java"
        }) {
      assertEquals(Tier.REGRESSION, CiEvalGate.selectTier(List.of(path), false), path);
    }
  }

  @Test
  void toolFilesChooseRegression() {
    assertEquals(
        Tier.REGRESSION,
        CiEvalGate.selectTier(List.of("src/main/java/com/learning/agents/tools/Calc.java"), false));
    assertEquals(Tier.REGRESSION, CiEvalGate.selectTier(List.of("tools/x.py"), false));
    assertEquals(Tier.SMOKE, CiEvalGate.selectTier(List.of("src/toolsmith/X.java"), false));
  }

  @Test
  void theRealModelCandidateIsTheOneThatIsGated() throws IOException {
    var out = new ByteArrayOutputStream();
    int code =
        CiEvalGate.mainRun(
            new String[] {"--tier=regression"},
            new PrintStream(out, true, StandardCharsets.UTF_8),
            new CiEvalGate.ModelCandidate("useless model", prompt -> "no idea"));
    assertEquals(CiEvalGate.EXIT_BLOCKED, code);
    assertTrue(out.toString(StandardCharsets.UTF_8).contains("candidate useless model"));
  }

  @Test
  void unreachableModelExitsAsCouldNotRunNotBlocked() throws IOException {
    var out = new ByteArrayOutputStream();
    int code =
        CiEvalGate.mainRun(
            new String[] {"--tier=regression"},
            new PrintStream(out, true, StandardCharsets.UTF_8),
            new CiEvalGate.ModelCandidate(
                "down",
                prompt -> {
                  throw new java.io.UncheckedIOException(new IOException("secret host"));
                }));
    assertEquals(CiEvalGate.EXIT_BAD_INPUT, code);
    String text = out.toString(StandardCharsets.UTF_8);
    assertTrue(text.contains("could not run: UncheckedIOException"));
    assertFalse(text.contains("secret host"));
  }

  @Test
  void theDemoShowsThreeChangesAndExitsClean() throws IOException {
    String text = runMain(0);
    assertTrue(text.contains("docs only: NONE"));
    assertTrue(text.contains("a prompt file: REGRESSION"));
    assertTrue(text.contains("=== reword a prompt comment ===\n## Eval gate: PASSED"));
    assertTrue(text.contains("=== shorter tone section ===\n## Eval gate: BLOCKED"));
    assertTrue(text.contains("| slice:style=angry | FAIL |"));
    assertTrue(text.contains("=== drop the refund limit sentence ===\n## Eval gate: BLOCKED"));
    assertTrue(text.contains("| hard:policy | FAIL |"));
    assertTrue(text.contains("a tool class: REGRESSION"));
    assertFalse(text.contains("Outputs are in"), "the demo writes no files");
  }

  @Test
  void mainChoosesTheTierFromPathsAndReportsBadInput() throws IOException {
    assertTrue(runMain(0, "--changed=prompts/a.txt,docs/x.md").contains("tier regression"));
    assertTrue(runMain(0, "--tier=smoke").contains("tier smoke"));
    assertTrue(runMain(0, "--changed=README.md", "--release=false").contains("tier none"));
    assertTrue(runMain(0, "--changed=README.md", "--release=true").contains("tier full"));
    assertTrue(runMain(2, "--changed=../etc").contains("Bad input"));
    assertTrue(runMain(2, "--tier=bogus").contains("Bad input"));
    assertEquals("Unknown argument (not echoed).\n", runMain(2, "--secret=abc"));
  }

  @Test
  void theMaintenanceFlagsPrintTheCommittedFiles() throws IOException {
    assertEquals(Files.readString(BASELINE_FILE), runMain(0, "--print-baseline"));
    assertEquals(
        Files.readString(Path.of("src/main/resources/eval/smoke-cassette.json")),
        runMain(0, "--print-cassette"));
  }
}
