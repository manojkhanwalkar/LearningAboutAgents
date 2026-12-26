package com.learning.agents.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.learning.agents.eval.HumanLabelJudge.Annotator;
import com.learning.agents.eval.LabDataset.LabCase;
import com.learning.agents.eval.Verdict.Confidence;
import org.junit.jupiter.api.Test;

class OtherJudgesTest {

  private static final LabCase CASE =
      LabDataset.load().cases().stream()
          .filter(c -> c.labels("v2").disagree())
          .findFirst()
          .orElseThrow();

  @Test
  void humanLabelJudgeReturnsEachAnnotatorsLabelForTheMatchingVersion() {
    for (String version : LabDataset.VERSIONS) {
      var labels = CASE.labels(version);
      String output = CASE.output(version);
      assertEquals(
          labels.annotator1(),
          new HumanLabelJudge(Annotator.ANNOTATOR1).judge(CASE, output).score());
      assertEquals(
          labels.annotator2(),
          new HumanLabelJudge(Annotator.ANNOTATOR2).judge(CASE, output).score());
      assertEquals(
          labels.adjudicated(),
          new HumanLabelJudge(Annotator.ADJUDICATED).judge(CASE, output).score());
    }
    assertEquals("human adjudicated", new HumanLabelJudge(Annotator.ADJUDICATED).name());
  }

  @Test
  void humanLabelJudgeIsInvalidForTextThatIsNotAnOutputOfTheCase() {
    Verdict v = new HumanLabelJudge(Annotator.ADJUDICATED).judge(CASE, "something else");
    assertFalse(v.valid());
    assertEquals(Verdict.INVALID_SCORE, v.score());
  }

  @Test
  void codeCheckJudgeGivesTwoOrZeroWithHighConfidence() {
    var judge =
        new CodeCheckJudge("mentions 10 business days", s -> s.contains("10 business days"));
    Verdict pass = judge.judge(CASE, "within 10 business days");
    assertEquals(2, pass.score());
    assertEquals(Confidence.HIGH, pass.confidence());
    Verdict fail = judge.judge(CASE, "soon");
    assertTrue(fail.valid());
    assertEquals(0, fail.score());
    assertEquals("code check mentions 10 business days", judge.name());
  }

  @Test
  void codeCheckJudgeIsInvalidWhenTheCheckThrows() {
    var judge =
        new CodeCheckJudge(
            "boom",
            s -> {
              throw new IllegalStateException("x");
            });
    assertFalse(judge.judge(CASE, "a").valid());
  }

  @Test
  void verdictKeepsScoreAndValidFlagConsistent() {
    assertThrows(IllegalArgumentException.class, () -> new Verdict(3, "r", Confidence.LOW, true));
    assertThrows(IllegalArgumentException.class, () -> new Verdict(-1, "r", Confidence.LOW, true));
    assertThrows(IllegalArgumentException.class, () -> new Verdict(1, "r", Confidence.LOW, false));
    assertEquals("", new Verdict(1, null, Confidence.LOW, true).reason());
    assertEquals(0, Verdict.of(0, "r", Confidence.LOW).score());
    assertFalse(Verdict.invalid("why").valid());
  }
}
