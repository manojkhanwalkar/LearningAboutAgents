package com.learning.agents.coding;

import com.learning.agents.fakes.CodeHostService;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;

/**
 * The CI job of the fake code host (chapter 106): the workspace tests plus one lint rule, run on a
 * checked-out copy of every pushed commit. The log it writes is a few hundred lines: a long run of
 * fetch and compile noise, then the test output, then a summary at the end (as real CI logs end).
 *
 * <p><b>The lint rule</b> is {@code line-length}: no line of a {@code src/*.java} file may be over
 * {@value #LINE_LIMIT} characters. {@link #lint} is also what the agent runs before it pushes.
 *
 * <p><b>A flaky test</b> is simulated, because a real flake cannot be made on demand: when
 * configured, the very first CI run of this pipeline also reports a failing test (a network step
 * that "times out") and the test never fails again. Everything else is real: the workspace tests
 * run for real (through the {@link TestRunner} given), and the lint reads the real files.
 */
public final class CiPipeline implements CodeHostService.CiJob {

  /** The longest line the lint rule allows. */
  public static final int LINE_LIMIT = 100;

  /** The name of the simulated flaky check. */
  public static final String FLAKY_TEST = "registry reachable";

  private static final int NOISE_LINES = 220;

  private final TestRunner runner;
  private final AtomicBoolean flake;

  /**
   * Creates the job.
   *
   * @param runner runs the workspace tests on the exported tree
   * @param flakyOnFirstRun whether the first run of this job also fails the flaky check
   */
  public CiPipeline(TestRunner runner, boolean flakyOnFirstRun) {
    this.runner = runner;
    this.flake = new AtomicBoolean(flakyOnFirstRun);
  }

  /** The lint violations of a tree, as {@code path:line: message} lines, in file and line order. */
  public static List<String> lint(Path root) {
    var found = new ArrayList<String>();
    Path src = root.resolve("src");
    if (!Files.isDirectory(src)) {
      return found;
    }
    try (Stream<Path> files = Files.list(src)) {
      for (Path file : files.filter(p -> p.toString().endsWith(".java")).sorted().toList()) {
        if (!Files.isRegularFile(file, java.nio.file.LinkOption.NOFOLLOW_LINKS)
            || Files.size(file) > 100_000) {
          continue;
        }
        int number = 0;
        for (String line : Files.readAllLines(file)) {
          number++;
          if (line.length() > LINE_LIMIT) {
            found.add(
                "src/"
                    + file.getFileName()
                    + ":"
                    + number
                    + ": line is "
                    + line.length()
                    + " characters (limit "
                    + LINE_LIMIT
                    + ")");
          }
        }
      }
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    return found;
  }

  @Override
  public CodeHostService.CiResult run(Path tree, String sha, int attempt) {
    var log = new ArrayList<String>();
    log.add("[ci] job started for " + sha.substring(0, 7) + ", attempt " + attempt);
    for (int i = 1; i <= NOISE_LINES; i++) {
      log.add(String.format(Locale.ROOT, "[ci] fetching package-%03d ... ok", i));
    }
    TestResult tests;
    try {
      tests = runner.run(tree);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return new CodeHostService.CiResult(false, "[ci] interrupted");
    }
    var failed = new ArrayList<>(tests.failureNames());
    log.add("[tests] " + tests.passes() + " passed, " + tests.failures() + " failed");
    boolean flaked = flake.compareAndSet(true, false);
    if (flaked) {
      failed.add(FLAKY_TEST);
      log.add("[tests] FAIL " + FLAKY_TEST + ": timeout after 30 s");
    }
    for (String name : tests.failureNames()) {
      log.add("[tests] FAIL " + name);
    }
    final List<String> lint = lint(tree);
    log.add("== SUMMARY ==");
    log.add("tests: " + tests.passes() + " passed, " + failed.size() + " failed");
    failed.forEach(name -> log.add("FAILED: " + name));
    log.add("lint: " + lint.size() + " violation(s)");
    lint.forEach(line -> log.add("LINT: " + line));
    boolean ok = tests.passed() && !flaked && lint.isEmpty();
    log.add("status: " + (ok ? "success" : "failure"));
    return new CodeHostService.CiResult(ok, String.join("\n", log));
  }
}
