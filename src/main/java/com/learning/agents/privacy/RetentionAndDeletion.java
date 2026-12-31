package com.learning.agents.privacy;

import com.learning.agents.fakes.Json;
import com.learning.agents.fakes.ManualClock;
import com.learning.agents.llm.PromptText;
import com.learning.agents.service.SessionStore;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.text.Normalizer;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Retention, access and deletion (chapter 116). When a person asks what is held about them, or asks
 * for it to be deleted, you must know every place their data went, including derived copies:
 * embedding rows, cache entries, memory facts, eval cases and the placeholder mappings of chapter
 * 115. This class keeps a <em>data inventory</em> (each {@link DataStore} registers its name, how
 * it finds a user's records, and its retention), and on top of it provides:
 *
 * <ul>
 *   <li>{@link #export}: everything held about a user as one JSON file grouped by store, written
 *       atomically under a fixed root, the file name built only from a validated user id;
 *   <li>{@link #delete}: delete from every store, then a verification {@linkplain #sweep sweep}
 *       that searches every store, and any unregistered copy you hand it, for the user's
 *       identifiers, their normalised forms (NFKC, case, separators, zero-width characters) and the
 *       user's placeholders;
 *   <li>{@link #placeHold}: a legal hold on one record pauses its deletion, by a request and by the
 *       retention job alike, and the reason is in the audit;
 *   <li>{@link #runRetention}: delete records older than their store's retention on an injected
 *       clock (a record exactly as old as the retention is expired; one second younger is kept).
 * </ul>
 *
 * <p>Every deletion writes an {@link AuditEntry} with the time, the action, the store, the record
 * ids, a count and the reason, never the deleted content. Deleting twice is harmless: the second
 * request finds nothing and says so.
 *
 * <p>This sample needs no model, so there is no placeholder LLM: the data is seeded and the run is
 * about stores, not model replies. The stores are the real {@link SessionStore} and {@link
 * PiiVault} behind adapters, and {@link StandInStore}s that stand for the index, cache, memory,
 * eval, review and cassette stores of earlier examples, which have no per-user find or delete
 * method.
 *
 * <p>Limits: the sweep reports an unregistered copy but cannot delete it (it is not in the
 * inventory, which is the point); backups and logs outside the inventory are out of reach; a legal
 * hold reason must not contain personal data (it is checked against a plain-text pattern, which
 * blocks addresses and the like, but is not a guarantee); the clock is the only source of age.
 */
public final class RetentionAndDeletion {

  /** Most stores in the inventory. */
  public static final int MAX_STORES = 50;

  /** Most legal holds. */
  public static final int MAX_HOLDS = 10_000;

  /** Most audit entries kept (older ones are dropped and counted). */
  public static final int MAX_AUDIT = 5_000;

  /** Most records per store in one export or one retention run. */
  public static final int MAX_RECORDS = 10_000;

  /** Longest text exported per record. */
  public static final int MAX_EXPORT_TEXT = 2_000;

  /** Most identifiers in one deletion request. */
  public static final int MAX_IDENTIFIERS = 20;

  /**
   * Shortest identifier (after normalising) the sweep accepts: shorter ones would match anything.
   */
  public static final int MIN_IDENTIFIER = 4;

  private static final Pattern USER_ID = Pattern.compile("[a-z0-9][a-z0-9_-]{1,39}");
  private static final Pattern REASON = Pattern.compile("[A-Za-z0-9 .,:;_/()-]{3,200}");

  /**
   * One audit record: ids, counts and reasons, never content.
   *
   * @param at when
   * @param action {@code export}, {@code delete}, {@code retention-delete}, {@code hold-placed},
   *     {@code hold-released} or {@code kept-by-hold}
   * @param store the store name, or {@code -} for none
   * @param userId the person, or {@code -}
   * @param recordIds ids of the records concerned
   * @param count how many
   * @param reason {@code user-request}, {@code retention}, or the hold's reason
   */
  public record AuditEntry(
      Instant at,
      String action,
      String store,
      String userId,
      List<String> recordIds,
      int count,
      String reason) {}

  /**
   * A record the sweep found.
   *
   * @param store the store, or the name of the unregistered copy
   * @param recordId the record
   * @param matched {@code identifier}, {@code normalised form} or {@code placeholder}
   * @param held true when a legal hold keeps it, so it is expected to remain
   */
  public record Leftover(String store, String recordId, String matched, boolean held) {}

  /**
   * The outcome of {@link #delete}.
   *
   * @param userId the person
   * @param deleted records deleted per store
   * @param keptByHold {@code store/record} ids a legal hold kept, including held records that only
   *     the sweep found (filed under nobody or another user)
   * @param leftovers what the sweep found that is not held
   */
  public record DeletionReport(
      String userId,
      Map<String, Integer> deleted,
      List<String> keptByHold,
      List<Leftover> leftovers) {

    /** Total records deleted. */
    public int deletedTotal() {
      return deleted.values().stream().mapToInt(Integer::intValue).sum();
    }

    /** True when nothing is held back and the sweep found nothing: the person is gone. */
    public boolean nothingLeft() {
      return keptByHold.isEmpty() && leftovers.isEmpty();
    }
  }

  /**
   * The outcome of {@link #runRetention}.
   *
   * @param deleted records deleted per store
   * @param keptByHold expired records a legal hold kept, as {@code store/record}
   * @param notScanned records beyond {@link #MAX_RECORDS} left for the next run
   */
  public record RetentionReport(
      Map<String, Integer> deleted, List<String> keptByHold, int notScanned) {}

  private final Clock clock;
  private final Path root;
  private final Map<String, DataStore> stores = new LinkedHashMap<>();
  private final Map<String, String> holds = new LinkedHashMap<>();
  private final Deque<AuditEntry> audit = new ArrayDeque<>();
  private long droppedAudit;

  /**
   * A service whose exports go under {@code exportRoot} (created if missing).
   *
   * @throws UncheckedIOException if the root cannot be created or resolved
   */
  public RetentionAndDeletion(Clock clock, Path exportRoot) {
    this.clock = clock;
    try {
      Files.createDirectories(exportRoot);
      this.root = exportRoot.toRealPath();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  // ---- inventory -------------------------------------------------------------------------

  /**
   * Adds a store to the data inventory.
   *
   * @throws IllegalArgumentException if the name is taken or the inventory is full
   */
  public synchronized void register(DataStore store) {
    if (stores.containsKey(store.name()) || stores.size() >= MAX_STORES) {
      throw new IllegalArgumentException("cannot register store: " + store.name());
    }
    stores.put(store.name(), store);
  }

  /** The inventory as printable lines: store, retention, derived or not, what it stands for. */
  public synchronized List<String> inventory() {
    var lines = new ArrayList<String>();
    for (DataStore store : stores.values()) {
      String retention = store.retention().map(d -> d.toDays() + " days").orElse("until deleted");
      lines.add(
          String.format(
              Locale.ROOT,
              "%-16s %-14s %-8s %s",
              store.name(),
              retention,
              store.derived() ? "derived" : "primary",
              store.standsFor()));
    }
    return lines;
  }

  private static String checkUser(String userId) {
    if (userId == null || !USER_ID.matcher(userId).matches()) {
      throw new IllegalArgumentException("user id must match " + USER_ID.pattern());
    }
    return userId;
  }

  // ---- legal holds -----------------------------------------------------------------------

  /**
   * Pauses deletion of one record.
   *
   * @param reason plain text (3 to 200 chars of letters, digits and simple punctuation); no
   *     personal data
   * @return false when the store or record does not exist or the hold list is full
   * @throws IllegalArgumentException if the reason is not plain text
   */
  public synchronized boolean placeHold(String store, String recordId, String reason) {
    if (reason == null || !REASON.matcher(reason).matches()) {
      throw new IllegalArgumentException("hold reason must match " + REASON.pattern());
    }
    var target = stores.get(store);
    if (target == null
        || holds.size() >= MAX_HOLDS
        || target.all().stream().noneMatch(item -> item.id().equals(recordId))) {
      return false;
    }
    holds.put(store + "/" + recordId, reason);
    record("hold-placed", store, "-", List.of(recordId), 1, reason);
    return true;
  }

  /**
   * Lifts a hold.
   *
   * @return true if there was one
   */
  public synchronized boolean releaseHold(String store, String recordId) {
    String reason = holds.remove(store + "/" + recordId);
    if (reason == null) {
      return false;
    }
    record("hold-released", store, "-", List.of(recordId), 1, reason);
    return true;
  }

  private boolean held(String store, String recordId) {
    return holds.containsKey(store + "/" + recordId);
  }

  // ---- export ----------------------------------------------------------------------------

  /**
   * Writes everything held about {@code userId} to {@code export-<userId>.json} under the root,
   * grouped by store. The file is written to a temporary file and moved into place atomically.
   *
   * @return the file
   * @throws IllegalArgumentException for an invalid user id
   * @throws IllegalStateException if the target is a symbolic link
   */
  public synchronized Path export(String userId) {
    checkUser(userId);
    var grouped = new LinkedHashMap<String, Object>();
    int total = 0;
    boolean truncated = false;
    for (DataStore store : stores.values()) {
      var records = new ArrayList<Object>();
      for (DataStore.Item item : store.find(userId)) {
        if (records.size() >= MAX_RECORDS) {
          truncated = true;
          break;
        }
        var entry = new LinkedHashMap<String, Object>();
        entry.put("id", item.id());
        entry.put("kind", item.kind());
        entry.put("createdAt", String.valueOf(item.createdAt()));
        entry.put("heldByLegalHold", held(store.name(), item.id()));
        String text = item.text() == null ? "" : item.text();
        boolean cut = text.length() > MAX_EXPORT_TEXT;
        truncated |= cut;
        entry.put("textTruncated", cut);
        entry.put("text", PromptText.truncate(text, MAX_EXPORT_TEXT));
        records.add(entry);
      }
      total += records.size();
      grouped.put(store.name(), records);
    }
    var document = new LinkedHashMap<String, Object>();
    document.put("user", userId);
    document.put("generatedAt", clock.instant().toString());
    document.put("truncated", truncated);
    document.put("stores", grouped);
    Path target = exportFile(userId);
    if (!target.startsWith(root) || Files.isSymbolicLink(target)) {
      throw new IllegalStateException("export target is not a plain file under the root");
    }
    try {
      Path temp = Files.createTempFile(root, "export-", ".tmp");
      try {
        Files.writeString(temp, Json.write(document), StandardCharsets.UTF_8);
        Files.move(
            temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
      } finally {
        // a half-written export is a full copy of the person's data: never leave it behind
        Files.deleteIfExists(temp);
      }
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    record("export", "-", userId, List.of(), total, "access-request");
    return target;
  }

  private Path exportFile(String userId) {
    return root.resolve("export-" + userId + ".json").normalize();
  }

  // ---- deletion and sweep ----------------------------------------------------------------

  /**
   * Deletes everything held about {@code userId} from every store, then runs the verification
   * sweep. Records under a legal hold stay and are listed. The needles for the sweep are the given
   * identifiers, the real values behind the user's placeholders in the vault (taken before they are
   * deleted) and the user's placeholders. The user's access export file, if one was written, is
   * deleted too (reported as store {@code exports}).
   *
   * @param identifiers the person's raw identifiers (an email, a phone number, a name) to look for
   *     in every copy; each at least {@link #MIN_IDENTIFIER} characters once normalised
   * @param extraCopies stores that are not in the inventory but may hold copies, to search as well
   * @throws IllegalArgumentException for an invalid user id or identifier
   */
  public synchronized DeletionReport delete(
      String userId, Set<String> identifiers, List<? extends DataStore> extraCopies) {
    checkUser(userId);
    var needles = new LinkedHashSet<>(checkIdentifiers(identifiers));
    var placeholders = new LinkedHashMap<String, Set<String>>();
    for (DataStore store : stores.values()) {
      if (store instanceof VaultDataStore) {
        for (DataStore.Item item : store.find(userId)) {
          var tokens = new LinkedHashSet<String>();
          item.text()
              .lines()
              .forEach(line -> {
                int eq = line.indexOf(" = ");
                if (eq > 0) {
                  tokens.add(line.substring(0, eq));
                  String value = line.substring(eq + 3);
                  if (canonB(value).length() >= MIN_IDENTIFIER) {
                    needles.add(value);
                  }
                }
              });
          placeholders.put(item.id(), tokens);
        }
      }
    }
    var deleted = new LinkedHashMap<String, Integer>();
    var kept = new ArrayList<String>();
    for (DataStore store : stores.values()) {
      var ids = new ArrayList<String>();
      for (DataStore.Item item : store.find(userId)) {
        if (held(store.name(), item.id())) {
          kept.add(store.name() + "/" + item.id());
          record(
              "kept-by-hold",
              store.name(),
              userId,
              List.of(item.id()),
              1,
              holds.get(store.name() + "/" + item.id()));
        } else if (store.delete(item.id())) {
          ids.add(item.id());
        }
      }
      deleted.put(store.name(), ids.size());
      if (!ids.isEmpty()) {
        record("delete", store.name(), userId, ids, ids.size(), "user-request");
      }
    }
    // The access export is itself a copy of everything about the person: delete it too.
    try {
      if (Files.deleteIfExists(exportFile(userId))) {
        deleted.put("exports", 1);
        record("delete", "exports", userId, List.of("export-" + userId), 1, "user-request");
      }
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    var leftovers = sweep(needles, placeholders, extraCopies);
    // a held copy that only the sweep found still means the person is not gone
    for (Leftover l : leftovers) {
      String record = l.store() + "/" + l.recordId();
      if (l.held() && !kept.contains(record)) {
        kept.add(record);
      }
    }
    return new DeletionReport(
        userId,
        java.util.Collections.unmodifiableMap(deleted),
        List.copyOf(kept),
        leftovers.stream().filter(l -> !l.held()).toList());
  }

  private static Set<String> checkIdentifiers(Set<String> identifiers) {
    if (identifiers.size() > MAX_IDENTIFIERS) {
      throw new IllegalArgumentException("too many identifiers (max " + MAX_IDENTIFIERS + ")");
    }
    for (String id : identifiers) {
      if (id.length() > 200 || canonB(id).length() < MIN_IDENTIFIER) {
        throw new IllegalArgumentException(
            "identifier must have at least " + MIN_IDENTIFIER + " letters or digits");
      }
    }
    return identifiers;
  }

  /**
   * Searches every store and every extra copy for the needles and the placeholders. A placeholder
   * counts only in a record of its own conversation, because {@code <EMAIL_1>} is a different value
   * in every conversation.
   *
   * @param needles raw identifiers; each is matched as written, and in its normalised forms
   * @param placeholdersByConversation the user's placeholders, by conversation id
   * @param extraCopies stores outside the inventory to search too
   * @return everything found, with the records a legal hold keeps flagged
   */
  public synchronized List<Leftover> sweep(
      Set<String> needles,
      Map<String, Set<String>> placeholdersByConversation,
      List<? extends DataStore> extraCopies) {
    var found = new ArrayList<Leftover>();
    var sources = new ArrayList<DataStore>(stores.values());
    sources.addAll(extraCopies);
    var forms = new ArrayList<String[]>();
    for (String needle : needles) {
      forms.add(new String[] {needle, canonA(needle), canonB(needle)});
    }
    for (DataStore store : sources) {
      for (DataStore.Item item : store.all()) {
        String raw = item.text() == null ? "" : item.text();
        String a = canonA(raw);
        String b = canonB(raw);
        String matched = null;
        for (String[] form : forms) {
          if (raw.contains(form[0])) {
            matched = "identifier";
            break;
          }
          if (a.contains(form[1]) || b.contains(form[2])) {
            matched = "normalised form";
          }
        }
        if (matched == null && item.conversationId() != null) {
          for (String token :
              placeholdersByConversation.getOrDefault(item.conversationId(), Set.of())) {
            if (raw.contains(token)) {
              matched = "placeholder";
              break;
            }
          }
        }
        if (matched != null) {
          found.add(new Leftover(store.name(), item.id(), matched, held(store.name(), item.id())));
        }
      }
    }
    return found;
  }

  // ---- normalisation ---------------------------------------------------------------------

  /** NFKD, lower case, ASCII digits, no format characters or combining marks, spaces collapsed. */
  static String canonA(String text) {
    var out = new StringBuilder(text.length());
    boolean space = false;
    for (int i = 0; i < text.length(); ) {
      int cp = text.codePointAt(i);
      i += Character.charCount(cp);
      int type = Character.getType(cp);
      if (type == Character.FORMAT
          || type == Character.NON_SPACING_MARK
          || type == Character.ENCLOSING_MARK) {
        continue;
      }
      String piece =
          type == Character.DECIMAL_DIGIT_NUMBER
              ? Integer.toString(Character.digit(cp, 10))
              : unmarked(cp).toLowerCase(Locale.ROOT);
      if (piece.isBlank()) {
        if (!space && out.length() > 0) {
          out.append(' ');
        }
        space = true;
      } else {
        out.append(piece);
        space = false;
      }
    }
    return out.toString().strip();
  }

  /** The decomposed form of a code point without its accents, so both spellings of one match. */
  private static String unmarked(int cp) {
    var out = new StringBuilder(2);
    Normalizer.normalize(new String(Character.toChars(cp)), Normalizer.Form.NFKD)
        .codePoints()
        .filter(c -> Character.getType(c) != Character.NON_SPACING_MARK)
        .forEach(out::appendCodePoint);
    return out.toString();
  }

  /** {@link #canonA} reduced to letters and digits, so separators cannot hide a value. */
  static String canonB(String text) {
    var out = new StringBuilder();
    String a = canonA(text);
    for (int i = 0; i < a.length(); i++) {
      if (Character.isLetterOrDigit(a.charAt(i))) {
        out.append(a.charAt(i));
      }
    }
    return out.toString();
  }

  // ---- retention -------------------------------------------------------------------------

  /**
   * Deletes every record older than its store's retention, except records under a legal hold. A
   * record is expired when {@code now - createdAt >= retention}. Stores kept "until deleted" are
   * skipped. At most {@link #MAX_RECORDS} records per store are looked at in one run.
   */
  public synchronized RetentionReport runRetention() {
    Instant now = clock.instant();
    var deleted = new LinkedHashMap<String, Integer>();
    var kept = new ArrayList<String>();
    int notScanned = 0;
    for (DataStore store : stores.values()) {
      if (store.retention().isEmpty()) {
        continue;
      }
      Duration retention = store.retention().get();
      var all = store.all();
      notScanned += Math.max(0, all.size() - MAX_RECORDS);
      var ids = new ArrayList<String>();
      for (DataStore.Item item : all.subList(0, Math.min(all.size(), MAX_RECORDS))) {
        if (item.createdAt() == null
            || Duration.between(item.createdAt(), now).compareTo(retention) < 0) {
          continue;
        }
        if (held(store.name(), item.id())) {
          kept.add(store.name() + "/" + item.id());
          record(
              "kept-by-hold",
              store.name(),
              "-",
              List.of(item.id()),
              1,
              holds.get(store.name() + "/" + item.id()));
        } else if (store.delete(item.id())) {
          ids.add(item.id());
        }
      }
      deleted.put(store.name(), ids.size());
      if (!ids.isEmpty()) {
        record("retention-delete", store.name(), "-", ids, ids.size(), "retention");
      }
    }
    return new RetentionReport(
        java.util.Collections.unmodifiableMap(deleted), List.copyOf(kept), notScanned);
  }

  // ---- audit -----------------------------------------------------------------------------

  private void record(
      String action, String store, String userId, List<String> ids, int count, String reason) {
    if (audit.size() >= MAX_AUDIT) {
      audit.removeFirst();
      droppedAudit++;
    }
    audit.addLast(
        new AuditEntry(clock.instant(), action, store, userId, List.copyOf(ids), count, reason));
  }

  /** The audit trail (ids, stores, counts, reasons, times; never content). */
  public synchronized List<AuditEntry> auditTrail() {
    return List.copyOf(audit);
  }

  /** Audit entries dropped to stay within {@link #MAX_AUDIT}. */
  public synchronized long droppedAudit() {
    return droppedAudit;
  }

  // ---- demo ------------------------------------------------------------------------------

  /** Runs the whole story on seeded data: inventory, export, hold, deletion, sweep, retention. */
  public static void main(String[] args) throws IOException {
    var clock = new ManualClock();
    Path dir = Path.of("target", "retention-demo");
    var vault = new PiiVault(clock);
    var service = new RetentionAndDeletion(clock, dir);
    var sessions = new SessionDataStore(new SessionStore.InMemory(100), clock, Duration.ofDays(90));
    var traces =
        new StandInStore("traces", "ConfigRollout traces (example 80)", Duration.ofDays(30), false);
    var index =
        new StandInStore(
            "vector-index", "IncrementalIndexer rows (example 70)", Duration.ofDays(90), true);
    var memory = new StandInStore("memory-facts", "FactStore (example 60)", null, true);
    var cache =
        new StandInStore("semantic-cache", "SemanticCache (chapter 32)", Duration.ofDays(7), true);
    var evals = new StandInStore("eval-cases", "FeedbackToEvals (example 77)", null, true);
    var reviews =
        new StandInStore("review-items", "ReviewQueue (example 75)", Duration.ofDays(365), false);
    var cassettes =
        new StandInStore("cassettes", "RecordReplayLlm (example 10)", Duration.ofDays(30), true);
    var vaultStore = new VaultDataStore(vault, Duration.ofDays(90));
    for (DataStore store :
        List.of(sessions, traces, index, memory, cache, evals, reviews, cassettes, vaultStore)) {
      service.register(store);
    }

    String email = "alice@fernhill.example";
    String raw = "Hi, I am Alice Roe, " + email + ", my card is 4111 1111 1111 1111.";
    vault.open("conv-alice", "alice");
    vault.open("conv-bob", "bob");
    var redaction = PiiRedaction.rulesOnly(vault);
    String redacted = redaction.redact("conv-alice", raw);
    sessions.start(
        "alice",
        List.of(new SessionStore.Turn("user", raw), new SessionStore.Turn("assistant", "Thanks.")));
    sessions.start("bob", List.of(new SessionStore.Turn("user", "Where is my order?")));
    Instant now = clock.instant();
    traces.add(new DataStore.Item("trace-1", "alice", "conv-alice", "trace", redacted, now));
    index.add(new DataStore.Item("emb-1", "alice", "conv-alice", "embedding row", redacted, now));
    memory.add(
        new DataStore.Item(
            "fact-1", "alice", null, "memory fact", "Alice prefers email at " + email, now));
    cache.add(
        new DataStore.Item(
            "cache-1", "alice", null, "cache entry", "Refund for " + email + "?", now));
    evals.add(new DataStore.Item("case-1", "alice", "conv-alice", "eval case", redacted, now));
    reviews.add(
        new DataStore.Item("review-1", "alice", "conv-alice", "review item", redacted, now));
    cassettes.add(new DataStore.Item("cass-1", "alice", null, "cassette", raw, now));
    traces.add(
        new DataStore.Item("trace-2", "bob", "conv-bob", "trace", "Where is my order?", now));
    var backup = new StandInStore("backup-copy", "an unregistered CSV export", null, true);
    backup.add(
        new DataStore.Item("row-7", null, null, "csv row", "alice@fernhill.example,ref 88", now));

    System.out.println("Data inventory (store, retention, kind, stands for)");
    service.inventory().forEach(line -> System.out.println("  " + line));
    Path file = service.export("alice");
    System.out.println();
    System.out.println(
        "Access request: " + Files.size(file) + " bytes written to " + file.getFileName());
    service.placeHold("review-items", "review-1", "Open dispute 4471 under legal review");
    System.out.println("Legal hold placed on review-items/review-1");

    var report = service.delete("alice", Set.of(email, "Alice Roe"), List.of(backup));
    System.out.println();
    System.out.println("Deletion for alice: " + report.deletedTotal() + " records deleted");
    report.deleted().forEach((store, n) -> System.out.println("  " + store + ": " + n));
    System.out.println("Kept by legal hold: " + report.keptByHold());
    System.out.println("Sweep leftovers:");
    report
        .leftovers()
        .forEach(l ->
            System.out.println("  " + l.store() + "/" + l.recordId() + " (" + l.matched() + ")"));
    var again = service.delete("alice", Set.of(email), List.of());
    System.out.println(
        "Second request: " + again.deletedTotal() + " deleted, held " + again.keptByHold());

    clock.advance(Duration.ofDays(31));
    var retention = service.runRetention();
    System.out.println();
    System.out.println(
        "Retention after 31 days: " + retention.deleted() + ", held " + retention.keptByHold());
    System.out.println();
    System.out.println("Audit trail (ids and counts, no content):");
    service.auditTrail().forEach(entry -> System.out.println("  " + entry));
  }
}
