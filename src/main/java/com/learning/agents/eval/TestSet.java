package com.learning.agents.eval;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;

/**
 * A versioned set of test cases (chapter 123). Every change returns a new set with the next version
 * and a changelog entry that names the cases added and removed and the reason; the content hash
 * tells at a glance whether any field of any case changed.
 *
 * @param name the set's name, such as {@code regression}
 * @param version the version, starting at 1
 * @param cases the cases, immutable, with unique ids, in id order
 * @param changelog one entry per version, oldest first
 */
public record TestSet(String name, int version, List<TestCase> cases, List<ChangeEntry> changelog) {

  /** The most cases one set may hold. */
  public static final int MAX_CASES = 5_000;

  /** The most changelog entries one set keeps. */
  public static final int MAX_CHANGES = 1_000;

  /** The longest reason or name. */
  public static final int MAX_REASON = 500;

  /**
   * One version's change.
   *
   * @param version the version this change produced
   * @param added the ids added, sorted
   * @param removed the ids removed, sorted
   * @param reason why; never blank
   */
  public record ChangeEntry(int version, List<String> added, List<String> removed, String reason) {

    /** Copies the lists and refuses a blank or oversized reason. */
    public ChangeEntry {
      if (reason == null || reason.isBlank() || reason.length() > MAX_REASON) {
        throw new IllegalArgumentException("a change needs a reason of 1.." + MAX_REASON);
      }
      added = List.copyOf(added);
      removed = List.copyOf(removed);
    }
  }

  /** Checks the set, sorts the cases by id and copies everything. */
  public TestSet {
    if (name == null || name.isBlank() || name.length() > TestCase.MAX_ID) {
      throw new IllegalArgumentException("set name must be 1.." + TestCase.MAX_ID);
    }
    if (version < 1) {
      throw new IllegalArgumentException("version starts at 1");
    }
    if (cases.size() > MAX_CASES) {
      throw new IllegalArgumentException("more than " + MAX_CASES + " cases");
    }
    var sorted = new ArrayList<>(cases);
    sorted.sort(Comparator.comparing(TestCase::id));
    Set<String> ids = new HashSet<>();
    for (var c : sorted) {
      if (!ids.add(c.id())) {
        throw new IllegalArgumentException("duplicate case id " + c.id());
      }
    }
    cases = List.copyOf(sorted);
    if (changelog.size() > MAX_CHANGES) {
      throw new IllegalArgumentException("more than " + MAX_CHANGES + " changelog entries");
    }
    changelog = List.copyOf(changelog);
  }

  /** Creates version 1 of a set; the changelog starts with every case "added". */
  public static TestSet create(String name, List<TestCase> cases, String reason) {
    var ids = cases.stream().map(TestCase::id).sorted().toList();
    return new TestSet(name, 1, cases, List.of(new ChangeEntry(1, ids, List.of(), reason)));
  }

  /**
   * Returns the next version with {@code extra} added.
   *
   * @throws IllegalArgumentException for a blank reason, an empty change or an id already present
   */
  public TestSet add(List<TestCase> extra, String reason) {
    var all = new ArrayList<>(cases);
    all.addAll(extra);
    return next(all, extra.stream().map(TestCase::id).sorted().toList(), List.of(), reason);
  }

  /**
   * Returns the next version without the cases {@code ids}.
   *
   * @throws IllegalArgumentException for a blank reason, an empty change or an unknown id
   */
  public TestSet remove(Set<String> ids, String reason) {
    var present = new HashSet<String>();
    cases.forEach(c -> present.add(c.id()));
    for (var id : ids) {
      if (!present.contains(id)) {
        throw new IllegalArgumentException("cannot remove unknown case " + id);
      }
    }
    var kept = cases.stream().filter(c -> !ids.contains(c.id())).toList();
    return next(kept, List.of(), ids.stream().sorted().toList(), reason);
  }

  /**
   * Returns the next version with {@code replacement} in place of the case of the same id; the
   * changelog records the id as removed and added.
   */
  public TestSet replace(TestCase replacement, String reason) {
    var kept = new ArrayList<TestCase>();
    boolean found = false;
    for (var c : cases) {
      if (c.id().equals(replacement.id())) {
        found = true;
      } else {
        kept.add(c);
      }
    }
    if (!found) {
      throw new IllegalArgumentException("cannot replace unknown case " + replacement.id());
    }
    kept.add(replacement);
    return next(kept, List.of(replacement.id()), List.of(replacement.id()), reason);
  }

  private TestSet next(
      List<TestCase> newCases, List<String> added, List<String> removed, String reason) {
    if (added.isEmpty() && removed.isEmpty()) {
      throw new IllegalArgumentException("a change must add or remove a case");
    }
    var entry = new ChangeEntry(version + 1, added, removed, reason);
    var log = new ArrayList<>(changelog);
    log.add(entry);
    return new TestSet(name, version + 1, newCases, log);
  }

  /**
   * Returns the content hash: SHA-256, as hex, over every field of every case in id order. Each
   * field is written as a 4-byte length and then its UTF-8 bytes, and the case count comes first,
   * so two different case lists never serialize alike and no field boundary can be shifted. The
   * name, version and changelog are not part of the content.
   */
  public String contentHash() {
    MessageDigest digest;
    try {
      digest = MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 is required by every JDK", e);
    }
    digest.update(ByteBuffer.allocate(4).putInt(cases.size()).array());
    for (var c : cases) {
      for (var field :
          List.of(
              c.id(),
              c.intent().name(),
              c.difficulty().name(),
              c.style().name(),
              c.risk().name(),
              c.question(),
              c.expected(),
              c.origin().kind().name(),
              c.origin().generatorVersion(),
              c.canary())) {
        var bytes = field.getBytes(StandardCharsets.UTF_8);
        digest.update(ByteBuffer.allocate(4).putInt(bytes.length).array());
        digest.update(bytes);
      }
    }
    return HexFormat.of().formatHex(digest.digest());
  }

  /** Returns the case ids, in id order. */
  public Set<String> ids() {
    var ids = new HashSet<String>();
    cases.forEach(c -> ids.add(c.id()));
    return Set.copyOf(ids);
  }
}
