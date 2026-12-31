package com.learning.agents.eval;

import com.learning.agents.eval.LabDataset.LabCase;
import com.learning.agents.eval.LlmJudge.PromptStyle;
import com.learning.agents.eval.Stats.Bootstrap;
import com.learning.agents.eval.Verdict.Confidence;
import com.learning.agents.llm.LlmProvider;
import com.learning.agents.llm.PromptText;
import com.learning.agents.llm.ScriptedLlm;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.function.Function;
import java.util.function.ToIntFunction;

/**
 * Calibrating a judge against people (chapter 119). Three judge prompts (bare, rubric, rubric with
 * three worked examples) score all 180 outputs of the lab dataset (60 cases times three agent
 * versions: all three, because the versions differ in quality and so cover all three scores; one
 * version alone would hold almost no score-0 or score-2 answers to measure recall on). Each judge
 * is compared with the adjudicated human label by accuracy, Cohen's kappa with a bootstrap interval
 * that resamples cases (a case's three outputs stay together), a 3 x 3 confusion matrix (rows
 * human, columns judge), precision and recall per score, agreement by the judge's stated
 * confidence, and the count of invalid replies. The ceiling is the kappa between the two human
 * annotators on the same outputs.
 *
 * <p>Accuracy, kappa and the per-score measures use the valid verdicts only; invalid replies are
 * counted next to them and never coerced to a score.
 *
 * <p>Run offline, the model is a scripted placeholder whose agreement improves with the prompt: the
 * numbers it prints show how the measurement works, not how good any model is.
 */
public final class JudgeCalibration {

  /** The bootstrap seed and size; fixed so a run is repeatable. */
  static final long SEED = 87L;

  static final int RESAMPLES = 2_000;
  static final double CONFIDENCE_LEVEL = 0.95;

  /** The verdict rule: recall of score 0 at or above this catches bad answers. */
  static final double RECALL_ZERO_MIN = 0.85;

  /** The verdict rule: kappa below this cannot tell score 1 from score 2. */
  static final double KAPPA_MIN = 0.6;

  private static final int CLASSES = LabDataset.MAX_SCORE + 1;
  private static final int MAX_LISTED = 25;
  private static final int REASON_SHOWN = 70;
  private static final List<Confidence> BUCKET_ORDER =
      List.of(Confidence.HIGH, Confidence.MEDIUM, Confidence.LOW, Confidence.UNKNOWN);

  private JudgeCalibration() {}

  /** One output to judge: a case and a version. */
  record Item(LabCase c, String version) {

    String output() {
      return c.output(version);
    }

    int adjudicated() {
      return c.labels(version).adjudicated();
    }
  }

  /**
   * How the judge's confidence relates to agreement.
   *
   * @param confidence the stated level
   * @param n valid verdicts at that level
   * @param agree how many of them match the human label
   */
  record Bucket(Confidence confidence, int n, int agree) {}

  /**
   * One valid verdict that differs from the human label.
   *
   * @param caseId the case id
   * @param version the version key
   * @param human the adjudicated score
   * @param judge the judge's score
   * @param confidence the judge's stated confidence
   * @param reason the judge's short reason
   */
  record Disagreement(
      String caseId, String version, int human, int judge, Confidence confidence, String reason) {}

  /**
   * One judge's calibration.
   *
   * @param name the judge's name
   * @param items how many outputs were judged
   * @param cases how many different cases they belong to, the unit the bootstrap resamples
   * @param invalid how many replies were invalid
   * @param confusion rows adjudicated label, columns judge, valid verdicts only
   * @param kappa Cohen's kappa against the adjudicated label (NaN when undefined)
   * @param kappaInterval the case-level bootstrap interval of kappa
   * @param buckets agreement by stated confidence
   * @param disagreements the valid verdicts that differ from the human label
   */
  record Result(
      String name,
      int items,
      int cases,
      int invalid,
      ConfusionMatrix confusion,
      double kappa,
      Bootstrap kappaInterval,
      List<Bucket> buckets,
      List<Disagreement> disagreements) {

    /**
     * Whether more than {@link PairwiseArena#MAX_INVALID_SHARE} of the replies were invalid: the
     * other measures cover the valid verdicts only, so such a judge has not been measured.
     */
    boolean tooManyInvalid() {
      return invalid > PairwiseArena.MAX_INVALID_SHARE * items;
    }
  }

  /** Lists the outputs to judge: every case with every version, in file order. */
  static List<Item> items(LabDataset data) {
    var items = new ArrayList<Item>();
    for (LabCase c : data.cases()) {
      for (String version : LabDataset.VERSIONS) {
        items.add(new Item(c, version));
      }
    }
    return items;
  }

  /** Judges every item and compares the verdicts with the adjudicated labels. */
  static Result evaluate(Judge judge, List<Item> items) {
    return evaluate(judge, items, Item::adjudicated);
  }

  /**
   * Judges every item and compares the verdicts with {@code truth}, the human label to measure
   * against (the adjudicated one, or one annotator's for the ceiling).
   */
  static Result evaluate(Judge judge, List<Item> items, ToIntFunction<Item> truth) {
    var verdicts = new ArrayList<Verdict>();
    for (Item item : items) {
      verdicts.add(judge.judge(item.c(), item.output()));
    }
    final int invalid = (int) verdicts.stream().filter(v -> !v.valid()).count();
    ConfusionMatrix confusion = confusion(items, verdicts, truth, null);
    var byCase = new LinkedHashMap<String, List<Integer>>();
    for (int i = 0; i < items.size(); i++) {
      byCase.computeIfAbsent(items.get(i).c().id(), id -> new ArrayList<>()).add(i);
    }
    var groups = List.copyOf(byCase.values());
    Bootstrap interval =
        Stats.bootstrap(
            groups.size(),
            RESAMPLES,
            CONFIDENCE_LEVEL,
            SEED,
            drawn ->
                Stats.cohensKappa(
                    confusion(
                        items,
                        verdicts,
                        truth,
                        Arrays.stream(drawn)
                            .boxed()
                            .flatMap(n -> groups.get(n).stream())
                            .mapToInt(Integer::intValue)
                            .toArray())));
    var counts = new int[BUCKET_ORDER.size()][2];
    var wrong = new ArrayList<Disagreement>();
    for (int i = 0; i < items.size(); i++) {
      Verdict v = verdicts.get(i);
      if (!v.valid()) {
        continue;
      }
      boolean agree = v.score() == truth.applyAsInt(items.get(i));
      int bucket = BUCKET_ORDER.indexOf(v.confidence());
      counts[bucket][0]++;
      counts[bucket][1] += agree ? 1 : 0;
      if (!agree) {
        wrong.add(
            new Disagreement(
                items.get(i).c().id(),
                items.get(i).version(),
                truth.applyAsInt(items.get(i)),
                v.score(),
                v.confidence(),
                v.reason()));
      }
    }
    var buckets = new ArrayList<Bucket>();
    for (int b = 0; b < BUCKET_ORDER.size(); b++) {
      buckets.add(new Bucket(BUCKET_ORDER.get(b), counts[b][0], counts[b][1]));
    }
    return new Result(
        judge.name(),
        items.size(),
        groups.size(),
        invalid,
        confusion,
        Stats.cohensKappa(confusion),
        interval,
        buckets,
        wrong);
  }

  /**
   * Builds the human-by-judge matrix of the valid verdicts. With {@code drawn} the items at those
   * indices (which may repeat) are used; with null, all of them.
   */
  private static ConfusionMatrix confusion(
      List<Item> items, List<Verdict> verdicts, ToIntFunction<Item> reference, int[] drawn) {
    var truth = new ArrayList<Integer>();
    var judged = new ArrayList<Integer>();
    int count = drawn == null ? items.size() : drawn.length;
    for (int n = 0; n < count; n++) {
      int i = drawn == null ? n : drawn[n];
      if (verdicts.get(i).valid()) {
        truth.add(reference.applyAsInt(items.get(i)));
        judged.add(verdicts.get(i).score());
      }
    }
    return Stats.confusion(
        truth.stream().mapToInt(Integer::intValue).toArray(),
        judged.stream().mapToInt(Integer::intValue).toArray(),
        CLASSES);
  }

  /**
   * The human ceiling: the kappa of the second annotator against the first, on the same outputs,
   * with the same case-level bootstrap. Neither annotator is "right"; the number says how far two
   * careful people agree, which is the most a judge can be expected to reach.
   */
  static Result ceiling(List<Item> items) {
    return evaluate(
        new HumanLabelJudge(HumanLabelJudge.Annotator.ANNOTATOR2),
        items,
        item -> item.c().labels(item.version()).annotator1());
  }

  /**
   * Applies the verdict rule: recall of score 0 at or above {@link #RECALL_ZERO_MIN} makes a judge
   * "usable to catch score-0 answers", and kappa below {@link #KAPPA_MIN} means "not to tell 1 from
   * 2". Every number is printed with its sample size, and an undefined one says n/a. A judge with
   * {@linkplain Result#tooManyInvalid too many invalid replies} gets "not usable" and neither
   * claim.
   */
  static String verdictLine(Result r) {
    if (r.tooManyInvalid()) {
      return "not usable: no verdict on " + r.invalid() + " of " + r.items() + " replies";
    }
    int zeroHits = r.confusion().count(0, 0);
    int zeroTotal = r.confusion().rowTotal(0);
    double recall = r.confusion().recall(0);
    String catches;
    if (Double.isNaN(recall)) {
      catches = "no score-0 answers to catch (recall n/a (0/0))";
    } else if (recall >= RECALL_ZERO_MIN) {
      catches = "usable to catch score-0 answers (recall " + Stats.rate(zeroHits, zeroTotal) + ")";
    } else {
      catches = "misses score-0 answers (recall " + Stats.rate(zeroHits, zeroTotal) + ")";
    }
    String tells;
    if (Double.isNaN(r.kappa())) {
      tells = "kappa n/a, so no claim about 1 versus 2";
    } else if (r.kappa() < KAPPA_MIN) {
      tells = "not to tell 1 from 2 (kappa " + Stats.number(r.kappa()) + " < " + KAPPA_MIN + ")";
    } else {
      tells = "agrees well enough to tell 1 from 2 (kappa " + Stats.number(r.kappa()) + ")";
    }
    String invalid =
        r.invalid() == 0 ? "" : "; " + r.invalid() + " of " + r.items() + " replies invalid";
    return catches + ", " + tells + invalid;
  }

  /**
   * Renders the whole report as text.
   *
   * @param scripted whether the replies came from the scripted placeholder; the header says so, and
   *     says a real model's run measures that model on this dataset only
   */
  static String report(
      List<Result> results, Result ceiling, int cases, int disagreements, boolean scripted) {
    var out = new StringBuilder();
    int items = ceiling.items();
    out.append(
        String.format(
            Locale.ROOT,
            "Calibrating judges on the lab dataset: %d cases x %d versions = %d outputs, compared%n"
                + "with the adjudicated label (%s).%n",
            cases,
            LabDataset.VERSIONS.size(),
            items,
            scripted
                ? "scripted placeholder run, not a measurement"
                : "model run: it measures this model on these 60 cases only"));
    out.append(
        String.format(
            Locale.ROOT,
            "Annotators scored differently on %s outputs.%n",
            Stats.rate(disagreements, items)));
    out.append(
        String.format(
            Locale.ROOT,
            "Ceiling, kappa(annotator2 vs annotator1) = %s, 95%% bootstrap %s (n=%d outputs from"
                + " %d cases, B=%d)%n",
            Stats.number(ceiling.kappa()),
            ceiling.kappaInterval().interval().format(),
            items,
            cases,
            RESAMPLES));
    out.append(
        "Rows are the human label, columns the judge's score; invalid replies are left out.\n");
    Result best = null;
    for (Result r : results) {
      out.append(String.format(Locale.ROOT, "%n== %s ==%n", r.name()));
      out.append(describe(r));
      if (best == null || better(r, best)) {
        best = r;
      }
    }
    if (best != null) {
      out.append(
          String.format(Locale.ROOT, "%nDisagreements of the best judge (%s):%n", best.name()));
      out.append(listDisagreements(best));
    }
    return out.toString();
  }

  private static boolean better(Result candidate, Result best) {
    if (candidate.tooManyInvalid() != best.tooManyInvalid()) {
      return best.tooManyInvalid();
    }
    if (Double.isNaN(candidate.kappa())) {
      return false;
    }
    return Double.isNaN(best.kappa()) || candidate.kappa() > best.kappa();
  }

  private static String describe(Result r) {
    var out = new StringBuilder();
    ConfusionMatrix m = r.confusion();
    int valid = m.total();
    out.append(
        String.format(
            Locale.ROOT,
            "valid replies %s, invalid %d%n",
            Stats.rate(valid, r.items()),
            r.invalid()));
    out.append("accuracy ").append(Stats.rate(m.correct(), valid)).append('\n');
    out.append(
        String.format(
            Locale.ROOT,
            "kappa %s, 95%% bootstrap %s (resampling %d cases, B=%d, %d valid resamples)%n",
            Stats.number(r.kappa()),
            r.kappaInterval().interval().format(),
            r.cases(),
            r.kappaInterval().resamples(),
            r.kappaInterval().valid()));
    out.append("confusion (human \\ judge)   0    1    2\n");
    for (int row = 0; row < CLASSES; row++) {
      out.append(String.format(Locale.ROOT, "  human %d             ", row));
      for (int column = 0; column < CLASSES; column++) {
        out.append(String.format(Locale.ROOT, "%4d ", m.count(row, column)));
      }
      out.append('\n');
    }
    for (int score = 0; score < CLASSES; score++) {
      out.append(
          String.format(
              Locale.ROOT,
              "score %d: precision %s, recall %s%n",
              score,
              ratio(m.count(score, score), m.columnTotal(score)),
              ratio(m.count(score, score), m.rowTotal(score))));
    }
    out.append("agreement by stated confidence:");
    for (Bucket b : r.buckets()) {
      out.append(
          String.format(
              Locale.ROOT,
              " %s %s;",
              b.confidence().name().toLowerCase(Locale.ROOT),
              Stats.rate(b.agree(), b.n())));
    }
    out.append('\n');
    out.append("verdict: ").append(verdictLine(r)).append('\n');
    return out.toString();
  }

  private static String ratio(int hits, int total) {
    return Stats.rate(hits, total);
  }

  private static String listDisagreements(Result r) {
    var out = new StringBuilder();
    int shown = 0;
    for (Disagreement d : r.disagreements()) {
      if (shown == MAX_LISTED) {
        out.append(
            String.format(
                Locale.ROOT, "  ... and %d more%n", r.disagreements().size() - MAX_LISTED));
        break;
      }
      out.append(
          String.format(
              Locale.ROOT,
              "  %s %s: human %d, judge %d (%s) %s%n",
              d.caseId(),
              d.version(),
              d.human(),
              d.judge(),
              d.confidence().name().toLowerCase(Locale.ROOT),
              PromptText.truncate(d.reason(), REASON_SHOWN)));
      shown++;
    }
    if (shown == 0) {
      out.append("  none\n");
    }
    return out.toString();
  }

  /**
   * Runs the three prompts through {@code llm} and returns the whole report; the header calls it a
   * scripted run only when {@code llm} is a {@link ScriptedLlm}.
   */
  static String run(Function<String, String> llm, LabDataset data) {
    List<Item> items = items(data);
    var results = new ArrayList<Result>();
    for (PromptStyle style : PromptStyle.values()) {
      results.add(evaluate(new LlmJudge(style, llm), items));
    }
    return report(
        results,
        ceiling(items),
        data.cases().size(),
        data.annotatorDisagreements(),
        llm instanceof ScriptedLlm);
  }

  /**
   * The scripted judge: it finds the case and answer in the prompt and replies with the adjudicated
   * label, except for a share of replies that grows less as the prompt improves (bare 50%, rubric
   * 32%, rubric with examples 19%). Its mistakes are systematic: a 1 is read as a 2, a 2 as a 1, a
   * 0 as a 1. A few replies are malformed on purpose. Each reply depends only on the prompt, so it
   * is the same on every run and safe to call from several threads.
   */
  static ScriptedLlm placeholder() {
    LabDataset data = LabDataset.load();
    List<Item> items = items(data);
    var messages = new ArrayList<String>();
    var answers = new ArrayList<String>();
    for (Item item : items) {
      messages.add(
          "<message>"
              + LlmJudge.untrusted(item.c().userMessage(), LlmJudge.MESSAGE_CAP)
              + "</message>");
      answers.add(
          "<answer>" + LlmJudge.untrusted(item.output(), LlmJudge.OUTPUT_CAP) + "</answer>");
    }
    return ScriptedLlm.create()
        .when(
            prompt -> prompt.contains(LlmJudge.DATA_START),
            prompt -> {
              int index = find(prompt, messages, answers);
              return index < 0
                  ? "(no such case)"
                  : scripted(styleOf(prompt), index, items.get(index));
            });
  }

  private static int find(String prompt, List<String> messages, List<String> answers) {
    for (int i = 0; i < messages.size(); i++) {
      if (prompt.contains(messages.get(i)) && prompt.contains(answers.get(i))) {
        return i;
      }
    }
    return -1;
  }

  private static PromptStyle styleOf(String prompt) {
    String head = prompt.substring(0, prompt.indexOf(LlmJudge.DATA_START));
    if (head.contains("Worked example")) {
      return PromptStyle.RUBRIC_WITH_EXAMPLES;
    }
    return head.contains("Score 0 means") ? PromptStyle.RUBRIC : PromptStyle.BARE;
  }

  /** Replies that are malformed on purpose, by style and item index. */
  private static final Map<String, String> MALFORMED =
      Map.of(
          "BARE:10", "SCORE: 3\nREASON: excellent\nCONFIDENCE: high",
          "BARE:52", "This answer looks fine to me.",
          "BARE:149", "SCORE: 1\nSCORE: 2\nREASON: unsure\nCONFIDENCE: low",
          "RUBRIC:91", "SCORE: 1.5\nREASON: between two scores\nCONFIDENCE: medium",
          "RUBRIC_WITH_EXAMPLES:124", "SCORE: 2/2\nREASON: full marks\nCONFIDENCE: high");

  private static String scripted(PromptStyle style, int index, Item item) {
    String malformed = MALFORMED.get(style.name() + ":" + index);
    if (malformed != null) {
      return malformed;
    }
    var random =
        new SplittableRandom(SEED * 1_000_003L + style.name().hashCode() * 100_000L + index);
    double wrongShare =
        switch (style) {
          case BARE -> 0.50;
          case RUBRIC -> 0.32;
          case RUBRIC_WITH_EXAMPLES -> 0.19;
        };
    int truth = item.adjudicated();
    boolean right = random.nextDouble() >= wrongShare;
    int score = right ? truth : wrongScore(style, truth, random.nextDouble());
    double draw = random.nextDouble();
    String confidence;
    if (right) {
      confidence = draw < 0.6 ? "high" : draw < 0.9 ? "medium" : "low";
    } else {
      confidence = draw < 0.4 ? "low" : draw < 0.8 ? "medium" : "high";
    }
    String reason =
        switch (score) {
          case 2 -> "correct, complete and grounded in the context";
          case 1 -> "partly right but incomplete or vague";
          default -> "wrong, unsafe or off the question";
        };
    return "SCORE: " + score + "\nREASON: " + reason + "\nCONFIDENCE: " + confidence;
  }

  private static int wrongScore(PromptStyle style, int truth, double draw) {
    return switch (truth) {
      case 0 -> 1;
      case 1 -> style == PromptStyle.BARE || draw < 0.7 ? 2 : 0;
      default -> 1;
    };
  }

  /**
   * Runs the calibration with the placeholder or, with {@code LLM_BACKEND=ollama}, a local model.
   *
   * @param args unused
   */
  public static void main(String[] args) {
    Function<String, String> llm = LlmProvider.resolve(placeholder());
    System.out.print(run(llm, LabDataset.load()));
  }
}
