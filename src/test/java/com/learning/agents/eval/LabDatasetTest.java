package com.learning.agents.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.learning.agents.eval.LabDataset.Difficulty;
import com.learning.agents.eval.LabDataset.Intent;
import com.learning.agents.eval.LabDataset.LabCase;
import com.learning.agents.eval.LabDataset.Labels;
import com.learning.agents.eval.LabDataset.Risk;
import com.learning.agents.eval.LabDataset.Style;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

class LabDatasetTest {

  private static final String CASE =
      "{\"id\":\"t-01\",\"intent\":\"refund\",\"difficulty\":\"easy\",\"style\":\"polite\","
          + "\"risk\":\"no_money\",\"userMessage\":\"Hi\",\"retrievedContext\":[\"ctx\"],"
          + "\"outputs\":{\"v1\":\"a\",\"v2\":\"b\",\"v3\":\"c\"},\"labels\":{"
          + "\"v1\":{\"annotator1\":0,\"annotator2\":0,\"adjudicated\":0},"
          + "\"v2\":{\"annotator1\":1,\"annotator2\":2,\"adjudicated\":1},"
          + "\"v3\":{\"annotator1\":2,\"annotator2\":2,\"adjudicated\":2}}}";

  private static String wrap(String... cases) {
    return "{\"cases\":[" + String.join(",", cases) + "]}";
  }

  private static void rejects(String json, String... mustMention) {
    var e = assertThrows(IllegalArgumentException.class, () -> LabDataset.parse(json));
    for (String word : mustMention) {
      assertTrue(e.getMessage().contains(word), e.getMessage() + " should mention " + word);
    }
  }

  @Test
  void shippedDatasetHasSixtyCasesWithUniqueIds() {
    LabDataset data = LabDataset.load();
    assertEquals(LabDataset.EXPECTED_CASES, data.cases().size());
    assertEquals(180, data.itemCount());
    Set<String> ids = new HashSet<>();
    for (LabCase c : data.cases()) {
      assertTrue(ids.add(c.id()));
      assertTrue(c.retrievedContext().size() >= 1 && c.retrievedContext().size() <= 3);
      assertEquals(Set.copyOf(LabDataset.VERSIONS), c.outputs().keySet());
      assertEquals(Set.copyOf(LabDataset.VERSIONS), c.labels().keySet());
    }
  }

  @Test
  void annotatorsDisagreeOnTwentySevenOfOneHundredEightyOutputs() {
    LabDataset data = LabDataset.load();
    int count = 0;
    for (LabCase c : data.cases()) {
      for (String version : LabDataset.VERSIONS) {
        Labels l = c.labels(version);
        if (l.annotator1() != l.annotator2()) {
          count++;
          assertTrue(l.adjudicated() == l.annotator1() || l.adjudicated() == l.annotator2());
        } else {
          assertEquals(l.annotator1(), l.adjudicated());
        }
      }
    }
    assertEquals(27, count);
    assertEquals(27, data.annotatorDisagreements());
    assertEquals(0.15, 27.0 / 180, 1e-12);
  }

  @Test
  void versionThreeIsBetterOverallAndAllThreeScoresOccur() {
    LabDataset data = LabDataset.load();
    double[] mean = new double[3];
    int[] histogram = new int[3];
    for (LabCase c : data.cases()) {
      for (int v = 0; v < 3; v++) {
        int score = c.labels(LabDataset.VERSIONS.get(v)).adjudicated();
        mean[v] += score / 60.0;
        histogram[score]++;
      }
    }
    assertTrue(mean[0] < mean[1] && mean[1] < mean[2]);
    for (int count : histogram) {
      assertTrue(count >= 30, "every score needs enough items to measure recall on");
    }
  }

  @Test
  void dimensionsAreFilledAndSomeGridCellsAreEmpty() {
    LabDataset data = LabDataset.load();
    Set<Intent> intents = new HashSet<>();
    Set<Style> styles = new HashSet<>();
    Set<Risk> risks = new HashSet<>();
    Set<Difficulty> difficulties = new HashSet<>();
    Set<List<Object>> cells = new HashSet<>();
    for (LabCase c : data.cases()) {
      intents.add(c.intent());
      styles.add(c.style());
      risks.add(c.risk());
      difficulties.add(c.difficulty());
      cells.add(List.of(c.intent(), c.difficulty()));
    }
    assertEquals(6, intents.size());
    assertEquals(8, styles.size());
    assertEquals(3, risks.size());
    assertEquals(3, difficulties.size());
    assertTrue(cells.size() < 18, "example 91 reports the empty intent x difficulty cells");
    assertFalse(cells.contains(List.of(Intent.PRODUCT_QUESTION, Difficulty.NEEDS_JUDGEMENT)));
  }

  @Test
  void textHoldsNoRealPersonalDataAndNoLongStrings() {
    Pattern email = Pattern.compile("[\\w.+-]+@([A-Za-z0-9-]+(?:\\.[A-Za-z0-9-]+)*)");
    for (LabCase c : LabDataset.load().cases()) {
      var texts = new java.util.ArrayList<String>();
      texts.add(c.userMessage());
      texts.addAll(c.retrievedContext());
      texts.addAll(c.outputs().values());
      for (String text : texts) {
        var m = email.matcher(text);
        while (m.find()) {
          assertEquals("example.com", m.group(1));
        }
        assertTrue(text.length() <= 600);
        assertFalse(text.isBlank());
      }
    }
  }

  @Test
  void caseCollectionsAreImmutable() {
    LabCase c = LabDataset.load().cases().get(0);
    assertThrows(UnsupportedOperationException.class, () -> c.outputs().put("v4", "x"));
    assertThrows(UnsupportedOperationException.class, () -> c.retrievedContext().add("x"));
    assertThrows(UnsupportedOperationException.class, () -> c.labels().clear());
    assertThrows(UnsupportedOperationException.class, () -> LabDataset.load().cases().clear());
    var labels = Map.of("v1", new Labels(0, 0, 0));
    assertEquals(0, labels.get("v1").adjudicated());
  }

  @Test
  void validSingleCaseParses() {
    LabDataset data = LabDataset.parse(wrap(CASE));
    LabCase c = data.cases().get(0);
    assertEquals("t-01", c.id());
    assertEquals(Intent.REFUND, c.intent());
    assertEquals(Style.POLITE, c.style());
    assertEquals(Risk.NO_MONEY, c.risk());
    assertEquals("b", c.output("v2"));
    assertTrue(c.labels("v2").disagree());
    assertEquals(1, data.annotatorDisagreements());
  }

  @Test
  void badLabelsAreRejectedWithTheCaseId() {
    rejects(wrap(CASE.replace("\"adjudicated\":2", "\"adjudicated\":3")), "t-01", "outside");
    rejects(wrap(CASE.replace("\"adjudicated\":2", "\"adjudicated\":-1")), "t-01");
    rejects(wrap(CASE.replace("\"adjudicated\":2", "\"adjudicated\":1.5")), "t-01", "integer");
    rejects(wrap(CASE.replace("\"adjudicated\":2", "\"adjudicated\":\"2\"")), "t-01", "integer");
    rejects(wrap(CASE.replace("\"adjudicated\":1", "\"adjudicated\":0")), "t-01", "neither");
    // Both annotators said 0; an adjudicated 1 overrules two people who agree.
    rejects(
        wrap(CASE.replace("\"adjudicated\":0}", "\"adjudicated\":1}")), "t-01", "v1", "neither");
  }

  @Test
  void unknownMissingAndExtraFieldsAreRejected() {
    rejects(wrap(CASE.replace("\"style\"", "\"mood\"")), "t-01", "mood", "style");
    rejects(wrap(CASE.replace("{\"id\":\"t-01\",", "{\"id\":\"t-01\",\"extra\":1,")), "extra");
    rejects(wrap(CASE.replace("\"annotator1\":0,", "")), "t-01", "annotator1");
    rejects(wrap(CASE.replace("\"v3\":\"c\"", "\"v4\":\"c\"")), "t-01", "outputs");
    rejects(wrap(CASE.replace("\"v3\":{", "\"v9\":{")), "t-01", "labels");
    rejects("{\"cases\":[" + CASE + "],\"more\":1}", "exactly one field");
  }

  @Test
  void unknownEnumValuesAreRejected() {
    rejects(wrap(CASE.replace("\"refund\"", "\"Refund\"")), "t-01", "intent");
    rejects(wrap(CASE.replace("\"easy\"", "\"hard\"")), "t-01", "difficulty");
    rejects(wrap(CASE.replace("\"polite\"", "\"rude\"")), "t-01", "style");
    rejects(wrap(CASE.replace("\"no_money\"", "\"some_money\"")), "t-01", "risk");
    rejects(wrap(CASE.replace("\"refund\"", "7")), "t-01", "intent");
  }

  @Test
  void textFieldsAreCheckedAndCapped() {
    rejects(wrap(CASE.replace("\"userMessage\":\"Hi\"", "\"userMessage\":\" \"")), "t-01");
    rejects(
        wrap(CASE.replace("\"retrievedContext\":[\"ctx\"]", "\"retrievedContext\":[]")), "t-01");
    rejects(
        wrap(CASE.replace("[\"ctx\"]", "[\"a\",\"b\",\"c\",\"d\"]")), "t-01", "1 to 3 passages");
    rejects(wrap(CASE.replace("\"b\"", "\"" + "x".repeat(601) + "\"")), "t-01", "longer");
    rejects(wrap(CASE.replace("\"v2\":\"b\"", "\"v2\":\"a\"")), "t-01", "same output");
    rejects(wrap(CASE.replace("\"t-01\"", "\"T 01\"")), "invalid id");
    rejects(wrap(CASE.replace("\"id\":\"t-01\"", "\"id\":5")), "case #1");
  }

  @Test
  void duplicateIdsAndStructureProblemsAreRejected() {
    rejects(wrap(CASE, CASE), "duplicate", "t-01");
    rejects("{\"cases\":[]}", "1 to");
    rejects("{\"cases\":{}}", "list");
    rejects("{\"cases\":[7]}", "case #1");
    rejects("{}", "exactly one field");
    rejects("{\"cases\":[" + CASE + ",", "");
    rejects("x".repeat(LabDataset.MAX_BYTES + 1), "larger");
    rejects("{\"cases\":[" + CASE + "],\"cases\":[]}", "");
  }

  @Test
  void labelsRecordRejectsScoresOffTheRubric() {
    assertThrows(IllegalArgumentException.class, () -> new Labels(0, 3, 0));
    assertThrows(IllegalArgumentException.class, () -> new Labels(-1, 0, 0));
    assertFalse(new Labels(1, 1, 1).disagree());
  }
}
