package com.learning.agents.privacy;

import com.learning.agents.service.SessionStore;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * The sessions of example 78 as a {@link DataStore}. It wraps a real {@link SessionStore} (find and
 * delete are the real ones). The session store keeps no creation time, so this adapter notes one
 * per session when it is created through it.
 */
public final class SessionDataStore implements DataStore {

  private final SessionStore store;
  private final Clock clock;
  private final Duration retention;
  private final Map<String, java.time.Instant> created = new LinkedHashMap<>();

  /** A session adapter; sessions are kept for {@code retention}. */
  public SessionDataStore(SessionStore store, Clock clock, Duration retention) {
    this.store = store;
    this.clock = clock;
    this.retention = retention;
  }

  /**
   * Starts a session for {@code owner} (a user id) with the given turns.
   *
   * @return the session id, or empty when the store is full
   */
  public synchronized Optional<String> start(String owner, List<SessionStore.Turn> turns) {
    try {
      var session = store.create(owner);
      if (session.isEmpty()) {
        return Optional.empty();
      }
      // noted before the save: a session that failed to save must still be found and deleted
      created.put(session.get().id(), clock.instant());
      store.save(session.get().with(turns.toArray(new SessionStore.Turn[0])));
      return Optional.of(session.get().id());
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  @Override
  public String name() {
    return "sessions";
  }

  @Override
  public String standsFor() {
    return "SessionStore (example 78)";
  }

  @Override
  public Optional<Duration> retention() {
    return Optional.of(retention);
  }

  @Override
  public boolean derived() {
    return false;
  }

  private Optional<Item> item(String id) {
    return store
        .find(id)
        .map(session ->
            new Item(
                id,
                session.owner(),
                null,
                "session",
                session.history().stream()
                    .map(turn -> turn.role() + ": " + turn.text())
                    .collect(Collectors.joining("\n")),
                created.get(id)));
  }

  @Override
  public synchronized List<Item> find(String userId) {
    return all().stream().filter(item -> userId.equals(item.userId())).toList();
  }

  @Override
  public synchronized List<Item> all() {
    var items = new ArrayList<Item>();
    for (String id : created.keySet()) {
      item(id).ifPresent(items::add);
    }
    return items;
  }

  @Override
  public synchronized boolean delete(String recordId) {
    try {
      boolean deleted = store.delete(recordId);
      // only now: a delete that threw must leave the session visible to the retry
      created.remove(recordId);
      return deleted;
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
