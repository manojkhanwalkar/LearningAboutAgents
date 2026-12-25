package com.learning.agents.harness.eval;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.learning.agents.harness.eval.HarnessBench.Config;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * What a benchmark produced: the settings and one {@link RunResult} per run. It holds counts and
 * sizes only, never prompt, reply or task text, and no timings (timings are in the traces), so two
 * runs of the same plan give equal results.
 *
 * <p><b>The file.</b> {@link #write} writes JSON to a temporary file next to the target and moves
 * it into place, so a reader never sees half a file. {@link #read} reads at most {@value
 * #MAX_FILE_BYTES} bytes, rejects unknown fields and missing fields, and checks the numbers; any
 * problem is an {@link IllegalArgumentException} with a short message (the position of a parse
 * error, never file content), never a {@code NullPointerException}.
 *
 * @param version the file format version, 1
 * @param trials the trials per task and configuration (k)
 * @param seeds the seeds of the tasks
 * @param configs the configurations, in table order
 * @param runs every run, in plan order
 */
public record BenchResults(
    int version, int trials, List<Long> seeds, List<Config> configs, List<RunResult> runs) {

  /** The file format version this class writes and reads. */
  public static final int VERSION = 1;

  /** The most bytes {@link #read} accepts. */
  public static final long MAX_FILE_BYTES = 8L * 1024 * 1024;

  /** The most runs one result holds. */
  public static final int MAX_RUNS = 20_000;

  private static final ObjectMapper JSON =
      new ObjectMapper()
          .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
          .enable(DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES)
          .enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
          .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
          .enable(SerializationFeature.INDENT_OUTPUT);

  /** How a run ended. */
  public enum Status {
    /** The loop stopped by itself and the end state was graded. */
    OK,
    /** The run was cancelled after the per-run timeout; it counts as a failure. */
    TIMED_OUT,
    /** The run threw; it counts as a failure. */
    FAILED
  }

  /**
   * One run: a task (environment and seed), a trial and a configuration.
   *
   * @param config the configuration name
   * @param environment the environment name
   * @param seed the task seed
   * @param trial the trial number, from 0
   * @param status how it ended
   * @param success whether the grader passed every check (always false unless {@code OK})
   * @param turns model calls made
   * @param toolRuns tool handlers called
   * @param toolErrors tool results that reported an error
   * @param tokens estimated tokens of all prompts and replies (chars / 4)
   * @param stop the loop's stop reason, or a short error class name for a failed run
   */
  public record RunResult(
      String config,
      String environment,
      long seed,
      int trial,
      Status status,
      boolean success,
      int turns,
      int toolRuns,
      int toolErrors,
      int tokens,
      String stop) {

    /** Checks the fields. */
    public RunResult {
      if (config == null
          || environment == null
          || status == null
          || stop == null
          || trial < 0
          || turns < 0
          || toolRuns < 0
          || toolErrors < 0
          || tokens < 0
          || (success && status != Status.OK)) {
        throw new IllegalArgumentException("invalid run result");
      }
    }

    /** Returns the task id, {@code environment/seed}. */
    public String task() {
      return environment + "/" + seed;
    }
  }

  /** Per-configuration totals. */
  public record Summary(
      String config,
      int runs,
      int successes,
      int tasks,
      int tasksAny,
      int tasksAll,
      int failedRuns,
      int turns,
      int tokens,
      int toolErrors) {

    /** Returns the Wilson interval of pass@1 (n = runs). */
    public BenchStats.Interval passAt1Interval() {
      return BenchStats.wilson(successes, runs);
    }

    /** Returns the mean turns per run, 0 when there are no runs. */
    public double meanTurns() {
      return runs == 0 ? 0.0 : (double) turns / runs;
    }

    /** Returns the estimated cost in USD at {@link HarnessBench#PRICE_PER_1K_TOKENS_USD}. */
    public double cost() {
      return tokens / 1000.0 * HarnessBench.PRICE_PER_1K_TOKENS_USD;
    }
  }

  /** Checks the lists and copies them. */
  public BenchResults {
    seeds = List.copyOf(seeds);
    configs = List.copyOf(configs);
    runs = List.copyOf(runs);
    if (version != VERSION) {
      throw new IllegalArgumentException("unsupported results version " + version);
    }
    if (trials < 1 || trials > 64 || runs.size() > MAX_RUNS) {
      throw new IllegalArgumentException("trials or run count out of range");
    }
    Set<String> names = new HashSet<>();
    configs.forEach(c -> names.add(c.name()));
    if (names.size() != configs.size()) {
      throw new IllegalArgumentException("duplicate configuration name");
    }
    for (RunResult r : runs) {
      if (!names.contains(r.config()) || r.trial() >= trials) {
        throw new IllegalArgumentException("a run does not match the settings");
      }
    }
  }

  /** Returns the totals of one configuration, from its runs. */
  public Summary summary(String config) {
    var mine = runs.stream().filter(r -> r.config().equals(config)).toList();
    var byTask = new java.util.LinkedHashMap<String, List<Boolean>>();
    int successes = 0;
    int failed = 0;
    int turns = 0;
    int tokens = 0;
    int errors = 0;
    for (RunResult r : mine) {
      byTask.computeIfAbsent(r.task(), t -> new ArrayList<>()).add(r.success());
      successes += r.success() ? 1 : 0;
      failed += r.status() == Status.OK ? 0 : 1;
      turns += r.turns();
      tokens += r.tokens();
      errors += r.toolErrors();
    }
    int any = (int) byTask.values().stream().filter(BenchStats::passAtK).count();
    int all = (int) byTask.values().stream().filter(BenchStats::passPowK).count();
    return new Summary(
        config, mine.size(), successes, byTask.size(), any, all, failed, turns, tokens, errors);
  }

  /** Writes the results to {@code file} (parent directories are created), replacing it whole. */
  public void write(Path file) throws IOException {
    Path dir = file.toAbsolutePath().getParent();
    Files.createDirectories(dir);
    Path tmp = Files.createTempFile(dir, "results", ".tmp");
    try {
      JSON.writeValue(tmp.toFile(), this);
      Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    } finally {
      Files.deleteIfExists(tmp);
    }
  }

  /**
   * Reads results written by {@link #write}.
   *
   * @throws IOException if the file cannot be read
   * @throws IllegalArgumentException if the content is truncated, corrupt, has unknown or missing
   *     fields, or fails the checks of the constructors
   */
  public static BenchResults read(Path file) throws IOException {
    try (InputStream in = Files.newInputStream(file)) {
      byte[] bytes = in.readNBytes((int) MAX_FILE_BYTES + 1);
      if (bytes.length > MAX_FILE_BYTES) {
        throw new IllegalArgumentException("results file is over " + MAX_FILE_BYTES + " bytes");
      }
      BenchResults r = JSON.readValue(bytes, BenchResults.class);
      if (r == null) {
        throw new IllegalArgumentException("results file is empty");
      }
      return r;
    } catch (JsonProcessingException e) {
      var at = e.getLocation();
      throw new IllegalArgumentException(
          String.format(
              Locale.ROOT,
              "results file is not valid (%s at line %d, column %d)",
              e.getClass().getSimpleName(),
              at == null ? -1 : at.getLineNr(),
              at == null ? -1 : at.getColumnNr()));
    }
  }
}
