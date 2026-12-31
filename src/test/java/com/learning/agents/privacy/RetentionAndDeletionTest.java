package com.learning.agents.privacy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.learning.agents.fakes.Json;
import com.learning.agents.fakes.ManualClock;
import com.learning.agents.privacy.RetentionAndDeletion.Leftover;
import com.learning.agents.service.SessionStore;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RetentionAndDeletionTest {

  private static final String EMAIL = "alice@fernhill.example";
  private static final String CARD = "4111 1111 1111 1111";
  private static final String RAW = "I am Alice Roe, " + EMAIL + ", card " + CARD;

  @TempDir Path dir;

  private ManualClock clock;
  private PiiVault vault;
  private SessionStore.InMemory sessionBacking;
  private SessionDataStore sessions;
  private StandInStore traces;
  private StandInStore index;
  private StandInStore memory;
  private StandInStore cache;
  private StandInStore evals;
  private StandInStore reviews;
  private RetentionAndDeletion service;
  private String redacted;

  private DataStore.Item item(String id, String user, String conversation, String text) {
    return new DataStore.Item(id, user, conversation, "kind", text, clock.instant());
  }

  @BeforeEach
  void setUp() {
    clock = new ManualClock();
    vault = new PiiVault(clock);
    service = new RetentionAndDeletion(clock, dir.resolve("exports"));
    sessionBacking = new SessionStore.InMemory(50);
    sessions = new SessionDataStore(sessionBacking, clock, Duration.ofDays(90));
    traces = new StandInStore("traces", "traces", Duration.ofDays(30), false);
    index = new StandInStore("vector-index", "index", Duration.ofDays(90), true);
    memory = new StandInStore("memory-facts", "memory", null, true);
    cache = new StandInStore("semantic-cache", "cache", Duration.ofDays(7), true);
    evals = new StandInStore("eval-cases", "evals", null, true);
    reviews = new StandInStore("review-items", "reviews", Duration.ofDays(365), false);
    for (DataStore store :
        List.of(
            sessions,
            traces,
            index,
            memory,
            cache,
            evals,
            reviews,
            new VaultDataStore(vault, Duration.ofDays(90)))) {
      service.register(store);
    }
    vault.open("conv-a", "alice");
    vault.open("conv-b", "bob");
    var redaction = PiiRedaction.rulesOnly(vault);
    redacted = redaction.redact("conv-a", RAW);
    redaction.redact("conv-b", "bob@other.example");
    sessions.start("alice", List.of(new SessionStore.Turn("user", RAW)));
    sessions.start("bob", List.of(new SessionStore.Turn("user", "hello")));
    traces.add(item("trace-1", "alice", "conv-a", redacted));
    traces.add(item("trace-2", "bob", "conv-b", "hello <EMAIL_1>"));
    index.add(item("emb-1", "alice", "conv-a", redacted));
    memory.add(item("fact-1", "alice", null, "Alice prefers email at " + EMAIL));
    cache.add(item("cache-1", "alice", null, "Refund for " + EMAIL));
    evals.add(item("case-1", "alice", "conv-a", redacted));
    reviews.add(item("review-1", "alice", "conv-a", redacted));
  }

  private RetentionAndDeletion.DeletionReport deleteAlice(List<DataStore> extra) {
    return service.delete("alice", Set.of(EMAIL, "Alice Roe"), extra);
  }

  // ---- inventory and export ----------------------------------------------------------------

  @Test
  void theInventoryListsEveryStoreWithItsRetention() {
    var lines = service.inventory();
    assertEquals(8, lines.size());
    assertTrue(lines.get(0).contains("sessions") && lines.get(0).contains("90 days"));
    assertTrue(lines.stream().anyMatch(l -> l.contains("traces") && l.contains("30 days")));
    assertTrue(
        lines.stream().anyMatch(l -> l.contains("memory-facts") && l.contains("until deleted")));
    assertTrue(lines.stream().anyMatch(l -> l.contains("semantic-cache") && l.contains("7 days")));
    assertTrue(lines.stream().anyMatch(l -> l.contains("review-items") && l.contains("365 days")));
    assertTrue(lines.stream().anyMatch(l -> l.contains("eval-cases") && l.contains("derived")));
  }

  @Test
  void registeringTheSameNameTwiceOrTooManyStoresIsRefused() {
    assertThrows(IllegalArgumentException.class, () -> service.register(traces));
    var fresh = new RetentionAndDeletion(clock, dir.resolve("e2"));
    for (int i = 0; i < RetentionAndDeletion.MAX_STORES; i++) {
      fresh.register(new StandInStore("s" + i, "x", null, false));
    }
    assertThrows(
        IllegalArgumentException.class,
        () -> fresh.register(new StandInStore("extra", "x", null, false)));
  }

  @Test
  @SuppressWarnings("unchecked")
  void exportCoversEveryRegisteredStoreInOneJsonFile() throws IOException {
    Path file = service.export("alice");
    assertEquals("export-alice.json", file.getFileName().toString());
    var doc = Json.readObject(Files.readString(file));
    var stores = (Map<String, Object>) doc.get("stores");
    assertEquals(
        List.of(
            "sessions",
            "traces",
            "vector-index",
            "memory-facts",
            "semantic-cache",
            "eval-cases",
            "review-items",
            "pii-vault"),
        List.copyOf(stores.keySet()));
    for (String name : stores.keySet()) {
      assertEquals(1, ((List<Object>) stores.get(name)).size(), name);
    }
    assertEquals("alice", doc.get("user"));
    assertEquals(false, doc.get("truncated"));
    try (var files = Files.list(file.getParent())) {
      assertEquals(1, files.count()); // no temporary file left behind
    }
    var other = Json.readObject(Files.readString(service.export("bob")));
    assertFalse(Files.readString(service.export("bob")).contains(EMAIL));
    assertEquals("bob", other.get("user"));
  }

  @Test
  void exportRejectsAnythingButPlainUserId() {
    for (String bad : new String[] {"../etc", "a/b", "A", "x", "a b", "", "alice\n", "al..ice/"}) {
      assertThrows(IllegalArgumentException.class, () -> service.export(bad), bad);
    }
    assertThrows(IllegalArgumentException.class, () -> service.export(null));
  }

  @Test
  void exportRefusesSymbolicLinkAtTheTarget() throws IOException {
    Path exports = dir.resolve("exports");
    Path outside = dir.resolve("outside.txt");
    Files.writeString(outside, "keep");
    Files.createSymbolicLink(exports.resolve("export-alice.json"), outside);
    assertThrows(IllegalStateException.class, () -> service.export("alice"));
    assertEquals("keep", Files.readString(outside));
  }

  @Test
  void exportMarksLegalHoldsAndCutsLongText() throws IOException {
    service.placeHold("review-items", "review-1", "Open dispute under review");
    cache.add(item("cache-long", "alice", null, "x".repeat(5_000)));
    String json = Files.readString(service.export("alice"));
    assertTrue(json.contains("\"heldByLegalHold\":true"));
    assertFalse(json.contains("x".repeat(2_001)));
  }

  @Test
  void exportSaysWhenRecordTextWasCut() throws IOException {
    cache.add(item("cache-long", "alice", null, "x".repeat(5_000)));
    var doc = Json.readObject(Files.readString(service.export("alice")));
    assertEquals(true, doc.get("truncated"));
    assertTrue(Files.readString(service.export("alice")).contains("\"textTruncated\":true"));
  }

  @Test
  void deletionAlsoDeletesTheUsersExportFile() {
    Path file = service.export("alice");
    Path bobs = service.export("bob");
    var report = deleteAlice(List.of());
    assertFalse(Files.exists(file), "the access export is a copy of the person's data");
    assertTrue(Files.exists(bobs));
    assertEquals(1, report.deleted().get("exports"));
    assertTrue(
        service.auditTrail().stream()
            .anyMatch(e -> e.action().equals("delete") && e.store().equals("exports")));
    int audit = service.auditTrail().size();
    assertEquals(0, deleteAlice(List.of()).deletedTotal());
    assertEquals(audit, service.auditTrail().size());
  }

  @Test
  void storeWithTooManyRecordsMakesTheExportSayTruncated() throws IOException {
    var big = new BigStore(RetentionAndDeletion.MAX_RECORDS + 3);
    service.register(big);
    var doc = Json.readObject(Files.readString(service.export("alice")));
    assertEquals(true, doc.get("truncated"));
  }

  // ---- deletion ----------------------------------------------------------------------------

  @Test
  void deletionRemovesPrimaryAndDerivedRecordsButNotOtherUsers() {
    var report = deleteAlice(List.of());
    assertTrue(report.nothingLeft(), report.leftovers().toString());
    assertEquals(8, report.deletedTotal());
    assertEquals(1, sessionBacking.count()); // only bob's session is left
    assertEquals(List.of(), index.find("alice"));
    assertEquals(List.of(), cache.find("alice"));
    assertEquals(List.of(), memory.find("alice"));
    assertEquals(List.of(), evals.find("alice"));
    assertEquals(List.of(), vault.conversationsOf("alice"));
    assertEquals(1, traces.find("bob").size());
    assertEquals(List.of("conv-b"), vault.conversationsOf("bob"));
  }

  @Test
  void deletingTwiceIsHarmlessAndTheSecondRequestSaysNothingIsLeft() {
    deleteAlice(List.of());
    int audit = service.auditTrail().size();
    var again = deleteAlice(List.of());
    assertEquals(0, again.deletedTotal());
    assertTrue(again.nothingLeft());
    assertEquals(audit, service.auditTrail().size());
  }

  @Test
  void theSweepFindsCopyOutsideTheInventory() {
    var backup = new StandInStore("backup-copy", "csv", null, true);
    backup.add(item("row-7", null, null, "alice@fernhill.example,ref 88"));
    var report = deleteAlice(List.of(backup));
    assertFalse(report.nothingLeft());
    assertEquals(
        List.of(new Leftover("backup-copy", "row-7", "identifier", false)), report.leftovers());
  }

  @Test
  void theSweepFindsNormalisedFormsOfAnIdentifier() {
    String fullwidthAt = Character.toString(0xFF20);
    String zeroWidth = Character.toString(0x200B);
    memory.add(
        item(
            "fact-2",
            null,
            null,
            "mail ALICE" + fullwidthAt + "fernhill" + zeroWidth + ".example"));
    cache.add(item("cache-2", null, null, "a.l.i.c.e @ fernhill . example"));
    cache.add(item("cache-3", null, null, "card 4111-1111-1111-1111"));
    var report = service.delete("alice", Set.of(EMAIL, CARD), List.of());
    var found = report.leftovers().stream().map(Leftover::recordId).sorted().toList();
    assertEquals(List.of("cache-2", "cache-3", "fact-2"), found);
    assertTrue(report.leftovers().stream().allMatch(l -> l.matched().equals("normalised form")));
  }

  @Test
  void theSweepFindsThePlaceholdersOfTheUsersOwnConversationsOnly() {
    traces.add(item("trace-9", null, "conv-a", "orphan " + vault.tokensOf("conv-a").get(0)));
    traces.add(item("trace-8", null, "conv-b", "orphan <EMAIL_1> of another conversation"));
    var report = service.delete("alice", Set.of("nothing-matches-here"), List.of());
    assertEquals(
        List.of(new Leftover("traces", "trace-9", "placeholder", false)), report.leftovers());
  }

  @Test
  void identifiersAreValidated() {
    assertThrows(
        IllegalArgumentException.class, () -> service.delete("alice", Set.of("ab"), List.of()));
    assertThrows(
        IllegalArgumentException.class, () -> service.delete("alice", Set.of("- - -"), List.of()));
    assertThrows(
        IllegalArgumentException.class,
        () -> service.delete("alice", Set.of("x".repeat(201)), List.of()));
    var many = new java.util.HashSet<String>();
    for (int i = 0; i <= RetentionAndDeletion.MAX_IDENTIFIERS; i++) {
      many.add("identifier-" + i);
    }
    assertThrows(IllegalArgumentException.class, () -> service.delete("alice", many, List.of()));
    assertThrows(IllegalArgumentException.class, () -> service.delete("../x", Set.of(), List.of()));
    assertEquals(2, sessionBacking.count()); // nothing was deleted by the refused calls
  }

  // ---- legal hold --------------------------------------------------------------------------

  @Test
  void legalHoldKeepsTheRecordAndThePersonIsNotReportedGone() {
    assertTrue(service.placeHold("review-items", "review-1", "Open dispute under legal review"));
    var report = deleteAlice(List.of());
    assertEquals(List.of("review-items/review-1"), report.keptByHold());
    assertFalse(report.nothingLeft());
    assertEquals(1, reviews.find("alice").size());
    assertEquals(List.of(), report.leftovers()); // held records are expected, not leftovers
    var kept =
        service.auditTrail().stream()
            .filter(e -> e.action().equals("kept-by-hold"))
            .findFirst()
            .orElseThrow();
    assertEquals("Open dispute under legal review", kept.reason());
    assertEquals(List.of("review-1"), kept.recordIds());
  }

  @Test
  void theRetentionJobCannotBypassLegalHold() {
    service.placeHold("traces", "trace-1", "Regulator request 2026");
    clock.advance(Duration.ofDays(31));
    var report = service.runRetention();
    assertEquals(List.of("traces/trace-1"), report.keptByHold());
    assertEquals(1, traces.find("alice").size());
    assertEquals(1, report.deleted().get("traces")); // trace-2 of bob expired, trace-1 held
    assertTrue(service.releaseHold("traces", "trace-1"));
    assertFalse(service.releaseHold("traces", "trace-1"));
    assertEquals(1, service.runRetention().deleted().get("traces"));
  }

  @Test
  void holdsNeedRealRecordAndPlainReason() {
    assertFalse(service.placeHold("traces", "no-such-record", "Some plain reason"));
    assertFalse(service.placeHold("no-such-store", "trace-1", "Some plain reason"));
    assertThrows(
        IllegalArgumentException.class, () -> service.placeHold("traces", "trace-1", EMAIL));
    assertThrows(
        IllegalArgumentException.class, () -> service.placeHold("traces", "trace-1", "ab"));
    assertThrows(
        IllegalArgumentException.class, () -> service.placeHold("traces", "trace-1", null));
    assertTrue(service.auditTrail().isEmpty());
  }

  // ---- retention ---------------------------------------------------------------------------

  @Test
  void recordExactlyAsOldAsTheRetentionIsDeletedAndOneSecondYoungerIsKept() {
    cache.add(new DataStore.Item("edge-old", "carol", null, "k", "t", clock.instant()));
    clock.advance(Duration.ofSeconds(1));
    cache.add(new DataStore.Item("edge-young", "carol", null, "k", "t", clock.instant()));
    clock.advance(Duration.ofDays(7).minusSeconds(1));
    // now: edge-old is exactly 7 days old; edge-young is 7 days minus one second
    var report = service.runRetention();
    assertEquals(2, report.deleted().get("semantic-cache")); // cache-1 and edge-old
    assertEquals(
        List.of("edge-young"), cache.find("carol").stream().map(DataStore.Item::id).toList());
  }

  @Test
  void storesKeptUntilDeletedAreNeverExpired() {
    clock.advance(Duration.ofDays(5_000));
    var report = service.runRetention();
    assertEquals(1, memory.find("alice").size());
    assertEquals(1, evals.find("alice").size());
    assertFalse(report.deleted().containsKey("memory-facts"));
    assertEquals(0, sessionBacking.count());
  }

  @Test
  void retentionLooksAtMostMaxRecordsPerStoreAndCountsTheRest() {
    var big = new BigStore(RetentionAndDeletion.MAX_RECORDS + 5);
    service.register(big);
    clock.advance(Duration.ofDays(2));
    var report = service.runRetention();
    assertEquals(5, report.notScanned());
    assertEquals(RetentionAndDeletion.MAX_RECORDS, report.deleted().get("big"));
  }

  // ---- audit -------------------------------------------------------------------------------

  @Test
  void theAuditTrailHoldsNoDeletedContent() throws IOException {
    service.export("alice");
    service.placeHold("review-items", "review-1", "Open dispute under legal review");
    deleteAlice(List.of());
    clock.advance(Duration.ofDays(400));
    service.runRetention();
    String audit = service.auditTrail().toString();
    for (String secret :
        List.of(EMAIL, "Alice Roe", CARD, "4111", "fernhill", redacted, "Refund for")) {
      assertFalse(audit.contains(secret), secret);
    }
    assertTrue(audit.contains("trace-1"));
    assertTrue(service.auditTrail().stream().anyMatch(e -> e.action().equals("retention-delete")));
    assertTrue(service.auditTrail().stream().allMatch(e -> e.at() != null));
  }

  @Test
  void theAuditTrailIsBounded() {
    for (int i = 0; i < RetentionAndDeletion.MAX_AUDIT / 2 + 5; i++) {
      assertTrue(service.placeHold("traces", "trace-1", "Reason number " + i));
      assertTrue(service.releaseHold("traces", "trace-1"));
    }
    assertEquals(RetentionAndDeletion.MAX_AUDIT, service.auditTrail().size());
    assertEquals(10, service.droppedAudit());
  }

  // ---- adapters ----------------------------------------------------------------------------

  @Test
  void standInStoreRefusesBadIdsAndOverflowButAllowsReplacing() {
    var store = new StandInStore("s", "x", null, false);
    assertFalse(store.add(item("bad id", "u", null, "t")));
    assertFalse(store.add(item("", "u", null, "t")));
    for (int i = 0; i < StandInStore.MAX_ITEMS; i++) {
      assertTrue(store.add(item("r" + i, "u", null, "t")));
    }
    assertFalse(store.add(item("overflow", "u", null, "t")));
    assertTrue(store.add(item("r0", "u", null, "changed")));
    assertEquals("changed", store.all().get(0).text());
    assertTrue(store.delete("r0"));
    assertFalse(store.delete("r0"));
  }

  @Test
  void sessionAdapterUsesTheRealStore() {
    var tiny = new SessionDataStore(new SessionStore.InMemory(1), clock, Duration.ofDays(1));
    Optional<String> id = tiny.start("alice", List.of(new SessionStore.Turn("user", "hi")));
    assertTrue(id.isPresent());
    assertEquals(Optional.empty(), tiny.start("alice", List.of()));
    assertEquals("user: hi", tiny.find("alice").get(0).text());
    assertEquals(List.of(), tiny.find("bob"));
    assertTrue(tiny.delete(id.get()));
    assertFalse(tiny.delete(id.get()));
    assertEquals(Optional.of(Duration.ofDays(1)), tiny.retention());
    assertFalse(tiny.derived());
  }

  @Test
  void vaultAdapterFindsAndDeletesConversationsOfAnOwner() {
    var adapter = new VaultDataStore(vault, Duration.ofDays(90));
    assertEquals(2, adapter.all().size());
    var mine = adapter.find("alice").get(0);
    assertTrue(mine.text().contains(EMAIL));
    assertEquals("conv-a", mine.conversationId());
    assertTrue(adapter.delete("conv-a"));
    assertFalse(adapter.delete("conv-a"));
    assertTrue(adapter.derived());
    assertTrue(adapter.standsFor().contains("83"));
  }

  @Test
  void normalisationFoldsCaseWidthSeparatorsAndInvisibles() {
    assertEquals(
        "alice@x.com", RetentionAndDeletion.canonA("ALICE" + Character.toString(0xFF20) + "x.com"));
    assertEquals("a b", RetentionAndDeletion.canonA("  a \t\n b  "));
    assertEquals(
        "41111111",
        RetentionAndDeletion.canonB("4-1" + Character.toString(0x200B) + "1 1.1 1 1 1"));
    assertEquals(
        "12", RetentionAndDeletion.canonB(Character.toString(0x0661) + Character.toString(0x0662)));
  }

  /** A session store whose first delete fails, like a full or read-only disk. */
  private static final class FailingOnce implements SessionStore {
    private final SessionStore backing = new SessionStore.InMemory(5);
    private boolean failSave;
    private boolean failDelete;

    @Override
    public Optional<Session> find(String id) {
      return backing.find(id);
    }

    @Override
    public Optional<Session> create(String owner) throws IOException {
      return backing.create(owner);
    }

    @Override
    public void save(Session session) throws IOException {
      if (failSave) {
        failSave = false;
        throw new IOException("disk full");
      }
      backing.save(session);
    }

    @Override
    public boolean delete(String id) throws IOException {
      if (failDelete) {
        failDelete = false;
        throw new IOException("read only");
      }
      return backing.delete(id);
    }

    @Override
    public int count() {
      return backing.count();
    }

    @Override
    public int corruptSkipped() {
      return backing.corruptSkipped();
    }
  }

  @Test
  void sessionWhoseDeleteFailedIsStillFoundAndDeletedOnRetry() {
    var store = new FailingOnce();
    var adapter = new SessionDataStore(store, clock, Duration.ofDays(1));
    adapter.start("alice", List.of(new SessionStore.Turn("user", "hi")));
    var fresh = new RetentionAndDeletion(clock, dir.resolve("e3"));
    fresh.register(adapter);
    store.failDelete = true;
    assertThrows(UncheckedIOException.class, () -> fresh.delete("alice", Set.of(EMAIL), List.of()));
    var retry = fresh.delete("alice", Set.of(EMAIL), List.of());
    assertEquals(1, retry.deletedTotal());
    assertEquals(0, store.count());
  }

  @Test
  void sessionWhoseFirstSaveFailedIsStillDeleted() {
    var store = new FailingOnce();
    var adapter = new SessionDataStore(store, clock, Duration.ofDays(1));
    store.failSave = true;
    assertThrows(
        UncheckedIOException.class,
        () -> adapter.start("alice", List.of(new SessionStore.Turn("user", "hi"))));
    assertEquals(1, adapter.find("alice").size());
  }

  @Test
  void heldRecordThatOnlyTheSweepFindsStillCountsAsKept() {
    evals.add(item("case-9", null, null, "mail " + EMAIL));
    assertTrue(service.placeHold("eval-cases", "case-9", "Open dispute under legal review"));
    var report = deleteAlice(List.of());
    assertEquals(List.of("eval-cases/case-9"), report.keptByHold());
    assertFalse(report.nothingLeft());
  }

  @Test
  void theSweepMatchesComposedAndDecomposedAccentsBothWays() {
    String composed = "Jos" + Character.toString(0xE9) + " Ruiz";
    String decomposed = "Jose" + Character.toString(0x301) + " Ruiz";
    traces.add(item("t-composed", null, null, composed));
    traces.add(item("t-decomposed", null, null, decomposed));
    for (String identifier : List.of(composed, decomposed)) {
      assertEquals(
          List.of("t-composed", "t-decomposed"),
          service.sweep(Set.of(identifier), Map.of(), List.of()).stream()
              .map(Leftover::recordId)
              .toList());
    }
  }

  @Test
  void failedExportLeavesNoTemporaryCopyBehind() throws IOException {
    Path exports = dir.resolve("exports");
    Files.createDirectories(exports.resolve("export-alice.json").resolve("in-the-way"));
    assertThrows(UncheckedIOException.class, () -> service.export("alice"));
    try (var files = Files.list(exports)) {
      assertEquals(
          List.of("export-alice.json"), files.map(f -> f.getFileName().toString()).toList());
    }
  }

  @Test
  void recordWithNoTextDoesNotBreakTheSweep() {
    traces.add(item("empty", null, null, null));
    assertEquals(
        List.of(),
        service.sweep(Set.of(EMAIL), Map.of(), List.of(traces)).stream()
            .filter(l -> l.recordId().equals("empty"))
            .toList());
  }

  @Test
  void mainRunsTheWholeStory() throws IOException {
    var out = new ByteArrayOutputStream();
    var original = System.out;
    System.setOut(new PrintStream(out, true, StandardCharsets.UTF_8));
    try {
      RetentionAndDeletion.main(new String[0]);
    } finally {
      System.setOut(original);
    }
    String text = out.toString(StandardCharsets.UTF_8);
    assertTrue(text.contains("Kept by legal hold: [review-items/review-1]"));
    assertTrue(text.contains("backup-copy/row-7 (identifier)"));
    assertTrue(text.contains("Second request: 0 deleted"));
    assertFalse(
        text.contains("Audit trail")
            && text.substring(text.indexOf("Audit trail")).contains("Alice Roe"));
  }

  /** A store that reports many records for everyone, to test the caps. */
  private final class BigStore implements DataStore {
    private final int size;

    BigStore(int size) {
      this.size = size;
    }

    @Override
    public String name() {
      return "big";
    }

    @Override
    public String standsFor() {
      return "test";
    }

    @Override
    public Optional<Duration> retention() {
      return Optional.of(Duration.ofDays(1));
    }

    @Override
    public boolean derived() {
      return false;
    }

    @Override
    public List<Item> find(String userId) {
      return all();
    }

    @Override
    public List<Item> all() {
      var items = new ArrayList<Item>();
      Instant created = clock.instant().minus(Duration.ofDays(1));
      for (int i = 0; i < size; i++) {
        items.add(new Item("b" + i, "alice", null, "k", "t", created));
      }
      return items;
    }

    @Override
    public boolean delete(String recordId) {
      return true;
    }
  }
}
