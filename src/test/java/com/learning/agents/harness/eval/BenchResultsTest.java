package com.learning.agents.harness.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.learning.agents.harness.eval.BenchResults.RunResult;
import com.learning.agents.harness.eval.BenchResults.Status;
import com.learning.agents.harness.eval.HarnessBench.Config;
import com.learning.agents.harness.eval.HarnessBench.Feature;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BenchResultsTest {

  static RunResult run(String config, String env, long seed, int trial, boolean success) {
    return new RunResult(
        config, env, seed, trial, Status.OK, success, 3, 2, 0, 100, "FINAL_ANSWER");
  }

  /** Two tasks, four trials each: task A wins 4 of 4, task B 1 of 4. */
  static BenchResults sample() {
    var runs = new ArrayList<RunResult>();
    for (int t = 0; t < 4; t++) {
      runs.add(run("base", "bug-fix", 1, t, true));
      runs.add(run("base", "bug-fix", 2, t, t == 0));
    }
    return new BenchResults(
        1,
        4,
        List.of(1L, 2L),
        List.of(new Config("base", Set.of()), new Config("+todo", Set.of(Feature.TODO))),
        runs);
  }

  @Test
  void summaryCountsTrialsAndTasks() {
    var s = sample().summary("base");

    assertEquals(8, s.runs());
    assertEquals(5, s.successes());
    assertEquals(2, s.tasks());
    assertEquals(2, s.tasksAny());
    assertEquals(1, s.tasksAll());
    assertEquals(0, s.failedRuns());
    assertEquals(3.0, s.meanTurns(), 1e-12);
    assertEquals(800, s.tokens());
    assertEquals(800 / 1000.0 * HarnessBench.PRICE_PER_1K_TOKENS_USD, s.cost(), 1e-12);
  }

  @Test
  void summaryOfConfigurationWithoutRunsIsEmptyNotNan() {
    var s = sample().summary("+todo");

    assertEquals(0, s.runs());
    assertEquals(0.0, s.meanTurns());
    assertEquals(0.0, s.passAt1Interval().low());
    assertEquals(1.0, s.passAt1Interval().high());
  }

  @Test
  void theFileRoundTrips(@TempDir Path dir) throws IOException {
    var results = sample();
    Path file = dir.resolve("deep/er/results.json");

    results.write(file);

    assertEquals(results, BenchResults.read(file));
    try (var files = Files.list(file.getParent())) {
      assertEquals(1, files.count(), "no temporary file is left behind");
    }
  }

  @Test
  void truncatedFileIsClearErrorNotNullPointer(@TempDir Path dir) throws IOException {
    Path file = dir.resolve("results.json");
    sample().write(file);
    String text = Files.readString(file);
    Files.writeString(file, text.substring(0, text.length() / 2));

    var e = assertThrows(IllegalArgumentException.class, () -> BenchResults.read(file));

    assertTrue(e.getMessage().startsWith("results file is not valid"), e.getMessage());
  }

  @Test
  void corruptAndEmptyFilesAreRejected(@TempDir Path dir) throws IOException {
    Path file = dir.resolve("results.json");
    Files.writeString(file, "not json at all");
    assertThrows(IllegalArgumentException.class, () -> BenchResults.read(file));
    Files.writeString(file, "");
    assertThrows(IllegalArgumentException.class, () -> BenchResults.read(file));
    Files.writeString(file, "null");
    assertThrows(IllegalArgumentException.class, () -> BenchResults.read(file));
  }

  @Test
  void unknownAndMissingFieldsAreRejected(@TempDir Path dir) throws IOException {
    Path file = dir.resolve("results.json");
    sample().write(file);
    String text = Files.readString(file);

    Files.writeString(file, text.replace("\"trials\"", "\"extra\" : 1, \"trials\""));
    assertThrows(IllegalArgumentException.class, () -> BenchResults.read(file));

    Files.writeString(file, text.replace("\"trials\" : 4,", ""));
    assertThrows(IllegalArgumentException.class, () -> BenchResults.read(file));

    Files.writeString(file, text.replace("\"version\" : 1", "\"version\" : 2"));
    assertThrows(IllegalArgumentException.class, () -> BenchResults.read(file));

    Files.writeString(file, text + " trailing");
    assertThrows(IllegalArgumentException.class, () -> BenchResults.read(file));
  }

  @Test
  void fileOverTheCapIsRefusedBeforeParsing(@TempDir Path dir) throws IOException {
    Path file = dir.resolve("results.json");
    sample().write(file);
    String text = Files.readString(file);
    int pad = (int) BenchResults.MAX_FILE_BYTES - text.length() + 1;
    Files.writeString(file, text + " ".repeat(pad));

    var e = assertThrows(IllegalArgumentException.class, () -> BenchResults.read(file));

    assertTrue(e.getMessage().contains("over " + BenchResults.MAX_FILE_BYTES), e.getMessage());
    Files.writeString(file, text + " ".repeat(pad - 1));
    assertEquals(sample(), BenchResults.read(file), "exactly at the cap is read");
  }

  @Test
  void errorNamesThePositionButNeverTheContent(@TempDir Path dir) throws IOException {
    Path file = dir.resolve("results.json");
    sample().write(file);
    String text = Files.readString(file);
    Files.writeString(file, text.replace("\"base\"", "\"SECRET-../name\""));

    var e = assertThrows(IllegalArgumentException.class, () -> BenchResults.read(file));

    assertTrue(e.getMessage().startsWith("results file is not valid"), e.getMessage());
    assertFalse(e.getMessage().contains("SECRET"), e.getMessage());

    Files.writeString(file, text.replace("\"base\"", "SECRETTOKEN"));
    var parse = assertThrows(IllegalArgumentException.class, () -> BenchResults.read(file));
    assertTrue(parse.getMessage().contains(" at line "), parse.getMessage());
    assertFalse(parse.getMessage().contains("SECRET"), parse.getMessage());
  }

  @Test
  void trialCountOutsideTheRangeIsRejected() {
    var configs = List.of(new Config("base", Set.of()));
    assertThrows(
        IllegalArgumentException.class,
        () -> new BenchResults(1, 0, List.of(), configs, List.of()));
    assertThrows(
        IllegalArgumentException.class,
        () -> new BenchResults(1, 65, List.of(), configs, List.of()));
    assertEquals(64, new BenchResults(1, 64, List.of(), configs, List.of()).trials());
  }

  @Test
  void runOfAnUnknownConfigurationIsRejected() {
    var runs = List.of(run("other", "bug-fix", 1, 0, true));
    var configs = List.of(new Config("base", Set.of()));
    var seeds = List.of(1L);

    assertThrows(
        IllegalArgumentException.class, () -> new BenchResults(1, 4, seeds, configs, runs));
    assertThrows(
        IllegalArgumentException.class,
        () -> new BenchResults(1, 4, seeds, List.of(configs.get(0), configs.get(0)), List.of()));
    assertThrows(
        IllegalArgumentException.class,
        () -> new BenchResults(1, 4, seeds, configs, List.of(run("base", "bug-fix", 1, 4, true))));
  }

  @Test
  void runThatDidNotFinishCannotBeSuccess() {
    assertThrows(
        IllegalArgumentException.class,
        () -> new RunResult("base", "bug-fix", 1, 0, Status.TIMED_OUT, true, 0, 0, 0, 0, "x"));
    assertThrows(
        IllegalArgumentException.class,
        () -> new RunResult("base", "bug-fix", 1, 0, Status.OK, false, -1, 0, 0, 0, ""));
  }
}
