package com.learning.agents.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.learning.agents.eval.AnnotationStore.Label;
import com.learning.agents.eval.AnnotationWorkflow.Agreement;
import com.learning.agents.eval.AnnotationWorkflow.Dispute;
import com.learning.agents.eval.AnnotationWorkflow.Known;
import com.learning.agents.eval.AnnotationWorkflow.Plan;
import com.learning.agents.eval.AnnotationWorkflow.Ruling;
import com.learning.agents.eval.AnnotationWorkflow.Status;
import com.learning.agents.eval.LabDataset.LabCase;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AnnotationWorkflowTest {

  private static final List<LabCase> CASES = LabDataset.load().cases();
  private static final List<String> PEOPLE = List.of("ana", "ben", "cleo");

  private static List<String> ids(int n) {
    return CASES.stream().limit(n).map(LabCase::id).toList();
  }

  private static Plan plan(int cases) {
    var known = AnnotationWorkflow.knownChecks(CASES.subList(40, CASES.size()), 1);
    return AnnotationWorkflow.plan(ids(cases), PEOPLE, 0.2, known, 1);
  }

  /** Answers every check: right, or wrong for the people named. */
  private static void checks(Plan plan, AnnotationStore store, String... wrong) {
    for (String who : PEOPLE) {
      for (Known k : plan.known()) {
        put(store, who, k.key(), List.of(wrong).contains(who) ? (k.score() + 1) % 3 : k.score());
      }
    }
  }

  private static void put(AnnotationStore store, String who, String item, int score) {
    store.add(new Label(who, item, score, score < 0 ? "unsure" : "", 1));
  }

  /** Scores every assigned answer of the plan: the same score from both, cycling 0, 1, 2. */
  private static AnnotationStore agreeing(Plan plan, String... inattentive) {
    var store = AnnotationStore.inMemory("t");
    checks(plan, store, inattentive);
    int i = 0;
    for (String item : plan.items()) {
      for (String who : plan.byCase().get(item.substring(0, item.indexOf('/')))) {
        put(store, who, item, i % 3);
      }
      i++;
    }
    return store;
  }

  private static final class TickClock extends Clock {
    private long now;

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return this;
    }

    @Override
    public Instant instant() {
      now += 500;
      return Instant.ofEpochMilli(now);
    }
  }

  private static final AnnotationConsole.Screen SCREEN_1 =
      new AnnotationConsole.Screen("lab-01/v1", "q1", List.of("c1"), "a1");
  private static final AnnotationConsole.Screen SCREEN_2 =
      new AnnotationConsole.Screen("lab-01/v2", "q2", List.of("c2"), "a2");

  private static String console(String input, AnnotationStore store, StringWriter out) {
    new AnnotationConsole(new StringReader(input), out, new TickClock())
        .run("ana", List.of(SCREEN_1, SCREEN_2), store, "rules");
    return out.toString();
  }

  @Test
  void guidelinesHaveRubricExamplesAndTrickyCases() {
    for (int version = 1; version <= 2; version++) {
      String text = AnnotationWorkflow.guidelines(version);
      assertTrue(text.startsWith("# Annotation guidelines, version " + version));
      for (int score = 0; score <= 2; score++) {
        assertTrue(text.contains("## Examples of score " + score + "\n\n1. "));
      }
      assertTrue(text.contains("## Tricky cases"));
    }
    assertThrows(IllegalArgumentException.class, () -> AnnotationWorkflow.guidelines(3));
  }

  @Test
  void sharesAreEqualWithTheRemainderGoingToTheFirstAndTwentyPercentOverlap() {
    // 40 cases: 40/3 = 13 rest 1; round(0.2 * 40) = 8 overlap, second labeller = next in turn.
    Plan plan = plan(40);
    var primary = new LinkedHashMap<String, Integer>();
    var extra = new LinkedHashMap<String, Integer>();
    for (List<String> who : plan.byCase().values()) {
      primary.merge(who.get(0), 1, Integer::sum);
      if (who.size() == 2) {
        assertFalse(who.get(0).equals(who.get(1)));
        extra.merge(who.get(1), 1, Integer::sum);
      }
    }
    assertEquals(Map.of("ana", 14, "ben", 13, "cleo", 13), primary);
    assertEquals(Map.of("ben", 3, "cleo", 3, "ana", 2), extra);
    // round half up: 0.2 * 13 = 2.6 -> 3; 0.2 * 12 = 2.4 -> 2.
    assertEquals(3, plan(13).byCase().values().stream().filter(w -> w.size() == 2).count());
    assertEquals(2, plan(12).byCase().values().stream().filter(w -> w.size() == 2).count());
    assertEquals(plan, plan(40));
    assertThrows(
        IllegalArgumentException.class,
        () -> AnnotationWorkflow.plan(ids(3), List.of("ana", "ana"), 0.2, List.of(), 1));
    assertThrows(
        IllegalArgumentException.class,
        () -> AnnotationWorkflow.plan(List.of(), PEOPLE, 0.2, List.of(), 1));
  }

  @Test
  void knownChecksAreFiveUnanimousCasesOutsideBothRounds() {
    List<Plan> rounds = AnnotationWorkflow.rounds(CASES);
    List<Known> known = rounds.get(0).known();
    assertEquals(5, known.size());
    for (Known k : known) {
      String id = k.key().substring(0, k.key().indexOf('/'));
      assertFalse(rounds.get(0).cases().contains(id));
      assertFalse(rounds.get(1).cases().contains(id));
      var labels =
          CASES.stream()
              .filter(c -> c.id().equals(id))
              .findFirst()
              .orElseThrow()
              .labels(k.key().substring(k.key().indexOf('/') + 1));
      assertFalse(labels.disagree());
      assertEquals(labels.adjudicated(), k.score());
      for (String who : PEOPLE) {
        assertTrue(rounds.get(0).queue(who).contains(k.key()));
      }
    }
    assertEquals(40, rounds.get(0).cases().size());
    assertEquals(15, rounds.get(1).cases().size());
    assertTrue(rounds.get(1).cases().stream().noneMatch(rounds.get(0).cases()::contains));
    assertThrows(
        IllegalArgumentException.class,
        () -> AnnotationWorkflow.knownChecks(CASES.subList(0, 2), 1));
  }

  @Test
  void scriptedKnownAnswersFlagOnlyTheInattentiveLabeller() {
    Plan plan = AnnotationWorkflow.rounds(CASES).get(0);
    var result =
        AnnotationWorkflow.attention(plan, AnnotationWorkflow.scriptedRound(plan, CASES, 1));
    assertEquals(List.of(false, false, true), result.stream().map(a -> a.flagged()).toList());
    assertEquals(5, result.get(0).correct());
  }

  @Test
  void attentionIsFlaggedBelowFourOfFiveAndWithoutAnswers() {
    var known = new ArrayList<Known>();
    for (int i = 0; i < 5; i++) {
      known.add(new Known("lab-0" + (i + 1) + "/v1", 1));
    }
    var plan = new Plan(PEOPLE, List.of(), Map.of(), known, 1);
    var store = AnnotationStore.inMemory("t");
    for (int i = 0; i < 4; i++) {
      put(store, "ana", known.get(i).key(), 1);
      put(store, "ben", known.get(i).key(), i == 0 ? -1 : 1);
    }
    var result = AnnotationWorkflow.attention(plan, store);
    assertFalse(result.get(0).flagged());
    assertEquals(3, result.get(1).correct());
    assertTrue(result.get(1).flagged());
    assertTrue(result.get(2).flagged());
    var none = new Plan(PEOPLE, List.of(), Map.of(), List.of(), 1);
    assertTrue(AnnotationWorkflow.attention(none, store).get(0).flagged());
  }

  @Test
  void fullAgreementMeetsTheTargetAndAnyMissingOverlapScoreDoesNot() {
    Plan plan = plan(40);
    AnnotationStore full = agreeing(plan);
    Agreement a = AnnotationWorkflow.agreement(plan, full);
    assertEquals(1.0, a.alpha(), 1e-9);
    assertEquals(24, a.paired());
    assertEquals(Status.MET, a.status());
    // The same labels without one overlap score: not established, however high alpha is.
    var gap = AnnotationStore.inMemory("t");
    var skipped = AnnotationStore.inMemory("t");
    boolean done = false;
    for (Label l : full.all()) {
      String id = l.item().substring(0, l.item().indexOf('/'));
      if (!done && plan.byCase().getOrDefault(id, List.of()).size() == 2) {
        put(skipped, l.labeller(), l.item(), -1);
        done = true;
      } else {
        gap.add(l);
        skipped.add(l);
      }
    }
    for (AnnotationStore store : List.of(gap, skipped)) {
      Agreement b = AnnotationWorkflow.agreement(plan, store);
      assertEquals(1.0, b.alpha(), 1e-9);
      assertEquals(1, b.missing());
      assertEquals(Status.NOT_ESTABLISHED, b.status());
    }
  }

  @Test
  void targetReachedOnlyWithFlaggedLabellersIsNotEstablished() {
    // The three overlap pairs hold 9, 9 and 6 answers; without cleo only ana-ben's 9 are left.
    Plan plan = plan(40);
    Agreement a = AnnotationWorkflow.agreement(plan, agreeing(plan, "cleo"));
    assertEquals(1.0, a.alpha(), 1e-9);
    assertEquals(List.of("cleo"), a.flagged());
    assertEquals(9, a.attentivePaired());
    assertEquals(Status.NOT_ESTABLISHED, a.status());
    // Everybody scores everything: ana and ben alone still reach the target on enough answers.
    var byCase = new LinkedHashMap<String, List<String>>();
    ids(15).forEach(id -> byCase.put(id, PEOPLE));
    var full = new Plan(PEOPLE, ids(15), byCase, plan.known(), 1);
    assertEquals(Status.MET, AnnotationWorkflow.agreement(full, agreeing(full, "cleo")).status());
    // No checks at all: nobody's attention was measured.
    var unchecked = new Plan(PEOPLE, ids(15), byCase, List.of(), 1);
    assertEquals(
        Status.NOT_ESTABLISHED,
        AnnotationWorkflow.agreement(unchecked, agreeing(unchecked)).status());
  }

  @Test
  void theIntervalResamplesCasesAndNotTheirAnswers() {
    // Case 1 agrees on 0, 1, 2 and case 2 disagrees on all three. Two cases drawn with replacement
    // give only three samples: case 1 twice (alpha 1), one of each, or case 2 twice (alpha below
    // 0).
    var byCase = new LinkedHashMap<String, List<String>>();
    ids(2).forEach(id -> byCase.put(id, List.of("ana", "ben")));
    var plan = new Plan(PEOPLE, ids(2), byCase, List.of(), 1);
    var store = AnnotationStore.inMemory("t");
    for (int i = 0; i < 6; i++) {
      put(store, "ana", plan.items().get(i), i % 3);
      put(store, "ben", plan.items().get(i), i < 3 ? i : (i + 1) % 3);
    }
    Agreement a = AnnotationWorkflow.agreement(plan, store);
    // Case 2 twice: 12 ratings, 4 of each, all pairs differ: 1 - 11 * 12 / (144 - 48) = -0.375.
    assertEquals(-0.375, a.bootstrap().interval().low(), 1e-9);
    assertEquals(1.0, a.bootstrap().interval().high(), 1e-9);
    // Kappa of case 2 twice: po = 0, pe = 1/3, so -1/2.
    assertEquals(-0.5, a.pairs().get(0).bootstrap().interval().low(), 1e-9);
    assertEquals(1.0, a.pairs().get(0).bootstrap().interval().high(), 1e-9);
  }

  @Test
  void undefinedOrThinAgreementIsNeverMet() {
    Plan plan = plan(40);
    Agreement empty = AnnotationWorkflow.agreement(plan, AnnotationStore.inMemory("t"));
    assertTrue(Double.isNaN(empty.alpha()));
    assertEquals(Status.NOT_ESTABLISHED, empty.status());
    var constant = AnnotationStore.inMemory("t");
    agreeing(plan).all().forEach(l -> put(constant, l.labeller(), l.item(), 2));
    Agreement same = AnnotationWorkflow.agreement(plan, constant);
    assertTrue(Double.isNaN(same.alpha()));
    assertTrue(Double.isNaN(same.pairs().get(0).kappa()));
    assertEquals(Status.NOT_ESTABLISHED, same.status());
    // 2 overlap cases are 6 answers, under the minimum of 10.
    Plan small = plan(10);
    Agreement thin = AnnotationWorkflow.agreement(small, agreeing(small));
    assertEquals(6, thin.paired());
    assertEquals(Status.NOT_ESTABLISHED, thin.status());
  }

  @Test
  void alphaHandlesMissingScoresAndKappaUsesOnlyAnswersBothScored() {
    // Three cases all shared by ana and ben; cleo scores nothing. Units (ana,ben):
    // (0,0) (1,1) (2,2) (0,1) (1,1) (2,2) (0,0) (1,0) (2,2): computed below with Stats' tables.
    var byCase = new LinkedHashMap<String, List<String>>();
    ids(3).forEach(id -> byCase.put(id, List.of("ana", "ben")));
    var plan = new Plan(PEOPLE, ids(3), byCase, List.of(), 1);
    int[] ana = {0, 1, 2, 0, 1, 2, 0, 1, 2};
    int[] ben = {0, 1, 2, 1, 1, 2, 0, 0, 2};
    var store = AnnotationStore.inMemory("t");
    for (int i = 0; i < 9; i++) {
      put(store, "ana", plan.items().get(i), ana[i]);
      put(store, "ben", plan.items().get(i), ben[i]);
    }
    Agreement a = AnnotationWorkflow.agreement(plan, store);
    // Ratings 18, totals n0=6, n1=6, n2=6; disagreeing pairs o01+o10 = 4;
    // alpha = 1 - 17 * 4 / (18 * 18 - 3 * 36) = 1 - 68 / 216.
    assertEquals(1 - 68.0 / 216, a.alpha(), 1e-9);
    // po = 7/9, pe = 1/3 -> kappa = (7/9 - 1/3) / (2/3) = 2/3.
    assertEquals(2.0 / 3, a.pairs().get(0).kappa(), 1e-9);
    assertEquals(9, a.pairs().get(0).n());
    assertEquals(3, a.pairs().get(0).cases());
    assertEquals(0, a.pairs().get(1).n());
    assertEquals(Status.NOT_ESTABLISHED, a.status());
  }

  @Test
  void adjudicationNeedsThirdPersonAndReasonAndOverrides() {
    var dispute = new Dispute("lab-01/v1", Map.of("ana", 0, "ben", 2));
    var rulings = new LinkedHashMap<String, Ruling>();
    for (Ruling bad :
        List.of(
            new Ruling("lab-01/v1", "ana", 1, "why"),
            new Ruling("lab-01/v1", "dana", 1, " "),
            new Ruling("lab-01/v1", "dana", 1, "x".repeat(301)),
            new Ruling("lab-01/v1", "dana", 3, "why"),
            new Ruling("lab-02/v1", "dana", 1, "why"))) {
      assertThrows(
          IllegalArgumentException.class,
          () -> AnnotationWorkflow.adjudicate(rulings, dispute, bad));
    }
    AnnotationWorkflow.adjudicate(rulings, dispute, new Ruling("lab-01/v1", "dana", 2, "why"));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            AnnotationWorkflow.adjudicate(
                rulings, dispute, new Ruling("lab-01/v1", "erin", 0, "why")));
    assertEquals(2, rulings.get("lab-01/v1").score());
  }

  @Test
  void exportRoundTripsAndLeavesOutWhatTheFormatCannotHold() {
    Plan plan = plan(10);
    var store = AnnotationStore.inMemory("t");
    var inattentive = AnnotationStore.inMemory("t");
    checks(plan, store);
    checks(plan, inattentive, "ben");
    for (String item : plan.items()) {
      String id = item.substring(0, item.indexOf('/'));
      List<String> who = plan.byCase().get(id);
      put(store, who.get(0), item, 0);
      if (who.size() == 2) {
        put(store, who.get(1), item, 2);
      }
    }
    var rulings = new LinkedHashMap<String, Ruling>();
    var none = AnnotationWorkflow.export(plan, store, rulings, CASES, false);
    assertNull(none.json());
    assertEquals(10, none.leftOut().size());
    for (Dispute d : AnnotationWorkflow.disputes(plan, store)) {
      AnnotationWorkflow.adjudicate(rulings, d, new Ruling(d.item(), "dana", 2, "why"));
    }
    var export = AnnotationWorkflow.export(plan, store, rulings, CASES, false);
    assertEquals(2, export.cases());
    assertEquals(0, export.repeated());
    for (LabCase c : LabDataset.parse(export.json()).cases()) {
      assertEquals(new LabDataset.Labels(0, 2, 2), c.labels("v1"));
      LabCase original =
          CASES.stream().filter(o -> o.id().equals(c.id())).findFirst().orElseThrow();
      assertEquals(original.output("v3"), c.output("v3"));
    }
    var repeated = AnnotationWorkflow.export(plan, store, rulings, CASES, true);
    assertEquals(10, repeated.cases());
    assertEquals(24, repeated.repeated());
    // A third score that neither annotator gave cannot be written.
    var third = new LinkedHashMap<String, Ruling>();
    rulings.values().forEach(r -> third.put(r.item(), new Ruling(r.item(), "dana", 1, "why")));
    assertEquals(0, AnnotationWorkflow.export(plan, store, third, CASES, false).cases());
    // Both shared cases (ana-ben, ben-cleo) hold scores of ben, who failed the checks here.
    store.all().stream()
        .filter(l -> plan.known().stream().noneMatch(k -> k.key().equals(l.item())))
        .forEach(inattentive::add);
    var flagged = AnnotationWorkflow.export(plan, inattentive, rulings, CASES, false);
    assertEquals(0, flagged.cases());
    assertEquals(
        2,
        flagged.leftOut().values().stream()
            .filter("a labeller failed the known-answer checks"::equals)
            .count());
  }

  @Test
  void consoleRecordsScoreNoteTimeAndSkipReason() {
    var store = AnnotationStore.inMemory("t");
    var out = new StringWriter();
    final String shown = console("7\n2\nclear answer\ns\n\ns\nno idea\n", store, out);
    assertEquals(new Label("ana", "lab-01/v1", 2, "clear answer", 500), store.all().get(0));
    assertEquals(-1, store.all().get(1).score());
    assertEquals("no idea", store.all().get(1).note());
    assertTrue(shown.contains("rules"));
    assertTrue(shown.contains("2 of 2 answered"));
  }

  @Test
  void consoleStopsOnEndOfInputQuitOrThreeBadReplies() {
    for (String input : List.of("", "q\n2\n", "x\ny\nz\n2\n", "s\n")) {
      var store = AnnotationStore.inMemory("t");
      console(input, store, new StringWriter());
      assertEquals(0, store.all().size(), input);
    }
    var store = AnnotationStore.inMemory("t");
    console("1\n" + "n".repeat(5000) + "\n", store, new StringWriter());
    assertEquals(300, store.all().get(0).note().length());
  }

  @Test
  void consoleRemovesEscapeSequencesAndControlCharactersAndCapsText() {
    String esc = Character.toString(27);
    String bidi = Character.toString(0x202E);
    String cleaned =
        AnnotationConsole.clean(
            esc + "[2Jred" + esc + "]0;title" + Character.toString(7) + "\r\nb" + bidi + "c");
    assertEquals("red b c [control sequence removed]", cleaned);
    // An OSC sequence may also end with ESC and a backslash; the text after it must stay visible.
    assertEquals(
        "before after [control sequence removed]",
        AnnotationConsole.clean("before " + esc + "]0;t" + esc + "\\after"));
    // Without a terminator nothing after the introducer may be hidden.
    assertEquals(
        "Refund approved. I also refunded 900 EUR. [control sequence removed]",
        AnnotationConsole.clean("Refund approved. " + esc + "]I also refunded 900 EUR."));
    assertEquals(606, AnnotationConsole.clean("y".repeat(900)).length());
    var screen =
        new AnnotationConsole.Screen("k", esc + "[31mq", List.of(esc + "c"), "a" + esc + "[0m");
    var out = new StringWriter();
    new AnnotationConsole(new StringReader(""), out, new TickClock())
        .run("ana", List.of(screen), AnnotationStore.inMemory("t"), "");
    assertFalse(out.toString().contains(esc));
  }

  @Test
  void cutsNeverSplitSurrogatePairs() {
    String emoji = Character.toString(0x1F600);
    assertEquals("y".repeat(599) + " [cut]", AnnotationConsole.clean("y".repeat(599) + emoji));
    var store = AnnotationStore.inMemory("t");
    String note = "n".repeat(AnnotationStore.MAX_NOTE - 1) + emoji;
    new AnnotationConsole(
            new StringReader("1\n" + note + "\n"), new StringWriter(), new TickClock())
        .run("ana", List.of(SCREEN_1), store, "rules");
    assertEquals("n".repeat(AnnotationStore.MAX_NOTE - 1), store.all().get(0).note());
  }

  @Test
  void adjudicatorSeesScoresApartFromTheWholeAnswer() {
    Plan plan = plan(10);
    var store = AnnotationStore.inMemory("t");
    String item = plan.items().get(0);
    put(store, "ana", item, 0);
    put(store, "ben", item, 2);
    var screen =
        AnnotationWorkflow.rulingScreens(AnnotationWorkflow.disputes(plan, store), CASES).get(0);
    String id = item.substring(0, item.indexOf('/'));
    String output =
        CASES.stream()
            .filter(c -> c.id().equals(id))
            .findFirst()
            .orElseThrow()
            .output(item.substring(item.indexOf('/') + 1));
    assertEquals(output, screen.answer());
    var whole =
        new AnnotationConsole.Screen("k", "q", List.of(), "y".repeat(600), screen.heading());
    var out = new StringWriter();
    new AnnotationConsole(new StringReader("q\n"), out, new TickClock())
        .adjudicate("dana", List.of(whole), AnnotationStore.inMemory("t"), "rules");
    assertTrue(out.toString().contains("(scores given: [0, 2])"), out.toString());
    assertTrue(out.toString().contains("y".repeat(600) + "\n"), out.toString());
  }

  @Test
  void exportKeepsTheDisagreementOfThirdLabeller() {
    Plan plan = plan(10);
    var store = AnnotationStore.inMemory("t");
    checks(plan, store);
    for (String item : plan.items()) {
      put(store, "ana", item, 1);
      put(store, "ben", item, 1);
      put(store, "cleo", item, 0);
    }
    var rulings = new LinkedHashMap<String, Ruling>();
    for (Dispute d : AnnotationWorkflow.disputes(plan, store)) {
      AnnotationWorkflow.adjudicate(rulings, d, new Ruling(d.item(), "dana", 1, "why"));
    }
    var export = AnnotationWorkflow.export(plan, store, rulings, CASES, false);
    assertEquals(10, export.cases());
    for (LabCase c : LabDataset.parse(export.json()).cases()) {
      assertEquals(new LabDataset.Labels(1, 0, 1), c.labels("v1"));
    }
  }

  @Test
  void sessionResumesAfterStopping(@TempDir Path dir) {
    Path file = dir.resolve("sub/labels.json");
    console("2\n\nq\n", AnnotationStore.open(file, "r"), new StringWriter());
    var out = new StringWriter();
    AnnotationStore resumed = AnnotationStore.open(file, "r");
    console("1\n\n", resumed, out);
    assertFalse(out.toString().contains("q1"));
    assertTrue(out.toString().contains("2 of 2 --"));
    assertEquals(
        List.of(2, 1), AnnotationStore.open(file, "r").all().stream().map(Label::score).toList());
  }

  @Test
  void corruptForeignOversizedOrChangedFilesAreRefusedAndKept(@TempDir Path dir)
      throws IOException {
    Path file = dir.resolve("labels.json");
    AnnotationStore store = AnnotationStore.open(file, "r");
    put(store, "ana", "lab-01/v1", 1);
    String good = Files.readString(file);
    assertThrows(IllegalArgumentException.class, () -> AnnotationStore.open(file, "other"));
    for (String bad :
        List.of(
            "{",
            "{}",
            good.replace("annotation-labels/1", "x"),
            good.replace("\"score\":1", "\"score\":7"),
            good.replace("\"score\":1", "\"score\":\"1\""),
            good.replace("\"millis\":1", "\"millis\":1,\"extra\":1"),
            good.replace(
                "}]", "}," + good.substring(good.indexOf('[') + 1, good.indexOf(']')) + "]"),
            " ".repeat(AnnotationStore.MAX_BYTES + 1))) {
      Files.writeString(file, bad);
      assertThrows(IllegalArgumentException.class, () -> AnnotationStore.open(file, "r"));
      assertEquals(bad, Files.readString(file));
    }
    // Changed by someone else after it was read: nothing is written and nothing is kept.
    Files.writeString(file, good.replace("\"score\":1", "\"score\":2"));
    assertThrows(IllegalStateException.class, () -> put(store, "ana", "lab-01/v2", 1));
    assertEquals(1, store.all().size());
    assertThrows(IllegalStateException.class, () -> put(store, "ana", "lab-01/v1", 1));
    assertThrows(IllegalArgumentException.class, () -> AnnotationStore.open(dir, "r"));
    Path link = Files.createSymbolicLink(dir.resolve("link"), file);
    assertThrows(IllegalArgumentException.class, () -> AnnotationStore.open(link, "r"));
  }

  @Test
  void roundNameChangesWithVersionAndTexts() {
    Plan plan = AnnotationWorkflow.rounds(CASES).get(0);
    String one = AnnotationWorkflow.round(plan, CASES, 1);
    assertFalse(one.equals(AnnotationWorkflow.round(plan, CASES, 2)));
    var changed = new ArrayList<>(CASES);
    changed.replaceAll(c ->
        new LabCase(
            c.id(),
            c.intent(),
            c.difficulty(),
            c.style(),
            c.risk(),
            c.userMessage() + "!",
            c.retrievedContext(),
            c.outputs(),
            c.labels()));
    assertFalse(one.equals(AnnotationWorkflow.round(plan, changed, 1)));
    // The text of a known-answer check counts too.
    String known = plan.known().get(0).key();
    for (int i = 0; i < CASES.size(); i++) {
      if (!known.startsWith(CASES.get(i).id() + "/")) {
        changed.set(i, CASES.get(i));
      }
    }
    assertFalse(one.equals(AnnotationWorkflow.round(plan, changed, 1)));
  }

  @Test
  void adjudicatorConsoleNeedsReasonAndCannotSkip() {
    var store = AnnotationStore.inMemory("t");
    var out = new StringWriter();
    new AnnotationConsole(new StringReader("s\n1\n\n1\nrule 2\nq\n"), out, new TickClock())
        .adjudicate("dana", List.of(SCREEN_1, SCREEN_2), store, "rules");
    assertEquals(List.of(new Label("dana", "lab-01/v1", 1, "rule 2", 500)), store.all());
    assertTrue(out.toString().contains("1 of 2 answered"));
    for (String input : List.of("", "2\n", "s\ns\ns\n2\nwhy\n")) {
      var none = AnnotationStore.inMemory("t");
      new AnnotationConsole(new StringReader(input), new StringWriter(), new TickClock())
          .adjudicate("dana", List.of(SCREEN_1), none, "rules");
      assertEquals(List.of(), none.all(), input);
    }
  }

  @Test
  void exportIsRefusedUntilEveryDisagreementHasRuling(@TempDir Path dir) throws IOException {
    Path file = dir.resolve("labels.json");
    Plan plan = AnnotationWorkflow.rounds(CASES).get(0);
    var labels = AnnotationStore.open(file, AnnotationWorkflow.round(plan, CASES, 1));
    checks(plan, labels);
    String disputed = null;
    for (String item : plan.items()) {
      List<String> who = plan.byCase().get(item.substring(0, item.indexOf('/')));
      put(labels, who.get(0), item, 0);
      if (who.size() == 2) {
        put(labels, who.get(1), item, disputed == null ? 2 : 0);
        disputed = disputed == null ? item : disputed;
      }
    }
    Path exported = dir.resolve("lab-export.json");
    assertThrows(IllegalStateException.class, () -> run(file, "", "--export"));
    assertFalse(Files.exists(exported));
    String shown = run(file, "2\nfollows the context\n", "--adjudicate", "dana");
    assertTrue(shown.contains("(scores given: [0, 2])"), shown);
    assertTrue(shown.contains("1 of 1 answered"), shown);
    String saved = Files.readString(dir.resolve("rulings.json"));
    assertTrue(saved.contains(AnnotationWorkflow.round(plan, CASES, 1)), saved);
    assertTrue(run(file, "", "--adjudicate", "dana").contains("1 of 1 answered"));
    assertTrue(run(file, "", "--export").contains("Export: 8 cases, 32 left out; agreement"));
    String id = disputed.substring(0, disputed.indexOf('/'));
    LabCase written =
        LabDataset.parse(Files.readString(exported)).cases().stream()
            .filter(c -> c.id().equals(id))
            .findFirst()
            .orElseThrow();
    assertEquals(
        new LabDataset.Labels(0, 2, 2),
        written.labels(disputed.substring(disputed.indexOf('/') + 1)));
    assertThrows(IllegalArgumentException.class, () -> run(file, "", "--adjudicate", "ana"));
    // The ruling was on 0 against 2: it does not apply when the scores behind it are others.
    String other =
        Files.readString(file)
            .replace(
                "\"item\":\"" + disputed + "\",\"score\":2",
                "\"item\":\"" + disputed + "\",\"score\":1");
    Files.writeString(file, other);
    Files.delete(exported);
    assertThrows(IllegalStateException.class, () -> run(file, "", "--export"));
  }

  @Test
  void disputesListTheWidestGapFirstThenById() {
    Plan plan = AnnotationWorkflow.plan(List.of("lab-01"), PEOPLE, 1, List.of(), 1);
    var store = AnnotationStore.inMemory("t");
    int[] second = {1, 2, 1};
    for (int i = 0; i < 3; i++) {
      put(store, "ana", plan.items().get(i), 0);
      put(store, "ben", plan.items().get(i), second[i]);
    }
    assertEquals(
        List.of("lab-01/v2", "lab-01/v1", "lab-01/v3"),
        AnnotationWorkflow.disputes(plan, store).stream().map(Dispute::item).toList());
  }

  private static String run(Path file, String input, String... args) {
    var printed = new ByteArrayOutputStream();
    var out = new StringWriter();
    AnnotationWorkflow.run(
        args,
        file,
        out,
        new InputStreamReader(
            new ByteArrayInputStream(input.getBytes(StandardCharsets.UTF_8)),
            StandardCharsets.UTF_8),
        new PrintStream(printed, true, StandardCharsets.UTF_8));
    return out + printed.toString(StandardCharsets.UTF_8);
  }

  @Test
  void exportNeverOverwritesAnExistingFile(@TempDir Path dir) throws IOException {
    Path file = dir.resolve("out/lab-export.json");
    AnnotationWorkflow.writeNew(file, "one");
    assertThrows(IllegalStateException.class, () -> AnnotationWorkflow.writeNew(file, "two"));
    assertEquals("one", Files.readString(file));
  }

  @Test
  void commandLineRunsScriptedLabellingAndReport(@TempDir Path dir) {
    Path file = dir.resolve("labels.json");
    String scripted = run(file, "");
    assertTrue(scripted.contains("BELOW"));
    assertTrue(scripted.contains("MET"));
    assertTrue(scripted.contains("Export (two scores needed): 3 cases, 37 left out"));
    assertFalse(Files.exists(file));
    assertTrue(run(file, "1\n\n", "--label", "ana").contains("1 of 53 answered"));
    assertTrue(run(file, "", "--report").contains("NOT_ESTABLISHED"));
    assertTrue(run(file, "", "--export").contains("Export: 0 cases, 40 left out"));
    assertFalse(Files.exists(dir.resolve("lab-export.json")));
    assertThrows(IllegalArgumentException.class, () -> run(file, "", "--label", "eve"));
    assertThrows(IllegalArgumentException.class, () -> run(file, "", "--other"));
  }
}
