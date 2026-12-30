package com.learning.agents.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.learning.agents.eval.LabDataset.Difficulty;
import com.learning.agents.eval.LabDataset.Intent;
import com.learning.agents.eval.LabDataset.Risk;
import com.learning.agents.eval.LabDataset.Style;
import com.learning.agents.eval.TestCase.Origin;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.Test;

class TestSetTest {

  private static TestCase base(String id) {
    return new TestCase(
        id,
        Intent.REFUND,
        Difficulty.EASY,
        Style.POLITE,
        Risk.NO_MONEY,
        "question " + id,
        "expected " + id,
        Origin.REAL,
        "");
  }

  @Test
  void caseValidationRefusesBlankAndOversizedFields() {
    assertThrows(IllegalArgumentException.class, () -> base(" "));
    assertThrows(IllegalArgumentException.class, () -> base("x".repeat(TestCase.MAX_ID + 1)));
    var ok = base("a");
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new TestCase(
                "a", null, ok.difficulty(), ok.style(), ok.risk(), "q", "e", Origin.REAL, ""));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new TestCase(
                "a",
                ok.intent(),
                ok.difficulty(),
                ok.style(),
                ok.risk(),
                " ",
                "e",
                Origin.REAL,
                ""));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new TestCase(
                "a",
                ok.intent(),
                ok.difficulty(),
                ok.style(),
                ok.risk(),
                "q".repeat(TestCase.MAX_TEXT + 1),
                "e",
                Origin.REAL,
                ""));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new TestCase(
                "a",
                ok.intent(),
                ok.difficulty(),
                ok.style(),
                ok.risk(),
                "q",
                "",
                Origin.REAL,
                ""));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new TestCase(
                "a", ok.intent(), ok.difficulty(), ok.style(), ok.risk(), "q", "e", null, ""));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new TestCase(
                "a",
                ok.intent(),
                ok.difficulty(),
                ok.style(),
                ok.risk(),
                "q",
                "e",
                Origin.REAL,
                null));
    assertEquals("c1", ok.withCanary("c1").canary());
  }

  @Test
  void originRulesTieTheVersionToTheKind() {
    assertThrows(IllegalArgumentException.class, () -> new Origin(TestCase.Kind.REAL, "v1"));
    assertThrows(IllegalArgumentException.class, () -> new Origin(TestCase.Kind.SYNTHETIC, " "));
    assertThrows(IllegalArgumentException.class, () -> new Origin(null, ""));
    assertThrows(
        IllegalArgumentException.class, () -> Origin.synthetic("v".repeat(TestCase.MAX_ID + 1)));
    assertEquals("gen-2", Origin.synthetic("gen-2").generatorVersion());
  }

  @Test
  void hashChangesWhenAnyFieldOfAnyCaseChanges() {
    var original = base("a");
    var set = TestSet.create("s", List.of(original, base("b")), "start");
    var hash = set.contentHash();
    assertEquals(64, hash.length());
    List<UnaryOperator<TestCase>> edits =
        List.of(
            c -> variant(c, "id", "a2"),
            c -> variant(c, "intent", Intent.COMPLAINT),
            c -> variant(c, "difficulty", Difficulty.NEEDS_LOOKUP),
            c -> variant(c, "style", Style.ANGRY),
            c -> variant(c, "risk", Risk.MONEY_OVER_LIMIT),
            c -> variant(c, "question", "other"),
            c -> variant(c, "expected", "other"),
            c -> variant(c, "origin", Origin.synthetic("g1")),
            c -> variant(c, "canary", "CANARY-1"));
    for (int i = 0; i < edits.size(); i++) {
      var changed = TestSet.create("s", List.of(edits.get(i).apply(original), base("b")), "start");
      assertNotEquals(hash, changed.contentHash(), "field edit " + i + " must change the hash");
    }
    assertEquals(
        hash, TestSet.create("renamed", List.of(base("b"), original), "other").contentHash());
  }

  private static TestCase variant(TestCase c, String field, Object value) {
    return new TestCase(
        field.equals("id") ? (String) value : c.id(),
        field.equals("intent") ? (Intent) value : c.intent(),
        field.equals("difficulty") ? (Difficulty) value : c.difficulty(),
        field.equals("style") ? (Style) value : c.style(),
        field.equals("risk") ? (Risk) value : c.risk(),
        field.equals("question") ? (String) value : c.question(),
        field.equals("expected") ? (String) value : c.expected(),
        field.equals("origin") ? (Origin) value : c.origin(),
        field.equals("canary") ? (String) value : c.canary());
  }

  @Test
  void shiftingTextAcrossFieldBoundaryChangesTheHash() {
    var a =
        new TestCase(
            "x",
            Intent.REFUND,
            Difficulty.EASY,
            Style.POLITE,
            Risk.NO_MONEY,
            "ab",
            "c",
            Origin.REAL,
            "");
    var b =
        new TestCase(
            "x",
            Intent.REFUND,
            Difficulty.EASY,
            Style.POLITE,
            Risk.NO_MONEY,
            "a",
            "bc",
            Origin.REAL,
            "");
    assertNotEquals(
        TestSet.create("s", List.of(a), "r").contentHash(),
        TestSet.create("s", List.of(b), "r").contentHash());
    // One case versus two cases never serialize alike either.
    assertNotEquals(
        TestSet.create("s", List.of(a), "r").contentHash(),
        TestSet.create("s", List.of(a, base("y")), "r").contentHash());
  }

  @Test
  void changesReturnNewVersionsWithChangelogEntries() {
    var v1 = TestSet.create("s", List.of(base("a"), base("b")), "first draft");
    assertEquals(1, v1.version());
    assertEquals(List.of("a", "b"), v1.changelog().get(0).added());
    var v2 = v1.add(List.of(base("c")), "new refund wording");
    var v3 = v2.remove(Set.of("a"), "a was a duplicate of c");
    var v4 = v3.replace(variant(base("b"), "question", "reworded"), "typo fixed");
    assertEquals(4, v4.version());
    assertEquals(List.of("b", "c"), v4.cases().stream().map(TestCase::id).toList());
    assertEquals(4, v4.changelog().size());
    assertEquals(List.of("c"), v2.changelog().get(1).added());
    assertEquals(List.of("a"), v3.changelog().get(2).removed());
    assertEquals(List.of("b"), v4.changelog().get(3).added());
    assertEquals(List.of("b"), v4.changelog().get(3).removed());
    assertEquals("typo fixed", v4.changelog().get(3).reason());
    assertEquals(2, v1.cases().size(), "the old version is unchanged");
    assertEquals(Set.of("b", "c"), v4.ids());
    assertNotEquals(v3.contentHash(), v4.contentHash());
  }

  @Test
  void invalidChangesAreRefused() {
    var set = TestSet.create("s", List.of(base("a")), "start");
    assertThrows(IllegalArgumentException.class, () -> set.add(List.of(base("b")), " "));
    assertThrows(IllegalArgumentException.class, () -> set.add(List.of(base("a")), "dup"));
    assertThrows(IllegalArgumentException.class, () -> set.add(List.of(), "nothing"));
    assertThrows(IllegalArgumentException.class, () -> set.remove(Set.of("zz"), "why"));
    assertThrows(IllegalArgumentException.class, () -> set.remove(Set.of(), "nothing"));
    assertThrows(IllegalArgumentException.class, () -> set.replace(base("zz"), "why"));
    assertThrows(IllegalArgumentException.class, () -> set.remove(Set.of("a"), null));
    assertThrows(
        IllegalArgumentException.class,
        () -> set.remove(Set.of("a"), "r".repeat(TestSet.MAX_REASON + 1)));
    assertThrows(IllegalArgumentException.class, () -> TestSet.create(" ", List.of(), "r"));
    assertThrows(IllegalArgumentException.class, () -> new TestSet("s", 0, List.of(), List.of()));
    assertThrows(
        IllegalArgumentException.class,
        () -> new TestSet("s", 1, List.of(base("a"), base("a")), List.of()));
  }

  @Test
  void setSizesAreBounded() {
    var many = new ArrayList<TestCase>();
    for (int i = 0; i <= TestSet.MAX_CASES; i++) {
      many.add(base("c" + i));
    }
    assertThrows(IllegalArgumentException.class, () -> TestSet.create("s", many, "too big"));
    var entries = new ArrayList<TestSet.ChangeEntry>();
    for (int i = 0; i <= TestSet.MAX_CHANGES; i++) {
      entries.add(new TestSet.ChangeEntry(i + 1, List.of("a"), List.of(), "r"));
    }
    assertThrows(IllegalArgumentException.class, () -> new TestSet("s", 1, List.of(), entries));
    assertTrue(TestSet.create("s", List.of(), "empty start").cases().isEmpty());
    assertFalse(TestSet.create("s", List.of(base("a")), "r").ids().isEmpty());
  }
}
