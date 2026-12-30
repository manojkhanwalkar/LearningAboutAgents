package com.learning.agents.human;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.learning.agents.fakes.Json;
import com.learning.agents.fakes.ManualClock;
import com.learning.agents.human.EscalationAgent.Trigger;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class EscalationLogTest {

  private final ManualClock clock = new ManualClock();
  @TempDir Path dir;

  @Test
  void recordsAndReadsBackAcrossInstances() throws IOException {
    Path file = dir.resolve("sub/log.json");
    assertTrue(new EscalationLog(file, clock).record("c1", Trigger.AUTHORITY, "Gave a credit."));
    var again = new EscalationLog(file, clock).outcomes();
    assertEquals(1, again.size());
    assertEquals(
        new EscalationLog.Outcome("c1", "AUTHORITY", "Gave a credit.", LocalDate.of(2026, 3, 2)),
        again.get(0));
  }

  @Test
  void recordingTheSameCaseTwiceKeepsTheFirst() throws IOException {
    var log = new EscalationLog(dir.resolve("log.json"), clock);
    assertTrue(log.record("c1", Trigger.AUTHORITY, "first"));
    assertFalse(log.record("c1", Trigger.FRUSTRATION, "second"));
    assertEquals(1, log.outcomes().size());
    assertEquals("first", log.outcomes().get(0).resolution());
  }

  @Test
  void resolutionTextIsFlattenedAndCapped() throws IOException {
    var log = new EscalationLog(dir.resolve("log.json"), clock);
    log.record("c1", Trigger.AUTHORITY, "a\nb\u0007" + "z".repeat(5_000));
    String text = log.outcomes().get(0).resolution();
    assertEquals(EscalationLog.MAX_RESOLUTION, text.length());
    assertTrue(text.startsWith("a b z"));
    log.record("c2", Trigger.AUTHORITY, null);
    assertEquals("", log.outcomes().get(1).resolution());
  }

  @Test
  void corruptFileIsReportedAndTreatedAsEmpty() throws IOException {
    Path file = dir.resolve("log.json");
    Files.writeString(file, "{not json");
    var log = new EscalationLog(file, clock);
    assertTrue(log.outcomes().isEmpty());
    assertTrue(log.loadProblem().orElseThrow().startsWith("unreadable file"));
  }

  @Test
  void problemClearsOnceTheFileIsRepaired() throws IOException {
    Path file = dir.resolve("log.json");
    Files.writeString(file, "{not json");
    var log = new EscalationLog(file, clock);
    assertTrue(log.outcomes().isEmpty());
    Files.writeString(file, "{\"outcomes\": []}");
    assertTrue(log.outcomes().isEmpty());
    assertTrue(log.loadProblem().isEmpty());
    assertTrue(log.record("c1", Trigger.AUTHORITY, "x"));
  }

  @Test
  void corruptFileIsNeverOverwrittenByRecording() throws IOException {
    Path file = dir.resolve("log.json");
    Files.writeString(file, "{not json");
    var log = new EscalationLog(file, clock);
    assertThrows(IOException.class, () -> log.record("c1", Trigger.AUTHORITY, "x"));
    assertEquals("{not json", Files.readString(file));
  }

  @Test
  void oversizedFileIsNeverOverwrittenByRecording() throws IOException {
    Path file = dir.resolve("log.json");
    Files.write(file, new byte[EscalationLog.MAX_FILE_BYTES + 1]);
    var log = new EscalationLog(file, clock);
    assertThrows(IOException.class, () -> log.record("c1", Trigger.AUTHORITY, "x"));
    assertEquals(EscalationLog.MAX_FILE_BYTES + 1, Files.size(file));
  }

  @Test
  void recordThatWouldPassTheSizeCapIsRefusedAndTheLogStaysReadable() throws IOException {
    Path file = dir.resolve("log.json");
    String big = "€".repeat(EscalationLog.MAX_RESOLUTION);
    var items = new ArrayList<Map<String, Object>>();
    while (true) {
      var next = new ArrayList<>(items);
      next.add(
          Map.of(
              "caseId",
              "c" + items.size(),
              "trigger",
              "AUTHORITY",
              "resolution",
              big,
              "date",
              "2026-03-02"));
      if (Json.write(Map.of("outcomes", next)).getBytes(StandardCharsets.UTF_8).length
          > EscalationLog.MAX_FILE_BYTES) {
        break;
      }
      items = next;
    }
    Files.writeString(file, Json.write(Map.of("outcomes", items)), StandardCharsets.UTF_8);
    var log = new EscalationLog(file, clock);
    String nextId = "c" + items.size();
    assertThrows(IllegalStateException.class, () -> log.record(nextId, Trigger.AUTHORITY, big));
    assertEquals(items.size(), log.outcomes().size());
    assertTrue(log.loadProblem().isEmpty());
  }

  @Test
  void anOversizedFileIsNotLoaded() throws IOException {
    Path file = dir.resolve("log.json");
    Files.write(file, new byte[EscalationLog.MAX_FILE_BYTES + 1]);
    var log = new EscalationLog(file, clock);
    assertTrue(log.outcomes().isEmpty());
    assertTrue(log.loadProblem().orElseThrow().contains("larger than"));
  }

  @Test
  void missingFileIsEmptyWithNoProblem() {
    var log = new EscalationLog(dir.resolve("none.json"), clock);
    assertTrue(log.outcomes().isEmpty());
    assertTrue(log.loadProblem().isEmpty());
  }

  @Test
  void fileWithoutOutcomesIsEmpty() throws IOException {
    Path file = dir.resolve("log.json");
    Files.writeString(file, "{\"other\": 1}");
    assertTrue(new EscalationLog(file, clock).outcomes().isEmpty());
  }

  @Test
  void theLogIsCapped() throws IOException {
    var log = new EscalationLog(dir.resolve("log.json"), clock);
    for (int i = 0; i < EscalationLog.MAX_OUTCOMES; i++) {
      assertTrue(log.record("c" + i, Trigger.AUTHORITY, "x"));
    }
    assertThrows(IllegalStateException.class, () -> log.record("extra", Trigger.AUTHORITY, "x"));
  }

  @Test
  void writesLeaveNoTemporaryFiles() throws IOException {
    new EscalationLog(dir.resolve("log.json"), clock).record("c1", Trigger.AUTHORITY, "x");
    try (Stream<Path> files = Files.list(dir)) {
      assertEquals(1, files.count());
    }
  }

  @Test
  void anUnwritableLocationFails() throws IOException {
    Path blocker = dir.resolve("file");
    Files.writeString(blocker, "x");
    var log = new EscalationLog(blocker.resolve("log.json"), clock);
    assertThrows(IOException.class, () -> log.record("c1", Trigger.AUTHORITY, "x"));
  }

  @Test
  void theDefaultFileIsUnderTarget() {
    assertTrue(EscalationLog.defaultFile().toString().endsWith(".json"));
  }

  @Test
  void jsonThatIsNotAnEscalationLogIsNeverOverwritten() throws IOException {
    for (String other :
        new String[] {
          "{\"nextId\":3,\"items\":[]}", "{\"outcomes\":[7]}", "{\"outcomes\":[{}]}"
        }) {
      Path file = Files.writeString(dir.resolve("other.json"), other);
      var log = new EscalationLog(file, clock);
      assertThrows(IOException.class, () -> log.record("c1", Trigger.AUTHORITY, "x"), other);
      assertEquals(other, Files.readString(file));
    }
  }
}
