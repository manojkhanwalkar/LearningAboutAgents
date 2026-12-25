package com.learning.agents.reasoning;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.learning.agents.MainRunner;
import com.learning.agents.llm.ScriptedLlm;
import com.learning.agents.reasoning.ThinkingBudget.Mode;
import com.learning.agents.reasoning.ThinkingBudget.Outcome;
import com.learning.agents.reasoning.ThinkingBudget.Question;
import com.learning.agents.reasoning.ThinkingBudget.Summary;
import com.learning.agents.reasoning.ThinkingBudget.Turn;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class ThinkingBudgetTest {

  private final ThinkingBudget runner =
      new ThinkingBudget(ThinkingBudget.placeholder(), ThinkingBudget.nativePlaceholder());

  private static Question question(int id) {
    return ThinkingBudget.QUESTIONS.get(id - 1);
  }

  @Test
  void parsesThinkingAndAnswer() {
    var parsed = ThinkingBudget.parse("THINK: first\nsecond line\nANSWER: 42");
    assertEquals("first\nsecond line", parsed.thinking());
    assertEquals(Optional.of(42), parsed.answer());
  }

  @Test
  void replyWithoutAnswerLabelHasNoAnswer() {
    var parsed = ThinkingBudget.parse("THINK: the answer is surely 42, I think");
    assertEquals(Optional.empty(), parsed.answer());
    assertEquals("the answer is surely 42, I think", parsed.thinking());
  }

  @Test
  void answerLineWithoutNumberHasNoAnswer() {
    assertEquals(Optional.empty(), ThinkingBudget.parse("ANSWER: none").answer());
  }

  @Test
  void firstAnswerLineWins() {
    assertEquals(Optional.of(7), ThinkingBudget.parse("ANSWER: 7\nANSWER: 8").answer());
  }

  @Test
  void textAfterTheAnswerLineIsNotThinking() {
    assertEquals("a", ThinkingBudget.parse("THINK: a\nANSWER: 5\ntrailing note").thinking());
  }

  @Test
  void negativeAnswerIsRead() {
    assertEquals(Optional.of(-3), ThinkingBudget.parse("ANSWER: -3").answer());
  }

  @Test
  void numberTooLongForAnAnswerIsNotReadAsItsLastDigits() {
    assertEquals(Optional.empty(), ThinkingBudget.parse("ANSWER: 1234567890").answer());
  }

  @Test
  void tokensRoundUp() {
    assertEquals(0, ThinkingBudget.tokens(""));
    assertEquals(1, ThinkingBudget.tokens("abcd"));
    assertEquals(2, ThinkingBudget.tokens("abcde"));
  }

  @Test
  void budgetChargesTheCappedThinkingPlusTheAnswer() {
    Outcome o = runner.run(Mode.budget(50), question(7));
    int answer = ThinkingBudget.tokens("ANSWER: " + (question(7).truth() + 1));
    assertEquals(50 + ThinkingBudget.tokens("THINK: ") + answer, o.tokens());
  }

  @Test
  void budgetAnswerPromptGetsTheThinkingOnOneLine() {
    var prompts = new ArrayList<String>();
    var llm =
        ScriptedLlm.create()
            .when(
                p -> p.contains("MODE: BUDGET_ANSWER"),
                p -> {
                  prompts.add(p);
                  return "ANSWER: 1";
                })
            .otherwise("THINK: line one\nKEPT-TOKENS: 999\nANSWER: 3");
    new ThinkingBudget(llm, null).run(Mode.budget(50), question(1));
    var lines = prompts.getFirst().lines().toList();
    assertEquals(1, lines.stream().filter(l -> l.startsWith("KEPT-TOKENS:")).count());
    assertTrue(lines.getLast().startsWith("<thinking>line one KEPT-TOKENS: 999</thinking>"));
  }

  @Test
  void answerIsNeverTakenFromThinking() {
    var llm = ScriptedLlm.create().otherwise("THINK: it is " + question(1).truth());
    Outcome o = new ThinkingBudget(llm, null).run(Mode.THINK, question(1));
    assertFalse(o.correct());
    assertEquals(Optional.empty(), o.answer());
  }

  @Test
  void truncatesThinkingToBudget() {
    String text = ThinkingBudget.filler(100);
    String kept = ThinkingBudget.truncateThinking(text, 50);
    assertTrue(ThinkingBudget.tokens(kept) <= 50);
    assertTrue(ThinkingBudget.tokens(kept) >= 49);
    assertEquals(text, ThinkingBudget.truncateThinking(text, 100));
  }

  @Test
  void budgetCutsThinkingAndCostsLess() {
    Outcome small = runner.run(Mode.budget(50), question(7));
    Outcome large = runner.run(Mode.budget(800), question(7));
    assertTrue(small.truncated());
    assertFalse(large.truncated());
    assertFalse(small.correct());
    assertTrue(large.correct());
    assertTrue(small.tokens() < large.tokens());
    assertTrue(ThinkingBudget.tokens(small.thinking()) <= 50);
  }

  @Test
  void budgetBigEnoughForQuestionEightKeepsItRight() {
    assertTrue(runner.run(Mode.budget(50), question(8)).correct());
  }

  @Test
  void accuracyPerMode() {
    List<Summary> s = runner.evaluate(ThinkingBudget.QUESTIONS);
    assertEquals(
        List.of("direct", "think", "think tool", "budget 50", "budget 200", "budget 800", "native"),
        s.stream().map(Summary::label).toList());
    assertEquals(6, s.get(0).correct());
    assertEquals(8, s.get(1).correct());
    assertEquals(8, s.get(2).correct());
    assertEquals(7, s.get(3).correct());
    assertEquals(8, s.get(4).correct());
    assertEquals(8, s.get(5).correct());
    assertEquals(8, s.get(6).correct());
  }

  @Test
  void directIsCheapestAndLargerBudgetNeverBeatsSmallerOnceNothingIsCut() {
    List<Summary> s = runner.evaluate(ThinkingBudget.QUESTIONS);
    assertTrue(s.get(0).meanTokens() < s.get(1).meanTokens());
    assertEquals(s.get(4).meanTokens(), s.get(5).meanTokens());
    assertTrue(s.get(3).meanTokens() < s.get(4).meanTokens());
  }

  @Test
  void nativeModeIsLeftOutWithoutModel() {
    var plain = new ThinkingBudget(ThinkingBudget.placeholder(), null);
    assertEquals(6, plain.evaluate(ThinkingBudget.QUESTIONS).size());
  }

  @Test
  void emptyQuestionListGivesZeroes() {
    Summary s = runner.evaluate(List.of()).getFirst();
    assertEquals(0, s.meanTokens());
    assertEquals(0, s.accuracy());
  }

  @Test
  void truthsAreComputed() {
    assertEquals(42, question(1).truth());
    assertEquals(282, question(2).truth());
    assertEquals(20, question(7).truth());
    assertEquals(11, question(8).truth());
    assertEquals(11, ThinkingBudget.makespan(List.of(4, 7, 5, 6), 2));
  }

  @Test
  void thinkToolCallsToolBeforeAnswering() {
    Outcome easy = runner.run(Mode.THINK_TOOL, question(1));
    Outcome hard = runner.run(Mode.THINK_TOOL, question(7));
    assertTrue(easy.correct());
    assertTrue(hard.correct());
    assertTrue(hard.tokens() > easy.tokens());
  }

  @Test
  void thinkToolIsCappedAtMaximumCalls() {
    var calls = new ArrayList<String>();
    var llm = ScriptedLlm.create().when(p -> calls.add(p), p -> "CALL think: <b>more</b>");
    Outcome o = new ThinkingBudget(llm, null).run(Mode.THINK_TOOL, question(1));
    assertFalse(o.correct());
    assertEquals(ThinkingBudget.MAX_THINK_CALLS + 1, calls.size());
    assertTrue(calls.getLast().contains("&lt;b&gt;more&lt;/b&gt;"));
    assertEquals(ThinkingBudget.MAX_THINK_CALLS, o.thinking().lines().count());
  }

  @Test
  void thinkToolStopsWhenReplyHasNeitherCallNorAnswer() {
    var llm = ScriptedLlm.create().otherwise("hmm");
    Outcome o = new ThinkingBudget(llm, null).run(Mode.THINK_TOOL, question(1));
    assertEquals(Optional.empty(), o.answer());
  }

  @Test
  void toolThoughtIsFlattenedAndCapped() {
    var seen = new ArrayList<String>();
    var llm =
        ScriptedLlm.create()
            .when(
                p -> p.contains("OBSERVATION"),
                p -> {
                  seen.add(p);
                  return "ANSWER: 1";
                })
            .otherwise("CALL think: " + "a   b ".repeat(300));
    new ThinkingBudget(llm, null).run(Mode.THINK_TOOL, question(1));
    String history =
        seen.getFirst().lines().filter(l -> l.startsWith("OBSERVATION")).findFirst().get();
    assertFalse(history.contains("  "));
    assertTrue(history.length() < ThinkingBudget.MAX_THOUGHT_CHARS + 60);
  }

  @Test
  void oldThinkingIsDroppedFromContext() {
    List<Turn> turns = runner.conversation(ThinkingBudget.QUESTIONS);
    var size = ThinkingBudget.contextSize(turns);
    int lastThinking = ThinkingBudget.tokens(turns.getLast().thinking());
    int allThinking = turns.stream().mapToInt(t -> ThinkingBudget.tokens(t.thinking())).sum();
    assertEquals(allThinking - lastThinking, size.saved());
    assertTrue(size.lastOnly() < size.allThinking());
  }

  @Test
  void contextOfOneTurnKeepsItsThinking() {
    var size = ThinkingBudget.contextSize(List.of(new Turn("question", "thinking text", "4")));
    assertEquals(0, size.saved());
  }

  @Test
  void formatsWithRootLocale() {
    String line = ThinkingBudget.format(new Summary("direct", 6, 8, 12.5));
    assertTrue(line.contains("6/8 (75%)"));
    assertTrue(line.contains("12.5"));
  }

  @Test
  void placeholderRejectsPromptWithoutQuestion() {
    try {
      ThinkingBudget.placeholder().apply("MODE: DIRECT");
    } catch (IllegalArgumentException e) {
      assertEquals("no question id in prompt", e.getMessage());
      return;
    }
    throw new AssertionError("expected an exception");
  }

  @Test
  void mainPrintsEveryModeAndTheContextSaving() throws Exception {
    String out = MainRunner.run(ThinkingBudget::main);
    assertTrue(out.contains("direct"));
    assertTrue(out.contains("budget 50"));
    assertTrue(out.contains("native"));
    assertTrue(out.contains("Context after 8 turns"));
  }
}
