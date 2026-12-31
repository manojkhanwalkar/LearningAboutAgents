package com.learning.agents.harness;

import com.learning.agents.harness.core.SteerTool;
import com.learning.agents.harness.core.SteerTool.ToolOutput;
import com.learning.agents.harness.core.Steering;
import com.learning.agents.harness.core.SteeringLoop;
import com.learning.agents.harness.core.SteeringLoop.Config;
import com.learning.agents.harness.core.SteeringLoop.Event;
import com.learning.agents.harness.core.Tool;
import com.learning.agents.harness.core.Tool.Param;
import com.learning.agents.harness.core.Tool.Tier;
import com.learning.agents.llm.LlmProvider;
import com.learning.agents.llm.PromptText;
import com.learning.agents.llm.ScriptedLlm;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.regex.Pattern;

/**
 * Steering and interrupts (chapter 81). People do not wait for an agent to finish: they narrow the
 * task, change their mind, and stop a search that is taking too long. {@link SteeringLoop} lets
 * them do that safely. A thread-safe inbox is read between turns, and what it holds reaches the
 * very next prompt as one marked block; {@code interrupt()} cancels the tool in flight
 * (cooperatively, through a {@code CancelToken}) and stops the run with its transcript kept; {@code
 * pause()} holds the loop between turns with its state in memory until {@code resume()}.
 *
 * <p>The sample's tools: {@code read_metric} (fast) and {@code search_logs} (slow: it works in
 * steps and checks the token before each).
 *
 * <p><b>The run is scripted</b>, and so is the user. The clock is a counter the sample moves: 1 s
 * at the start of each turn and 250 ms for each step of the slow search. A timeline of what the
 * person does is keyed to that clock: at 2 s two messages arrive together (the task narrows to one
 * region), at 3 s the person asks for a pause and, as soon as the loop is paused, resumes it with a
 * new instruction, and at 5 s, while the slow search runs, the person interrupts. The run stops
 * with its transcript kept, and a second run continues from that transcript with a new instruction.
 * The placeholder model reacts to the marked block at the top of the prompt, so the trace shows the
 * plan changing. It measures nothing about real models or real users.
 *
 * <p>Nothing here prints or logs a prompt, a reply or a user's message. The optional command-line
 * arguments are ignored.
 */
public final class SteeringHarness {

  static final String TASK = "Find out why checkout latency rose last week and report the cause.";

  static final String NARROW_1 = "Only look at the eu region.";

  static final String NARROW_2 = "Skip the us region, it is not affected.";

  static final String RESUME_INSTRUCTION = "Also check the gateway timeouts.";

  static final String CONTINUE_INSTRUCTION = "Skip the log search and summarize what you have.";

  /** What one step of the slow search costs on the sample's clock. */
  static final long STEP_MS = 250;

  /** How many steps the slow search would take if nobody interrupted it. */
  static final int SEARCH_STEPS = 40;

  private static final Pattern WORD = Pattern.compile("[a-z0-9_-]{1,24}");

  private SteeringHarness() {}

  /** A clock that only moves when the sample moves it. */
  static final class ManualClock implements LongSupplier {
    private final AtomicLong now = new AtomicLong();

    @Override
    public long getAsLong() {
      return now.get();
    }

    long advance(long ms) {
      return now.addAndGet(ms);
    }
  }

  /** What the person does, and when on the sample's clock; every action runs once. */
  static final class Timeline {
    private static final class Action {
      final long atMs;
      final Runnable run;
      boolean fired;

      Action(long atMs, Runnable run) {
        this.atMs = atMs;
        this.run = run;
      }
    }

    private final List<Action> actions = new ArrayList<>();

    synchronized void at(long atMs, Runnable run) {
      actions.add(new Action(atMs, run));
    }

    /** Runs, in the order they were added, every action that is due and has not run. */
    void fire(long nowMs) {
      List<Runnable> due = new ArrayList<>();
      synchronized (this) {
        for (Action a : actions) {
          if (!a.fired && a.atMs <= nowMs) {
            a.fired = true;
            due.add(a.run);
          }
        }
      }
      due.forEach(Runnable::run);
    }
  }

  /** A short, code-checked word for the trace; anything else prints as {@code ?}. */
  private static String word(Object value) {
    String s = String.valueOf(value);
    return WORD.matcher(s).matches() ? s : "?";
  }

  /**
   * The two tools. {@code onStep} runs before each step of the slow search (it moves the clock).
   */
  static List<SteerTool> tools(List<String> calls, Runnable onStep, long checkMs) {
    var readMetric =
        SteerTool.of(
            "read_metric",
            "Reads one metric ('latency' or 'deploys') for a region ('all', 'eu', 'us' or 'ap')."
                + " Fast.",
            List.of(
                new Param("metric", Tool.Type.STRING, true),
                new Param("region", Tool.Type.STRING, true)),
            Tier.READ,
            (args, token) -> {
              String m = word(args.get("metric"));
              String r = word(args.get("region"));
              calls.add("read_metric metric=" + m + " region=" + r);
              return ToolOutput.done(metric(m, r));
            });
    var searchLogs =
        SteerTool.of(
            "search_logs",
            "Searches the logs of the last week for a phrase. Slow: it works in steps and stops"
                + " early when the user interrupts.",
            List.of(new Param("query", Tool.Type.STRING, true)),
            Tier.READ,
            (args, token) -> {
              calls.add("search_logs query=" + word(args.get("query")));
              for (int step = 1; step <= SEARCH_STEPS; step++) {
                if (token.isCancelled()) {
                  calls.add("  search_logs stopped before step " + step);
                  return ToolOutput.cancelled("stopped before step " + step);
                }
                onStep.run();
                token.awaitCancelled(checkMs);
              }
              return ToolOutput.done("3 gateway timeouts, all in the eu region.");
            });
    return List.of(readMetric, searchLogs);
  }

  private static String metric(String metric, String region) {
    return switch (metric + "/" + region) {
      case "latency/all" ->
          "p95 latency in ms by region: eu 910, us 340, ap 330 (a week ago: eu 310)";
      case "latency/eu" -> "eu p95 latency is 910 ms, a week ago 310 ms; the error rate is flat";
      case "deploys/eu" -> "eu: the cache-config deploy went out two days before the rise";
      default -> "no data for " + metric + " in " + region;
    };
  }

  // ---- the script ----------------------------------------------------------------------------

  /** The marked block at the top of a prompt, or an empty string when there is none. */
  static String topBlock(String prompt) {
    if (!prompt.startsWith("<user_updates")) {
      return "";
    }
    int end = prompt.indexOf("</user_updates>");
    return end < 0 ? prompt : prompt.substring(0, end);
  }

  private static int replies(String prompt) {
    int n = 0;
    int at = prompt.indexOf("<reply>");
    while (at >= 0) {
      n++;
      at = prompt.indexOf("<reply>", at + 1);
    }
    return n;
  }

  /**
   * Replies that react to what the user added: the plan starts wide, narrows to one region when the
   * marked block says so, takes up the gateway when the resume instruction says so, and ends in a
   * summary when told to stop searching.
   */
  static ScriptedLlm placeholder() {
    return ScriptedLlm.create()
        .when(
            p -> topBlock(p).contains("summarize"),
            p ->
                "FINAL: Checkout latency in eu rose from 310 ms to 910 ms after the cache-config"
                    + " deploy; the log search was stopped before it finished.")
        .when(
            p -> topBlock(p).contains("gateway"),
            p -> "TOOL: search_logs {\"query\": \"gateway-timeouts\"}")
        .when(
            p -> replies(p) == 0,
            p -> "TOOL: read_metric {\"metric\": \"latency\", \"region\": \"all\"}")
        .when(
            p -> topBlock(p).contains("eu region"),
            p -> "TOOL: read_metric {\"metric\": \"latency\", \"region\": \"eu\"}")
        .when(
            p -> replies(p) == 2 && p.contains("<user_update"),
            p -> "TOOL: read_metric {\"metric\": \"deploys\", \"region\": \"eu\"}")
        .otherwise("FINAL: the script has ended");
  }

  // ---- running and printing ------------------------------------------------------------------

  /**
   * Both runs of the scripted session; {@code second} is {@code null} when the first run ended
   * before the interrupt, so there was nothing to continue.
   */
  record Session(
      SteeringLoop.Result first, SteeringLoop.Result second, List<String> calls, long endMs) {}

  /**
   * Runs the scripted timeline: the first run until the interrupt, then, if it did stop without
   * finishing, a continuation.
   *
   * @param llm the model
   * @param listener receives every event of both runs
   * @param checkMs how long (real time) the slow search waits between its steps
   */
  static Session run(Function<String, String> llm, Consumer<Event> listener, long checkMs) {
    var clock = new ManualClock();
    var calls = Collections.synchronizedList(new ArrayList<String>());
    var steering = new Steering();
    var timeline = new Timeline();
    var paused = new CountDownLatch(1);
    timeline.at(2_000, () -> steering.post(NARROW_1));
    timeline.at(2_000, () -> steering.post(NARROW_2));
    timeline.at(3_000, steering::pause);
    timeline.at(5_000, steering::interrupt);
    Consumer<Event> both =
        e -> {
          listener.accept(e);
          if (e.kind() == SteeringLoop.Kind.PAUSED) {
            paused.countDown();
          }
          if (e.kind() == SteeringLoop.Kind.TURN_STARTED) {
            timeline.fire(clock.advance(1_000));
          }
        };
    var config =
        new Config(
            clock,
            Duration.ofMillis(5),
            Duration.ofMinutes(5),
            Duration.ofMinutes(5),
            Duration.ofSeconds(2));
    var loop =
        new SteeringLoop(
            llm,
            tools(
                calls,
                () -> {
                  clock.advance(STEP_MS);
                  timeline.fire(clock.getAsLong());
                },
                checkMs),
            config,
            both);
    // The person's second hand: waits until the loop says it is paused, then resumes it.
    Thread person =
        Thread.ofPlatform()
            .daemon()
            .start(() -> {
              try {
                if (paused.await(30, TimeUnit.SECONDS)) {
                  steering.resume(RESUME_INSTRUCTION);
                }
              } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
              }
            });
    var first = loop.run(TASK, steering);
    person.interrupt();
    boolean unfinished =
        first.stop() == SteeringLoop.Stop.INTERRUPTED
            || first.stop() == SteeringLoop.Stop.PAUSE_TIMEOUT;
    var second = unfinished ? loop.continueRun(first, CONTINUE_INSTRUCTION, new Steering()) : null;
    return new Session(first, second, List.copyOf(calls), clock.getAsLong());
  }

  /** One trace line; names, numbers and enum values only. */
  static String formatEvent(Event e) {
    String at = String.format(Locale.ROOT, "%5d ms ", e.atMs());
    String body =
        switch (e.kind()) {
          case TURN_STARTED -> "turn " + e.turn();
          case UPDATES_DELIVERED ->
              "  " + e.count() + " user message(s) at the top of the prompt, in arrival order";
          case UPDATES_DROPPED -> "  " + e.count() + " message(s) dropped; the prompt says so";
          case TOOL_STARTED -> "  tool " + e.tool() + " starts";
          case TOOL_RETURNED -> "  tool " + e.tool() + " ended " + e.outcome();
          case REPLY_REJECTED -> "  rejected " + e.outcome();
          case PAUSED -> "  paused before turn " + e.turn() + ", state kept in memory";
          case RESUMED -> "  resumed; turn " + e.turn() + " goes on";
          case STOPPED -> "stopped " + e.stop();
        };
    return at + body;
  }

  private static void summary(String name, SteeringLoop.Result r) {
    int steps = r.outcomes().values().stream().mapToInt(Integer::intValue).sum();
    System.out.println(
        name
            + ": turns "
            + r.firstTurn()
            + " to "
            + r.lastTurn()
            + ", model calls "
            + r.modelCalls()
            + ", tool runs "
            + r.toolRuns()
            + ", cancelled tools "
            + r.cancelledTools()
            + ", pauses "
            + r.pauses()
            + ", stop "
            + r.stop());
    System.out.println(
        "  outcomes " + r.outcomes() + " add up to " + steps + " (turns " + r.turns() + ")");
    var in = r.inbox();
    System.out.println(
        "  inbox: posted "
            + in.posted()
            + ", delivered "
            + in.delivered()
            + ", dropped "
            + in.dropped()
            + ", undelivered "
            + in.undelivered()
            + "; transcript kept: "
            + r.transcript().size()
            + " entries");
  }

  /** Runs the scripted session and prints the trace and the counters. */
  public static void main(String[] args) {
    System.out.println(
        "Limits: "
            + SteeringLoop.MAX_TURNS
            + " turns, inbox "
            + Steering.MAX_INBOX
            + " messages of "
            + Steering.MAX_MESSAGE_CHARS
            + " chars, one tool thread.");
    System.out.println("The model and the user are scripts on an injected clock: this shows the");
    System.out.println(
        "wiring (delivery, cancellation, pause), not how real users or models behave.");
    System.out.println();
    System.out.println("Task: " + TASK);
    Function<String, String> llm = LlmProvider.resolve(placeholder());
    var session = run(llm, e -> System.out.println(formatEvent(e)), 1);
    System.out.println();
    System.out.println("what the tools were asked, in order:");
    session.calls().forEach(c -> System.out.println("  " + c));
    System.out.println();
    report(session);
  }

  /** Prints the counters of the runs and the last answer, which is untrusted model text. */
  static void report(Session session) {
    var last = session.second();
    if (last == null) {
      last = session.first();
      summary("run 1", last);
      System.out.println(
          "run 1 ended with " + last.stop() + " before the interrupt; nothing to continue");
    } else {
      summary("run 1 (interrupted)", session.first());
      summary("run 2 (continued from the kept transcript)", last);
    }
    System.out.println("answer: " + PromptText.printable(last.answer(), 200));
  }
}
