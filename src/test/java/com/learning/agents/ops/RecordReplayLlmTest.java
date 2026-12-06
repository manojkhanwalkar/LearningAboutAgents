package com.learning.agents.ops;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.learning.agents.MainRunner;
import com.learning.agents.OllamaConfig;
import com.learning.agents.ops.RecordReplayLlm.MissingRecordingException;
import com.learning.agents.ops.RecordReplayLlm.Mode;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RecordReplayLlmTest {

  @TempDir Path dir;

  private static String never(String prompt) {
    throw new AssertionError("replay must not call the delegate");
  }

  /** A delegate that numbers its replies, so repeated prompts get different answers. */
  private static Function<String, String> counting(AtomicInteger calls) {
    return p -> p + " #" + calls.incrementAndGet();
  }

  @Test
  void recordThenReplayReturnsIdenticalRepliesWithoutCallingTheDelegate() {
    Path cassette = dir.resolve("c.json");
    var calls = new AtomicInteger();
    var recorder = new RecordReplayLlm(counting(calls), Mode.RECORD, cassette, "m");
    String a = recorder.apply("alpha");
    String b = recorder.apply("beta");

    var replayer = new RecordReplayLlm(RecordReplayLlmTest::never, Mode.REPLAY, cassette, "m");

    assertEquals(a, replayer.apply("alpha"));
    assertEquals(b, replayer.apply("beta"));
    assertEquals(2, calls.get());
  }

  @Test
  void repeatedPromptsReplayInOrderAndOneMoreThrows() {
    Path cassette = dir.resolve("c.json");
    var recorder = new RecordReplayLlm(counting(new AtomicInteger()), Mode.RECORD, cassette, "m");
    var recorded = List.of(recorder.apply("q"), recorder.apply("q"), recorder.apply("q"));

    var replayer = new RecordReplayLlm(RecordReplayLlmTest::never, Mode.REPLAY, cassette, "m");

    assertEquals(recorded, List.of(replayer.apply("q"), replayer.apply("q"), replayer.apply("q")));
    assertThrows(MissingRecordingException.class, () -> replayer.apply("q"));
  }

  @Test
  void missingPromptInReplayNamesTheKeyAndPreview() {
    Path cassette = dir.resolve("c.json");
    new RecordReplayLlm(p -> "reply", Mode.RECORD, cassette, "m").apply("original prompt");
    var replayer = new RecordReplayLlm(RecordReplayLlmTest::never, Mode.REPLAY, cassette, "m");

    var e = assertThrows(MissingRecordingException.class, () -> replayer.apply("changed prompt"));

    assertTrue(e.getMessage().contains(RecordReplayLlm.key("changed prompt")));
    assertTrue(e.getMessage().contains("\"changed prompt\""));
    assertTrue(e.getMessage().contains("re-record"));
  }

  @Test
  void autoRecordsOnlyWhatIsMissing() {
    Path cassette = dir.resolve("c.json");
    new RecordReplayLlm(p -> "old " + p, Mode.RECORD, cassette, "m").apply("known");
    var calls = new AtomicInteger();

    var auto = new RecordReplayLlm(counting(calls), Mode.AUTO, cassette, "m");

    assertEquals("old known", auto.apply("known"));
    assertEquals("new #1", auto.apply("new"));
    assertEquals("known #2", auto.apply("known"));
    assertEquals(2, calls.get());
    assertEquals(
        3,
        new RecordReplayLlm(RecordReplayLlmTest::never, Mode.REPLAY, cassette, "m")
            .recordedReplies());
  }

  @Test
  void cassetteSurvivesWriteAndReadRoundTrip() throws Exception {
    Path cassette = dir.resolve("nested/dir/c.json");
    String longPrompt = "x".repeat(500) + "\r\nend";
    new RecordReplayLlm(p -> "réponse \"quoted\"\n", Mode.RECORD, cassette, "llama3.1")
        .apply(longPrompt);

    String json = Files.readString(cassette);

    assertTrue(json.contains("\"version\" : 1"));
    assertTrue(json.contains("\"model\" : \"llama3.1\""));
    assertFalse(json.contains("x".repeat(RecordReplayLlm.PREVIEW_CHARS + 1)), "preview is capped");
    assertEquals(
        "réponse \"quoted\"\n",
        new RecordReplayLlm(RecordReplayLlmTest::never, Mode.REPLAY, cassette, "m")
            .apply(longPrompt.replace("\r\n", "\n")));
    try (var files = Files.list(cassette.getParent())) {
      assertEquals(List.of(cassette), files.toList(), "no temporary file left behind");
    }
  }

  @Test
  void wrongCassetteVersionIsRejected() throws Exception {
    Path cassette = dir.resolve("c.json");
    Files.writeString(cassette, "{\"version\":99,\"model\":\"m\",\"entries\":[]}");

    assertThrows(
        IllegalStateException.class,
        () -> new RecordReplayLlm(RecordReplayLlmTest::never, Mode.REPLAY, cassette, "m"));
  }

  @Test
  void replayWithoutCassetteFailsAtConstruction() {
    Path missing = dir.resolve("typo.json");

    var e =
        assertThrows(
            IllegalStateException.class,
            () -> new RecordReplayLlm(RecordReplayLlmTest::never, Mode.REPLAY, missing, "m"));

    assertTrue(e.getMessage().contains("typo.json"));
  }

  @Test
  void autoWithoutCassetteStartsEmpty() {
    var auto = new RecordReplayLlm(p -> "fresh", Mode.AUTO, dir.resolve("new.json"), "m");

    assertEquals(0, auto.recordedReplies());
    assertEquals("fresh", auto.apply("q"));
  }

  @Test
  void malformedCassetteIsRejectedWithItsName() throws Exception {
    Path noEntries = dir.resolve("no-entries.json");
    Files.writeString(noEntries, "{\"version\":1,\"model\":\"m\"}");
    Path noReplies = dir.resolve("no-replies.json");
    Files.writeString(noReplies, "{\"version\":1,\"model\":\"m\",\"entries\":[{\"key\":\"k\"}]}");

    for (Path cassette : List.of(noEntries, noReplies)) {
      var e =
          assertThrows(
              IllegalStateException.class,
              () -> new RecordReplayLlm(RecordReplayLlmTest::never, Mode.REPLAY, cassette, "m"));
      assertTrue(e.getMessage().contains(cassette.getFileName().toString()), e.getMessage());
    }
  }

  @Test
  void failedSaveLeavesNoTemporaryFile() throws Exception {
    // The cassette path is a non-empty folder, so moving the temporary file onto it fails.
    Path cassette = dir.resolve("c.json");
    Files.createDirectories(cassette.resolve("child"));
    var recorder = new RecordReplayLlm(p -> "reply", Mode.RECORD, cassette, "m");

    assertThrows(UncheckedIOException.class, () -> recorder.apply("q"));

    assertEquals(0, recorder.recordedReplies(), "the unsaved reply is not kept");
    try (var files = Files.list(dir)) {
      assertEquals(List.of(cassette), files.toList(), "no temporary file left behind");
    }
  }

  @Test
  void modelNameIsTheOllamaModelOnlyForTheOllamaBackend() {
    assertEquals(OllamaConfig.modelName(), RecordReplayLlm.modelName(" Ollama "));
    assertEquals("placeholder", RecordReplayLlm.modelName("placeholder"));
    assertEquals("placeholder", RecordReplayLlm.modelName(null));
  }

  @Test
  void concurrentRecordingLosesNoEntries() throws Exception {
    Path cassette = dir.resolve("c.json");
    var recorder = new RecordReplayLlm(p -> "reply to " + p, Mode.RECORD, cassette, "m");
    List<Future<String>> futures = new ArrayList<>();
    try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
      for (int i = 0; i < 50; i++) {
        String prompt = "prompt " + (i % 10);
        futures.add(executor.submit(() -> recorder.apply(prompt)));
      }
      for (var f : futures) {
        f.get();
      }
    }

    var replayer = new RecordReplayLlm(RecordReplayLlmTest::never, Mode.REPLAY, cassette, "m");

    assertEquals(50, replayer.recordedReplies());
    for (int i = 0; i < 10; i++) {
      for (int n = 0; n < 5; n++) {
        assertEquals("reply to prompt " + i, replayer.apply("prompt " + i));
      }
    }
  }

  @Test
  void keyIgnoresLineEndingsOnly() {
    assertEquals(RecordReplayLlm.key("a\nb"), RecordReplayLlm.key("a\r\nb"));
    assertEquals(RecordReplayLlm.key("a\nb"), RecordReplayLlm.key("a\rb"));
    assertFalse(RecordReplayLlm.key("a b").equals(RecordReplayLlm.key("a  b")));
    assertEquals(64, RecordReplayLlm.key("").length());
  }

  @Test
  void demoRecordsThenReplaysWithZeroCalls() throws Exception {
    String out =
        MainRunner.run(args ->
            RecordReplayLlm.demo(dir.resolve("router.json"), RecordReplayLlm.DEFAULT_QUERIES));

    assertTrue(out.contains("RECORD (delegate calls: 6)"));
    assertTrue(out.contains("REPLAY (delegate calls: 0)"));
    assertTrue(out.contains("Replay matches the recording."));
  }

  @Test
  void mainRoutesThePromptFromArgs() throws Exception {
    String out = MainRunner.run(RecordReplayLlm::main, "Where", "is", "my", "refund?");

    assertTrue(out.contains("Where is my refund? -> "), out);
    assertTrue(out.contains("RECORD (delegate calls: 2)"), out);
    assertTrue(out.contains("REPLAY (delegate calls: 0)"), out);
    assertTrue(Files.exists(RecordReplayLlm.DEFAULT_CASSETTE));
  }
}
