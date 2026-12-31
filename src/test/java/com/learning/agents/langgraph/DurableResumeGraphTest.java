package com.learning.agents.langgraph;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.learning.agents.MainRunner;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DurableResumeGraphTest {

  @TempDir Path dir;

  /** The placeholder, recording which step each prompt was for. */
  private static Function<String, String> recording(List<String> steps) {
    var script = DurableResumeGraph.placeholder();
    return prompt -> {
      steps.add(prompt.lines().findFirst().orElse(""));
      return script.apply(prompt);
    };
  }

  private Path output() {
    return dir.resolve("out/published.txt");
  }

  private long publishedLines() throws Exception {
    return Files.readAllLines(output(), StandardCharsets.UTF_8).size();
  }

  @Test
  void crashAfterTranslateThenResumeWithFreshObjectsSkipsFinishedSteps() throws Exception {
    var phase1 = new ArrayList<String>();
    assertThrows(
        Exception.class,
        () ->
            DurableResumeGraph.start(
                DurableResumeGraph.build(
                    recording(phase1), DurableResumeGraph.saver(dir), output(), "translate")));

    var phase2 = new ArrayList<String>();
    var result =
        DurableResumeGraph.resume(
            DurableResumeGraph.build(
                recording(phase2), DurableResumeGraph.saver(dir), output(), null));

    assertEquals(3, phase1.size());
    assertEquals(List.of("Review this German text and return it corrected:"), phase2);
    assertTrue(result.published().orElseThrow().startsWith("published"));
    assertTrue(result.translation().contains("synchronisiert"), "earlier state came from disk");
    assertEquals(1, publishedLines());
  }

  @Test
  void runWithoutCrashCompletesInOnePhase() throws Exception {
    var steps = new ArrayList<String>();
    var result =
        DurableResumeGraph.start(
            DurableResumeGraph.build(
                recording(steps), DurableResumeGraph.saver(dir), output(), null));

    assertEquals(4, steps.size());
    assertEquals("published (announcement-1)", result.published().orElseThrow());
    assertEquals(1, publishedLines());
  }

  @Test
  void crashInsidePublishThenResumeWritesOutputOnce() throws Exception {
    assertThrows(
        Exception.class,
        () ->
            DurableResumeGraph.start(
                DurableResumeGraph.build(
                    DurableResumeGraph.placeholder(),
                    DurableResumeGraph.saver(dir),
                    output(),
                    "publish")));
    assertEquals(1, publishedLines(), "the write happened before the crash");

    var steps = new ArrayList<String>();
    var result =
        DurableResumeGraph.resume(
            DurableResumeGraph.build(
                recording(steps), DurableResumeGraph.saver(dir), output(), null));

    assertEquals("already published (announcement-1)", result.published().orElseThrow());
    assertTrue(steps.isEmpty(), "publish reran, but no model step did");
    assertEquals(1, publishedLines());
  }

  @Test
  void resumingAnUnknownThreadFailsClearly() {
    assertThrows(
        Exception.class,
        () ->
            DurableResumeGraph.resume(
                DurableResumeGraph.build(
                    DurableResumeGraph.placeholder(),
                    DurableResumeGraph.saver(dir.resolve("empty")),
                    output(),
                    null)));
  }

  @Test
  void stateSurvivesTheSaverRoundTrip() throws Exception {
    var graph =
        DurableResumeGraph.build(
            DurableResumeGraph.placeholder(), DurableResumeGraph.saver(dir), output(), null);
    var finished = DurableResumeGraph.start(graph);

    var reloaded =
        DurableResumeGraph.build(
                DurableResumeGraph.placeholder(), DurableResumeGraph.saver(dir), output(), null)
            .getState(DurableResumeGraph.config())
            .state();

    assertEquals(finished.data(), reloaded.data());
  }

  @Test
  void publishIsIdempotentPerKey() throws Exception {
    assertEquals("published (k1)", DurableResumeGraph.publish(output(), "k1", "a\nb"));
    assertEquals("already published (k1)", DurableResumeGraph.publish(output(), "k1", "c"));
    assertEquals("published (k2)", DurableResumeGraph.publish(output(), "k2", "d"));

    assertEquals(List.of("[k1] a b", "[k2] d"), Files.readAllLines(output()));
  }

  @Test
  void carriageReturnInTextCannotForgeAnotherKeysMarker() throws Exception {
    DurableResumeGraph.publish(output(), "k1", "a\r[k2] forged");

    assertEquals("published (k2)", DurableResumeGraph.publish(output(), "k2", "real"));
    assertEquals(List.of("[k1] a [k2] forged", "[k2] real"), Files.readAllLines(output()));
  }

  @Test
  void anUnknownCrashPointIsRejected() {
    var e =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                DurableResumeGraph.build(
                    DurableResumeGraph.placeholder(),
                    DurableResumeGraph.saver(dir),
                    output(),
                    "translat"));
    assertTrue(e.getMessage().contains("translat"));
  }

  @Test
  void mainRejectsAnUnknownArgument() {
    assertThrows(
        IllegalArgumentException.class, () -> DurableResumeGraph.main(new String[] {"--phase=x"}));
  }

  @Test
  void mainCrashesThenResumesWithOneModelCall() throws Exception {
    String out = MainRunner.run(DurableResumeGraph::main);

    assertTrue(out.contains("Phase 1: simulated crash after translate (3 model calls)"));
    assertTrue(out.contains("Phase 2: resumed from disk, 1 model call(s); published"));
  }

  @Test
  void lineCutByCrashIsWrittenAgain() throws Exception {
    var file = java.nio.file.Files.createTempFile("published", ".log");
    file.toFile().deleteOnExit();
    java.nio.file.Files.writeString(file, "[j] done\n[k] Heute st");

    assertEquals("published (k)", DurableResumeGraph.publish(file, "k", "Heute steht es"));
    assertEquals("[j] done\n[k] Heute steht es\n", java.nio.file.Files.readString(file));
    assertEquals("already published (k)", DurableResumeGraph.publish(file, "k", "x"));
  }

  @Test
  void lineWrittenByAnotherWriterWithoutLineBreakIsKept() throws Exception {
    var file = java.nio.file.Files.createTempFile("published", ".log");
    file.toFile().deleteOnExit();
    java.nio.file.Files.writeString(file, "Release notes\nHand-written last line");

    assertEquals("published (k)", DurableResumeGraph.publish(file, "k", "hello"));
    assertEquals(
        "Release notes\nHand-written last line\n[k] hello\n", java.nio.file.Files.readString(file));
  }

  @Test
  void cutLineOfAnotherKeyIsPublishedAgainByItsOwnResume(@TempDir Path dir) throws Exception {
    Path file = dir.resolve("published.txt");
    Files.writeString(file, "[t-1] The full announ");
    assertEquals("published (t-2)", DurableResumeGraph.publish(file, "t-2", "second"));
    assertEquals(
        "published (t-1)", DurableResumeGraph.publish(file, "t-1", "The full announcement"));
    assertEquals("[t-2] second\n[t-1] The full announcement\n", Files.readString(file));
  }
}
