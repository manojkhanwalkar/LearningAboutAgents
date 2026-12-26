package com.learning.agents.privacy;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * A thin in-memory {@link DataStore} that stands for a store of an earlier example (the vector
 * index of example 70, the semantic cache of chapter 32, memory facts, eval cases, review items,
 * cassettes). Those classes keep their records inside and have no "find by user" or "delete one
 * record" method, so this stand-in holds the same kind of record and lets chapter 116 show the
 * inventory, export, deletion and retention without changing them. It is bounded.
 */
public final class StandInStore implements DataStore {

  /** Most records held; further adds are refused. */
  public static final int MAX_ITEMS = 10_000;

  static final Pattern ID = Pattern.compile("[A-Za-z0-9_.:-]{1,64}");

  private final String name;
  private final String standsFor;
  private final Duration retention;
  private final boolean derived;
  private final Map<String, Item> items = new LinkedHashMap<>();

  /**
   * A stand-in store.
   *
   * @param name the store name
   * @param standsFor the earlier example it represents
   * @param retention how long records may be kept, or null for until deleted
   * @param derived whether its records are derived copies
   */
  public StandInStore(String name, String standsFor, Duration retention, boolean derived) {
    this.name = name;
    this.standsFor = standsFor;
    this.retention = retention;
    this.derived = derived;
  }

  /**
   * Adds or replaces a record.
   *
   * @return false (refused) when the store is full or the id is not a plain id
   */
  public synchronized boolean add(Item item) {
    if (!ID.matcher(item.id()).matches()
        || (!items.containsKey(item.id()) && items.size() >= MAX_ITEMS)) {
      return false;
    }
    items.put(item.id(), item);
    return true;
  }

  @Override
  public String name() {
    return name;
  }

  @Override
  public String standsFor() {
    return standsFor;
  }

  @Override
  public Optional<Duration> retention() {
    return Optional.ofNullable(retention);
  }

  @Override
  public boolean derived() {
    return derived;
  }

  @Override
  public synchronized List<Item> find(String userId) {
    var found = new ArrayList<Item>();
    for (Item item : items.values()) {
      if (userId.equals(item.userId())) {
        found.add(item);
      }
    }
    return found;
  }

  @Override
  public synchronized List<Item> all() {
    return List.copyOf(items.values());
  }

  @Override
  public synchronized boolean delete(String recordId) {
    return items.remove(recordId) != null;
  }
}
