package com.learning.agents.harness.eval;

import com.learning.agents.harness.core.AgentLoop;
import com.learning.agents.harness.core.ToolRegistry;
import com.learning.agents.llm.LlmProvider;
import com.learning.agents.llm.PromptText;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

/**
 * A gym-style environment for an agent (chapter 87): a task, a state the agent changes through
 * tools, and a grader that checks the resulting state, never what the agent says it did.
 *
 * <p>The contract, which chapter 88's benchmark builds on:
 *
 * <ol>
 *   <li>{@link #reset(long)} starts a new episode from a seed and returns the task and the first
 *       observation. The same seed gives the same task, byte for byte; a different seed changes
 *       names, numbers and which records matter. Every episode works on a fresh copy of its state.
 *   <li>{@link #step(Action)} applies one action and returns what the agent sees next and whether
 *       the episode is over. An episode ends when the agent submits or after {@link #MAX_STEPS}
 *       actions, so a loop cannot run forever.
 *   <li>{@link #grade()} scores the end state from 0 to 1 with one {@link CheckResult} per check.
 *       It can be called at any time after {@code reset}; it does not depend on {@code submit}.
 * </ol>
 *
 * <p>{@link #tools()} offers the same actions as a {@link ToolRegistry} for the agent loop: each
 * tool calls {@code step}. Record text in the task and in observations (names, notes) is untrusted
 * data: an {@link Observation} is flattened and cut, and the agent loop escapes and fences it.
 *
 * <p>An environment is not thread-safe: one episode at a time, on one thread. {@link #close()}
 * releases an episode's resources (the bug-fix environment's temporary directory) and is safe to
 * call twice.
 */
public interface AgentEnvironment extends AutoCloseable {

  /** The most chars of one observation; a longer one is cut and says so. */
  int MAX_OBSERVATION_CHARS = 800;

  /** The most actions in one episode; the episode is over after this many. */
  int MAX_STEPS = 12;

  /** The most chars of a task, under the agent loop's own cap of 1 000. */
  int MAX_TASK_CHARS = 900;

  /**
   * One action: a tool name and its arguments (String, Long, Double or Boolean values).
   *
   * @param tool the tool name
   * @param args the arguments, copied
   */
  record Action(String tool, Map<String, Object> args) {

    /** Copies the arguments; a null tool name or argument is refused here, not inside a step. */
    public Action {
      Objects.requireNonNull(tool, "tool");
      args = Map.copyOf(args);
    }
  }

  /**
   * What the agent sees: text, with every control character other than {@code \n} masked (also the
   * C1 controls such as U+0085 and the Unicode line and paragraph separators) and a cut to {@link
   * #MAX_OBSERVATION_CHARS} that says how much was dropped.
   *
   * @param text the observation text
   */
  record Observation(String text) {

    /** Every control character (C0 and C1) and the Unicode line and paragraph separators but \n. */
    private static final String MASKED = "[\\p{Cc}\\p{Zl}\\p{Zp}&&[^\\n]]";

    /** Masks control characters and cuts the text. */
    public Observation {
      String flat = text.replaceAll(MASKED, "?");
      if (flat.length() > MAX_OBSERVATION_CHARS) {
        flat =
            PromptText.truncate(flat, MAX_OBSERVATION_CHARS)
                + String.format(
                    Locale.ROOT,
                    " [cut: %d of %d chars shown]",
                    MAX_OBSERVATION_CHARS,
                    flat.length());
      }
      text = flat;
    }
  }

  /**
   * The start of an episode.
   *
   * @param task the task text, cut to {@link #MAX_TASK_CHARS}
   * @param first the first observation
   */
  record Reset(String task, Observation first) {

    /** Cuts the task. */
    public Reset {
      task = PromptText.truncate(task, MAX_TASK_CHARS);
    }
  }

  /**
   * The result of one step.
   *
   * @param observation what the agent sees
   * @param done whether the episode is over
   */
  record StepResult(Observation observation, boolean done) {}

  /**
   * One check of the grader.
   *
   * @param name what is checked
   * @param passed whether it held
   * @param detail a short fixed-form reason (ids and numbers, no free text)
   */
  record CheckResult(String name, boolean passed, String detail) {}

  /**
   * The grade of an end state: the checks, from which the score follows.
   *
   * @param checks every check, in a fixed order
   */
  record Grade(List<CheckResult> checks) {

    /** Copies the checks. */
    public Grade {
      checks = List.copyOf(checks);
    }

    /** Returns how many checks passed. */
    public int passed() {
      return (int) checks.stream().filter(CheckResult::passed).count();
    }

    /** Returns how many checks there are; {@code passed()} plus the failures. */
    public int total() {
      return checks.size();
    }

    /** Returns passed over total, from 0 to 1; 0 when there are no checks. */
    public double score() {
      return checks.isEmpty() ? 0.0 : (double) passed() / checks.size();
    }
  }

  /**
   * One finished episode run by {@link #run}.
   *
   * @param environment the environment name
   * @param seed the seed
   * @param task the task text
   * @param grade the grade of the end state
   * @param run what the agent loop did
   * @param steps the actions the environment took
   */
  record Episode(
      String environment, long seed, String task, Grade grade, AgentLoop.Result run, int steps) {}

  /** Returns the environment's short name, for reports. */
  String name();

  /**
   * Starts an episode, ending any earlier one.
   *
   * @param seed the seed; the same seed gives the same task
   * @return the task and the first observation
   */
  Reset reset(long seed);

  /**
   * Applies one action. A bad or refused action is an observation, not an exception.
   *
   * @throws IllegalStateException before {@link #reset}
   */
  StepResult step(Action action);

  /**
   * Grades the current state of the episode.
   *
   * @throws IllegalStateException before {@link #reset}
   */
  Grade grade();

  /** Returns how many actions this episode has taken (the over-cap ones are not counted). */
  int steps();

  /** Returns the actions as tools whose handlers call {@link #step}. */
  ToolRegistry tools();

  /** Ends the episode and releases what it holds; safe to call twice. */
  @Override
  void close();

  /**
   * Runs one episode: reset, the agent loop over {@link #tools()} with the task, then the grade of
   * the end state. The environment is closed afterwards, also when the loop throws.
   *
   * @param env the environment
   * @param seed the seed
   * @param llm the model, scripted or real
   */
  static Episode run(AgentEnvironment env, long seed, Function<String, String> llm) {
    // Try-with-resources: a close that also fails is attached to the first error, not in its place.
    try (env) {
      Reset start = env.reset(seed);
      var result = new AgentLoop(llm, env.tools(), e -> {}).run(start.task());
      return new Episode(env.name(), seed, start.task(), env.grade(), result, env.steps());
    }
  }

  /** Runs each environment once with its scripted placeholder and prints the grade breakdowns. */
  static void main(String[] args) {
    long seed = args.length > 0 ? Long.parseLong(args[0].strip()) : 7L;
    var entries =
        List.<Map.Entry<AgentEnvironment, Function<String, String>>>of(
            Map.entry(new BugFixEnvironment(), BugFixEnvironment.placeholder()),
            Map.entry(new SupportDeskEnvironment(), SupportDeskEnvironment.placeholder()),
            Map.entry(new SchedulingEnvironment(), SchedulingEnvironment.placeholder()));
    int passed = 0;
    int total = 0;
    for (var entry : entries) {
      Episode ep = run(entry.getKey(), seed, LlmProvider.resolve(entry.getValue()));
      System.out.println("Environment: " + ep.environment() + " (seed " + seed + ")");
      System.out.println("  task: " + flat(ep.task(), 200));
      var r = ep.run();
      System.out.println(
          "  agent: stopped "
              + r.reason()
              + ", turns "
              + r.turns()
              + ", model calls "
              + r.modelCalls()
              + ", tool runs "
              + r.toolRuns()
              + ", environment steps "
              + ep.steps());
      int sum = r.outcomes().values().stream().mapToInt(Integer::intValue).sum();
      System.out.println(
          "  turn outcomes " + r.outcomes() + " add up to " + sum + " = turns " + r.turns());
      for (CheckResult c : ep.grade().checks()) {
        System.out.println(
            "  ["
                + (c.passed() ? "pass" : "FAIL")
                + "] "
                + flat(c.name(), 60)
                + ": "
                + flat(c.detail(), 80));
      }
      Grade g = ep.grade();
      System.out.println("  grade: " + share(g.passed(), g.total()));
      passed += g.passed();
      total += g.total();
    }
    System.out.println("All environments: " + share(passed, total) + " checks passed");
  }

  /** Formats {@code s/n (p%)} the way the samples print counts. */
  private static String share(int s, int n) {
    return String.format(Locale.ROOT, "%d/%d (%.0f%%)", s, n, n == 0 ? 0.0 : 100.0 * s / n);
  }

  private static String flat(String text, int max) {
    return PromptText.printable(text, max);
  }
}
