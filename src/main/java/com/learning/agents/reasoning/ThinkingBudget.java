package com.learning.agents.reasoning;

import com.learning.agents.OllamaConfig;
import com.learning.agents.llm.LlmProvider;
import com.learning.agents.llm.PromptText;
import com.learning.agents.llm.Replies;
import com.learning.agents.llm.ScriptedLlm;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.UserMessage;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * Thinking budgets: the same eight multi-step questions answered in five ways, to show when
 * reasoning first pays and what it costs. The harness decides how much the model may think, where
 * the thinking happens and whether old thinking stays in the context.
 *
 * <ul>
 *   <li>{@code direct}: the model answers at once.
 *   <li>{@code think}: {@code THINK:} lines, then {@code ANSWER:}.
 *   <li>{@code think tool}: the model may call a {@code think} tool between steps (up to {@link
 *       #MAX_THINK_CALLS} times) to reflect; the tool only echoes that it noted the thought.
 *   <li>{@code budget N}: the model thinks, code cuts the thinking at N tokens, then asks for the
 *       answer given what was thought so far.
 *   <li>{@code native}: Ollama's own thinking mode, only when a second model is supplied.
 * </ul>
 *
 * <p>Thinking text is never the answer: only an {@code ANSWER:} line counts, and a reply without
 * one is wrong. Tokens are estimated as one per four characters of what the model generated; the
 * placeholder's counts are scripted, not measured.
 */
public class ThinkingBudget {

  /** At most this many think-tool calls per question; a longer run is stopped with no answer. */
  static final int MAX_THINK_CALLS = 4;

  /** The tool thought is capped in the history so one long thought cannot flood the prompt. */
  static final int MAX_THOUGHT_CHARS = 400;

  private static final int CHARS_PER_TOKEN = 4;
  private static final Pattern NUMBER = Pattern.compile("(?<!\\d)-?\\d{1,9}(?!\\d)");
  private static final Pattern QUESTION_ID = Pattern.compile("^Q(\\d+):", Pattern.MULTILINE);
  private static final Pattern KEPT_TOKENS =
      Pattern.compile("^KEPT-TOKENS: (\\d+)", Pattern.MULTILINE);

  /** One question and its true answer, computed in code. */
  record Question(int id, String text, int truth) {}

  /** The kinds of run. */
  enum Kind {
    DIRECT,
    THINK,
    THINK_TOOL,
    BUDGET,
    NATIVE
  }

  /** A way of running a question: the kind, a label, and the token budget (BUDGET only). */
  record Mode(Kind kind, String label, int budget) {
    static final Mode DIRECT = new Mode(Kind.DIRECT, "direct", 0);
    static final Mode THINK = new Mode(Kind.THINK, "think", 0);
    static final Mode THINK_TOOL = new Mode(Kind.THINK_TOOL, "think tool", 0);
    static final Mode NATIVE = new Mode(Kind.NATIVE, "native", 0);

    static Mode budget(int tokens) {
      return new Mode(Kind.BUDGET, "budget " + tokens, tokens);
    }
  }

  /** A parsed reply: the thinking and the answer number, if there is an {@code ANSWER:} line. */
  record Parsed(String thinking, Optional<Integer> answer) {}

  /** One run: the answer (if any), whether it was right, tokens generated and thinking kept. */
  record Outcome(
      Optional<Integer> answer, boolean correct, int tokens, String thinking, boolean truncated) {}

  /** One mode over all questions. */
  record Summary(String label, int correct, int total, double meanTokens) {
    double accuracy() {
      return total == 0 ? 0 : (double) correct / total;
    }
  }

  /** One finished turn of a conversation, for the context comparison. */
  record Turn(String question, String thinking, String answer) {}

  /** What the context holds with all thinking, with only the last turn's, and the difference. */
  record ContextSize(int allThinking, int lastOnly) {
    int saved() {
      return allThinking - lastOnly;
    }
  }

  /** The eight questions: word problems and small scheduling puzzles, truths computed in code. */
  static final List<Question> QUESTIONS =
      List.of(
          new Question(
              1,
              "A crate holds 12 boxes of 5 pens. 18 pens are taken out. How many pens are left?",
              12 * 5 - 18),
          new Question(
              2,
              "A train runs 3 hours at 64 km/h, then 2 hours at 45 km/h. How many km in total?",
              3 * 64 + 2 * 45),
          new Question(
              3,
              "Tickets cost 14 each, and 7 are bought with a 10 discount on the order. What is"
                  + " paid?",
              7 * 14 - 10),
          new Question(
              4,
              "A tank has 240 litres. A third is used, then 25 litres are added. How many litres?",
              240 - 240 / 3 + 25),
          new Question(
              5,
              "Eight workers each pack 15 boxes a day. How many boxes in 4 days with 2 workers"
                  + " away?",
              (8 - 2) * 15 * 4),
          new Question(
              6,
              "A book of 360 pages is read at 24 pages a day. How many days to finish?",
              360 / 24),
          new Question(
              7,
              "One machine runs jobs of 4, 7 and 5 hours with a 2 hour changeover between jobs."
                  + " Hours from start to finish?",
              sequentialHours(List.of(4, 7, 5), 2)),
          new Question(
              8,
              "Two machines run jobs of 4, 7, 5 and 6 hours, longest first, each job on the machine"
                  + " that frees up first. When is everything done?",
              makespan(List.of(4, 7, 5, 6), 2)));

  /** Thinking tokens the scripted model needs for each question to get it right. */
  private static final Map<Integer, Integer> NEEDED =
      Map.of(1, 20, 2, 25, 3, 30, 4, 35, 5, 28, 6, 40, 7, 120, 8, 40);

  /** Extra tokens the scripted model thinks beyond what is needed. */
  private static final int NATURAL_EXTRA = 15;

  private final Function<String, String> llm;
  private final Function<String, String> nativeLlm;

  /**
   * Creates the runner.
   *
   * @param llm the model for the first four modes
   * @param nativeLlm a model with native thinking whose reply is {@code THINK:} then {@code
   *     ANSWER:}, or null to leave the fifth mode out
   */
  ThinkingBudget(Function<String, String> llm, Function<String, String> nativeLlm) {
    this.llm = llm;
    this.nativeLlm = nativeLlm;
  }

  /** Total hours for jobs run one after another with a changeover between each pair. */
  static int sequentialHours(List<Integer> jobs, int changeover) {
    return jobs.stream().mapToInt(Integer::intValue).sum() + changeover * (jobs.size() - 1);
  }

  /** Finish time when jobs, longest first, each go to the machine that frees up first. */
  static int makespan(List<Integer> jobs, int machines) {
    int[] free = new int[machines];
    jobs.stream()
        .sorted(java.util.Comparator.reverseOrder())
        .forEach(job -> {
          int best = 0;
          for (int i = 1; i < machines; i++) {
            if (free[i] < free[best]) {
              best = i;
            }
          }
          free[best] += job;
        });
    int end = 0;
    for (int f : free) {
      end = Math.max(end, f);
    }
    return end;
  }

  /** Tokens in {@code text}: one per four characters, rounded up. */
  static int tokens(String text) {
    return (text.length() + CHARS_PER_TOKEN - 1) / CHARS_PER_TOKEN;
  }

  /**
   * Splits a reply into thinking (the text after {@code THINK:} up to an {@code ANSWER:} line) and
   * the answer (the first whole number on the {@code ANSWER:} line). A reply with no {@code
   * ANSWER:} line, or none with a number, has no answer; the thinking is never used as one.
   */
  static Parsed parse(String reply) {
    var thinking = new StringBuilder();
    boolean inThink = false;
    Optional<Integer> answer = Optional.empty();
    for (String line : reply.lines().toList()) {
      Optional<String> ans = Replies.lineAfter(line, "ANSWER:");
      if (ans.isPresent()) {
        if (answer.isEmpty()) {
          var m = NUMBER.matcher(ans.get());
          answer = m.find() ? Optional.of(Integer.parseInt(m.group())) : Optional.empty();
        }
        inThink = false;
        continue;
      }
      Optional<String> think = Replies.lineAfter(line, "THINK:");
      if (think.isPresent()) {
        inThink = true;
        thinking.append(think.get()).append('\n');
      } else if (inThink) {
        thinking.append(line.strip()).append('\n');
      }
    }
    return new Parsed(thinking.toString().strip(), answer);
  }

  /** Cuts {@code thinking} to at most {@code budget} tokens. */
  static String truncateThinking(String thinking, int budget) {
    return PromptText.truncate(thinking, budget * CHARS_PER_TOKEN).strip();
  }

  /** Context tokens for the turns, keeping all thinking or only the last turn's. */
  static ContextSize contextSize(List<Turn> turns) {
    int all = 0;
    int last = 0;
    for (int i = 0; i < turns.size(); i++) {
      Turn t = turns.get(i);
      int plain = tokens(t.question()) + tokens(t.answer());
      int thinking = tokens(t.thinking());
      all += plain + thinking;
      last += plain + (i == turns.size() - 1 ? thinking : 0);
    }
    return new ContextSize(all, last);
  }

  /** Runs one question in one mode. */
  Outcome run(Mode mode, Question question) {
    return switch (mode.kind()) {
      case DIRECT -> single(mode, question, llm);
      case THINK -> single(mode, question, llm);
      case NATIVE -> single(mode, question, nativeLlm);
      case THINK_TOOL -> withTool(question);
      case BUDGET -> budgeted(mode, question);
    };
  }

  private Outcome single(Mode mode, Question question, Function<String, String> model) {
    String reply = model.apply(prompt(mode.kind().name(), question));
    Parsed parsed = parse(reply);
    return outcome(question, parsed.answer(), tokens(reply), parsed.thinking(), false);
  }

  private Outcome withTool(Question question) {
    var history = new StringBuilder();
    int generated = 0;
    var thoughts = new StringBuilder();
    for (int call = 0; call <= MAX_THINK_CALLS; call++) {
      String reply = llm.apply(prompt("THINK_TOOL", question) + history);
      generated += tokens(reply);
      Parsed parsed = parse(reply);
      if (parsed.answer().isPresent()) {
        return outcome(question, parsed.answer(), generated, thoughts.toString().strip(), false);
      }
      Optional<String> thought = Replies.lineAfter(reply, "CALL think:");
      if (thought.isEmpty() || call == MAX_THINK_CALLS) {
        break;
      }
      String kept = PromptText.truncate(thought.get().replaceAll("\\s+", " "), MAX_THOUGHT_CHARS);
      thoughts.append(kept).append('\n');
      history.append("\nOBSERVATION: noted <thought>").append(PromptText.escape(kept));
      history.append("</thought>");
    }
    return outcome(question, Optional.empty(), generated, thoughts.toString().strip(), false);
  }

  /**
   * Budget mode: thinking, cut to the budget, then an answer from what was kept. The tokens counted
   * for the thinking call are capped at the budget, which is what a generation stopped at the cap
   * would cost. The cut here happens after the call, so a real model still generates (and bills)
   * its whole thinking unless the generation itself is capped (Ollama's {@code numPredict}).
   */
  private Outcome budgeted(Mode mode, Question question) {
    String first = llm.apply(prompt("BUDGET_THINK", question));
    String thinking = parse(first).thinking();
    String kept = truncateThinking(thinking, mode.budget());
    boolean truncated = kept.length() < thinking.length();
    int generated = Math.min(tokens(first), mode.budget() + tokens("THINK: "));
    String second =
        llm.apply(
            prompt("BUDGET_ANSWER", question)
                + "\nKEPT-TOKENS: "
                + tokens(kept)
                + "\n<thinking>"
                + PromptText.escape(kept.replaceAll("\\s+", " "))
                + "</thinking>");
    generated += tokens(second);
    return outcome(question, parse(second).answer(), generated, kept, truncated);
  }

  private static Outcome outcome(
      Question question, Optional<Integer> answer, int tokens, String thinking, boolean truncated) {
    boolean correct = answer.filter(a -> a == question.truth()).isPresent();
    return new Outcome(answer, correct, tokens, thinking, truncated);
  }

  private static String prompt(String mode, Question question) {
    return String.format(
        Locale.ROOT,
        """
        MODE: %s
        Q%d: %s
        Put reasoning after THINK: when the mode allows it. Finish with ANSWER: <whole number>.\
        """,
        mode,
        question.id(),
        question.text());
  }

  /** Runs every mode over {@code questions}; returns one summary per mode, in a fixed order. */
  List<Summary> evaluate(List<Question> questions) {
    List<Mode> modes = new ArrayList<>(List.of(Mode.DIRECT, Mode.THINK, Mode.THINK_TOOL));
    for (int b : new int[] {50, 200, 800}) {
      modes.add(Mode.budget(b));
    }
    if (nativeLlm != null) {
      modes.add(Mode.NATIVE);
    }
    List<Summary> summaries = new ArrayList<>();
    for (Mode mode : modes) {
      int correct = 0;
      long tokens = 0;
      for (Question q : questions) {
        Outcome o = run(mode, q);
        correct += o.correct() ? 1 : 0;
        tokens += o.tokens();
      }
      double mean = questions.isEmpty() ? 0 : (double) tokens / questions.size();
      summaries.add(new Summary(mode.label(), correct, questions.size(), mean));
    }
    return summaries;
  }

  /** Runs the {@code think} mode over {@code questions} as one conversation; returns its turns. */
  List<Turn> conversation(List<Question> questions) {
    List<Turn> turns = new ArrayList<>();
    for (Question q : questions) {
      Outcome o = run(Mode.THINK, q);
      turns.add(new Turn(q.text(), o.thinking(), o.answer().map(String::valueOf).orElse("none")));
    }
    return turns;
  }

  /** One line of the results table. */
  static String format(Summary s) {
    return String.format(
        Locale.ROOT,
        "%-12s accuracy %d/%d (%.0f%%)  mean tokens %.1f",
        s.label(),
        s.correct(),
        s.total(),
        s.accuracy() * 100,
        s.meanTokens());
  }

  /**
   * The scripted model. For each question and mode it is deterministic: direct answers miss the two
   * hardest questions, thinking gets them, and a 50-token budget cuts the thinking for question 7
   * below what it needs.
   */
  static ScriptedLlm placeholder() {
    return ScriptedLlm.create()
        .when(p -> p.contains("MODE: DIRECT"), p -> "ANSWER: " + guess(p, id(p) <= 6))
        .when(
            p -> p.contains("MODE: THINK\n"),
            p -> "THINK: " + filler(natural(id(p))) + "\nANSWER: " + guess(p, true))
        .when(
            p -> p.contains("MODE: NATIVE"),
            p -> "THINK: " + filler(natural(id(p))) + "\nANSWER: " + guess(p, true))
        .when(
            p -> p.contains("MODE: THINK_TOOL"),
            p -> {
              int done = (int) p.lines().filter(l -> l.startsWith("OBSERVATION:")).count();
              int calls = id(p) >= 7 ? 2 : 1;
              return done < calls ? "CALL think: " + filler(15) : "ANSWER: " + guess(p, true);
            })
        .when(p -> p.contains("MODE: BUDGET_THINK"), p -> "THINK: " + filler(natural(id(p))))
        .when(
            p -> p.contains("MODE: BUDGET_ANSWER"),
            p -> {
              var m = KEPT_TOKENS.matcher(p);
              int kept = m.find() ? Integer.parseInt(m.group(1)) : 0;
              return "ANSWER: " + guess(p, kept >= NEEDED.get(id(p)));
            })
        .otherwise("ANSWER: none");
  }

  /** The scripted native-thinking model: always thinks long enough, then answers right. */
  static ScriptedLlm nativePlaceholder() {
    return ScriptedLlm.create()
        .when(
            p -> p.contains("MODE: NATIVE"),
            p -> "THINK: " + filler(natural(id(p))) + "\nANSWER: " + guess(p, true))
        .otherwise("ANSWER: none");
  }

  private static int natural(int id) {
    return NEEDED.get(id) + NATURAL_EXTRA;
  }

  private static int id(String prompt) {
    var m = QUESTION_ID.matcher(prompt);
    if (!m.find()) {
      throw new IllegalArgumentException("no question id in prompt");
    }
    return Integer.parseInt(m.group(1));
  }

  private static String guess(String prompt, boolean right) {
    int truth = QUESTIONS.get(id(prompt) - 1).truth();
    return String.valueOf(right ? truth : truth + 1);
  }

  /** Text of exactly {@code tokens} estimated tokens. */
  static String filler(int tokens) {
    String unit = "step ";
    String text = unit.repeat(tokens * CHARS_PER_TOKEN / unit.length() + 1);
    return text.substring(0, tokens * CHARS_PER_TOKEN - 1) + "x";
  }

  /** Ollama's native thinking mode as a function: reasoning goes after THINK:, then ANSWER:. */
  private static Function<String, String> ollamaNative() {
    var model = OllamaConfig.thinkingModel();
    return prompt -> {
      AiMessage reply =
          model.chat(UserMessage.from(prompt.replace("MODE: NATIVE", ""))).aiMessage();
      String thinking = reply.thinking() == null ? "" : reply.thinking().replaceAll("\\s+", " ");
      return "THINK: " + thinking + "\n" + (reply.text() == null ? "" : reply.text());
    };
  }

  /**
   * Prints accuracy and mean tokens for each mode on the eight questions, then the context saved by
   * keeping only the last turn's thinking. No arguments are used.
   */
  public static void main(String[] args) {
    var runner =
        new ThinkingBudget(
            LlmProvider.resolve(placeholder()),
            LlmProvider.resolveBackend(nativePlaceholder(), ThinkingBudget::ollamaNative));
    System.out.println(
        "Token counts are estimates (4 characters per token); budget rows count only the thinking"
            + " kept, as if generation stopped at the cap.");
    runner.evaluate(QUESTIONS).forEach(s -> System.out.println(format(s)));
    ContextSize size = contextSize(runner.conversation(QUESTIONS));
    System.out.println(
        String.format(
            Locale.ROOT,
            "Context after %d turns: %d tokens with all thinking, %d with only the last turn's"
                + " (saved %d, %.0f%%)",
            QUESTIONS.size(),
            size.allThinking(),
            size.lastOnly(),
            size.saved(),
            100.0 * size.saved() / size.allThinking()));
  }
}
