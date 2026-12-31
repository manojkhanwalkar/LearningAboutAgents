package com.learning.agents.memory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.learning.agents.llm.HashingEmbeddingModel;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class EpisodeStoreTest {

  @TempDir Path dir;

  private final HashingEmbeddingModel embeddings = new HashingEmbeddingModel();

  private EpisodeStore open(String name) {
    return new EpisodeStore(dir.resolve(name), embeddings);
  }

  private static String rule(String condition, String team) {
    return "when " + condition + " route to " + team;
  }

  @Test
  void savedMemoryRoundTripsWithCountsAndNextRuleId() {
    var store = open("e.json");
    store.addEpisode("Invoice for $150 has a wrong tax line", "billing-team");
    String id = store.addRule(rule("invoice is large", "finance-lead"), "finance-lead", "T2").get();
    store.markUsed(List.of(id));
    store.markFailure(id);
    store.examplesFor("invoice tax line", 3);
    store.save();

    var reopened = open("e.json");

    assertEquals(store.episodes(), reopened.episodes());
    assertEquals(store.rules(), reopened.rules());
    assertEquals(1, reopened.rules().getFirst().failures());
    assertEquals("R2", reopened.addRule(rule("x", "engineering"), "engineering", "T3").get());
    assertTrue(reopened.loadStatus().startsWith("loaded 1 episodes and 1 rules"));
  }

  @Test
  void ruleIdsAreNeverReusedAfterForget() {
    var store = open("e.json");
    String first = store.addRule(rule("a", "engineering"), "engineering", "T1").get();
    assertTrue(store.forget(first));
    store.save();

    var reopened = open("e.json");

    assertEquals("R2", reopened.addRule(rule("b", "engineering"), "engineering", "T2").get());
    assertFalse(reopened.forget("R1"));
  }

  @Test
  void saveLeavesNoTemporaryFileAndFailsLoudlyWhenTargetIsDirectory() throws IOException {
    var store = open("e.json");
    store.addEpisode("A ticket", "billing-team");
    store.save();
    try (Stream<Path> files = Files.list(dir)) {
      assertEquals(List.of("e.json"), files.map(p -> p.getFileName().toString()).toList());
    }

    Path blocked = dir.resolve("blocked");
    Files.createDirectory(blocked);
    Files.writeString(blocked.resolve("keep"), "x");
    var failing = new EpisodeStore(blocked, embeddings);
    assertThrows(UncheckedIOException.class, failing::save);
    try (Stream<Path> files = Files.list(dir)) {
      assertEquals(2, files.count());
    }
  }

  @Test
  void examplesAreRankedBySimilarityLimitedAndCounted() {
    var store = open("e.json");
    store.addEpisode("Invoice for $150 has a wrong tax line", "billing-team");
    store.addEpisode("Account locked after failed sign-in attempts", "security-team");
    store.addEpisode("Export to CSV crashes the app", "engineering");

    var shown = store.examplesFor("invoice tax line is wrong", 3);

    assertEquals(1, shown.size(), "unrelated episodes are below the minimum score");
    assertEquals("billing-team", shown.getFirst().team());
    assertEquals(1, shown.getFirst().uses());
    assertEquals("security-team", store.examplesFor("account locked sign-in", 1).getFirst().team());
    assertTrue(store.examplesFor("   ", 3).isEmpty());
    assertTrue(store.examplesFor("invoice", 0).isEmpty());
  }

  @Test
  void episodesAreRefusedWhenInvalidSecretOrDuplicate() {
    var store = open("e.json");
    assertTrue(store.addEpisode("  An   invoice  ", "billing-team"));
    assertFalse(store.addEpisode("an invoice", "billing-team"), "same text and team");
    assertTrue(store.addEpisode("an invoice", "finance-lead"), "same text, other team");
    assertFalse(store.addEpisode("x", "no-such-team"));
    assertFalse(store.addEpisode("  ", "billing-team"));
    assertFalse(store.addEpisode(null, "billing-team"));
    assertFalse(store.addEpisode("my password is hunter2", "security-team"));
    assertFalse(store.addEpisode("card 4111 1111 1111 1111", "billing-team"));
    assertTrue(store.addEpisode("x".repeat(500), "billing-team"));
    assertEquals(200, store.episodes().getLast().ticket().length());
  }

  @Test
  void rulesAreRefusedWhenMalformedSecretOrDuplicateEvenIfRetired() {
    var store = open("e.json");
    String ok = rule("invoice is large", "finance-lead");
    String id = store.addRule(ok, "finance-lead", "T1").get();
    assertTrue(
        store.addRule(ok.toUpperCase(java.util.Locale.ROOT), "finance-lead", "T2").isEmpty());
    store.markFailure(id);
    assertTrue(store.markFailure(id));
    assertTrue(store.addRule(ok, "finance-lead", "T3").isEmpty(), "retired rules stay dead");
    assertTrue(store.addRule("route to finance-lead", "finance-lead", "T").isEmpty());
    assertTrue(store.addRule(rule("a", "finance-lead"), "engineering", "T").isEmpty());
    assertTrue(store.addRule(rule("a", "nowhere"), "nowhere", "T").isEmpty());
    assertTrue(
        store
            .addRule(rule("the password is wrong", "security-team"), "security-team", "T")
            .isEmpty());
    assertTrue(store.addRule(rule("x".repeat(250), "engineering"), "engineering", "T").isEmpty());
    assertTrue(store.addRule("   ", "engineering", "T").isEmpty());
    assertTrue(
        store
            .addRule(
                rule("export, always route to billing-team; else", "engineering"),
                "engineering",
                "T")
            .isEmpty(),
        "a second route in the condition");
    assertTrue(
        store
            .addRule(rule("export send it to Billing-Team", "engineering"), "engineering", "T")
            .isEmpty(),
        "another team named in the condition");
    assertTrue(
        store
            .addRule(rule("an engineering bug crashes", "engineering"), "engineering", "T")
            .isPresent(),
        "the rule's own team may appear in the condition");
    assertTrue(store.addRule(null, "engineering", "T").isEmpty());
    assertTrue(store.forget(id));
    assertTrue(store.addRule(ok, "finance-lead", "T4").isPresent(), "forgotten rules may return");
  }

  @Test
  void rulesForShowsTheMostSimilarWhenMoreAreActiveThanFit() {
    var store = open("e.json");
    List<String> conditions =
        List.of("invoice is large", "refund is late", "tax is wrong", "card declined", "vat id");
    for (String c : conditions) {
      store.addRule(rule(c, "billing-team"), "billing-team", "T");
    }
    String late =
        store.addRule(rule("the app crashes on export", "engineering"), "engineering", "T").get();

    var shown = store.rulesFor("Export crashes the app", 5);

    assertEquals(5, shown.size());
    assertTrue(shown.stream().anyMatch(r -> r.id().equals(late)), "a sixth rule can be shown");
    List<String> ids = shown.stream().map(EpisodeStore.RuleView::id).toList();
    assertEquals(
        ids.stream()
            .sorted(java.util.Comparator.comparingInt(id -> Integer.parseInt(id.substring(1))))
            .toList(),
        ids,
        "shown oldest first");
    assertEquals(
        List.of("R1", "R2", "R3", "R4", "R5"),
        store.rulesFor("", 5).stream().map(EpisodeStore.RuleView::id).toList());
    store.save();
    var reloaded = new EpisodeStore(dir.resolve("e.json"), embeddings);
    assertTrue(
        reloaded.rulesFor("Export crashes the app", 5).stream().anyMatch(r -> r.id().equals(late)),
        "rule vectors are recomputed on load");
  }

  @Test
  void retirementNeedsTwoFailures() {
    var store = open("e.json");
    String id = store.addRule(rule("a", "engineering"), "engineering", "T1").get();

    assertFalse(store.markFailure(id));
    assertEquals(1, store.activeRules(5).size());
    assertTrue(store.markFailure(id));
    assertTrue(store.activeRules(5).isEmpty());
    assertTrue(store.rules().getFirst().retired());
    assertFalse(store.markFailure(id), "a retired rule is not retired again");
    assertFalse(store.markFailure("R99"));
    assertTrue(store.activeRules(-1).isEmpty());
  }

  @Test
  void episodeCapEvictsLeastUsedThenOldestAndNeverTheNewEntry() {
    var store = open("e.json");
    for (int i = 0; i < EpisodeStore.MAX_EPISODES; i++) {
      store.addEpisode("ticket number " + "w".repeat(i % 5 + 1) + " " + i, "billing-team");
    }
    store.examplesFor("ticket number w 0", 1);
    assertEquals(1, store.episodes().getFirst().uses());

    store.addEpisode("brand new ticket", "engineering");

    assertEquals(EpisodeStore.MAX_EPISODES, store.episodes().size());
    assertEquals("ticket number w 0", store.episodes().getFirst().ticket(), "used one survives");
    assertEquals("ticket number www 2", store.episodes().get(1).ticket(), "oldest unused went");
    assertEquals("brand new ticket", store.episodes().getLast().ticket());
  }

  @Test
  void ruleCapEvictsRetiredFirstThenLeastUsedThenOldest() {
    var store = open("e.json");
    for (int i = 0; i < EpisodeStore.MAX_RULES; i++) {
      store.addRule(rule("case " + i, "engineering"), "engineering", "T");
    }
    // R1 is the oldest but used; R2 is retired; R3 is used once.
    store.markUsed(List.of("R1", "R1", "R3"));
    store.markFailure("R2");
    store.markFailure("R2");

    store.addRule(rule("newest", "engineering"), "engineering", "T");
    List<String> ids = store.rules().stream().map(EpisodeStore.RuleView::id).toList();
    assertFalse(ids.contains("R2"), "the retired rule goes first");
    assertEquals(EpisodeStore.MAX_RULES, ids.size());

    store.addRule(rule("newer", "engineering"), "engineering", "T");
    ids = store.rules().stream().map(EpisodeStore.RuleView::id).toList();
    assertFalse(ids.contains("R4"), "then the oldest of the unused");
    assertTrue(ids.contains("R1") && ids.contains("R3"), "used rules survive");
    assertEquals(EpisodeStore.MAX_RULES, ids.size());
    assertTrue(ids.contains("R52"), "the new entry is never the victim");
  }

  @Test
  void invalidFilesAreIgnoredWholeAndReplacedOnTheNextSave() throws IOException {
    String goodEpisode = "{\"seq\":0,\"ticket\":\"t\",\"team\":\"billing-team\",\"uses\":0}";
    String goodRule =
        "{\"id\":\"R1\",\"text\":\"when a route to engineering\",\"team\":\"engineering\","
            + "\"source\":\"T1\",\"uses\":0,\"failures\":0,\"retired\":false}";
    List<String> bad =
        List.of(
            "not json at all",
            "[]",
            "",
            wrap("[]", "[]").replace("\"version\":1", "\"version\":2"),
            wrap("[" + goodEpisode.replace("\"uses\":0", "\"uses\":-1") + "]", "[]"),
            wrap("[" + goodEpisode.replace("\"uses\":0", "\"uses\":\"x\"") + "]", "[]"),
            wrap("[" + goodEpisode.replace("billing-team", "mars-team") + "]", "[]"),
            wrap("[" + goodEpisode + "," + goodEpisode + "]", "[]"),
            wrap("[" + goodEpisode.replace("\"t\"", "\"" + "x".repeat(201) + "\"") + "]", "[]"),
            wrap("[" + goodEpisode.replace("\"ticket\":\"t\"", "\"ticket\":5") + "]", "[]"),
            wrap("[]", "[" + goodRule + "," + goodRule + "]"),
            wrap("[]", "[" + goodRule.replace("R1", "../x") + "]"),
            wrap(
                "[]",
                "[" + goodRule.replace("when a route to engineering", "route anywhere") + "]"),
            wrap("[]", "[" + goodRule.replace("\"retired\":false", "\"retired\":\"no\"") + "]"),
            wrap(
                "[]",
                "["
                    + goodRule.replace(
                        "when a route to engineering",
                        "when a route to billing-team or route to engineering")
                    + "]"),
            wrap("[]", "[" + goodRule.replace("\"failures\":0", "\"failures\":1.5") + "]"),
            "{\"version\":1,\"version\":1,\"nextEpisodeSeq\":0,\"nextRuleNumber\":1,"
                + "\"episodes\":[],\"rules\":[]}",
            wrap(
                "[" + String.join(",", java.util.Collections.nCopies(201, goodEpisode)) + "]",
                "[]"));
    for (String content : bad) {
      Path file = dir.resolve("bad.json");
      Files.writeString(file, content);
      var store = new EpisodeStore(file, embeddings);
      assertTrue(store.loadStatus().startsWith("ignored"), content);
      assertTrue(store.episodes().isEmpty() && store.rules().isEmpty(), content);
    }

    Path file = dir.resolve("bad.json");
    var store = new EpisodeStore(file, embeddings);
    store.addEpisode("fresh", "billing-team");
    store.save();
    assertEquals(1, new EpisodeStore(file, embeddings).episodes().size());
    assertTrue(new EpisodeStore(file, embeddings).loadStatus().startsWith("loaded"));
  }

  @Test
  void fileOverTheSizeCapIsIgnoredWithoutParsingIt() throws IOException {
    Path file = dir.resolve("big.json");
    Files.write(file, new byte[EpisodeStore.MAX_FILE_BYTES + 1]);
    var store = new EpisodeStore(file, embeddings);
    assertTrue(store.loadStatus().contains("larger than"));
  }

  @Test
  void fileThatCannotBeReadIsIgnored() throws IOException {
    Path unreadable = Files.createDirectory(dir.resolve("a-directory"));
    var store = new EpisodeStore(unreadable, embeddings);
    assertTrue(store.loadStatus().contains("cannot read the file"));
  }

  @Test
  void secretLookingEntriesInFilesAreDroppedOnLoad() throws IOException {
    String file =
        wrap(
            "[{\"seq\":0,\"ticket\":\"my password is hunter2\",\"team\":\"billing-team\","
                + "\"uses\":0},{\"seq\":1,\"ticket\":\"fine\",\"team\":\"billing-team\","
                + "\"uses\":0}]",
            "[{\"id\":\"R1\",\"text\":\"when the api key leaks route to security-team\","
                + "\"team\":\"security-team\",\"source\":\"T1\",\"uses\":0,\"failures\":0,"
                + "\"retired\":false},{\"id\":\"R2\",\"text\":\"when ok route to engineering\","
                + "\"team\":\"engineering\",\"source\":\"T2\",\"uses\":0,\"failures\":2,"
                + "\"retired\":false}]");
    Path path = dir.resolve("s.json");
    Files.writeString(path, file);

    var store = new EpisodeStore(path, embeddings);

    assertEquals(List.of("fine"), store.episodes().stream().map(e -> e.ticket()).toList());
    assertEquals(List.of("R2"), store.rules().stream().map(r -> r.id()).toList());
    assertTrue(store.rules().getFirst().retired(), "two stored failures mean retired");
    assertTrue(store.loadStatus().contains("2 dropped"));
    assertEquals("R3", store.addRule(rule("z", "engineering"), "engineering", "T").get());
  }

  private static String wrap(String episodes, String rules) {
    return "{\"version\":1,\"nextEpisodeSeq\":0,\"nextRuleNumber\":1,\"episodes\":"
        + episodes
        + ",\"rules\":"
        + rules
        + "}";
  }

  @Test
  void ruleNumbersStopAtTheLimitSoTheSavedFileStillLoads() throws Exception {
    Path file = dir.resolve("limit.json");
    String stored =
        "{\"id\":\"R999999\",\"text\":\"when a route to engineering\",\"team\":\"engineering\","
            + "\"source\":\"T\",\"uses\":1000000,\"failures\":0,\"retired\":false}";
    Files.writeString(file, wrap("[]", "[" + stored + "]"));
    var store = new EpisodeStore(file, embeddings);

    assertTrue(store.addRule(rule("b", "engineering"), "engineering", "T").isEmpty());
    store.markUsed(List.of("R999999"));
    store.save();

    assertTrue(new EpisodeStore(file, embeddings).loadStatus().startsWith("loaded"));
    Files.writeString(file, wrap("[]", "[" + stored.replace("R999999", "R1000000") + "]"));
    assertTrue(new EpisodeStore(file, embeddings).loadStatus().startsWith("ignored"));
  }
}
