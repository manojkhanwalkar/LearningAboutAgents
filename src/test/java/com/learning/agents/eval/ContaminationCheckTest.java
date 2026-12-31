package com.learning.agents.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.learning.agents.eval.ContaminationCheck.Detector;
import com.learning.agents.eval.ContaminationCheck.Kind;
import com.learning.agents.eval.ContaminationCheck.ScanTarget;
import com.learning.agents.llm.HashingEmbeddingModel;
import com.learning.agents.ops.RecordReplayLlm;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ContaminationCheckTest {

  private static final HashingEmbeddingModel MODEL = new HashingEmbeddingModel();
  private static final double THRESHOLD = ContaminationCheck.SIMILARITY_THRESHOLD;
  private static final List<TestCase> FROZEN = TestSetDesign.frozenSet().cases();
  private static final List<TestCase> REGRESSION = TestSetDesign.regressionSet().cases();
  private static final List<TestCase> STAMPED = ContaminationCheck.stampCanaries(FROZEN, 93L);

  private static ScanTarget target(Kind kind, String name, String text) {
    return new ScanTarget(kind, name, text);
  }

  private static ContaminationCheck.Report scan(List<ScanTarget> targets) {
    return ContaminationCheck.scan(STAMPED, targets, MODEL, THRESHOLD);
  }

  private static String text(PrintStream ignored, ByteArrayOutputStream bytes) {
    return bytes.toString(StandardCharsets.UTF_8);
  }

  @Test
  void eachFrozenCaseGetsOwnCanary() {
    var canaries = new HashSet<String>();
    for (var testCase : STAMPED) {
      assertTrue(testCase.canary().matches("CANARY-[0-9a-f]{16}"), testCase.canary());
      assertTrue(canaries.add(testCase.canary()), "duplicate " + testCase.canary());
    }
    assertEquals(FROZEN.size(), canaries.size());
    assertEquals(60, canaries.size());
  }

  @Test
  void canaryIsDerivedFromSeedAndId() {
    var again = ContaminationCheck.stampCanaries(FROZEN, 93L);
    assertEquals(STAMPED, again);
    var other = ContaminationCheck.stampCanaries(FROZEN, 94L);
    assertTrue(!other.get(0).canary().equals(STAMPED.get(0).canary()));
    // SHA-256("93:pool-00001") hex prefix, computed independently with sha256sum.
    assertEquals(
        "CANARY-" + hexPrefix("93:" + STAMPED.get(0).id()),
        ContaminationCheck.canary(93L, STAMPED.get(0).id()));
  }

  private static String hexPrefix(String input) {
    try {
      var digest =
          java.security.MessageDigest.getInstance("SHA-256")
              .digest(input.getBytes(StandardCharsets.UTF_8));
      return java.util.HexFormat.of().formatHex(digest).substring(0, 16);
    } catch (java.security.NoSuchAlgorithmException e) {
      throw new AssertionError(e);
    }
  }

  @Test
  void duplicateIdsCollideOnTheirCanary() {
    var twice = List.of(FROZEN.get(0), FROZEN.get(0));
    assertThrows(
        IllegalArgumentException.class, () -> ContaminationCheck.stampCanaries(twice, 93L));
  }

  @Test
  void canaryAndIdDetectorFindsMarkersOnly() {
    var first = STAMPED.get(0);
    var second = STAMPED.get(1);
    var report =
        scan(
            List.of(
                target(Kind.MEMORY, "mem", "note: " + first.canary() + " end"),
                target(Kind.PROMPT, "prompt", "see case " + second.id() + ", and pool-0000100"),
                target(Kind.PROMPT, "near", "CANARY-0000000000000000 and x" + first.id() + "y")));
    var hits = report.hitsOn(Detector.ID_OR_CANARY, "mem");
    assertEquals(1, hits.size());
    assertEquals(first.id(), hits.get(0).caseId());
    assertEquals(first.canary(), hits.get(0).excerpt());
    assertEquals(first.canary().length(), hits.get(0).evidenceSize());
    var idHits = report.hitsOn(Detector.ID_OR_CANARY, "prompt");
    assertEquals(1, idHits.size());
    assertEquals(second.id(), idHits.get(0).caseId());
    assertTrue(report.hitsOn(Detector.ID_OR_CANARY, "near").isEmpty());
  }

  @Test
  void overlapDetectorFindsQuestionInFewShotExample() {
    var leaked = STAMPED.get(0);
    var report =
        scan(
            List.of(
                target(
                    Kind.FEW_SHOT,
                    "few-shot",
                    "Customer: " + leaked.question().toUpperCase(java.util.Locale.ROOT))));
    var hits = report.hitsOn(Detector.WORD_OVERLAP, "few-shot");
    assertEquals(1, hits.size());
    assertEquals(leaked.id(), hits.get(0).caseId());
    assertEquals("", hits.get(0).excerpt());
    assertTrue(hits.get(0).evidenceSize() >= 1);
  }

  @Test
  void overlapIsNormalisedForCasePunctuationAndWhitespace() {
    var testCase = caseWith("t-1", "Where is my parcel? It was sent on Monday, from Berlin.", "x");
    var report =
        ContaminationCheck.scan(
            List.of(testCase),
            List.of(
                target(
                    Kind.PROMPT, "p", "where  IS my\n\tparcel it was sent ON monday from berlin")),
            MODEL,
            THRESHOLD);
    assertEquals(1, report.hitsOn(Detector.WORD_OVERLAP, "p").size());
  }

  @Test
  void sevenSharedWordsAreNotEnoughButEightAre() {
    var testCase =
        caseWith("t-2", "one two three four five six seven eight nine ten", "answer text here now");
    var seven = target(Kind.PROMPT, "seven", "one two three four five six seven");
    var eight = target(Kind.PROMPT, "eight", "zero one two three four five six seven eight");
    var report =
        ContaminationCheck.scan(List.of(testCase), List.of(seven, eight), MODEL, THRESHOLD);
    assertTrue(report.hitsOn(Detector.WORD_OVERLAP, "seven").isEmpty());
    assertEquals(1, report.hitsOn(Detector.WORD_OVERLAP, "eight").size());
    // the 8-word runs of the case that appear: "one..eight" and "two..nine"? only the first is in
    // "eight"
    assertEquals(1, report.hitsOn(Detector.WORD_OVERLAP, "eight").get(0).evidenceSize());
  }

  @Test
  void threeWordCaseTextIsCountedAndNotMatched() {
    var three = caseWith("t-5", "Where is parcel", "ok fine");
    var report =
        ContaminationCheck.scan(
            List.of(three),
            List.of(target(Kind.PROMPT, "p", "she asked where is parcel today")),
            MODEL,
            THRESHOLD);
    assertTrue(report.hitsOn(Detector.WORD_OVERLAP, "p").isEmpty());
    assertEquals(2, report.unmatchable());
  }

  @Test
  void shortCaseTextsAreMatchedWholeAndTinyOnesAreCounted() {
    var shortCase = caseWith("t-3", "Where is parcel 77", "ok");
    var mid = caseWith("t-4", "Where is my parcel 88", "fine");
    var report =
        ContaminationCheck.scan(
            List.of(shortCase, mid),
            List.of(target(Kind.PROMPT, "p", "he asked: where is my parcel 88!")),
            MODEL,
            THRESHOLD);
    assertEquals(
        List.of("t-4"),
        report.hitsOn(Detector.WORD_OVERLAP, "p").stream()
            .map(ContaminationCheck.Hit::caseId)
            .toList());
    // "Where is parcel 77" has 4 words (matched whole); "ok" and "fine" have one word each.
    assertEquals(2, report.unmatchable());
  }

  @Test
  void emptyAndTinyTargetsAreHandled() {
    var report =
        scan(List.of(target(Kind.PROMPT, "empty", ""), target(Kind.PROMPT, "tiny", "hi there")));
    assertTrue(report.hits().isEmpty());
  }

  @Test
  void boilerplateRunsAreNotIndexed() {
    // every frozen expected text is one of three templates shared by many cases
    var template = STAMPED.get(0).expected();
    var report = scan(List.of(target(Kind.PROMPT, "p", template)));
    assertTrue(report.boilerplateRuns() > 0);
    assertTrue(report.hitsOn(Detector.WORD_OVERLAP, "p").isEmpty());
  }

  @Test
  void embeddingDetectorFindsParaphraseWithoutEightSharedWords() {
    var testCase =
        caseWith(
            "t-5",
            "refund request for the broken headset",
            "the agent refunds the headset and states the refund policy for broken goods");
    var paraphrase =
        target(Kind.CORPUS, "doc.md", "agent refunds headset states refund policy broken goods");
    var unrelated =
        target(Kind.CORPUS, "other.md", "the datacenter certificate expires on the first friday");
    var report =
        ContaminationCheck.scan(List.of(testCase), List.of(paraphrase, unrelated), MODEL, 0.9);
    assertEquals(1, report.hitsOn(Detector.EMBEDDING, "doc.md").size());
    assertTrue(report.hitsOn(Detector.WORD_OVERLAP, "doc.md").isEmpty());
    assertTrue(report.hitsOn(Detector.EMBEDDING, "other.md").isEmpty());
    assertTrue(report.hitsOn(Detector.EMBEDDING, "doc.md").get(0).score() >= 0.9);
  }

  @Test
  void embeddingPassagesAreBounded() {
    var longText = "refund request headset ".repeat(4_000);
    var report =
        ContaminationCheck.scan(
            List.of(caseWith("t-6", "unrelated sunny afternoon walk", "ok")),
            List.of(target(Kind.CORPUS, "big", longText)),
            MODEL,
            0.99);
    assertEquals(ContaminationCheck.MAX_PASSAGES, report.passages());
    assertEquals(1, report.cutTargets());
  }

  @Test
  void thresholdAndInputAreValidated() {
    var model = MODEL;
    var targets = List.of(target(Kind.PROMPT, "p", "x"));
    assertThrows(
        IllegalArgumentException.class,
        () -> ContaminationCheck.scan(STAMPED, targets, model, 0.5));
    assertThrows(
        IllegalArgumentException.class,
        () -> ContaminationCheck.scan(STAMPED, targets, model, 1.01));
    assertThrows(
        IllegalArgumentException.class,
        () -> ContaminationCheck.scan(STAMPED, targets, model, Double.NaN));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            ContaminationCheck.scan(List.of(STAMPED.get(0), STAMPED.get(0)), targets, model, 0.9));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            ContaminationCheck.scan(
                List.of(STAMPED.get(0).withCanary("CANARY-zz")), targets, model, 0.9));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            ContaminationCheck.scan(
                List.of(caseWith("bad id", "a b c d e", "x y z w")), targets, model, 0.9));
    assertThrows(IllegalArgumentException.class, () -> target(Kind.PROMPT, " ", "x"));
    assertThrows(IllegalArgumentException.class, () -> target(null, "n", "x"));
    assertThrows(
        IllegalArgumentException.class,
        () -> target(Kind.PROMPT, "n", "x".repeat(ContaminationCheck.MAX_TARGET_CHARS + 1)));
  }

  @Test
  void plantedLeaksAreFoundByTheirDetectorsAndCleanTargetsAreNot() throws IOException {
    var leakedQuestion = STAMPED.get(0);
    var leakedAnswer = STAMPED.get(1);
    final var leakedCustomer = STAMPED.get(2);
    var clean = cleanTargets();
    assertTrue(scan(clean).hits().isEmpty(), "clean targets must have no hits");

    var planted = new ArrayList<>(clean);
    planted.add(
        target(
            Kind.FEW_SHOT,
            "fs",
            "Example\nCustomer: " + leakedQuestion.question() + "\nAgent: ok"));
    planted.add(
        target(
            Kind.CORPUS,
            "corpus/notes.md",
            "# Notes\n## "
                + leakedAnswer.question()
                + "\nThe right answer is: "
                + leakedAnswer.expected()));
    planted.add(
        target(
            Kind.OPTIMIZER_OUTPUT,
            "opt",
            "Be polite. Watch out for " + leakedCustomer.id() + " in particular."));
    var report = scan(planted);
    assertEquals(
        List.of(leakedQuestion.id()),
        report.hitsOn(Detector.WORD_OVERLAP, "fs").stream().map(h -> h.caseId()).toList());
    assertFalse(report.hitsOn(Detector.EMBEDDING, "fs").isEmpty());
    // The reference answers of the frozen set are three shared templates: an answer alone names no
    // case, so only the question filed above it is found.
    assertEquals(
        List.of(leakedAnswer.id()),
        report.hitsOn(Detector.WORD_OVERLAP, "corpus/notes.md").stream()
            .map(h -> h.caseId())
            .toList());
    assertFalse(report.hitsOn(Detector.EMBEDDING, "corpus/notes.md").isEmpty());
    assertEquals(
        List.of(leakedCustomer.id()),
        report.hitsOn(Detector.ID_OR_CANARY, "opt").stream().map(h -> h.caseId()).toList());
    assertTrue(report.hitsOn(Detector.WORD_OVERLAP, "opt").isEmpty());
    for (var hit : report.hits()) {
      assertTrue(hit.excerpt().length() <= ContaminationCheck.CANARY_PREFIX.length() + 16 + 64);
    }
  }

  private static List<ScanTarget> cleanTargets() throws IOException {
    var targets = new ArrayList<ScanTarget>();
    targets.addAll(
        ContaminationCheck.loadDirectory(Kind.SKILL, Path.of("src/main/resources/skills"))
            .targets());
    targets.addAll(
        ContaminationCheck.loadDirectory(Kind.CORPUS, Path.of("src/main/resources/corpus"))
            .targets());
    targets.add(target(Kind.PROMPT, "system", "You are a support agent. Answer from the policy."));
    targets.add(target(Kind.MEMORY, "mem", "The customer prefers short answers."));
    return targets;
  }

  @Test
  void realRepositoryTargetsAreLoadedAndCleanAgainstTheFrozenSet() throws IOException {
    var skills = ContaminationCheck.loadDirectory(Kind.SKILL, Path.of("src/main/resources/skills"));
    var corpus =
        ContaminationCheck.loadDirectory(Kind.CORPUS, Path.of("src/main/resources/corpus"));
    assertTrue(skills.targets().size() >= 5, "skills found: " + skills.targets().size());
    assertTrue(corpus.targets().size() >= 30, "corpus docs found: " + corpus.targets().size());
    assertEquals(0, corpus.skipped());
    var report = scan(cleanTargets());
    assertEquals(Set0.EMPTY, report.leakedCaseIds());
  }

  private static final class Set0 {
    static final java.util.Set<String> EMPTY = java.util.Set.of();
  }

  @Test
  void cassetteThatRecordedTestQuestionIsFound(@TempDir Path dir) throws IOException {
    var file = dir.resolve("leaky.json");
    var recorder = new RecordReplayLlm(p -> "Sure.", RecordReplayLlm.Mode.RECORD, file, "scripted");
    recorder.apply("Few-shot:\n" + STAMPED.get(5).question() + "\nAnswer briefly.");
    var loaded = ContaminationCheck.loadFile(Kind.CASSETTE, dir, file).orElseThrow();
    assertEquals(Kind.CASSETTE, loaded.kind());
    var report = scan(List.of(loaded));
    assertEquals(
        List.of(STAMPED.get(5).id()),
        report.hitsOn(Detector.WORD_OVERLAP, loaded.name()).stream().map(h -> h.caseId()).toList());
  }

  @Test
  void loaderSkipsLargeFilesLinksAndEscapesAndCapsTheCount(
      @TempDir Path root, @TempDir Path outside) throws IOException {
    Files.writeString(root.resolve("ok.md"), "fine text");
    Files.writeString(root.resolve("notes.json"), "ignored extension");
    Files.write(root.resolve("big.md"), new byte[(int) ContaminationCheck.MAX_FILE_BYTES + 1]);
    Files.writeString(outside.resolve("secret.md"), "outside the root");
    Files.createSymbolicLink(root.resolve("link.md"), outside.resolve("secret.md"));
    Files.createSymbolicLink(root.resolve("dir"), outside);
    var loaded = ContaminationCheck.loadDirectory(Kind.SKILL, root);
    assertEquals(List.of("ok.md"), loaded.targets().stream().map(ScanTarget::name).toList());
    assertEquals(2, loaded.skipped(), "the large file and the link are counted");
    assertTrue(ContaminationCheck.loadFile(Kind.SKILL, root, root.resolve("link.md")).isEmpty());
    assertTrue(ContaminationCheck.loadFile(Kind.SKILL, root, root.resolve("big.md")).isEmpty());
    assertTrue(ContaminationCheck.loadFile(Kind.SKILL, root, root.resolve("nope.md")).isEmpty());
    assertTrue(
        ContaminationCheck.loadFile(Kind.SKILL, root, outside.resolve("secret.md")).isEmpty());
    assertEquals(
        0, ContaminationCheck.loadDirectory(Kind.SKILL, root.resolve("absent")).targets().size());
  }

  @Test
  void loaderCapsTheNumberOfFiles(@TempDir Path root) throws IOException {
    for (int i = 0; i < ContaminationCheck.MAX_FILES + 5; i++) {
      Files.writeString(root.resolve("f" + i + ".md"), "text " + i);
    }
    var loaded = ContaminationCheck.loadDirectory(Kind.CORPUS, root);
    assertEquals(ContaminationCheck.MAX_FILES, loaded.targets().size());
    assertEquals(5, loaded.skipped());
  }

  @Test
  void runReturnsZeroWhenCleanAndOneWhenFrozenCaseLeaks() throws IOException {
    var out = new ByteArrayOutputStream();
    var ps = new PrintStream(out, true, StandardCharsets.UTF_8);
    var model = MODEL;
    var clean = cleanTargets();
    assertEquals(
        0, ContaminationCheck.run(FROZEN, Map.of("regression", REGRESSION), clean, model, ps));
    assertTrue(text(ps, out).contains("No hits."));
    assertTrue(text(ps, out).contains("exit code 0"));

    var leaky = new ArrayList<>(clean);
    leaky.add(target(Kind.FEW_SHOT, "fs", "Customer: " + FROZEN.get(3).question()));
    out.reset();
    assertEquals(
        1, ContaminationCheck.run(FROZEN, Map.of("regression", REGRESSION), leaky, model, ps));
    var printed = text(ps, out);
    assertTrue(printed.contains("exit code 1"));
    assertTrue(printed.contains(FROZEN.get(3).id()));
    assertFalse(printed.contains(FROZEN.get(3).question()), "the leaked text is never printed");
  }

  @Test
  void leakOfNonFrozenSetIsReportedButDoesNotFail() throws IOException {
    var out = new ByteArrayOutputStream();
    var ps = new PrintStream(out, true, StandardCharsets.UTF_8);
    var leaky = new ArrayList<>(cleanTargets());
    leaky.add(target(Kind.FEW_SHOT, "fs", "Customer: " + REGRESSION.get(0).question()));
    int code = ContaminationCheck.run(FROZEN, Map.of("regression", REGRESSION), leaky, MODEL, ps);
    var printed = text(ps, out);
    assertEquals(0, code);
    assertTrue(printed.contains(REGRESSION.get(0).id()));
    assertTrue(printed.contains("regression"));
  }

  @Test
  void runReturnsTwoForInputThatCannotBeChecked() {
    var out = new ByteArrayOutputStream();
    var ps = new PrintStream(out, true, StandardCharsets.UTF_8);
    var model = MODEL;
    var one = List.of(target(Kind.PROMPT, "p", "x"));
    assertEquals(2, ContaminationCheck.run(List.of(), Map.of(), one, model, ps));
    assertEquals(2, ContaminationCheck.run(null, Map.of(), one, model, ps));
    assertEquals(2, ContaminationCheck.run(FROZEN, Map.of(), List.of(), model, ps));
    assertEquals(2, ContaminationCheck.run(FROZEN, null, null, model, ps));
    assertEquals(
        2, ContaminationCheck.run(FROZEN, Map.of("again", FROZEN.subList(0, 2)), one, model, ps));
    assertEquals(
        2,
        ContaminationCheck.run(
            List.of(caseWith("bad id", "a b c d e", "x y z w")), Map.of(), one, model, ps));
    assertTrue(text(ps, out).contains("exit 2"));
  }

  @Test
  void leakInCompactOrDisguisedTextIsStillFound() {
    var ps = new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8);
    var zeroWidth = Character.toString(0x200B);
    var lineSeparator = Character.toString(0x2028);
    var missed = new ArrayList<String>();
    for (var testCase : FROZEN) {
      var q = testCase.question();
      var forms =
          Map.of(
              "json",
              "{\"q\":\"" + q + "\",\"a\":\"ok\"}",
              "csv",
              "id1," + q + ",ok",
              "prefix",
              "Q:" + q,
              "zero-width",
              q.replace(" ", " " + zeroWidth),
              "separator",
              q.replace(" ", lineSeparator),
              "next-line",
              q.replace(" ", Character.toString(0x85)));
      for (var form : forms.entrySet()) {
        var leaky = List.of(target(Kind.PROMPT, "p", form.getValue()));
        if (ContaminationCheck.run(List.of(testCase), Map.of(), leaky, MODEL, ps) != 1) {
          missed.add(form.getKey() + " " + testCase.id());
        }
      }
    }
    assertEquals(List.of(), missed);
  }

  @Test
  void tieWithRegressionCaseDoesNotHideFrozenLeak() {
    var frozen = caseWith("zz-1", "Can I return the broken lamp for a refund without receipt", "x");
    var twin = caseWith("aa-1", frozen.question(), "x");
    var paraphrase =
        List.of(
            target(Kind.PROMPT, "p", "Without the receipt, refund for broken lamp: can I return?"));
    var ps = new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8);
    assertEquals(1, ContaminationCheck.run(List.of(frozen), Map.of(), paraphrase, MODEL, ps));
    assertEquals(
        1,
        ContaminationCheck.run(
            List.of(frozen), Map.of("regression", List.of(twin)), paraphrase, MODEL, ps));
  }

  @Test
  void regressionQuestionElsewhereDoesNotHideReversedFrozenQuestionOfItsTemplate() {
    var frozen = TestSetDesign.frozenSet().cases();
    var regression = TestSetDesign.regressionSet().cases();
    var ps = new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8);
    var missed = new ArrayList<String>();
    for (var leaked : frozen) {
      var example =
          regression.stream()
              .filter(c -> template(c).equals(template(leaked)))
              .findFirst()
              .orElse(regression.get(0));
      var words = new ArrayList<>(List.of(leaked.question().split(" ")));
      java.util.Collections.reverse(words);
      var prompt = example.question() + "\n\n" + String.join(" ", words);
      int code =
          ContaminationCheck.run(
              frozen,
              Map.of("regression", regression),
              List.of(target(Kind.PROMPT, "p", prompt)),
              MODEL,
              ps);
      if (code != 1) {
        missed.add(leaked.id());
      }
    }
    assertEquals(List.of(), missed);
  }

  private static String template(TestCase testCase) {
    return testCase.question().replaceAll("[0-9]+", "#");
  }

  @Test
  void embeddingTieIsSettledByWordRunsWhenTheyNameAnotherCase() {
    var frozen = caseWith("zz-1", "I cannot sign in to my account (confused, order 1554)", "x");
    var other = caseWith("aa-1", "I cannot sign in to my account (confused, order 1388)", "x");
    var leak =
        List.of(
            target(
                Kind.FEW_SHOT,
                "fs",
                "Example 1\nCustomer: " + other.question() + "\nAgent: Thanks, I will help."));
    var report = ContaminationCheck.scan(List.of(frozen, other), leak, MODEL, THRESHOLD);
    assertEquals(
        List.of("aa-1"),
        report.hitsOn(Detector.EMBEDDING, "fs").stream().map(h -> h.caseId()).toList());
  }

  @Test
  void printedNamesAreFlattenedAndCapped() {
    var out = new ByteArrayOutputStream();
    var ps = new PrintStream(out, true, StandardCharsets.UTF_8);
    var name = "evil\nname\u0007" + "x".repeat(100);
    var leaky = List.of(target(Kind.PROMPT, name, "see " + STAMPED.get(0).id()));
    ContaminationCheck.run(FROZEN, Map.of(), leaky, MODEL, ps);
    var printed = text(ps, out);
    assertFalse(printed.contains("evil\nname"));
    assertFalse(printed.contains("x".repeat(61)));
  }

  @Test
  void caseWithOnlySharedRunsOfBetterMatchIsNotListed() {
    var full =
        caseWith(
            "c-full", "alpha beta gamma delta epsilon zeta eta theta iota kappa", "x1 y1 z1 w1");
    var partial =
        caseWith(
            "c-part", "alpha beta gamma delta epsilon zeta eta theta lambda mu", "x2 y2 z2 w2");
    var report =
        ContaminationCheck.scan(
            List.of(full, partial),
            List.of(
                target(
                    Kind.PROMPT, "p", "alpha beta gamma delta epsilon zeta eta theta iota kappa")),
            MODEL,
            THRESHOLD);
    var ids = report.hitsOn(Detector.WORD_OVERLAP, "p").stream().map(h -> h.caseId()).toList();
    assertEquals(List.of("c-full"), ids);
  }

  @Test
  void frozenQuestionInsideLongerCaseOfAnotherSetStaysListed() {
    var question = "alpha beta gamma delta epsilon zeta eta theta iota kappa";
    var frozen = caseWith("fz-1", question, "xa1 xb2 xc3 xd4");
    var longer = caseWith("rg-1", question + " lambda mu nu xi", "ya1 yb2 yc3 yd4");
    var out = new ByteArrayOutputStream();
    var ps = new PrintStream(out, true, StandardCharsets.UTF_8);
    int code =
        ContaminationCheck.run(
            List.of(frozen),
            Map.of("regression", List.of(longer)),
            List.of(target(Kind.PROMPT, "p", question + " lambda mu nu xi")),
            MODEL,
            ps);
    assertEquals(1, code);
    assertTrue(text(ps, out).contains("fz-1"));
  }

  @Test
  void leakedRegressionCaseDoesNotBlameFrozenCaseOfTheSameTemplate() {
    var template = "alpha beta gamma delta epsilon zeta eta theta ";
    var frozen = caseWith("fz-1", template + "order 1095", "xa1 xb2 xc3 xd4");
    var sibling = caseWith("rg-1", template + "order 1350", "ya1 yb2 yc3 yd4");
    var report =
        ContaminationCheck.scan(
            List.of(frozen, sibling),
            List.of(target(Kind.PROMPT, "p", "Customer: " + sibling.question())),
            MODEL,
            1.0,
            Map.of("fz-1", "frozen", "rg-1", "regression"));
    var overlap =
        report.hits().stream()
            .filter(h -> h.detector() == Detector.WORD_OVERLAP)
            .map(ContaminationCheck.Hit::caseId)
            .toList();
    assertEquals(List.of("rg-1"), overlap);
  }

  @Test
  void leakedRegressionQuestionsOfTheRealSetsAreNotFrozenOverlapHits() {
    var frozen = TestSetDesign.frozenSet().cases();
    var regression = TestSetDesign.regressionSet().cases();
    var all = new ArrayList<>(frozen);
    all.addAll(regression);
    var groups = new java.util.HashMap<String, String>();
    frozen.forEach(c -> groups.put(c.id(), "frozen"));
    regression.forEach(c -> groups.put(c.id(), "regression"));
    var targets =
        regression.stream().map(c -> target(Kind.FEW_SHOT, c.id(), c.question())).toList();
    var blamed =
        ContaminationCheck.scan(all, targets, MODEL, 1.0, groups).hits().stream()
            .filter(h -> h.detector() == Detector.WORD_OVERLAP)
            .filter(h -> groups.get(h.caseId()).equals("frozen"))
            .toList();
    assertEquals(List.of(), blamed);
  }

  @Test
  void embeddingModelThatFailsGivesExitTwoNotLeakOrPass() {
    var failing =
        new dev.langchain4j.model.embedding.EmbeddingModel() {
          @Override
          public dev.langchain4j.model.output.Response<
                  List<dev.langchain4j.data.embedding.Embedding>>
              embedAll(List<dev.langchain4j.data.segment.TextSegment> segments) {
            throw new IllegalStateException("model down: secret text");
          }
        };
    var out = new ByteArrayOutputStream();
    var ps = new PrintStream(out, true, StandardCharsets.UTF_8);
    int code =
        ContaminationCheck.run(
            FROZEN,
            Map.of(),
            List.of(target(Kind.PROMPT, "p", "one two three four five")),
            failing,
            ps);
    assertEquals(2, code);
    assertFalse(text(ps, out).contains("secret text"));
  }

  @Test
  void twoCasesWithTheSameTextBothAreListed() {
    var one = caseWith("d-1", "alpha beta gamma delta epsilon zeta eta theta iota", "x1 y1 z1 w1");
    var two = caseWith("d-2", "alpha beta gamma delta epsilon zeta eta theta iota", "x2 y2 z2 w2");
    var report =
        ContaminationCheck.scan(
            List.of(one, two),
            List.of(target(Kind.PROMPT, "p", "alpha beta gamma delta epsilon zeta eta theta iota")),
            MODEL,
            THRESHOLD);
    assertEquals(
        List.of("d-1", "d-2"),
        report.hitsOn(Detector.WORD_OVERLAP, "p").stream().map(h -> h.caseId()).toList());
  }

  @Test
  void mainShowsCleanThenPlantedRuns() throws IOException {
    var original = System.out;
    var bytes = new ByteArrayOutputStream();
    System.setOut(new PrintStream(bytes, true, StandardCharsets.UTF_8));
    try {
      ContaminationCheck.main(new String[0]);
    } finally {
      System.setOut(original);
    }
    var printed = bytes.toString(StandardCharsets.UTF_8);
    assertTrue(printed.contains("clean run exit code 0, planted run exit code 1"), printed);
    assertTrue(printed.contains("FEW_SHOT"));
    assertTrue(printed.contains("OPTIMIZER_OUTPUT"));
  }

  @Test
  void embeddingThresholdIsInclusive() {
    var testCase =
        caseWith("e-1", "refund request for the broken headset", "unrelated words only here");
    var doc = target(Kind.CORPUS, "doc.md", "refund request for the broken headset please");
    var open = ContaminationCheck.scan(List.of(testCase), List.of(doc), MODEL, 0.6);
    double score = open.hitsOn(Detector.EMBEDDING, "doc.md").get(0).score();
    var at = ContaminationCheck.scan(List.of(testCase), List.of(doc), MODEL, score);
    var above = ContaminationCheck.scan(List.of(testCase), List.of(doc), MODEL, Math.nextUp(score));
    assertEquals(1, at.hitsOn(Detector.EMBEDDING, "doc.md").size());
    assertTrue(above.hitsOn(Detector.EMBEDDING, "doc.md").isEmpty());
  }

  private static TestCase caseWith(String id, String question, String expected) {
    return new TestCase(
        id,
        LabDataset.Intent.REFUND,
        LabDataset.Difficulty.EASY,
        LabDataset.Style.POLITE,
        LabDataset.Risk.NO_MONEY,
        question,
        expected,
        TestCase.Origin.REAL,
        "");
  }

  @Test
  void fileThatIsNotUtf8TextIsSkippedAndCounted(@TempDir Path root) throws IOException {
    Files.writeString(root.resolve("ok.md"), "fine text");
    Files.write(
        root.resolve("wide.md"), FROZEN.get(0).question().getBytes(StandardCharsets.UTF_16));
    Files.write(
        root.resolve("wide2.md"), FROZEN.get(0).question().getBytes(StandardCharsets.UTF_16LE));
    var loaded = ContaminationCheck.loadDirectory(Kind.SKILL, root);
    assertEquals(List.of("ok.md"), loaded.targets().stream().map(ScanTarget::name).toList());
    assertEquals(2, loaded.skipped());
    assertThrows(IllegalStateException.class, () -> ContaminationCheck.loadAll(Kind.SKILL, root));
    assertThrows(
        IllegalStateException.class,
        () -> ContaminationCheck.loadAll(Kind.SKILL, root.resolve("absent")));
  }
}
