package com.learning.agents.multiagent.swarm;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.random.RandomGenerator;

/**
 * A bounded in-memory work queue with leases, retries, a dead-letter list and an idempotent result
 * store: the plumbing that lets many identical workers share one queue.
 *
 * <p>Every method takes one lock, so a claim, a completion and a reclaim are each atomic and no
 * caller can check and then act on stale state. Time comes from an injected {@link Ticker}, and
 * every call first returns the leases that have expired to the queue, so the outcome of a call
 * depends only on the clock and the order of calls, never on which thread got there first.
 *
 * <p>The rules:
 *
 * <ul>
 *   <li><b>Lease.</b> A claim takes a lease of {@code lease} and a fresh token. A completion or a
 *       failure is accepted only with the ticket's current token; the token of a worker whose lease
 *       ran out is stale for good, because a reclaim gives the ticket a new token.
 *   <li><b>Attempts count on claim.</b> A claim is an attempt whether it ends in a result, an error
 *       or a stall, so a poison ticket that hangs reaches the dead-letter list just like one that
 *       throws. After {@code maxAttempts} unsuccessful attempts the ticket is dead-lettered with a
 *       reason (an error class name or {@code lease expired}, never ticket or reply text).
 *   <li><b>Retry delay.</b> A failed ticket waits a random time between 0 and min({@code maxDelay},
 *       {@code baseDelay} * 2^(attempt-1)) (full jitter) before it can be claimed again. A ticket
 *       whose lease expired is claimable at once: the lease was the wait.
 *   <li><b>Idempotent results.</b> A result is stored by ticket id and the first writer wins; a
 *       late result is ignored and counted as a duplicate. This is at-least-once execution with
 *       idempotent results, which is <em>effectively once</em> for the stored outcome; the work
 *       itself can still run twice.
 *   <li><b>Bounded.</b> At most {@code capacity} tickets are accepted.
 *   <li><b>Finished</b> means every ticket is done or dead. A ticket whose lease has expired is
 *       first returned to the queue, so a lease that runs out after the last worker looked still
 *       counts as unfinished work, never as a drained queue.
 *   <li><b>Closed.</b> After {@link #close()} the state is frozen: no claim is handed out, and a
 *       completion or failure that arrives later (a worker that was interrupted, or whose model
 *       call ignored the interrupt) changes nothing, so it can neither burn an attempt nor
 *       dead-letter a ticket after the run has stopped.
 * </ul>
 *
 * <p>With {@code idempotent} false the queue is the failure demo: a completion is never checked
 * against the token or the store, and every result is appended, so a ticket handed on after a
 * timeout is processed twice and stored twice.
 */
public final class WorkQueue {

  /** Largest shift used for the retry cap, so the cap cannot overflow. */
  private static final int MAX_SHIFT = 20;

  /** One ticket: a short id and the (untrusted) text. */
  public record Ticket(String id, String text) {}

  /** A lease on a ticket: the worker may report with this token until the lease expires. */
  public record Claim(Ticket ticket, long token, int attempt) {}

  /** A stored answer for a ticket. */
  public record Result(
      String ticketId, String category, String reply, int attempt, String worker) {}

  /** A ticket that used all its attempts, and the reason of the last one. */
  public record DeadLetter(String ticketId, int attempts, String reason) {}

  /** What happened to a completion. */
  public enum Completion {
    /** The result was stored. */
    STORED,
    /** The ticket already has a result; this one was ignored. */
    DUPLICATE,
    /** The worker's lease is no longer current; this result was ignored. */
    STALE,
    /** The queue was closed; this result was ignored and nothing was counted. */
    CLOSED
  }

  /** A consistent copy of the queue's state. */
  public record Snapshot(
      List<Result> results,
      List<DeadLetter> deadLetters,
      List<String> unfinished,
      int duplicates,
      int retries,
      int claims) {}

  private enum State {
    READY,
    LEASED,
    DONE,
    DEAD
  }

  private static final class Entry {
    final Ticket ticket;
    State state = State.READY;
    int attempts;
    long availableAt;
    long token;
    long expiresAt;

    Entry(Ticket ticket) {
      this.ticket = ticket;
    }
  }

  private final Ticker ticker;
  private final RandomGenerator random;
  private final long leaseNanos;
  private final long baseDelayMillis;
  private final long maxDelayMillis;
  private final int maxAttempts;
  private final int capacity;
  private final boolean idempotent;

  private final Map<String, Entry> entries = new LinkedHashMap<>();
  private final List<Result> results = new ArrayList<>();
  private final List<DeadLetter> deadLetters = new ArrayList<>();
  private long nextToken = 1;
  private boolean closed;
  private int duplicates;
  private int retries;
  private int claims;

  /**
   * Creates a queue.
   *
   * @param capacity the most tickets it accepts, 1 or more
   * @param lease how long a claim lasts
   * @param maxAttempts unsuccessful attempts before a ticket is dead-lettered, 1 or more
   * @param baseDelay the first retry delay cap (the cap doubles per attempt)
   * @param maxDelay the largest retry delay cap
   * @param idempotent whether results are guarded by the token and the store (false is the demo of
   *     what goes wrong without them)
   * @param ticker the clock
   * @param random the random source for the retry delay, used under the queue's lock
   */
  public WorkQueue(
      int capacity,
      Duration lease,
      int maxAttempts,
      Duration baseDelay,
      Duration maxDelay,
      boolean idempotent,
      Ticker ticker,
      RandomGenerator random) {
    if (capacity < 1
        || maxAttempts < 1
        || lease.isNegative()
        || lease.isZero()
        || baseDelay.isNegative()
        || maxDelay.compareTo(baseDelay) < 0) {
      throw new IllegalArgumentException("bad work queue settings");
    }
    this.capacity = capacity;
    this.leaseNanos = lease.toNanos();
    this.maxAttempts = maxAttempts;
    this.baseDelayMillis = baseDelay.toMillis();
    this.maxDelayMillis = maxDelay.toMillis();
    this.idempotent = idempotent;
    this.ticker = ticker;
    this.random = random;
  }

  /** Adds a ticket; false if the queue is full or the id is already known. */
  public synchronized boolean offer(Ticket ticket) {
    if (entries.size() >= capacity || entries.containsKey(ticket.id())) {
      return false;
    }
    var entry = new Entry(ticket);
    entry.availableAt = ticker.nanos();
    entries.put(ticket.id(), entry);
    return true;
  }

  /**
   * Leases the first ticket that is ready, or returns empty if none is ready now or it is closed.
   */
  public synchronized Optional<Claim> claim() {
    if (closed) {
      return Optional.empty();
    }
    long now = ticker.nanos();
    expire(now);
    for (Entry entry : entries.values()) {
      if (entry.state == State.READY && now - entry.availableAt >= 0) {
        entry.state = State.LEASED;
        entry.attempts++;
        entry.token = nextToken++;
        entry.expiresAt = now + leaseNanos;
        claims++;
        return Optional.of(new Claim(entry.ticket, entry.token, entry.attempts));
      }
    }
    return Optional.empty();
  }

  /** Stores a result if the claim is still current and the ticket has none. */
  public synchronized Completion complete(Claim claim, Result result) {
    if (closed) {
      return Completion.CLOSED;
    }
    expire(ticker.nanos());
    Entry entry = entries.get(claim.ticket().id());
    if (entry == null) {
      return Completion.STALE;
    }
    if (!idempotent) {
      if (entry.state == State.DONE) {
        duplicates++;
      }
      entry.state = State.DONE;
      results.add(result);
      return Completion.STORED;
    }
    if (entry.state == State.DONE) {
      duplicates++;
      return Completion.DUPLICATE;
    }
    if (!isCurrent(entry, claim)) {
      duplicates++;
      return Completion.STALE;
    }
    entry.state = State.DONE;
    results.add(result);
    return Completion.STORED;
  }

  /**
   * Reports a failed attempt. Returns false, and changes nothing, if the claim is no longer current
   * or the queue is closed: a stalled worker's late error must not requeue a ticket somebody else
   * holds, and an error caused by stopping the run is not the ticket's fault.
   */
  public synchronized boolean fail(Claim claim, String reason) {
    if (closed) {
      return false;
    }
    long now = ticker.nanos();
    expire(now);
    Entry entry = entries.get(claim.ticket().id());
    if (entry == null || !isCurrent(entry, claim)) {
      return false;
    }
    release(entry, reason, now, true);
    return true;
  }

  /**
   * Freezes the queue: expired leases are returned one last time, then no claim, completion or
   * failure changes anything. Idempotent.
   */
  public synchronized void close() {
    if (!closed) {
      expire(ticker.nanos());
      closed = true;
    }
  }

  /** Whether {@link #close()} was called. */
  public synchronized boolean isClosed() {
    return closed;
  }

  /** Whether every ticket is done or dead, after returning expired leases to the queue. */
  public synchronized boolean finished() {
    expire(ticker.nanos());
    return entries.values().stream().allMatch(e -> e.state == State.DONE || e.state == State.DEAD);
  }

  /** A consistent copy of the results, dead letters and counters. */
  public synchronized Snapshot snapshot() {
    expire(ticker.nanos());
    var unfinished = new ArrayList<String>();
    for (Entry entry : entries.values()) {
      if (entry.state == State.READY || entry.state == State.LEASED) {
        unfinished.add(entry.ticket.id());
      }
    }
    return new Snapshot(
        List.copyOf(results),
        List.copyOf(deadLetters),
        List.copyOf(unfinished),
        duplicates,
        retries,
        claims);
  }

  /**
   * Full-jitter delay: random between 0 and min(maxDelay, baseDelay * 2^(attempt-1)), both ends
   * included. The cap saturates at maxDelay instead of overflowing for a large baseDelay.
   */
  Duration backoff(int attempt) {
    int shift = Math.min(attempt - 1, MAX_SHIFT);
    long cap =
        baseDelayMillis <= maxDelayMillis >> shift ? baseDelayMillis << shift : maxDelayMillis;
    return Duration.ofMillis(random.nextLong(cap + 1));
  }

  private static boolean isCurrent(Entry entry, Claim claim) {
    return entry.state == State.LEASED && entry.token == claim.token();
  }

  private void expire(long now) {
    if (closed) {
      return;
    }
    for (Entry entry : entries.values()) {
      if (entry.state == State.LEASED && now - entry.expiresAt >= 0) {
        release(entry, "lease expired", now, false);
      }
    }
  }

  private void release(Entry entry, String reason, long now, boolean delay) {
    if (entry.attempts >= maxAttempts) {
      entry.state = State.DEAD;
      deadLetters.add(new DeadLetter(entry.ticket.id(), entry.attempts, reason));
      return;
    }
    entry.state = State.READY;
    entry.availableAt = delay ? now + backoff(entry.attempts).toNanos() : now;
    retries++;
  }
}
