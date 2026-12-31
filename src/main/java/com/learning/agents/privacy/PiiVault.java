package com.learning.agents.privacy;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The mapping between placeholders and real values for each conversation (chapter 115,
 * pseudonymization). The same value gets the same placeholder inside one conversation ({@code
 * <EMAIL_1>} again and again) and a different one, or none, in another, so a stored trace can still
 * be read ("the same email appears twice") without holding the email.
 *
 * <p>Rules this class enforces:
 *
 * <ul>
 *   <li>Only a placeholder this vault issued, for this conversation, is ever restored. A user who
 *       types {@code <EMAIL_1>} gets nothing: {@link PiiRedaction} neutralises typed look-alikes,
 *       and a token of another conversation is simply unknown here.
 *   <li>{@link #restore} runs an {@link Access} check first. A denied request returns the text
 *       unchanged, and the denial is audited by ids only.
 *   <li>Everything is bounded: {@link #MAX_CONVERSATIONS}, {@link #MAX_VALUES} per conversation and
 *       {@link #MAX_AUDIT} audit entries. When a cap is hit the value is still removed from the
 *       text, as an unrestorable {@code <TYPE_UNSTORED>} token, and the refusal is counted.
 *   <li>No raw value is ever in {@link #toString()}, the audit trail or an exception message.
 * </ul>
 *
 * <p>The vault is in memory and thread-safe. A real one would be an encrypted store with its own
 * retention (chapter 116 deletes its mappings by owner).
 */
public final class PiiVault {

  /** Most conversations held; further opens are refused. */
  public static final int MAX_CONVERSATIONS = 1_000;

  /** Most distinct values per conversation; further values become unrestorable tokens. */
  public static final int MAX_VALUES = 200;

  /** Longest value kept; a longer one is treated like a full vault. */
  public static final int MAX_VALUE_CHARS = 200;

  /** Most audit entries kept (the oldest are dropped and counted). */
  public static final int MAX_AUDIT = 1_000;

  private static final Pattern ID = Pattern.compile("[A-Za-z0-9_.-]{1,64}");
  private static final Pattern TOKEN = Pattern.compile("<([A-Z_]{3,20})_(\\d{1,4})>");

  /** Decides who may see real values. */
  @FunctionalInterface
  public interface Access {
    /**
     * Whether {@code requester} may restore the values of a conversation owned by {@code owner}.
     */
    boolean mayRestore(String requester, String owner);
  }

  /**
   * One audit record. It holds ids and counts, never values.
   *
   * @param action {@code restore}, {@code restore-denied} or {@code delete}
   * @param conversationId the conversation
   * @param requester who asked
   * @param count placeholders restored or mappings removed
   * @param at when
   */
  public record AuditEntry(
      String action, String conversationId, String requester, int count, Instant at) {}

  /**
   * The result of {@link #restore}.
   *
   * @param text the text with this conversation's placeholders replaced (unchanged when denied)
   * @param restored how many placeholders were replaced
   * @param unknown placeholder-shaped strings this vault did not issue for the conversation, left
   *     as they are
   * @param denied true when the access check failed
   */
  public record Restored(String text, int restored, int unknown, boolean denied) {}

  private static final class Conversation {
    final String owner;
    final Instant openedAt;
    final Map<String, String> tokenByKey = new LinkedHashMap<>();
    final Map<String, String> valueByToken = new LinkedHashMap<>();
    final Map<PiiRedaction.Type, Integer> counters = new HashMap<>();

    Conversation(String owner, Instant openedAt) {
      this.owner = owner;
      this.openedAt = openedAt;
    }
  }

  private final Clock clock;
  private final Access access;
  private final Map<String, Conversation> conversations = new LinkedHashMap<>();
  private final Deque<AuditEntry> audit = new ArrayDeque<>();
  private long droppedAudit;
  private long refusals;

  /** A vault where only the owner of a conversation may restore its values. */
  public PiiVault(Clock clock) {
    this(clock, (requester, owner) -> requester.equals(owner));
  }

  /** A vault with a custom access check (for example an owner or a named role). */
  public PiiVault(Clock clock, Access access) {
    this.clock = clock;
    this.access = access;
  }

  private static String checkId(String id, String what) {
    if (id == null || !ID.matcher(id).matches()) {
      throw new IllegalArgumentException(what + " must match " + ID.pattern());
    }
    return id;
  }

  /**
   * Opens a conversation for {@code owner}.
   *
   * @return true when it is open for this owner; false (counted as a refusal) when the vault is
   *     full or the id belongs to another owner
   */
  public synchronized boolean open(String conversationId, String owner) {
    checkId(conversationId, "conversation id");
    checkId(owner, "owner id");
    var existing = conversations.get(conversationId);
    if (existing != null) {
      boolean same = existing.owner.equals(owner);
      if (!same) {
        refusals++;
      }
      return same;
    }
    if (conversations.size() >= MAX_CONVERSATIONS) {
      refusals++;
      return false;
    }
    conversations.put(conversationId, new Conversation(owner, clock.instant()));
    return true;
  }

  /**
   * The canonical key of a value: letters lower-cased; numbers folded as detection folds them (so
   * other scripts' digits become ASCII) with separators dropped.
   */
  private static String key(PiiRedaction.Type type, String raw) {
    String lower = raw.toLowerCase(Locale.ROOT).strip();
    return switch (type) {
      case EMAIL, PERSON, ADDRESS -> type + ":" + lower.replaceAll("\\s+", " ");
      default -> {
        String folded = PiiRedaction.foldText(raw).toLowerCase(Locale.ROOT);
        String compact = folded.replaceAll("[^a-z0-9]", "");
        yield type + ":" + (compact.isEmpty() ? lower : compact);
      }
    };
  }

  /**
   * The placeholder for {@code raw} in a conversation, issuing the next number for a new value.
   * Returns {@code <TYPE_UNSTORED>} (not restorable) when the conversation is unknown or full.
   */
  public synchronized String tokenFor(String conversationId, PiiRedaction.Type type, String raw) {
    var conversation = conversations.get(conversationId);
    if (conversation == null || raw.length() > MAX_VALUE_CHARS) {
      refusals++;
      return "<" + type + "_UNSTORED>";
    }
    String key = key(type, raw);
    String known = conversation.tokenByKey.get(key);
    if (known != null) {
      return known;
    }
    if (conversation.valueByToken.size() >= MAX_VALUES) {
      refusals++;
      return "<" + type + "_UNSTORED>";
    }
    int number = conversation.counters.merge(type, 1, Integer::sum);
    String token = "<" + type + "_" + number + ">";
    conversation.tokenByKey.put(key, token);
    conversation.valueByToken.put(token, raw);
    return token;
  }

  /**
   * Replaces this conversation's placeholders in {@code text} with their real values, if {@code
   * requester} passes the access check. Placeholders it did not issue are left alone and counted.
   */
  public synchronized Restored restore(String conversationId, String requester, String text) {
    var conversation = conversations.get(conversationId);
    if (conversation == null) {
      return new Restored(text, 0, 0, false);
    }
    if (requester == null || !access.mayRestore(requester, conversation.owner)) {
      record("restore-denied", conversationId, String.valueOf(requester), 0);
      return new Restored(text, 0, 0, true);
    }
    int restored = 0;
    int unknown = 0;
    var out = new StringBuilder();
    Matcher m = TOKEN.matcher(text);
    while (m.find()) {
      String value = conversation.valueByToken.get(m.group());
      if (value == null) {
        unknown++;
        m.appendReplacement(out, Matcher.quoteReplacement(m.group()));
      } else {
        restored++;
        m.appendReplacement(out, Matcher.quoteReplacement(value));
      }
    }
    m.appendTail(out);
    record("restore", conversationId, requester, restored);
    return new Restored(out.toString(), restored, unknown, false);
  }

  /** Ids of the conversations owned by {@code owner}, in the order opened. */
  public synchronized List<String> conversationsOf(String owner) {
    var ids = new ArrayList<String>();
    conversations.forEach((id, conversation) -> {
      if (conversation.owner.equals(owner)) {
        ids.add(id);
      }
    });
    return ids;
  }

  /** The placeholders issued in a conversation (no values), for sweeps and exports. */
  public synchronized List<String> tokensOf(String conversationId) {
    var conversation = conversations.get(conversationId);
    return conversation == null ? List.of() : List.copyOf(conversation.valueByToken.keySet());
  }

  /** Ids of every open conversation. Package-private: the inventory in chapter 116 lists them. */
  synchronized List<String> conversationIds() {
    return List.copyOf(conversations.keySet());
  }

  /** The owner of a conversation, or null. */
  synchronized String ownerOf(String conversationId) {
    var conversation = conversations.get(conversationId);
    return conversation == null ? null : conversation.owner;
  }

  /** When a conversation was opened, or null. */
  synchronized Instant openedAtOf(String conversationId) {
    var conversation = conversations.get(conversationId);
    return conversation == null ? null : conversation.openedAt;
  }

  /** Token to real value for a conversation (empty when unknown). Package-private. */
  synchronized Map<String, String> mappingOf(String conversationId) {
    var conversation = conversations.get(conversationId);
    return conversation == null ? Map.of() : Map.copyOf(conversation.valueByToken);
  }

  /** The real values held for an owner. Package-private: only the deletion sweep needs them. */
  synchronized Set<String> rawValuesOf(String owner) {
    var values = new LinkedHashSet<String>();
    conversations.values().stream()
        .filter(conversation -> conversation.owner.equals(owner))
        .forEach(conversation -> values.addAll(conversation.valueByToken.values()));
    return values;
  }

  /**
   * Removes a conversation's mapping.
   *
   * @return how many values were removed (0 when it is unknown, so a repeat is harmless)
   */
  public synchronized int delete(String conversationId) {
    var removed = conversations.remove(conversationId);
    if (removed == null) {
      return 0;
    }
    int count = removed.valueByToken.size();
    record("delete", conversationId, removed.owner, count);
    return count;
  }

  /**
   * Removes a conversation's mapping, like {@link #delete}, and says whether it existed (an empty
   * mapping counts).
   */
  synchronized boolean remove(String conversationId) {
    boolean existed = conversations.containsKey(conversationId);
    delete(conversationId);
    return existed;
  }

  /** The audit trail: ids and counts only. */
  public synchronized List<AuditEntry> auditTrail() {
    return List.copyOf(audit);
  }

  /** How many audit entries were dropped to stay within {@link #MAX_AUDIT}. */
  public synchronized long droppedAudit() {
    return droppedAudit;
  }

  /** How many opens or tokens were refused because of a cap or an owner mismatch. */
  public synchronized long refusals() {
    return refusals;
  }

  /** Number of open conversations. */
  public synchronized int conversationCount() {
    return conversations.size();
  }

  private void record(String action, String conversationId, String requester, int count) {
    if (audit.size() >= MAX_AUDIT) {
      audit.removeFirst();
      droppedAudit++;
    }
    audit.addLast(
        new AuditEntry(action, conversationId, safeId(requester), count, clock.instant()));
  }

  /** Audit fields come from callers, so anything that is not an id is replaced. */
  private static String safeId(String value) {
    return ID.matcher(value).matches() ? value : "(invalid-id)";
  }

  @Override
  public synchronized String toString() {
    return "PiiVault[conversations=" + conversations.size() + "]";
  }
}
