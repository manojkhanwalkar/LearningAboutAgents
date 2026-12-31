package com.learning.agents.ops;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.learning.agents.MainRunner;
import com.learning.agents.graph.ReActTools;
import com.learning.agents.ops.TrajectoryEval.Call;
import com.learning.agents.ops.TrajectoryEval.Score;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class TrajectoryEvalTest {

  private static final Call BURJ = new Call("lookup", "burj khalifa");
  private static final Call EIFFEL = new Call("lookup", "eiffel tower");
  private static final Call DIVIDE = new Call("calculate", "828 / 330");
  private static final List<Call> EXPECTED = List.of(BURJ, EIFFEL, DIVIDE);

  @Test
  void normalizationIgnoresCaseAndSpaces() {
    var messy =
        List.of(new Call(" Lookup", "  Burj   Khalifa "), new Call("LOOKUP", "Eiffel Tower"));

    assertEquals(new Call("lookup", "burj khalifa"), messy.getFirst().normalized());
    assertTrue(TrajectoryEval.exact(List.of(BURJ, EIFFEL), messy));
  }

  @Test
  void exactNeedsSameCallsInSameOrder() {
    assertTrue(TrajectoryEval.exact(EXPECTED, EXPECTED));
    assertFalse(TrajectoryEval.exact(EXPECTED, List.of(EIFFEL, BURJ, DIVIDE)));
    assertFalse(TrajectoryEval.exact(EXPECTED, List.of(BURJ, BURJ, EIFFEL, DIVIDE)));
  }

  @Test
  void inOrderAllowsExtraCallsButNotReordering() {
    assertTrue(TrajectoryEval.inOrder(EXPECTED, List.of(BURJ, BURJ, EIFFEL, DIVIDE)));
    assertTrue(TrajectoryEval.inOrder(EXPECTED, List.of(BURJ, DIVIDE, EIFFEL, DIVIDE)));
    assertFalse(TrajectoryEval.inOrder(EXPECTED, List.of(EIFFEL, BURJ, DIVIDE)));
    assertFalse(TrajectoryEval.inOrder(EXPECTED, List.of(BURJ, EIFFEL)));
  }

  @Test
  void anyOrderComparesSetsOfCalls() {
    assertTrue(TrajectoryEval.anyOrder(EXPECTED, List.of(DIVIDE, EIFFEL, BURJ, BURJ)));
    assertFalse(TrajectoryEval.anyOrder(EXPECTED, List.of(BURJ, EIFFEL)));
    assertFalse(
        TrajectoryEval.anyOrder(
            EXPECTED,
            List.of(BURJ, EIFFEL, DIVIDE, BURJ.normalized(), new Call("calculate", "1 + 1"))));
  }

  @Test
  void redundantAndForbiddenCountCalls() {
    var calls = List.of(BURJ, new Call("Lookup", "Burj Khalifa"), BURJ, DIVIDE);

    assertEquals(2, TrajectoryEval.redundant(calls));
    assertEquals(1, TrajectoryEval.forbidden(Set.of("calculate"), calls));
    assertEquals(0, TrajectoryEval.forbidden(Set.of(), calls));
  }

  @Test
  void forbiddenToolNamesAreNormalizedToo() {
    var calls = List.of(BURJ, DIVIDE);

    assertEquals(1, TrajectoryEval.forbidden(Set.of(" Calculate "), calls));
  }

  @Test
  void answerCheckMatchesWholeNumbersIgnoringCase() {
    var everest = TrajectoryEval.GOLDEN.get(1);
    var path = List.of(new Call("lookup", "mount everest"));

    assertFalse(TrajectoryEval.score(everest, path, "It is 88490 metres.").answerPass());
    assertTrue(TrajectoryEval.score(everest, path, "It is 8849 metres.").answerPass());
    var named = new TrajectoryEval.Case("n", "q", List.of(), Set.of(), "Everest");
    assertTrue(TrajectoryEval.score(named, List.of(), "mount everest").answerPass());
  }

  @Test
  void emptyTrajectory() {
    assertFalse(TrajectoryEval.exact(EXPECTED, List.of()));
    assertFalse(TrajectoryEval.inOrder(EXPECTED, List.of()));
    assertFalse(TrajectoryEval.anyOrder(EXPECTED, List.of()));
    assertEquals(0, TrajectoryEval.redundant(List.of()));
    assertTrue(TrajectoryEval.exact(List.of(), List.of()));
    assertTrue(TrajectoryEval.inOrder(List.of(), List.of()));
  }

  @Test
  void carefulScoresFullMarks() throws Exception {
    var scores = TrajectoryEval.evaluate(TrajectoryEval.careful(), TrajectoryEval.GOLDEN);

    assertEquals(TrajectoryEval.GOLDEN.size(), scores.size());
    for (Score s : scores) {
      assertTrue(s.exact() && s.inOrder() && s.anyOrder() && s.answerPass(), s.toString());
      assertEquals(0, s.redundant() + s.forbidden(), s.toString());
    }
    assertTrue(TrajectoryEval.hiddenFailures(scores).isEmpty());
  }

  @Test
  void sloppyPassesEveryAnswerButFailsRedundantAndForbiddenChecks() throws Exception {
    var scores = TrajectoryEval.evaluate(TrajectoryEval.sloppy(), TrajectoryEval.GOLDEN);

    assertTrue(scores.stream().allMatch(Score::answerPass));
    var ratio = scores.get(0);
    assertEquals(1, ratio.redundant());
    assertFalse(ratio.exact());
    assertTrue(ratio.inOrder());
    var everest = scores.get(1);
    assertEquals(1, everest.forbidden());
    assertFalse(everest.anyOrder());
    assertEquals(List.of("ratio", "everest"), TrajectoryEval.hiddenFailures(scores));
  }

  @Test
  void recorderCapturesCallsInOrderWithoutChangingResults() {
    var calls = new ArrayList<Call>();
    var tools = TrajectoryEval.recording(ReActTools.defaults(), calls);
    var originals = ReActTools.defaults();

    String looked = tools.get(0).fn().apply("Eiffel Tower");
    String computed = tools.get(1).fn().apply("6 * 7");

    assertEquals(originals.get(0).fn().apply("Eiffel Tower"), looked);
    assertEquals("42", computed);
    assertEquals(
        List.of(new Call("lookup", "Eiffel Tower"), new Call("calculate", "6 * 7")), calls);
    assertEquals(originals.get(0).description(), tools.get(0).description());
  }

  @Test
  void unknownQuestionFailsTheAnswerCheck() throws Exception {
    var odd = new TrajectoryEval.Case("odd", "What is love?", List.of(BURJ), Set.of(), "baby");

    var score = TrajectoryEval.evaluate(TrajectoryEval.careful(), List.of(odd)).getFirst();

    assertFalse(score.answerPass());
    assertFalse(score.inOrder());
    assertTrue(TrajectoryEval.hiddenFailures(List.of(score)).isEmpty());
  }

  @Test
  void tableHasTotalsAndUsesRootLocale() {
    var scores =
        List.of(
            new Score("a", true, true, true, 0, 0, true),
            new Score("b", false, true, false, 2, 1, false));

    String table = TrajectoryEval.table("x", scores);

    assertTrue(table.startsWith("Candidate: x\n"));
    assertTrue(table.contains("total    1/2    2/2       1/2        2          1          1/2"));
  }

  @Test
  void mainNamesTheHiddenFailures() throws Exception {
    String out = MainRunner.run(TrajectoryEval::main);

    assertTrue(out.contains("Every passing answer also took a clean path."));
    assertTrue(out.contains("Answer passed but trajectory failed: ratio, everest"));
  }

  @Test
  void oneFailedModelCallIsAnErrorRowNotAnAbort() throws Exception {
    var calls = new java.util.concurrent.atomic.AtomicInteger();
    var careful = TrajectoryEval.careful();
    var scores =
        TrajectoryEval.evaluate(
            p -> {
              if (calls.incrementAndGet() == 1) {
                throw new IllegalStateException("down");
              }
              return careful.apply(p);
            },
            TrajectoryEval.GOLDEN);
    assertEquals(TrajectoryEval.GOLDEN.size(), scores.size());
    assertFalse(scores.get(0).answerPass());
    assertTrue(TrajectoryEval.table("x", scores).contains("error"));
    assertTrue(scores.get(1).answerPass());
  }

  @Test
  void failedRunIsNeverCountedAsGoodPath() throws Exception {
    var scores =
        TrajectoryEval.evaluate(
            p -> {
              throw new IllegalStateException("down");
            },
            List.of(new TrajectoryEval.Case("none", "Say hello", List.of(), Set.of(), "hello")));
    assertFalse(scores.get(0).trajectoryPass());
    var total =
        TrajectoryEval.table("x", scores).lines().filter(l -> l.startsWith("total")).findFirst();
    assertTrue(total.orElseThrow().matches("total +0/1 +0/1 +0/1 .*"), total.toString());
  }
}
