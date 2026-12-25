package com.learning.agents.harness.eval;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.learning.agents.OllamaConfig;
import com.learning.agents.harness.ShapedText;
import com.learning.agents.harness.core.AgentEvent;
import com.learning.agents.harness.core.AgentEvent.Kind;
import com.learning.agents.harness.core.AgentLoop;
import com.learning.agents.harness.core.Hook;
import com.learning.agents.harness.core.Hook.Allow;
import com.learning.agents.harness.core.Hook.Block;
import com.learning.agents.harness.core.Hook.Policy;
import com.learning.agents.harness.core.HookedLoop;
import com.learning.agents.harness.core.Outcome;
import com.learning.agents.harness.core.StopReason;
import com.learning.agents.harness.core.TodoList;
import com.learning.agents.harness.core.TodoLoop;
import com.learning.agents.harness.core.Tool;
import com.learning.agents.harness.core.ToolRegistry;
import com.learning.agents.harness.eval.AgentEnvironment.Grade;
import com.learning.agents.harness.eval.BenchResults.RunResult;
import com.learning.agents.harness.eval.BenchResults.Status;
import com.learning.agents.harness.eval.BenchResults.Summary;
import com.learning.agents.llm.LlmProvider;
import com.learning.agents.ops.ObservedLlm;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * The harness benchmark (chapter 88): the same model under several harness configurations, so a
 * change to the harness is measured instead of felt. Every environment task of chapter 87 is run
 * {@link #TRIALS} times under every configuration; the report gives pass@1, pass@k, pass^k, turns,
 * tokens, tool errors and an estimated cost, each rate with a Wilson 95% interval.
 *
 * <p><b>The scripted numbers only show how the bench works.</b> The placeholder model ({@link
 * BenchModel}) succeeds more often under configurations with more features by a table written for
 * this sample. Nothing it prints says what shaping, a todo list or a stop check does for a real
 * model. Real comparisons need {@code LLM_BACKEND=ollama}, and even then the intervals decide
 * whether two configurations can be told apart.
 *
 * <p><b>Configurations are data</b> ({@link Config}: a name and a set of {@link Feature}s). The
 * features are the real pieces, chosen by what they wrap: with none, {@link AgentLoop} (chapter
 * 73); {@code SHAPING} passes every tool result through the result shaper (76); {@code TODO} runs
 * {@link TodoLoop} (82); {@code VERIFY} runs {@link HookedLoop} with a stop check that refuses a
 * finish while the last change to the environment has not been followed by a read-only tool call,
 * the evidence rule of chapter 83 without its bug-fix-only {@code run_tests} tool and without
 * requiring the check to pass. {@code TodoLoop} and {@code HookedLoop} are separate loops, so with
 * both features the todo list is the real {@link TodoList} behind a plain {@code todo_write} tool
 * inside {@code HookedLoop}, without the loop's rendering after the conversation and its stale
 * reminders.
 *
 * <p><b>Concurrency.</b> Runs go on virtual threads. At most {@code maxCalls} model calls are in
 * flight (a {@link Semaphore}) and at most {@code maxRuns} runs are active; a run that is not done
 * within the timeout (the wait for a model slot counts) is interrupted and counts as a failure; one
 * that ignores the interrupt is abandoned, so the bench still ends, but it keeps its thread, its
 * environment and any model-call permit it holds until it returns. An interrupt of the caller
 * cancels the bench: every run not yet finished or started is a failure named {@code interrupted},
 * so the counters still add up, and the flag stays set. Runs share nothing, the placeholder is a
 * pure function of its run, and results are collected in plan order, so a parallel bench gives
 * results equal to a serial one.
 *
 * <p><b>Honest limits.</b> The trials of one task are not independent samples of the world (same
 * task, same model), so the pass@1 interval is narrower than the truth; pass@k and pass^k use the
 * tasks as their sample. Cost is an estimate from chars / 4 and an assumed price.
 */
public final class HarnessBench {

  /** Trials per task and configuration (k). */
  public static final int TRIALS = 4;

  /** The fixed seeds; each environment is run once per seed, so a table can be reproduced. */
  public static final List<Long> SEEDS = List.of(11L, 12L, 13L, 14L);

  /** The most model calls in flight at once. */
  public static final int MAX_CONCURRENT_CALLS = 4;

  /** The most runs active at once. */
  public static final int MAX_CONCURRENT_RUNS = 16;

  /** The time one run may take, from when it is submitted. */
  public static final Duration RUN_TIMEOUT = Duration.ofSeconds(60);

  /** The assumed price of 1000 tokens in USD; an estimate for the table, not a price list. */
  public static final double PRICE_PER_1K_TOKENS_USD = 0.002;

  /** Where main writes results.json and the traces. */
  static final Path OUT_DIR = Path.of("target", "bench");

  private static final Pattern NAME = Pattern.compile("[A-Za-z0-9+_.-]{1,24}");
  private static final int TODO_STALE_TURNS = 3;
  private static final Duration HOOK_TIMEOUT = Duration.ofSeconds(2);
  private static final int MAX_LISTED_FAILURES = 5;
  private static final ObjectMapper TRACE_JSON = new ObjectMapper();

  private HarnessBench() {}

  /** A harness feature the benchmark can switch on. */
  public enum Feature {
    /** Shape every tool result (chapter 76). */
    SHAPING,
    /** A todo list (chapter 82). */
    TODO,
    /** A stop check that wants fresh evidence (chapter 83). */
    VERIFY
  }

  /**
   * A configuration: a name and the features that are on.
   *
   * @param name 1 to 24 of letters, digits and {@code + _ . -}
   * @param features the features, kept sorted by declaration order
   */
  public record Config(String name, Set<Feature> features) {

    /** Checks the name and copies the features. */
    public Config {
      if (name == null || !NAME.matcher(name).matches()) {
        throw new IllegalArgumentException("bad configuration name");
      }
      var copy = EnumSet.noneOf(Feature.class);
      copy.addAll(features);
      features = Collections.unmodifiableSet(copy);
    }

    /** Returns a name safe for a file name: other chars become {@code _}. */
    String fileSafeName() {
      return name.replaceAll("[^A-Za-z0-9_-]", "_");
    }
  }

  /** The five configurations of the chapter. */
  public static List<Config> standardConfigs() {
    return List.of(
        new Config("base", Set.of()),
        new Config("+shaping", Set.of(Feature.SHAPING)),
        new Config("+todo", Set.of(Feature.TODO)),
        new Config("+verify", Set.of(Feature.VERIFY)),
        new Config("all", EnumSet.allOf(Feature.class)));
  }

  /**
   * An environment the bench can run: a name, a factory of fresh instances and the scripted
   * placeholder of its tasks.
   */
  record EnvSpec(
      String name, Supplier<AgentEnvironment> factory, Supplier<Function<String, String>> script) {}

  /** The three environments of chapter 87. */
  static List<EnvSpec> standardEnvironments() {
    return List.of(
        new EnvSpec("bug-fix", BugFixEnvironment::new, BugFixEnvironment::placeholder),
        new EnvSpec(
            "support-desk", SupportDeskEnvironment::new, SupportDeskEnvironment::placeholder),
        new EnvSpec("scheduling", SchedulingEnvironment::new, SchedulingEnvironment::placeholder));
  }

  /** Creates the model of one run. */
  @FunctionalInterface
  interface ModelFactory {
    /** Returns the model for this task, trial and configuration; one per run. */
    Function<String, String> create(EnvSpec env, long seed, int trial, Config config);
  }

  /**
   * What to run.
   *
   * @param configs the configurations
   * @param environments the environments
   * @param seeds the seeds; tasks are environments x seeds
   * @param trials trials per task and configuration
   * @param maxCalls the cap on concurrent model calls
   * @param maxRuns the cap on active runs
   * @param timeout the time limit of one run
   */
  record Plan(
      List<Config> configs,
      List<EnvSpec> environments,
      List<Long> seeds,
      int trials,
      int maxCalls,
      int maxRuns,
      Duration timeout) {

    /** Checks the sizes. */
    Plan {
      if (configs.isEmpty()
          || environments.isEmpty()
          || seeds.isEmpty()
          || trials < 1
          || maxCalls < 1
          || maxRuns < 1
          || timeout.isZero()
          || timeout.isNegative()) {
        throw new IllegalArgumentException("empty or non-positive plan");
      }
      configs = List.copyOf(configs);
      environments = List.copyOf(environments);
      seeds = List.copyOf(seeds);
    }

    /** Returns the number of runs: configurations x environments x seeds x trials. */
    int runCount() {
      return configs.size() * environments.size() * seeds.size() * trials;
    }
  }

  /**
   * A finished bench.
   *
   * @param results the results, equal for equal plans
   * @param traceFailures traces that could not be written (the results are unaffected)
   */
  record Report(BenchResults results, int traceFailures) {}

  /** One run of the plan. */
  record Spec(int index, Config config, EnvSpec env, long seed, int trial) {}

  /** The loop's end and the grade. */
  private record Graded(String stop, StopReason reason, boolean success) {}

  // ---- running -------------------------------------------------------------------------------

  /**
   * Runs the plan.
   *
   * @param plan what to run
   * @param models makes the model of each run
   * @param traceDir where to write one trace per run, or {@code null} for none
   * @param clock nanosecond clock for the traces
   */
  static Report run(Plan plan, ModelFactory models, Path traceDir, LongSupplier clock) {
    var specs = new ArrayList<Spec>();
    for (Config c : plan.configs()) {
      for (EnvSpec e : plan.environments()) {
        for (long seed : plan.seeds()) {
          for (int t = 0; t < plan.trials(); t++) {
            specs.add(new Spec(specs.size(), c, e, seed, t));
          }
        }
      }
    }
    var calls = new Semaphore(plan.maxCalls());
    var slots = new Semaphore(plan.maxRuns());
    var traceFailures = new AtomicInteger();
    var results = new ArrayList<RunResult>();
    try (var exec = Executors.newVirtualThreadPerTaskExecutor()) {
      var futures = new ArrayList<Future<RunResult>>();
      for (Spec spec : specs) {
        try {
          slots.acquire();
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
          break;
        }
        futures.add(
            exec.submit(() -> {
              try {
                return supervise(spec, plan, models, calls, traceDir, clock, traceFailures);
              } finally {
                slots.release();
              }
            }));
      }
      for (int i = 0; i < futures.size(); i++) {
        results.add(await(futures.get(i), specs.get(i)));
      }
      // Runs never started because the caller was interrupted are failures too: counters add up.
      for (int i = futures.size(); i < specs.size(); i++) {
        results.add(failure(specs.get(i), Status.FAILED, "interrupted"));
      }
    }
    return new Report(
        new BenchResults(
            BenchResults.VERSION, plan.trials(), plan.seeds(), plan.configs(), results),
        traceFailures.get());
  }

  private static RunResult await(Future<RunResult> future, Spec spec) {
    try {
      return future.get();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      future.cancel(true);
      return failure(spec, Status.FAILED, "interrupted");
    } catch (ExecutionException e) {
      return failure(spec, Status.FAILED, e.getCause().getClass().getSimpleName());
    }
  }

  private static RunResult failure(Spec spec, Status status, String stop) {
    return new RunResult(
        spec.config().name(),
        spec.env().name(),
        spec.seed(),
        spec.trial(),
        status,
        false,
        0,
        0,
        0,
        0,
        stop);
  }

  /** Runs one run on its own thread under the timeout, and writes its trace. */
  private static RunResult supervise(
      Spec spec,
      Plan plan,
      ModelFactory models,
      Semaphore calls,
      Path traceDir,
      LongSupplier clock,
      AtomicInteger traceFailures)
      throws InterruptedException {
    var rec = new Recorder(clock);
    Status status = Status.OK;
    String stop = "";
    boolean success = false;
    StopReason reason = null;
    // A bare thread, not an executor that close() would wait for: a run that ignores the
    // interrupt is abandoned (it keeps its thread, environment and any model-call permit until it
    // returns) instead of hanging the bench.
    var work = new FutureTask<Graded>(() -> execute(spec, models, calls, rec));
    Thread.ofVirtual().start(work);
    try {
      Graded g = work.get(plan.timeout().toNanos(), TimeUnit.NANOSECONDS);
      stop = g.stop();
      success = g.success();
      reason = g.reason();
    } catch (TimeoutException e) {
      work.cancel(true);
      status = Status.TIMED_OUT;
      stop = "TIMED_OUT";
      reason = StopReason.INTERRUPTED;
    } catch (ExecutionException e) {
      status = Status.FAILED;
      stop = e.getCause().getClass().getSimpleName();
    } catch (InterruptedException e) {
      work.cancel(true);
      throw e;
    }
    rec.stopped(reason);
    if (traceDir != null) {
      try {
        writeTrace(traceDir, spec, rec.events());
      } catch (IOException | RuntimeException e) {
        traceFailures.incrementAndGet();
      }
    }
    return new RunResult(
        spec.config().name(),
        spec.env().name(),
        spec.seed(),
        spec.trial(),
        status,
        success,
        rec.turns(),
        rec.toolRuns(),
        rec.toolErrors(),
        rec.tokens(),
        stop);
  }

  /** Runs the environment, the loop of the configuration and the grader. */
  private static Graded execute(Spec spec, ModelFactory models, Semaphore calls, Recorder rec) {
    AgentEnvironment env = spec.env().factory().get();
    try {
      var start = env.reset(spec.seed());
      Function<String, String> model =
          gated(models.create(spec.env(), spec.seed(), spec.trial(), spec.config()), rec, calls);
      Set<Feature> features = spec.config().features();
      boolean shape = features.contains(Feature.SHAPING);
      String stop;
      StopReason reason;
      if (features.contains(Feature.VERIFY)) {
        var tools = new ArrayList<Tool>(toolsOf(env.tools()));
        if (features.contains(Feature.TODO)) {
          tools.add(todoTool(new TodoList()));
        }
        ToolRegistry registry = instrument(ToolRegistry.of(tools), rec, shape);
        var r = new HookedLoop(model, registry, verifyHooks(registry), e -> {}).run(start.task());
        stop = r.stop().name();
        reason = fromStop(r.stop());
      } else if (features.contains(Feature.TODO)) {
        var config = new TodoLoop.Config(AgentLoop.MAX_TURNS, TODO_STALE_TURNS, true);
        var r = new TodoLoop(model, instrument(env.tools(), rec, shape), config).run(start.task());
        stop = r.reason().name();
        reason = r.reason();
      } else {
        var r =
            new AgentLoop(model, instrument(env.tools(), rec, shape), e -> {}).run(start.task());
        stop = r.reason().name();
        reason = r.reason();
      }
      Grade grade = env.grade();
      return new Graded(stop, reason, grade.total() > 0 && grade.passed() == grade.total());
    } finally {
      env.close();
    }
  }

  private static StopReason fromStop(HookedLoop.Stop stop) {
    return switch (stop) {
      case FINAL_ANSWER, FINAL_UNCHECKED -> StopReason.FINAL_ANSWER;
      case MAX_TURNS -> StopReason.MAX_TURNS;
      case INTERRUPTED -> StopReason.INTERRUPTED;
      case REFUSED -> null;
    };
  }

  /** Wraps the model: one model call at a time per permit, counted and sized. */
  private static Function<String, String> gated(
      Function<String, String> inner, Recorder rec, Semaphore calls) {
    return prompt -> {
      try {
        calls.acquire();
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new CancellationException("interrupted while waiting for a model call");
      }
      try {
        rec.turnStarted();
        String reply = inner.apply(prompt);
        rec.modelReturned(
            ObservedLlm.estimateTokens(prompt)
                + (reply == null ? 0 : ObservedLlm.estimateTokens(reply)));
        return reply;
      } finally {
        calls.release();
      }
    };
  }

  private static List<Tool> toolsOf(ToolRegistry registry) {
    return registry.names().stream().map(n -> registry.find(n).orElseThrow()).toList();
  }

  /** Wraps every tool to record its call, and shapes its result when asked. */
  private static ToolRegistry instrument(ToolRegistry in, Recorder rec, boolean shape) {
    var tools = new ArrayList<Tool>();
    for (Tool t : toolsOf(in)) {
      tools.add(
          new Tool(
              t.name(),
              t.description(),
              t.params(),
              t.tier(),
              args -> {
                int argChars = Tool.canonical(t.name(), args).length();
                rec.toolCalled(t.name(), argChars);
                String result;
                try {
                  result = String.valueOf(t.handler().run(args));
                } catch (Exception e) {
                  rec.toolReturned(t.name(), argChars, 0, true);
                  throw e;
                }
                String seen = shape ? ShapedText.shape(result) : result;
                rec.toolReturned(t.name(), argChars, seen.length(), result.startsWith("ERROR"));
                return seen;
              },
              t.idempotent()));
    }
    return ToolRegistry.of(tools);
  }

  /** The {@code todo_write} tool inside HookedLoop: "status:text" items joined by ";". */
  private static Tool todoTool(TodoList list) {
    return new Tool(
        "todo_write",
        "Writes the todo list: items 'pending:text', 'in_progress:text' or 'done:text' joined by ;",
        List.of(new Tool.Param("plan", Tool.Type.STRING, true)),
        Tool.Tier.READ,
        args -> {
          var items = new ArrayList<TodoList.Item>();
          for (String part : parts(String.valueOf(args.get("plan")))) {
            int colon = part.indexOf(':');
            var status =
                colon < 0
                    ? java.util.Optional.<TodoList.Status>empty()
                    : TodoList.Status.parse(part.substring(0, colon).strip());
            if (status.isEmpty()) {
              return "ERROR: each item is status:text with status pending, in_progress or done";
            }
            items.add(new TodoList.Item(TodoList.clean(part.substring(colon + 1)), status.get()));
          }
          return switch (list.write(items)) {
            case TodoList.Accepted a -> list.summary();
            case TodoList.Rejected r -> "ERROR: todo rejected: " + r.reason();
          };
        });
  }

  private static List<String> parts(String plan) {
    var out = new ArrayList<String>();
    int from = 0;
    for (int at = plan.indexOf(';'); at >= 0; at = plan.indexOf(';', from)) {
      out.add(plan.substring(from, at));
      from = at + 1;
    }
    out.add(plan.substring(from));
    return out;
  }

  /**
   * The verify feature: remember the order of changes (a write or execute tool other than submit)
   * and checks (a read tool other than the todo list), and refuse a finish when the last change has
   * no check after it. Fresh per run; the counters are atomic because hooks run on the loop's hook
   * threads.
   */
  static List<Hook> verifyHooks(ToolRegistry registry) {
    var clock = new AtomicInteger();
    var lastChange = new AtomicInteger();
    var lastCheck = new AtomicInteger();
    return List.of(
        Hook.afterTool(
            "track_changes",
            Policy.FAIL_OPEN,
            HOOK_TIMEOUT,
            e -> {
              var tier = registry.find(e.tool()).map(Tool::tier);
              if (!e.tool().equals("submit")
                  && !e.tool().equals("todo_write")
                  && tier.isPresent()) {
                (tier.get() == Tool.Tier.READ ? lastCheck : lastChange)
                    .set(clock.incrementAndGet());
              }
              return new Allow();
            }),
        Hook.stop(
            "check_after_change",
            Policy.FAIL_CLOSED,
            HOOK_TIMEOUT,
            e ->
                lastChange.get() > lastCheck.get()
                    ? new Block(
                        "check_after_change",
                        "run a read-only tool to check your change before you finish")
                    : new Allow()));
  }

  // ---- the record of one run -----------------------------------------------------------------

  /** Counts and the event list of one run; thread-safe, holds sizes only. */
  private static final class Recorder {
    private final LongSupplier clock;
    private final long start;
    private final List<AgentEvent> events = new ArrayList<>();
    private int turns;
    private int toolRuns;
    private int toolErrors;
    private int tokens;

    Recorder(LongSupplier clock) {
      this.clock = clock;
      this.start = clock.getAsLong();
    }

    synchronized void turnStarted() {
      turns++;
      add(Kind.TURN_STARTED, null, 0, 0, null, null);
    }

    synchronized void modelReturned(int estimatedTokens) {
      tokens += estimatedTokens;
    }

    synchronized void toolCalled(String tool, int argChars) {
      toolRuns++;
      add(Kind.TOOL_CALLED, tool, argChars, 0, null, null);
    }

    synchronized void toolReturned(String tool, int argChars, int resultChars, boolean error) {
      toolErrors += error ? 1 : 0;
      add(
          Kind.TOOL_RETURNED,
          tool,
          argChars,
          resultChars,
          error ? Outcome.TOOL_ERROR : Outcome.TOOL_OK,
          null);
    }

    synchronized void stopped(StopReason reason) {
      add(Kind.STOPPED, null, 0, 0, null, reason);
    }

    private void add(
        Kind kind, String tool, int argChars, int resultChars, Outcome outcome, StopReason reason) {
      long ms = (clock.getAsLong() - start) / 1_000_000;
      events.add(
          new AgentEvent(
              events.size() + 1, kind, turns, tool, argChars, resultChars, ms, outcome, reason));
    }

    synchronized List<AgentEvent> events() {
      return List.copyOf(events);
    }

    synchronized int turns() {
      return turns;
    }

    synchronized int toolRuns() {
      return toolRuns;
    }

    synchronized int toolErrors() {
      return toolErrors;
    }

    synchronized int tokens() {
      return tokens;
    }
  }

  /**
   * Writes one JSON-lines trace, one {@link AgentEvent} per line, to {@code traceDir} under a name
   * built from the run's index and the sanitized configuration name, the environment name and two
   * numbers. No text from a prompt, reply or result is in it.
   */
  static Path writeTrace(Path traceDir, Spec spec, List<AgentEvent> events) throws IOException {
    String fileName =
        String.format(
            Locale.ROOT,
            "run-%04d-%s-%s-s%d-t%d.jsonl",
            spec.index(),
            spec.config().fileSafeName(),
            spec.env().name().replaceAll("[^A-Za-z0-9_-]", "_"),
            spec.seed(),
            spec.trial());
    Path root = traceDir.toAbsolutePath().normalize();
    Path file = root.resolve(fileName).normalize();
    if (!file.getParent().equals(root)) {
      throw new IOException("trace path escapes its directory");
    }
    Files.createDirectories(root);
    var sb = new StringBuilder();
    for (AgentEvent e : events) {
      sb.append(TRACE_JSON.writeValueAsString(e)).append('\n');
    }
    Files.writeString(file, sb, StandardCharsets.UTF_8);
    return file;
  }

  // ---- the report ----------------------------------------------------------------------------

  /** Returns a warning for every pair of configurations whose pass@1 intervals overlap. */
  static List<String> overlapWarnings(BenchResults results) {
    var warnings = new ArrayList<String>();
    var configs = results.configs();
    for (int i = 0; i < configs.size(); i++) {
      for (int j = i + 1; j < configs.size(); j++) {
        Summary a = results.summary(configs.get(i).name());
        Summary b = results.summary(configs.get(j).name());
        if (a.passAt1Interval().overlaps(b.passAt1Interval())) {
          warnings.add(
              "WARNING: pass@1 intervals overlap for "
                  + a.config()
                  + " "
                  + a.passAt1Interval().format()
                  + " and "
                  + b.config()
                  + " "
                  + b.passAt1Interval().format()
                  + ": not distinguishable");
        }
      }
    }
    return warnings;
  }

  /** Formats the results as the tables main prints. */
  static String format(BenchResults results, int traceFailures) {
    var out = new StringBuilder();
    var configs = results.configs();
    int tasks = results.configs().isEmpty() ? 0 : results.summary(configs.get(0).name()).tasks();
    out.append(
        String.format(
            Locale.ROOT,
            "%d configurations x %d tasks x %d trials = %d runs%n",
            configs.size(),
            tasks,
            results.trials(),
            results.runs().size()));
    out.append(
        String.format(
            Locale.ROOT,
            "%-9s %-16s %-16s %-16s %6s %7s %6s %9s%n",
            "config",
            "pass@1",
            "pass@" + results.trials(),
            "pass^" + results.trials(),
            "turns",
            "tokens",
            "errors",
            "est. $"));
    for (Config c : configs) {
      Summary s = results.summary(c.name());
      out.append(
          String.format(
              Locale.ROOT,
              "%-9s %-16s %-16s %-16s %6.1f %7d %6d %9.4f%n",
              c.name(),
              BenchStats.share(s.successes(), s.runs()),
              BenchStats.share(s.tasksAny(), s.tasks()),
              BenchStats.share(s.tasksAll(), s.tasks()),
              s.meanTurns(),
              s.tokens(),
              s.toolErrors(),
              s.cost()));
    }
    out.append("pass@1 counts trials, pass@k and pass^k count tasks; est. $ is chars/4 tokens at ")
        .append(
            String.format(Locale.ROOT, "$%.3f per 1k tokens (assumed)%n", PRICE_PER_1K_TOKENS_USD));
    appendComparison(out, results);
    results.runs().stream()
        .filter(r -> r.status() != Status.OK)
        .limit(MAX_LISTED_FAILURES)
        .forEach(r ->
            out.append(
                String.format(
                    Locale.ROOT,
                    "FAILED RUN %s %s trial %d: %s (%s)%n",
                    r.config(),
                    r.task(),
                    r.trial(),
                    r.status(),
                    r.stop())));
    long failed = results.runs().stream().filter(r -> r.status() != Status.OK).count();
    out.append(String.format(Locale.ROOT, "runs that failed or timed out: %d%n", failed));
    if (traceFailures > 0) {
      out.append(String.format(Locale.ROOT, "traces not written: %d%n", traceFailures));
    }
    return out.toString();
  }

  private static void appendComparison(StringBuilder out, BenchResults results) {
    if (results.configs().isEmpty()) {
      return;
    }
    Summary base = results.summary(results.configs().get(0).name());
    out.append(
        String.format(
            Locale.ROOT, "%nAgainst %s (pass@1, 95%% Wilson interval):%n", base.config()));
    for (Config c : results.configs().subList(1, results.configs().size())) {
      Summary s = results.summary(c.name());
      double delta =
          100.0
              * ((s.runs() == 0 ? 0 : (double) s.successes() / s.runs())
                  - (base.runs() == 0 ? 0 : (double) base.successes() / base.runs()));
      boolean overlap = s.passAt1Interval().overlaps(base.passAt1Interval());
      out.append(
          String.format(
              Locale.ROOT,
              "%-9s %-16s %+6.1f points  %s  %s%n",
              c.name(),
              BenchStats.share(s.successes(), s.runs()),
              delta,
              s.passAt1Interval().format(),
              overlap ? "not distinguishable from " + base.config() : "intervals do not overlap"));
    }
    overlapWarnings(results).forEach(w -> out.append(w).append('\n'));
  }

  /** The real backend: one Ollama chat model (built without a call) shared by every run. */
  static ModelFactory ollamaModels() {
    Function<String, String> real = OllamaConfig.chatModel()::chat;
    return (env, seed, trial, config) -> real;
  }

  /** Runs the standard bench with the scripted placeholder and prints the tables. */
  public static void main(String[] args) throws IOException {
    ModelFactory scripted =
        (env, seed, trial, config) ->
            BenchModel.create(env.name(), env.script().get(), seed, trial, config);
    ModelFactory models = LlmProvider.resolveBackend(scripted, HarnessBench::ollamaModels);
    var plan =
        new Plan(
            standardConfigs(),
            standardEnvironments(),
            SEEDS,
            TRIALS,
            MAX_CONCURRENT_CALLS,
            MAX_CONCURRENT_RUNS,
            RUN_TIMEOUT);
    Report report = run(plan, models, OUT_DIR.resolve("traces"), System::nanoTime);
    try {
      report.results().write(OUT_DIR.resolve("results.json"));
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    System.out.print(format(report.results(), report.traceFailures()));
    System.out.println(
        "results: " + OUT_DIR.resolve("results.json") + ", traces: " + OUT_DIR.resolve("traces"));
  }
}
