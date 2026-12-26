package com.learning.agents.privacy;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * Chapter 115's {@link PiiVault} as a {@link DataStore}: one record per conversation, whose text
 * lists the placeholders and the real values behind them (so an export shows the person what the
 * vault holds, and the sweep finds a mapping that was not deleted). Delete and find use the real
 * vault.
 */
public final class VaultDataStore implements DataStore {

  private final PiiVault vault;
  private final Duration retention;

  /** A vault adapter; mappings are kept for {@code retention}. */
  public VaultDataStore(PiiVault vault, Duration retention) {
    this.vault = vault;
    this.retention = retention;
  }

  @Override
  public String name() {
    return "pii-vault";
  }

  @Override
  public String standsFor() {
    return "PiiVault (example 83)";
  }

  @Override
  public Optional<Duration> retention() {
    return Optional.of(retention);
  }

  @Override
  public boolean derived() {
    return true;
  }

  private Item item(String conversationId) {
    String text =
        vault.mappingOf(conversationId).entrySet().stream()
            .map(entry -> entry.getKey() + " = " + entry.getValue())
            .collect(Collectors.joining("\n"));
    return new Item(
        conversationId,
        vault.ownerOf(conversationId),
        conversationId,
        "placeholder mapping",
        text,
        vault.openedAtOf(conversationId));
  }

  @Override
  public List<Item> find(String userId) {
    var items = new ArrayList<Item>();
    for (String id : vault.conversationsOf(userId)) {
      items.add(item(id));
    }
    return items;
  }

  @Override
  public List<Item> all() {
    return vault.conversationIds().stream().map(this::item).toList();
  }

  @Override
  public boolean delete(String recordId) {
    return vault.remove(recordId);
  }
}
