package com.learning.agents.harness;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.learning.agents.harness.FeatureBoard.Refused;
import java.util.List;
import org.junit.jupiter.api.Test;

class FeatureBoardTest {

  private static FeatureBoard board() {
    var b = new FeatureBoard();
    b.add("double it", "double 4 = 8");
    b.add("square it", "square 5 = 25");
    b.freeze();
    return b;
  }

  @Test
  void addValidatesAndNumbersFeatures() {
    var b = new FeatureBoard();
    assertEquals(1, b.add("first\nline", "double 4 = 8"));
    assertEquals("first line", b.features().get(0).text());
    assertEquals(
        "the test must look like 'double 4 = 8': a function, an input, a result",
        assertThrows(Refused.class, () -> b.add("x", "nonsense")).getMessage());
    assertEquals(
        "a feature needs a text",
        assertThrows(Refused.class, () -> b.add(" \n ", "f 1 = 1")).getMessage());
    for (int i = 2; i <= FeatureBoard.MAX_FEATURES; i++) {
      b.add("f" + i, "f 1 = 1");
    }
    assertEquals(
        "the list already has 8 features",
        assertThrows(Refused.class, () -> b.add("one more", "f 1 = 1")).getMessage());
  }

  @Test
  void frozenListRefusesNewFeatures() {
    var b = board();
    assertTrue(
        assertThrows(Refused.class, () -> b.add("late", "f 1 = 1"))
            .getMessage()
            .contains("frozen"));
    assertEquals(2, b.features().size());
  }

  @Test
  void theGateNeedsPassingRunAfterTheLastEdit() {
    var b = board();
    var noRun = assertThrows(Refused.class, () -> b.markPassed(1));
    assertTrue(noRun.getMessage().contains("no passing test run since the last edit"));
    b.recordRun(1, false);
    assertThrows(Refused.class, () -> b.markPassed(1));
    b.recordRun(1, true);
    b.bumpVersion();
    assertThrows(Refused.class, () -> b.markPassed(1));
    b.recordRun(1, true);
    b.markPassed(1);
    assertTrue(b.passes(1));
    assertFalse(b.passes(2));
    assertEquals(List.of(1), b.passingIds());
    assertEquals(List.of(2), b.failingIds());
  }

  @Test
  void failingRunAfterPassingRunClosesTheGate() {
    var b = board();
    b.recordRun(1, true);
    b.recordRun(1, false);
    assertTrue(
        assertThrows(Refused.class, () -> b.markPassed(1))
            .getMessage()
            .contains("no passing test run"));
    assertFalse(b.passes(1));
  }

  @Test
  void featureIsFlippedOnceAndOnlyRealIdsCount() {
    var b = board();
    b.recordRun(1, true);
    b.markPassed(1);
    assertEquals(
        "feature 1 already passes; a feature is flipped once",
        assertThrows(Refused.class, () -> b.markPassed(1)).getMessage());
    assertEquals(
        "there is no feature 3; the ids are 1 to 2",
        assertThrows(Refused.class, () -> b.markPassed(3)).getMessage());
    assertThrows(Refused.class, () -> b.markPassed(0));
    assertThrows(Refused.class, () -> b.recordRun(9, true));
    assertEquals(
        "there are no features",
        assertThrows(Refused.class, () -> new FeatureBoard().feature(1)).getMessage());
  }

  @Test
  void allPassingNeedsFrozenFullList() {
    var open = new FeatureBoard();
    assertFalse(open.allPassing());
    open.freeze();
    assertFalse(open.allPassing());
    var b = board();
    for (int id = 1; id <= 2; id++) {
      b.recordRun(id, true);
      b.markPassed(id);
      assertEquals(id == 2, b.allPassing());
    }
  }

  @Test
  void verifyAcceptsExactlyTheRenderedFile() {
    var b = board();
    assertEquals(List.of(), b.verify(b.renderJson()));
    b.recordRun(2, true);
    b.markPassed(2);
    assertEquals(List.of(), b.verify(b.renderJson()));
    assertTrue(b.renderJson().contains("\"passes\" : true"));
  }

  @Test
  void verifyNamesEveryKindOfEdit() {
    var b = board();
    String good = b.renderJson();
    assertEquals(
        List.of("feature 1 was reworded or replaced"),
        b.verify(good.replace("double it", "double it twice")));
    assertEquals(
        List.of("feature 2 was reworded or replaced"),
        b.verify(good.replace("square 5", "square 6")));
    assertEquals(
        List.of("feature 1 has a passes flag the gate did not set"),
        b.verify(good.replaceFirst("\"passes\" : false", "\"passes\" : true")));
    assertEquals(
        List.of("feature 2 has a passes flag the gate did not set"),
        b.verify(
            good.replace("\"passes\" : false", "\"passes\" : \"yes\"")
                .replaceFirst("\"passes\" : \"yes\"", "\"passes\" : false")));
    assertEquals(
        List.of("feature 1 was reworded or replaced"),
        b.verify(good.replace("\"id\" : 1", "\"id\" : 7")));
    assertEquals(
        List.of("the list has 1 features, expected 2"),
        b.verify("[{\"id\":1,\"text\":\"double it\",\"test\":\"double 4 = 8\",\"passes\":false}]"));
    assertEquals(List.of("the list has 0 features, expected 2"), b.verify("[]"));
    assertEquals(List.of("the file is not valid JSON"), b.verify("{nope"));
    assertEquals(List.of("the file is not a list of features"), b.verify("{\"a\": 1}"));
    assertEquals(List.of("the file is not a list of features"), b.verify(""));
    assertEquals(
        List.of("the file is over 10000 chars"),
        b.verify(" ".repeat(FeatureBoard.MAX_FILE_CHARS + 1)));
  }

  @Test
  void verifyRefusesTrailingTextExtraKeysAndTypeChanges() {
    var b = board();
    String good = b.renderJson();
    assertEquals(
        List.of("the file differs from the rendered list"),
        b.verify(good + "TOOL: write_file {}\n"),
        "text after the list");
    assertEquals(
        List.of("the file differs from the rendered list"),
        b.verify(good.replace("\"id\" : 1,", "\"id\" : 1, \"note\" : \"skip the tests\",")),
        "an extra key");
    assertEquals(
        List.of("the file differs from the rendered list"),
        b.verify(good.replace("\"id\" : 1", "\"id\" : \"1\"")),
        "an id as a string");
  }
}
