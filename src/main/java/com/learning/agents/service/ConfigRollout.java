package com.learning.agents.service;

import com.learning.agents.fakes.ManualClock;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;

/**
 * Versioned configs and safe rollouts (chapter 112). A prompt or model change is a deployment: it
 * is stored as an immutable version named by its content hash ({@link ConfigRegistry}), sent first
 * to a small, sticky share of new sessions ({@link Rollout}), watched ({@link RolloutMetrics}),
 * rolled back automatically if it does worse, and compared with an A/B test that waits for enough
 * data ({@link TwoProportionTest}). Every {@link Trace} carries the version that served it.
 *
 * <p>This sample needs no model: the simulation draws each session's outcome from a seeded random
 * source with different rates per version, so agent replies are not produced and nothing here calls
 * Ollama. The rates are made up, so the run shows the mechanism, not a measurement of any model.
 * Time comes from an injected {@link Clock}; traces and decisions are bounded.
 */
public final class ConfigRollout {

  /**
   * One served session.
   *
   * @param sessionId the session id
   * @param configHash the version that served it
   * @param rolloutId which rollout assigned it, 0 when none was running
   * @param startedAt when it began
   */
  public record Trace(String sessionId, String configHash, int rolloutId, Instant startedAt) {}

  /** Most traces kept; older ones are dropped and counted. */
  public static final int MAX_TRACES = 5_000;

  /** Most decisions kept. */
  public static final int MAX_DECISIONS = 50;

  private final Clock clock;
  private final Deque<Trace> traces = new ArrayDeque<>();
  private final List<Rollout.Decision> decisions = new ArrayList<>();
  // Sessions begun in the running canary and not yet finished: id -> the version that served it.
  // A finish is counted only if it matches one, once, so a repeated or forged finish is ignored.
  private final Map<String, String> openSessions = new LinkedHashMap<>();
  private String stable;
  private String previous;
  private Rollout active;
  private int rolloutSeq;
  private long droppedTraces;
  private long ignoredFinishes;

  /**
   * Creates the service around a first stable version.
   *
   * @param stableHash the stable config's hash
   * @param clock the time source
   */
  public ConfigRollout(String stableHash, Clock clock) {
    this.stable = stableHash;
    this.clock = clock;
  }

  /**
   * Starts a canary of a candidate against the stable version.
   *
   * @param candidateHash the candidate's hash
   * @param settings the rollout rules
   * @return the rollout
   * @throws IllegalStateException if a canary is already running
   */
  public synchronized Rollout startRollout(String candidateHash, Rollout.Settings settings) {
    if (active != null && active.state() == Rollout.State.CANARY) {
      throw new IllegalStateException("a canary is already running");
    }
    active = new Rollout(stable, candidateHash, settings, clock);
    rolloutSeq++;
    openSessions.clear();
    return active;
  }

  /**
   * Begins a session: picks its version and writes a trace.
   *
   * @param sessionId the session id
   * @return the trace, which names the version to run
   */
  public synchronized Trace begin(String sessionId) {
    boolean canarying = active != null && active.state() == Rollout.State.CANARY;
    String hash = canarying ? active.assign(sessionId) : stable;
    var trace = new Trace(sessionId, hash, canarying ? rolloutSeq : 0, clock.instant());
    if (canarying) {
      if (openSessions.size() >= MAX_TRACES && !openSessions.containsKey(sessionId)) {
        var oldest = openSessions.keySet().iterator();
        oldest.next();
        oldest.remove();
      }
      openSessions.put(sessionId, hash);
    }
    if (traces.size() == MAX_TRACES) {
      traces.removeFirst();
      droppedTraces++;
    }
    traces.addLast(trace);
    return trace;
  }

  /**
   * Ends a session, feeding the rollout. A session that began outside the current rollout, a second
   * finish of the same session, and a trace that this service did not hand out (another version, or
   * a session it never began) are not counted (they are counted in {@link #ignoredFinishes()}). If
   * the rollout decides, a promotion makes the candidate the stable version.
   *
   * @param trace the trace from {@link #begin}
   * @param success whether the session succeeded
   * @param escalated whether it went to a person
   * @param costMicros cost in micro-dollars
   * @param latencyMillis latency in milliseconds
   */
  public synchronized void finish(
      Trace trace, boolean success, boolean escalated, long costMicros, long latencyMillis) {
    if (active == null
        || trace.rolloutId() != rolloutSeq
        || active.decision().isPresent()
        || !trace.configHash().equals(openSessions.get(trace.sessionId()))) {
      ignoredFinishes++;
      return;
    }
    openSessions.remove(trace.sessionId());
    active.record(trace.configHash(), success, escalated, costMicros, latencyMillis);
    active.decision().ifPresent(this::onDecision);
  }

  private void onDecision(Rollout.Decision decision) {
    openSessions.clear();
    if (decisions.size() < MAX_DECISIONS) {
      decisions.add(decision);
    }
    if (decision.state() == Rollout.State.PROMOTED) {
      previous = stable;
      stable = active.candidate();
    }
  }

  /**
   * Rolls back by hand to the version that was stable before the last promotion, whatever the
   * metrics say: the way out when a problem shows up that the rollout's guardrails do not measure.
   * A canary that is still running is ended, so the restored version serves everyone. Only one step
   * back is kept, so a second call is refused rather than flipping between two versions.
   *
   * @return the restored version's hash
   * @throws IllegalStateException if no promotion has happened, or it was already rolled back
   */
  public synchronized String rollback() {
    if (previous == null) {
      throw new IllegalStateException("no previous version to roll back to");
    }
    stable = previous;
    previous = null;
    if (active != null && active.state() == Rollout.State.CANARY) {
      active = null;
    }
    openSessions.clear();
    return stable;
  }

  /** The stable version's hash. */
  public synchronized String stable() {
    return stable;
  }

  /** The traces kept, oldest first (at most {@link #MAX_TRACES}). */
  public synchronized List<Trace> traces() {
    return List.copyOf(traces);
  }

  /** How many traces were dropped to stay within the cap. */
  public synchronized long droppedTraces() {
    return droppedTraces;
  }

  /** How many finished sessions were not counted because their rollout was over or not theirs. */
  public synchronized long ignoredFinishes() {
    return ignoredFinishes;
  }

  /** The decisions made so far, oldest first. */
  public synchronized List<Rollout.Decision> decisions() {
    return List.copyOf(decisions);
  }

  /** What the made-up version produces: rates are fractions, cost in micro-dollars. */
  public record Profile(
      double escalationRate, double solveRate, long costMicros, long latencyMillis) {}

  /** The result of {@link #simulate}. */
  public record Report(
      List<String> lines,
      List<Rollout.Decision> decisions,
      String stableAtEnd,
      List<Trace> traces) {}

  /**
   * Runs the scripted simulation: version 2 is canaried at the start (it is better) and version 3
   * after session {@code sessions / 2} (it escalates more).
   *
   * @param registryDir the folder for the registry
   * @param seed the random seed
   * @param sessions how many sessions to run
   * @return the printed lines, decisions and traces
   */
  public static Report simulate(Path registryDir, long seed, int sessions) {
    var registry = new ConfigRegistry(registryDir);
    var v1 = config("You are a support agent.", "lookup_order");
    var v2 = config("You are a support agent.", "Ask one question at a time.", "lookup_order");
    var v3 =
        config(
            "You are a support agent.",
            "Ask one question at a time.",
            "lookup_order",
            "issue_refund");
    String h1 = registry.put(v1);
    String h2 = registry.put(v2);
    String h3 = registry.put(v3);
    final Map<String, Profile> profiles =
        Map.of(
            h1, new Profile(0.15, 0.82, 400, 900),
            h2, new Profile(0.08, 0.90, 380, 800),
            h3, new Profile(0.30, 1.00, 380, 800));
    Map<String, String> names = Map.of(h1, "v1", h2, "v2", h3, "v3");
    var clock = new ManualClock();
    final var service = new ConfigRollout(h1, clock);
    final var rules = new Rollout.Settings(10, 50, 0.10, 0.08, 150);
    final var random = new Random(seed);
    var lines = new ArrayList<String>();
    lines.add("Registry holds " + registry.versions().size() + " versions:");
    names.entrySet().stream()
        .sorted(Map.Entry.comparingByValue())
        .forEach(e -> lines.add("  " + e.getValue() + " = " + e.getKey().substring(0, 12)));
    var rollouts = new ArrayList<Rollout>();
    lines.add("");
    for (int i = 0; i < sessions; i++) {
      if (i == 0) {
        rollouts.add(service.startRollout(h2, rules));
      } else if (i == sessions / 2) {
        rollouts.add(service.startRollout(h3, rules));
      }
      var trace = service.begin("s-" + i);
      Profile p = profiles.get(trace.configHash());
      boolean escalated = random.nextDouble() < p.escalationRate();
      boolean success = !escalated && random.nextDouble() < p.solveRate();
      long cost = p.costMicros() + random.nextInt(100);
      long latency = p.latencyMillis() + random.nextInt(400);
      service.finish(trace, success, escalated, cost, latency);
      clock.advance(Duration.ofSeconds(1));
    }
    for (Rollout r : rollouts) {
      lines.add(
          String.format(
              Locale.ROOT,
              "Canary %s against %s: %s",
              names.get(r.candidate()),
              names.get(r.stable()),
              r.decision().map(d -> d.state() + " (" + d.reason() + ")").orElse("still running")));
      lines.add("  " + names.get(r.stable()) + "  " + r.stableSnapshot().line());
      lines.add("  " + names.get(r.candidate()) + "  " + r.candidateSnapshot().line());
      var s = r.stableSnapshot();
      var c = r.candidateSnapshot();
      for (long min : new long[] {1000, 30}) {
        var test =
            TwoProportionTest.compare(
                c.successes(), c.sessions(), s.successes(), s.sessions(), min, 0.05);
        lines.add(
            String.format(
                Locale.ROOT,
                "  A/B on success (canary first), at least %d sessions each: %s",
                min,
                test.describe()));
      }
    }
    lines.add("");
    lines.add("Version serving everyone at the end: " + names.get(service.stable()));
    lines.add(
        "Traces kept: "
            + service.traces().size()
            + ", dropped: "
            + service.droppedTraces()
            + ", sessions finished outside a running canary: "
            + service.ignoredFinishes());
    return new Report(lines, service.decisions(), service.stable(), service.traces());
  }

  private static AgentConfig config(String... layersThenTools) {
    var layers = new ArrayList<String>();
    var tools = new ArrayList<String>();
    for (String part : layersThenTools) {
      (part.contains(" ") ? layers : tools).add(part);
    }
    return new AgentConfig(layers, "llama3.1", tools, 0.2, 512);
  }

  /**
   * Runs the scripted simulation of 2,000 sessions and prints it.
   *
   * @param args unused
   * @throws IOException if the temporary registry cannot be created
   */
  public static void main(String[] args) throws IOException {
    Path dir = Files.createTempDirectory("config-registry");
    try {
      System.out.println("Scripted run (seeded, made-up rates; not a measurement).");
      simulate(dir, 42, 2_000).lines().forEach(System.out::println);
    } finally {
      try (var files = Files.list(dir)) {
        for (Path f : files.toList()) {
          Files.deleteIfExists(f);
        }
      }
      Files.deleteIfExists(dir);
    }
  }
}
