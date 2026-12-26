package com.learning.agents.privacy;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * One place that keeps data about people, as the data inventory sees it (chapter 116). A store says
 * what it is, how long it may keep records, how to find a user's records and how to delete one. The
 * retention job, the export, the deletion request and the sweep use only this interface.
 */
public interface DataStore {

  /**
   * One stored record as the inventory sees it.
   *
   * @param id the record id (letters, digits, {@code _ . : -}, at most 64): ids go into the audit
   *     trail, so they must never carry content
   * @param userId the person it is about, or null for a copy nobody attributed
   * @param conversationId the conversation it came from, or null (placeholders are only unique
   *     inside one conversation)
   * @param kind what it is, such as {@code embedding row} or {@code cache entry}
   * @param text its content, for export and for the sweep
   * @param createdAt when it was written, for retention
   */
  record Item(
      String id,
      String userId,
      String conversationId,
      String kind,
      String text,
      Instant createdAt) {}

  /** The store's unique name, such as {@code sessions}. */
  String name();

  /** Which earlier example this store is, or stands in for. */
  String standsFor();

  /** How long a record may be kept; empty means until the person or an operator deletes it. */
  Optional<Duration> retention();

  /** True when the records are copies derived from other data (embeddings, caches, memory). */
  boolean derived();

  /** Every record about {@code userId}. */
  List<Item> find(String userId);

  /** A snapshot of every record in the store, for retention and for the sweep. */
  List<Item> all();

  /**
   * Deletes one record.
   *
   * @return true if it existed
   */
  boolean delete(String recordId);
}
