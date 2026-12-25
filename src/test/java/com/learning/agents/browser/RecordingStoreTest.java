package com.learning.agents.browser;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RecordingStoreTest {

  @TempDir Path dir;
  private Path root;
  private RecordingStore store;

  @BeforeEach
  void setUp() throws IOException {
    root = dir.resolve("recs");
    store = new RecordingStore(root);
  }

  private static RecordedStep step(String name, String arg) {
    return new RecordedStep(
        RecordedStep.Kind.TYPE, "textbox", name, arg, RecordedStep.Expect.NONE, "type it", false);
  }

  @Test
  void recordingRoundTripsIncludingQuotesAndBackslashes() throws IOException {
    var rec =
        new Recording(
            "task \"one\"", List.of(step("Name \\ with \"quotes\"", "a\\b"), step("Other", "x")));
    store.save("demo-1", rec);
    var loaded = store.load("demo-1");
    assertEquals("loaded", loaded.note());
    assertEquals(rec, loaded.recording().orElseThrow());
  }

  @Test
  void saveLeavesOneFileAndNoTemporaryFile() throws IOException {
    store.save("demo", SelfHealingWebAgent.sampleRecording());
    store.save("demo", SelfHealingWebAgent.sampleRecording().steps().isEmpty() ? null : healed());
    try (Stream<Path> files = Files.list(root)) {
      assertEquals(List.of("demo.json"), files.map(p -> p.getFileName().toString()).toList());
    }
    assertEquals(1, store.load("demo").recording().orElseThrow().healedSteps());
  }

  private static Recording healed() {
    var steps = new ArrayList<>(SelfHealingWebAgent.sampleRecording().steps());
    steps.set(7, steps.get(7).healedTo("Download report"));
    return new Recording("t", steps);
  }

  @Test
  void namesCannotEscapeTheFolder() {
    for (String bad : List.of("../x", "a/b", "A", "", "x".repeat(41), "a.b", "..")) {
      assertThrows(IllegalArgumentException.class, () -> store.save(bad, healed()));
      assertThrows(IllegalArgumentException.class, () -> store.load(bad));
    }
  }

  @Test
  void linkInThePlaceOfTheFileIsNeitherReadNorWritten() throws IOException {
    Path target = dir.resolve("target.json");
    Files.writeString(target, "{}");
    Files.createSymbolicLink(root.resolve("link.json"), target);
    assertEquals("the recording file is a link", store.load("link").note());
    assertThrows(IOException.class, () -> store.save("link", healed()));
    assertEquals("{}", Files.readString(target));
  }

  @Test
  void missingLargeAndDamagedFilesGiveAnEmptyResultWithNote() throws IOException {
    assertEquals("no recording yet", store.load("none").note());
    Files.writeString(root.resolve("big.json"), "x".repeat(RecordingStore.MAX_BYTES + 1));
    assertEquals("the recording file is too large", store.load("big").note());
    String valid = Files.readString(writeValid("good"));
    for (String bad :
        List.of(
            "",
            "{",
            "[]",
            valid.substring(0, valid.length() / 2),
            valid.replace("\"version\":1", "\"version\":2"),
            valid.replace("\"count\":8", "\"count\":13"),
            valid.replace("\"count\":8", "\"count\":7"),
            valid.replace("CLICK", "DANCE"),
            valid.replace("\"role\":\"link\"", "\"role\":\"Link\""),
            valid.replace("\"healed\":false", "\"healed\":\"no\""))) {
      Files.writeString(root.resolve("bad.json"), bad);
      var loaded = store.load("bad");
      assertTrue(loaded.recording().isEmpty(), bad);
      assertEquals("the recording file is damaged", loaded.note());
    }
  }

  private Path writeValid(String name) throws IOException {
    store.save(name, SelfHealingWebAgent.sampleRecording());
    return root.resolve(name + ".json");
  }

  @Test
  void directoryInThePlaceOfTheFileIsMissingRecording() throws IOException {
    Files.createDirectory(root.resolve("dir.json"));
    assertEquals("no recording yet", store.load("dir").note());
  }

  @Test
  void recordingLargerThanTheCapIsNotWritten() {
    var steps = new ArrayList<RecordedStep>();
    for (int i = 0; i < Recording.MAX_STEPS; i++) {
      steps.add(step("n".repeat(120), "a".repeat(120)));
    }
    var big = new Recording("t", steps);
    assertThrows(IllegalArgumentException.class, () -> store.save("big", big));
    assertFalse(Files.exists(root.resolve("big.json")));
  }

  @Test
  void controlCharacterCannotBeStored() {
    assertThrows(IllegalArgumentException.class, () -> step("a\nb", "x"));
  }

  @Test
  void theRecordingRefusesSecretValues() {
    var secrets = new Secrets(Map.of("pw", "hunter22!x"));
    var leaky = new Recording("t", List.of(step("Name", "hunter22!x")));
    assertThrows(IllegalArgumentException.class, () -> leaky.requireNoSecrets(secrets));
    var ok = new Recording("t", List.of(step("Name", "alice")));
    assertEquals(ok, ok.requireNoSecrets(secrets));
  }

  @Test
  void recordingsAndStepsCheckTheirShape() {
    assertThrows(IllegalArgumentException.class, () -> new Recording("t", List.of()));
    var many = new ArrayList<RecordedStep>();
    for (int i = 0; i <= Recording.MAX_STEPS; i++) {
      many.add(step("n", "a"));
    }
    assertThrows(IllegalArgumentException.class, () -> new Recording("t", many));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new RecordedStep(
                RecordedStep.Kind.CLICK, "Bad", "n", "", RecordedStep.Expect.NONE, "d", false));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new RecordedStep(
                RecordedStep.Kind.CLICK, "button", "", "", RecordedStep.Expect.NONE, "d", false));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new RecordedStep(
                RecordedStep.Kind.TYPE, "textbox", "n", "", RecordedStep.Expect.NONE, "d", false));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new RecordedStep(
                RecordedStep.Kind.TYPE,
                "textbox",
                "n",
                "a",
                RecordedStep.Expect.DOWNLOAD,
                "d",
                false));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new RecordedStep(
                RecordedStep.Kind.CLICK,
                "link",
                "n".repeat(121),
                "",
                RecordedStep.Expect.NONE,
                "d",
                false));
    var wait =
        new RecordedStep(
            RecordedStep.Kind.WAIT_FOR, "row", "", "", RecordedStep.Expect.NONE, "d", false);
    assertFalse(wait.healable());
    assertTrue(step("n", "a").healable());
  }
}
