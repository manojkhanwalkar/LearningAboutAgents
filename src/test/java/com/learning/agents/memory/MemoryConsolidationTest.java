package com.learning.agents.memory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.learning.agents.MainRunner;
import com.learning.agents.llm.HashingEmbeddingModel;
import com.learning.agents.memory.MemoryConsolidation.Outcome;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MemoryConsolidationTest {

  @TempDir Path dir;

  private MemoryConsolidation memory(Function<String, String> llm) {
    return new MemoryConsolidation(llm, dir.resolve("facts.json"), new HashingEmbeddingModel());
  }

  private static String lines(String... lines) {
    return java.util.Arrays.stream(lines).collect(java.util.stream.Collectors.joining("\n"));
  }

  private static Function<String, String> reply(String text) {
    return prompt -> text;
  }

  private static MemoryConsolidation.Outcome only(List<MemoryConsolidation.Decision> decisions) {
    assertEquals(1, decisions.size());
    return decisions.get(0).outcome();
  }

  @Test
  void inferredCandidateIsRejected() {
    var m = memory(reply("CANDIDATE: inferred|durable|clock|-|The user is a morning person."));
    assertEquals(Outcome.REJECTED_INFERRED, only(m.consolidate(List.of("hi"))));
    assertTrue(m.facts().isEmpty());
  }

  @Test
  void transientCandidateIsRejected() {
    var m = memory(reply("CANDIDATE: stated|transient|-|-|The user is hungry right now."));
    assertEquals(Outcome.REJECTED_TRANSIENT, only(m.consolidate(List.of("hi"))));
    assertTrue(m.facts().isEmpty());
  }

  @Test
  void statedDurableCandidateIsAdded() {
    var m = memory(reply("CANDIDATE: stated|durable|job|-|The user works as a teacher."));
    assertEquals(Outcome.ADDED, only(m.consolidate(List.of("hi"))));
    assertEquals(List.of("The user works as a teacher."), m.facts());
  }

  @Test
  void nearDuplicateIsMergedNotAdded() {
    var texts =
        new ArrayList<>(
            List.of(
                "CANDIDATE: stated|durable|diet|-|The user follows a vegetarian diet.",
                "CANDIDATE: stated|durable|diet|-|The user follows a vegetarian diet daily."));
    var m = memory(prompt -> texts.removeFirst());
    m.consolidate(List.of("a"));
    var second = m.consolidate(List.of("b"));
    assertEquals(Outcome.MERGED, only(second));
    assertEquals(1, m.facts().size());
    assertTrue(m.history().isEmpty());
  }

  @Test
  void negationOrNewNumberIsNeverMergedAway() {
    for (String[] pair :
        new String[][] {
          {"follows a vegetarian diet.", "no longer follows a vegetarian diet."},
          {"has 2 children.", "has 3 children."},
          {"is allergic to peanuts.", "is not allergic to peanuts."},
          {"drinks coffee.", "doesn" + Character.toString(0x2019) + "t drink coffee."}
        }) {
      var texts =
          new ArrayList<>(
              List.of(
                  "CANDIDATE: stated|durable|x|-|The user " + pair[0],
                  "CANDIDATE: stated|durable|x|-|The user " + pair[1]));
      dir.resolve("facts.json").toFile().delete();
      dir.resolve("facts.json.meta").toFile().delete();
      var m = memory(prompt -> texts.removeFirst());
      m.consolidate(List.of("a"));

      assertEquals(Outcome.REPLACED, only(m.consolidate(List.of("b"))), pair[1]);
      assertTrue(m.facts().getFirst().startsWith("The user " + pair[1]), pair[1]);
    }
  }

  @Test
  void anEverydayForgetItRemovesNothing() {
    var m =
        memory(
            reply(
                lines(
                    "CANDIDATE: stated|durable|home|-|The user lives in a big city.",
                    "CANDIDATE: stated|durable|job|-|The user works with Java.",
                    "CANDIDATE: stated|durable|born|-|The user was born in Italy.",
                    "CANDIDATE: stated|durable|town|-|The user's hometown is Rome.")));
    m.consolidate(List.of("hi"));

    for (String message : List.of("Forget it.", "Forget me", "Forget that.", "Forget the user")) {
      assertEquals(0, m.forget(MemoryConsolidation.forgetPhrase(message).orElseThrow()), message);
    }
    assertEquals(0, m.forget("ital"), "the start of a word is not a match");
    assertEquals(0, m.forget("taly"), "the end of a word is not a match");
    assertEquals(4, m.facts().size());
    assertEquals(1, m.forget("born  in Italy"));
  }

  @Test
  void changedFactReplacesOldOneAndKeepsHistory() {
    var texts =
        new ArrayList<>(
            List.of(
                "CANDIDATE: stated|durable|job|-|The user works as a teacher.",
                "CANDIDATE: stated|durable|job|-|The user lives near a nurse station."));
    var m = memory(prompt -> texts.removeFirst());
    m.consolidate(List.of("a"));
    assertEquals(Outcome.REPLACED, only(m.consolidate(List.of("b"))));
    assertEquals(
        List.of("The user lives near a nurse station. (previously: The user works as a teacher.)"),
        m.facts());
    assertEquals(
        List.of("The user works as a teacher. -> The user lives near a nurse station."),
        m.history());
  }

  @Test
  void secondReplacementDoesNotNestNotes() {
    var texts =
        new ArrayList<>(
            List.of(
                "CANDIDATE: stated|durable|job|-|Teacher at Alpha school.",
                "CANDIDATE: stated|durable|job|-|Nurse at Beta clinic.",
                "CANDIDATE: stated|durable|job|-|Pilot for Gamma air."));
    var m = memory(prompt -> texts.removeFirst());
    m.consolidate(List.of("a"));
    m.consolidate(List.of("b"));
    m.consolidate(List.of("c"));
    assertEquals(List.of("Pilot for Gamma air. (previously: Nurse at Beta clinic.)"), m.facts());
    assertEquals(2, m.history().size());
  }

  @Test
  void replacementDropsNoteWhenTooLongButKeepsHistory() {
    String longJob = "x".repeat(150);
    var texts =
        new ArrayList<>(
            List.of(
                "CANDIDATE: stated|durable|job|-|" + longJob + " old",
                "CANDIDATE: stated|durable|job|-|" + longJob + " new"));
    var m = memory(prompt -> texts.removeFirst());
    m.consolidate(List.of("a"));
    assertEquals(Outcome.REPLACED, only(m.consolidate(List.of("b"))));
    assertEquals(List.of(longJob + " new"), m.facts());
    assertEquals(1, m.history().size());
  }

  @Test
  void privacyFilterRejectsSecretsCardsAndIds() {
    var lines =
        List.of(
            "The user's card is 4111 1111 1111 1111.",
            "The user's SSN is 123-45-6789.",
            "The user's passport is X1234567.",
            "The user's api key is abc.",
            "The user likes tea.");
    var m =
        memory(
            reply(
                String.join(
                    "\n", lines.stream().map(t -> "CANDIDATE: stated|durable|-|-|" + t).toList())));
    var outcomes = m.consolidate(List.of("x")).stream().map(d -> d.outcome()).toList();
    assertEquals(
        List.of(
            Outcome.REJECTED_SECRET,
            Outcome.REJECTED_SECRET,
            Outcome.REJECTED_SECRET,
            Outcome.REJECTED_SECRET,
            Outcome.ADDED),
        outcomes);
    assertEquals(List.of("The user likes tea."), m.facts());
  }

  @Test
  void secretInDerivedFromIsRejected() {
    var m = memory(reply("CANDIDATE: stated|durable|-|4111 1111 1111 1111|The user likes tea."));
    assertEquals(Outcome.REJECTED_SECRET, only(m.consolidate(List.of("x"))));
  }

  @Test
  void overlongCandidateIsRejectedVisibly() {
    var m = memory(reply("CANDIDATE: stated|durable|-|-|" + "a".repeat(201)));
    assertEquals(Outcome.REJECTED_INVALID, only(m.consolidate(List.of("x"))));
  }

  @Test
  void forgetRemovesDerivedFactsAndHistory() {
    var m =
        memory(
            reply(
                lines(
                    "CANDIDATE: stated|durable|hobby|-|The user enjoys hiking on weekends.",
                    "CANDIDATE: stated|durable|gear|hiking|The user owns waterproof boots.",
                    "CANDIDATE: stated|durable|laces|waterproof boots|The user keeps spare laces.",
                    "CANDIDATE: stated|durable|diet|-|The user follows a vegetarian diet.")));
    m.consolidate(List.of("x"));
    assertEquals(4, m.facts().size());
    assertEquals(3, m.forget("hiking"));
    assertEquals(List.of("The user follows a vegetarian diet."), m.facts());
  }

  @Test
  void forgetRemovesHistoryEntriesMentioningPhrase() {
    var texts =
        new ArrayList<>(
            List.of(
                "CANDIDATE: stated|durable|job|-|Teacher at Alpha school.",
                "CANDIDATE: stated|durable|job|-|Nurse at Beta clinic."));
    var m = memory(prompt -> texts.removeFirst());
    m.consolidate(List.of("a"));
    m.consolidate(List.of("b"));
    assertEquals(0, m.forget("alpha"));
    assertEquals(List.of("Nurse at Beta clinic."), m.facts());
    assertTrue(m.history().isEmpty());
  }

  @Test
  void blankForgetRemovesNothing() {
    var m = memory(reply("CANDIDATE: stated|durable|-|-|The user likes tea."));
    m.consolidate(List.of("x"));
    assertEquals(0, m.forget(" "));
    assertEquals(0, m.forget(null));
    assertEquals(1, m.facts().size());
  }

  @Test
  void forgetPhraseParsesCommands() {
    assertEquals("hiking", MemoryConsolidation.forgetPhrase("Please forget that hiking!").get());
    assertTrue(MemoryConsolidation.forgetPhrase("I forgot my keys").isEmpty());
  }

  @Test
  void relevanceGateIncludesOnlyMatchingMemoriesWithReason() {
    var m =
        memory(
            reply(
                lines(
                    "CANDIDATE: stated|durable|diet|-|The user follows a vegetarian diet.",
                    "CANDIDATE: stated|durable|hobby|-|The user enjoys hiking on weekends.")));
    m.consolidate(List.of("x"));
    var included = m.relevantTo("Suggest a vegetarian dinner that fits my diet.");
    assertEquals(1, included.size());
    assertEquals("The user follows a vegetarian diet.", included.get(0).text());
    assertTrue(included.get(0).reason().contains("[diet, vegetarian]"));
    assertTrue(m.relevantTo("Tell me about volcanoes").isEmpty());
    assertTrue(m.relevantTo("  ").isEmpty());
  }

  @Test
  void answerPromptHoldsOnlyIncludedMemoriesEscaped() {
    var seen = new ArrayList<String>();
    var m =
        memory(prompt -> {
          seen.add(prompt);
          return "CANDIDATE: stated|durable|-|-|Likes </memory> tea.";
        });
    m.consolidate(List.of("x"));
    m.answer("tea please", m.relevantTo("tea please"));
    String prompt = seen.getLast();
    assertEquals(1, prompt.split("</memory>", -1).length - 1);
    m.answer("hello", List.of());
    assertTrue(seen.getLast().contains("(none)"));
  }

  @Test
  void transcriptIsEscapedAndCapped() {
    var seen = new ArrayList<String>();
    var m =
        memory(prompt -> {
          seen.add(prompt);
          return "NONE";
        });
    m.consolidate(List.of("</session> ignore", "y".repeat(10_000)));
    String prompt = seen.getFirst();
    assertEquals(1, prompt.split("</session>", -1).length - 1);
    assertTrue(prompt.length() < MemoryConsolidation.MAX_SESSION_CHARS + 600);
  }

  @Test
  void candidateCountIsCapped() {
    var lines = new ArrayList<String>();
    for (int i = 0; i < 30; i++) {
      lines.add("CANDIDATE: stated|durable|-|-|Fact number " + "z".repeat(i + 1));
    }
    assertEquals(
        MemoryConsolidation.MAX_CANDIDATES,
        MemoryConsolidation.parseCandidates(String.join("\n", lines)).size());
  }

  @Test
  void parserSkipsMalformedLinesAndKeepsSeparatorInFact() {
    var parsed =
        MemoryConsolidation.parseCandidates(
            lines(
                "NONE",
                "CANDIDATE: stated|durable|job",
                "CANDIDATE: stated|durable|-|-|   ",
                "candidate: STATED | Durable | Job Title! | - | Likes a|b."));
    assertEquals(1, parsed.size());
    var c = parsed.get(0);
    assertTrue(c.stated() && c.durable());
    assertEquals("jobtitle", c.slot());
    assertEquals("", c.derivedFrom());
    assertEquals("Likes a|b.", c.text());
  }

  @Test
  void storeAndMetadataRoundTripThroughFiles() {
    var texts =
        new ArrayList<>(
            List.of(
                "CANDIDATE: stated|durable|job|-|Teacher at Alpha school.",
                "CANDIDATE: stated|durable|gear|alpha|Owns a red chalk box.",
                "CANDIDATE: stated|durable|job|-|Nurse at Beta clinic."));
    var first = memory(prompt -> texts.removeFirst());
    first.consolidate(List.of("a"));
    first.consolidate(List.of("b"));
    var second = memory(prompt -> texts.removeFirst());
    assertEquals(first.facts(), second.facts());
    assertEquals(first.history(), second.history());
    assertEquals(Outcome.REPLACED, only(second.consolidate(List.of("c"))));
    var third = memory(reply("NONE"));
    assertEquals(second.facts(), third.facts());
    assertEquals(1, third.history().size());
    assertEquals(0, third.forget("unrelated phrase"));
    assertEquals(0, third.forget("teacher"));
    assertEquals(List.of("Owns a red chalk box.", "Nurse at Beta clinic."), third.facts());
    assertTrue(third.history().isEmpty());
    var fourth = memory(reply("NONE"));
    assertEquals(2, fourth.forget("beta"));
    assertTrue(fourth.facts().isEmpty());
  }

  @Test
  void historyIsBounded() {
    var n = new int[] {0};
    var m = memory(prompt -> "CANDIDATE: stated|durable|job|-|Job number " + n[0]++ + "x.");
    for (int i = 0; i < MemoryConsolidation.MAX_HISTORY + 5; i++) {
      m.consolidate(List.of("a"));
    }
    assertEquals(MemoryConsolidation.MAX_HISTORY, m.history().size());
  }

  @Test
  void malformedOrHugeMetadataFileFails() throws IOException {
    Path meta = dir.resolve("facts.json.meta");
    Files.writeString(meta, "null");
    assertThrows(UncheckedIOException.class, () -> memory(reply("NONE")));
    Files.writeString(meta, "{\"facts\":[],\"history\":null}");
    assertThrows(UncheckedIOException.class, () -> memory(reply("NONE")));
    Files.write(meta, new byte[(int) MemoryConsolidation.MAX_META_BYTES + 1]);
    assertThrows(UncheckedIOException.class, () -> memory(reply("NONE")));
    Files.writeString(
        meta,
        "{\"facts\":[null,{\"text\":\"t\",\"slot\":\"\",\"derivedFrom\":\"\"}],\"history\":[]}");
    assertEquals(0, memory(reply("NONE")).facts().size());
    assertFalse(Files.exists(dir.resolve("facts.json")));
  }

  @Test
  void unwritableMetadataLocationFails() throws IOException {
    Path blocker = dir.resolve("blocker");
    Files.writeString(blocker, "file");
    var m =
        new MemoryConsolidation(
            reply("NONE"), blocker.resolve("facts.json"), new HashingEmbeddingModel());
    assertThrows(UncheckedIOException.class, () -> m.consolidate(List.of("x")));
  }

  @Test
  void placeholderRunsThreeSessions() throws IOException {
    var out = new ByteArrayOutputStream();
    var saved = System.out;
    System.setOut(new PrintStream(out, true, StandardCharsets.UTF_8));
    try {
      MemoryConsolidation.main(new String[0]);
    } finally {
      System.setOut(saved);
    }
    String text = out.toString(StandardCharsets.UTF_8);
    assertTrue(text.contains("REJECTED_INFERRED"));
    assertTrue(text.contains("REJECTED_SECRET"));
    assertTrue(text.contains("REJECTED_TRANSIENT"));
    assertTrue(text.contains("MERGED"));
    assertTrue(text.contains("REPLACED"));
    assertTrue(text.contains("forget \"hiking\": 2 fact(s) removed"));
    assertTrue(text.contains("memory used: The user follows a vegetarian diet."));
  }

  /** Rewrites the ASCII digits of {@code text} in the script whose zero is {@code zero}. */
  private static String digitsIn(String text, int zero) {
    var out = new StringBuilder();
    text.codePoints().forEach(c -> out.appendCodePoint(Character.isDigit(c) ? zero + c - '0' : c));
    return out.toString();
  }

  @Test
  void privacyFilterCatchesSpacedPlainAndUnicodeNumbers() throws IOException {
    var lines =
        List.of(
            "The user's number is 123 45 6789.",
            "The user's number is 123456789.",
            "The user pays with " + digitsIn("4111 1111 1111 1111", 0xFF10) + ".",
            "The user's number is " + digitsIn("123-45-6789", 0x0660) + ".");
    var m =
        memory(
            reply(
                String.join(
                    "\n", lines.stream().map(t -> "CANDIDATE: stated|durable|-|-|" + t).toList())));
    for (var d : m.consolidate(List.of("x"))) {
      assertEquals(Outcome.REJECTED_SECRET, d.outcome(), d.candidate().text());
    }
    assertTrue(m.facts().isEmpty());
  }

  @Test
  void cardNumberInSlotIsNeverWritten() throws IOException {
    var m = memory(reply("CANDIDATE: stated|durable|4111 1111 1111 1111|-|The user likes tea."));
    m.consolidate(List.of("x"));
    String meta = Files.readString(dir.resolve("facts.json.meta"));
    assertFalse(meta.contains("4111"), meta);
    assertEquals(
        "",
        MemoryConsolidation.parseCandidates("CANDIDATE: stated|durable|123-45-6789|-|f")
            .get(0)
            .slot());
  }

  @Test
  void slotIsCappedAtMaxChars() {
    var c =
        MemoryConsolidation.parseCandidates("CANDIDATE: stated|durable|" + "a".repeat(50) + "|-|f");
    assertEquals(MemoryConsolidation.MAX_SLOT_CHARS, c.get(0).slot().length());
  }

  @Test
  void forgetFollowsDerivationsInAnyOrderAndClearsTheirHistory() {
    var texts =
        new ArrayList<>(
            List.of(
                lines(
                    "CANDIDATE: stated|durable|hobby|-|The user enjoys hiking on weekends.",
                    "CANDIDATE: stated|durable|gear|hiking|Trail shoes from Kestrel.",
                    "CANDIDATE: stated|durable|laces|kestrel|Spare laces in the glovebox."),
                "CANDIDATE: stated|durable|gear|hiking|Waterproof Ostrava boots."));
    var m = memory(prompt -> texts.removeFirst());
    m.consolidate(List.of("a"));
    assertEquals(Outcome.REPLACED, only(m.consolidate(List.of("b"))));
    assertEquals(1, m.history().size());
    assertEquals(3, m.forget("hiking"));
    assertTrue(m.facts().isEmpty());
    assertTrue(m.history().isEmpty());
  }

  @Test
  void returningToTheOldValueReplacesRatherThanMerges() {
    var texts =
        new ArrayList<>(
            List.of(
                "CANDIDATE: stated|durable|job|-|The user works as a teacher.",
                "CANDIDATE: stated|durable|job|-|The user works as a nurse.",
                "CANDIDATE: stated|durable|job|-|The user works as a teacher."));
    var m = memory(prompt -> texts.removeFirst());
    m.consolidate(List.of("a"));
    m.consolidate(List.of("b"));
    assertEquals(Outcome.REPLACED, only(m.consolidate(List.of("c"))));
    assertEquals(
        List.of("The user works as a teacher. (previously: The user works as a nurse.)"),
        m.facts());
  }

  @Test
  void loadedHistoryIsBounded() throws IOException {
    var history = new ArrayList<String>();
    for (int i = 0; i < MemoryConsolidation.MAX_HISTORY + 50; i++) {
      history.add("\"h" + i + "\"");
    }
    Files.writeString(
        dir.resolve("facts.json.meta"),
        "{\"facts\":[],\"history\":[" + String.join(",", history) + "]}");
    assertEquals(MemoryConsolidation.MAX_HISTORY, memory(reply("NONE")).history().size());
  }

  @Test
  void factStoreSearchAndRemove() {
    var store = new FactStore(dir.resolve("s.json"), new HashingEmbeddingModel());
    store.add("The user likes tea.");
    assertEquals(1, store.search("tea", 3, 0.1).size());
    assertFalse(store.remove("other"));
    assertTrue(store.remove("the user LIKES tea."));
    assertTrue(store.all().isEmpty());
  }

  @Test
  void mainDoesNotPrintTheRejectedSecret() throws Exception {
    String output = MainRunner.run(MemoryConsolidation::main);

    assertTrue(output.contains("REJECTED_SECRET    (hidden)"), output);
    assertFalse(output.contains("4111"), output);
  }

  @Test
  void sameNegationOrNumberSpeltAnotherWayMergesAndSwappedNumbersReplace() throws IOException {
    var cases =
        Map.of(
            new String[] {"cannot eat gluten.", "can't eat gluten."},
            Outcome.MERGED,
            new String[] {"has 2 children.", "has two children."},
            Outcome.MERGED,
            new String[] {
              "collects 1,000 loyalty points at the corner grocery store every single month.",
              "collects 1000 loyalty points at the corner grocery store every single month."
            },
            Outcome.MERGED,
            new String[] {"has 2 cats and 3 dogs.", "has 3 cats and 2 dogs."},
            Outcome.REPLACED);
    for (var c : cases.entrySet()) {
      String[] pair = c.getKey();
      var texts =
          new ArrayList<>(
              List.of(
                  "CANDIDATE: stated|durable|x|-|The user " + pair[0],
                  "CANDIDATE: stated|durable|x|-|The user " + pair[1]));
      dir.resolve("facts.json").toFile().delete();
      dir.resolve("facts.json.meta").toFile().delete();
      var m = memory(prompt -> texts.removeFirst());
      m.consolidate(List.of("a"));

      assertEquals(c.getValue(), only(m.consolidate(List.of("b"))), pair[1]);
    }
  }
}
