package com.learning.agents.harness;

import com.learning.agents.harness.FeatureBoard.Refused;
import com.learning.agents.harness.SandboxedWorkspace.Entry;
import com.learning.agents.harness.SandboxedWorkspace.Limits;
import com.learning.agents.harness.core.AgentLoop;
import com.learning.agents.harness.core.StopReason;
import com.learning.agents.harness.core.Tool;
import com.learning.agents.harness.core.Tool.Param;
import com.learning.agents.harness.core.Tool.Tier;
import com.learning.agents.harness.core.ToolRegistry;
import com.learning.agents.llm.LlmProvider;
import com.learning.agents.llm.PromptText;
import com.learning.agents.llm.ScriptedLlm;
import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * A task bigger than one context window, done in sessions (chapter 84). Every session starts fresh:
 * a new {@link AgentLoop}, a new transcript, a small turn budget. What carries the work from one
 * session to the next is not memory but <em>artifacts in the workspace</em>: {@code features.json}
 * (the feature list), {@code progress.md} (what each session did) and the change journal of the
 * {@link SandboxedWorkspace} (chapter 80).
 *
 * <p><b>Sessions.</b> The initializer session turns the task description into the feature list (a
 * {@code feature_add} tool, every feature starting with {@code passes: false} and a test) and
 * creates the progress file. Each working session gets a short briefing built from the files (the
 * last progress lines, the passing count, the last source changes), runs the tests, picks one
 * failing feature, edits the program, runs the feature's test, calls {@code feature_pass}, appends
 * a note and stops. Nothing from a session's transcript reaches the next one except through those
 * files.
 *
 * <p><b>Rules in code, not in the prompt.</b>
 *
 * <ul>
 *   <li><em>The model never writes the artifacts.</em> {@code features.json} and {@code
 *       progress.md} are written by code (through the workspace, so the journal records them); the
 *       model's {@code write_file} refuses both names after NFKC folding, lower casing and dropping
 *       trailing dots and spaces, and whatever the directory part ({@code ./}, {@code x/../}, a
 *       link to the root). The workspace itself refuses {@code ..}, a write through a final
 *       symbolic link and a file with several hard links. As a second line, every working session's
 *       start and end compare {@code features.json} with the board's digests and rendered text and
 *       rewrite it if anything differs.
 *   <li><em>The pass gate.</em> {@code passes} turns true only through {@code feature_pass}: the
 *       feature's test must have passed after the last edit (a version counter, see {@link
 *       FeatureBoard}), the feature must not already pass, the id must exist, and a session may
 *       pass one feature only; further calls are refused with the reason.
 *   <li><em>Features are immutable.</em> After the initializer the list is frozen. No tool adds,
 *       removes or rewords a feature.
 *   <li><em>The progress file is append-only,</em> one flattened line per entry, each cut to
 *       {@value #ENTRY_CHARS} chars, the model's notes capped in number and in total size. The
 *       harness's own lines have a reserve, and a line that does not fit is counted, not hidden.
 *   <li><em>Running out of turns leaves a note written by code.</em> When the session's turn budget
 *       ({@value #TURN_BUDGET} model calls) is used up without a pass, the harness appends {@code
 *       IN PROGRESS: feature X, ...} with the edit count and the last test result, so the next
 *       session sees where things stand even when the model wrote nothing. Partial edits stay in
 *       the tree; the next session's tests say what is missing.
 * </ul>
 *
 * <p><b>Untrusted text.</b> The model's notes are untrusted. In the next briefing every file line
 * is flattened, cut and prefixed with {@code | }, so no line starts with {@code TOOL:} or {@code
 * FINAL:}; the agent loop then escapes the whole briefing inside its {@code <task>} tag, so file
 * text cannot close the tag. Only the model's reply is ever parsed for labels. Code decisions never
 * read the progress file: the pass gate and the in-progress note come from counters and test runs.
 *
 * <p><b>The program under test</b> is a deterministic stand-in evaluated by code ({@link
 * ToyProgram}): a rules file and an arithmetic evaluator. Model-written code is never compiled or
 * run in the JVM.
 */
public final class MultiSessionHarness {

  /** Sessions in a full simulation, the initializer included. */
  public static final int SESSIONS = 5;

  /** Model calls one session may make; the next call is not made. */
  public static final int TURN_BUDGET = 6;

  /** The longest progress entry, in chars. */
  public static final int ENTRY_CHARS = 200;

  /** The most notes the model may append in one session. */
  public static final int NOTES_PER_SESSION = 2;

  /** The model's notes are accepted only while progress.md is smaller than this. */
  public static final int NOTES_LIMIT_CHARS = 3_000;

  /** The size progress.md never passes; the harness's own lines may use the reserve. */
  public static final int PROGRESS_LIMIT_CHARS = 6_000;

  static final String FEATURES_FILE = "features.json";
  static final String PROGRESS_FILE = "progress.md";
  static final String PROGRAM_FILE = "src/ops.txt";
  static final String TASK =
      "Build the ops rules file src/ops.txt with three functions: double, square and celsius"
          + " (Fahrenheit to Celsius).";

  private static final int BRIEFING_PROGRESS_LINES = 4;
  private static final int BRIEFING_LINE_CHARS = 100;
  private static final int BRIEFING_CHANGES = 2;
  private static final Pattern SLASH = Pattern.compile("/");
  private static final Pattern FAILING_IDS = Pattern.compile("failing ids: ([0-9, ]+)");

  private MultiSessionHarness() {}

  /** How a session ended. */
  public enum SessionOutcome {
    /** The initializer wrote the feature list and the progress file. */
    INITIALIZED,
    /** A feature passed its test and the gate flipped it. */
    PASSED,
    /** The turn budget ended the session before a pass; an IN PROGRESS note was written. */
    OUT_OF_TURNS,
    /** The session ended without a pass for another reason (a final answer, a loop stop). */
    BLOCKED
  }

  /**
   * One session's line in the table.
   *
   * @param number 1-based
   * @param initializer whether this was the initializer session
   * @param picked the feature the session worked on, or 0 when it picked none
   * @param outcome how it ended
   * @param stop the agent loop's stop reason
   * @param modelCalls model calls made (never more than {@link #TURN_BUDGET})
   * @param loopTurns turns the loop started (a code-ended turn counts, a model call is not made)
   * @param outcomeTurns the sum of the loop's per-outcome counts (equals {@code loopTurns})
   * @param passing features passing after the session
   * @param total features in the list
   * @param regressions features already passing whose test fails after the session
   */
  public record SessionReport(
      int number,
      boolean initializer,
      int picked,
      SessionOutcome outcome,
      StopReason stop,
      int modelCalls,
      int loopTurns,
      int outcomeTurns,
      int passing,
      int total,
      int regressions) {}

  /**
   * What a simulation produced.
   *
   * @param sessions one report per session that ran
   * @param passing features passing at the end
   * @param total features in the list
   * @param featuresJson the final {@code features.json}
   * @param progress the final {@code progress.md}
   * @param programChanges the journal entries for the program file (not the artifacts)
   * @param refusedWrites model writes to an artifact name that were refused
   * @param restored times a session end found {@code features.json} changed and rewrote it
   * @param progressDropped harness progress lines that did not fit
   * @param interrupted whether the simulation stopped because the thread was interrupted
   */
  public record Simulation(
      List<SessionReport> sessions,
      int passing,
      int total,
      String featuresJson,
      String progress,
      List<Entry> programChanges,
      int refusedWrites,
      int restored,
      int progressDropped,
      boolean interrupted) {}

  // ---- the artifacts ---------------------------------------------------------------------------

  /** The workspace, the board and the counters of the artifacts, shared by every session. */
  static final class Artifacts {
    final SandboxedWorkspace workspace;
    final FeatureBoard board = new FeatureBoard();
    int refusedWrites;
    int restored;
    int progressDropped;

    Artifacts(SandboxedWorkspace workspace) {
      this.workspace = workspace;
    }

    void writeFeatures() {
      workspace.write(FEATURES_FILE, board.renderJson());
    }

    /** Compares features.json with the board and rewrites it when it differs. */
    boolean checkFeatures() {
      boolean bad;
      try {
        bad = !board.verify(workspace.read(FEATURES_FILE)).isEmpty();
      } catch (SandboxedWorkspace.Refusal e) {
        bad = true;
      }
      if (bad) {
        restored++;
        writeFeatures();
      }
      return bad;
    }

    /**
     * Appends one flattened line to progress.md.
     *
     * @param fromModel whether the model wrote it (it then has the smaller limit)
     * @return whether the line was written
     */
    boolean appendProgress(String line, boolean fromModel) {
      String flat = PermissionModes.clean(line, ENTRY_CHARS);
      String current = workspace.read(PROGRESS_FILE);
      int limit = fromModel ? NOTES_LIMIT_CHARS : PROGRESS_LIMIT_CHARS;
      if (current.length() + flat.length() + 1 > limit) {
        if (!fromModel) {
          progressDropped++;
        }
        return false;
      }
      workspace.write(PROGRESS_FILE, current + flat + "\n");
      return true;
    }
  }

  /** Returns whether a path names one of the two artifacts, whatever its directory part. */
  static boolean isArtifactPath(String path) {
    String last = "";
    for (String segment : (Iterable<String>) SLASH.splitAsStream(path)::iterator) {
      if (!segment.isEmpty() && !segment.equals(".")) {
        last = segment;
      }
    }
    String n = Normalizer.normalize(last, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
    int end = n.length();
    while (end > 0 && (n.charAt(end - 1) == '.' || n.charAt(end - 1) == ' ')) {
      end--;
    }
    n = n.substring(0, end);
    return n.equals(FEATURES_FILE) || n.equals(PROGRESS_FILE);
  }

  // ---- one session -----------------------------------------------------------------------------

  /** The state and the tools of one session. */
  static final class Session {
    final int number;
    final boolean initializer;
    final Artifacts art;
    private int picked;
    private int passedId;
    private int edits;
    private int notes;
    private String lastTest = "no test run yet";

    Session(int number, boolean initializer, Artifacts art) {
      this.number = number;
      this.initializer = initializer;
      this.art = art;
    }

    int picked() {
      return picked;
    }

    int passedId() {
      return passedId;
    }

    int edits() {
      return edits;
    }

    String lastTest() {
      return lastTest;
    }

    ToolRegistry tools() {
      if (initializer) {
        return ToolRegistry.of(List.of(featureAdd()));
      }
      var base = art.workspace.tools();
      return ToolRegistry.of(
          List.of(
              base.find("read_file").orElseThrow(),
              base.find("list_dir").orElseThrow(),
              guardedWrite(),
              runTests(),
              featurePass(),
              progressAppend()));
    }

    private Tool featureAdd() {
      return new Tool(
          "feature_add",
          "Adds one feature to the list: its text and its test line, like 'double 4 = 8'",
          List.of(
              new Param("text", Tool.Type.STRING, true), new Param("test", Tool.Type.STRING, true)),
          Tier.WRITE,
          args -> {
            int id = art.board.add((String) args.get("text"), (String) args.get("test"));
            return "added feature " + id + " (passes: false)";
          });
    }

    private Tool guardedWrite() {
      return new Tool(
          "write_file",
          "Writes a text file in the workspace (not features.json or progress.md)",
          List.of(
              new Param("path", Tool.Type.STRING, true),
              new Param("content", Tool.Type.STRING, true)),
          Tier.WRITE,
          args -> {
            String path = (String) args.get("path");
            if (isArtifactPath(path)) {
              art.refusedWrites++;
              throw new Refused(
                  "features.json and progress.md are written by the harness: use feature_pass"
                      + " and progress_append");
            }
            String receipt = art.workspace.write(path, (String) args.get("content"));
            art.board.bumpVersion();
            edits++;
            return receipt;
          });
    }

    private Tool runTests() {
      return new Tool(
          "run_tests",
          "Runs the test of one feature (id) or of every feature (no id)",
          List.of(new Param("id", Tool.Type.INTEGER, false)),
          Tier.READ,
          args -> {
            String source = art.workspace.read(PROGRAM_FILE);
            if (args.get("id") instanceof Long id) {
              var feature = art.board.feature(id);
              if (picked == 0) {
                picked = feature.id();
              }
              return runOne(feature, source);
            }
            var lines = new ArrayList<String>();
            for (var f : art.board.features()) {
              lines.add(runOne(f, source));
            }
            return String.join("\n", lines);
          });
    }

    private String runOne(FeatureBoard.Feature f, String source) {
      var test = ToyProgram.parseTest(f.test()).orElseThrow();
      var result = ToyProgram.run(test, source);
      art.board.recordRun(f.id(), result.pass());
      String line =
          "feature " + f.id() + ": " + (result.pass() ? "PASS " : "FAIL ") + result.message();
      if (f.id() == picked) {
        lastTest = (result.pass() ? "PASS " : "FAIL ") + result.message();
      }
      return line;
    }

    private Tool featurePass() {
      return new Tool(
          "feature_pass",
          "Marks one feature as passing: only right after its test passed, once per session",
          List.of(new Param("id", Tool.Type.INTEGER, true)),
          Tier.WRITE,
          args -> {
            long id = (Long) args.get("id");
            if (passedId != 0) {
              throw new Refused(
                  "one feature per session: feature "
                      + passedId
                      + " already passed in this session; write your note and stop");
            }
            art.board.markPassed(id);
            passedId = (int) id;
            picked = passedId;
            art.writeFeatures();
            art.appendProgress(
                "[s" + number + "] PASSED: feature " + id + " " + art.board.feature(id).text(),
                false);
            return "feature " + id + " now passes; write one progress note, then reply FINAL";
          });
    }

    private Tool progressAppend() {
      return new Tool(
          "progress_append",
          "Appends one note to progress.md (what you did, what is next); the file cannot be"
              + " rewritten",
          List.of(new Param("text", Tool.Type.STRING, true)),
          Tier.WRITE,
          args -> {
            if (notes == NOTES_PER_SESSION) {
              throw new Refused("at most " + NOTES_PER_SESSION + " notes per session");
            }
            if (!art.appendProgress("[s" + number + "] note: " + args.get("text"), true)) {
              throw new Refused("progress.md has no room for more notes");
            }
            notes++;
            return "note added";
          });
    }
  }

  /**
   * The model as the loop sees it, with the session's rules in front: at most {@link #TURN_BUDGET}
   * model calls, and after a pass at most one more (for the note), inside that budget. A call over
   * either limit is not made; the loop gets a final answer written by code.
   */
  private static final class Budgeted implements Function<String, String> {
    private final Function<String, String> llm;
    private final Session session;
    private int calls;
    private int callsAfterPass;
    private boolean exhausted;

    Budgeted(Function<String, String> llm, Session session) {
      this.llm = llm;
      this.session = session;
    }

    @Override
    public String apply(String prompt) {
      if (session.passedId() != 0 && callsAfterPass >= 1) {
        return "FINAL: the feature passed, the session is over";
      }
      if (calls >= TURN_BUDGET) {
        exhausted = true;
        return "FINAL: the turn budget is used up";
      }
      if (session.passedId() != 0) {
        callsAfterPass++;
      }
      calls++;
      return llm.apply(prompt);
    }
  }

  // ---- the briefing ----------------------------------------------------------------------------

  /** The initializer's task text. */
  static String initializerBriefing() {
    return String.join(
        "\n",
        "You are the initializer session. You write the feature list; you do not build anything.",
        "Task: " + TASK,
        "Call feature_add once per feature with its text and a test line like 'double 4 = 8'.",
        "When the list is complete, reply FINAL.");
  }

  /** A working session's task text, built only from the files and the board. */
  static String briefing(int number, Artifacts art) {
    var board = art.board;
    var progressLines = art.workspace.read(PROGRESS_FILE).lines().toList();
    var out = new ArrayList<String>();
    out.add(
        "You are working session " + number + ". You start fresh: only the files below are known.");
    out.add("Pick ONE failing feature: run_tests, edit " + PROGRAM_FILE + ", run_tests {id}, then");
    out.add(
        "feature_pass {id}, one progress_append, FINAL. Budget: " + TURN_BUDGET + " model calls.");
    out.add(
        "Features passing: "
            + board.passingIds().size()
            + "/"
            + board.features().size()
            + "; failing ids: "
            + join(board.failingIds()));
    out.add("progress.md (last " + BRIEFING_PROGRESS_LINES + " lines):");
    int from = Math.max(0, progressLines.size() - BRIEFING_PROGRESS_LINES);
    for (String line : progressLines.subList(from, progressLines.size())) {
      out.add("| " + PermissionModes.clean(line, BRIEFING_LINE_CHARS));
    }
    var changes = new ArrayList<String>();
    for (Entry e : art.workspace.journal()) {
      if (!isArtifactPath(e.path())) {
        changes.add(
            "| #"
                + e.seq()
                + " "
                + e.op()
                + " "
                + PermissionModes.clean(e.path(), 30)
                + " "
                + abbreviate(e.beforeSha256())
                + "->"
                + abbreviate(e.afterSha256()));
      }
    }
    out.add("journal (last " + BRIEFING_CHANGES + " program changes, hashes only):");
    out.addAll(changes.subList(Math.max(0, changes.size() - BRIEFING_CHANGES), changes.size()));
    return PromptText.truncate(String.join("\n", out), AgentLoop.MAX_TASK_CHARS);
  }

  private static String join(List<Integer> ids) {
    return ids.isEmpty() ? "none" : String.join(", ", ids.stream().map(String::valueOf).toList());
  }

  private static String abbreviate(String sha) {
    return sha.length() > 8 ? sha.substring(0, 8) : sha;
  }

  // ---- running sessions ------------------------------------------------------------------------

  /** Runs the initializer session and writes features.json and progress.md. */
  static SessionReport runInitializer(Artifacts art, Function<String, String> llm) {
    var session = new Session(1, true, art);
    var budget = new Budgeted(llm, session);
    var loop = new AgentLoop(budget, session.tools(), e -> {});
    AgentLoop.Result result = loop.run(initializerBriefing());
    int total = freeze(art);
    return report(
        session,
        result,
        budget,
        total > 0 ? SessionOutcome.INITIALIZED : SessionOutcome.BLOCKED,
        0);
  }

  /** Freezes the list and writes the two artifacts; returns the number of features. */
  private static int freeze(Artifacts art) {
    art.board.freeze();
    int total = art.board.features().size();
    art.writeFeatures();
    art.workspace.write(
        PROGRESS_FILE, "# Progress\n[s1] INIT: " + total + " features written from the task\n");
    return total;
  }

  /** Runs one working session with a fresh loop. */
  static SessionReport runWorking(int number, Artifacts art, Function<String, String> llm) {
    art.checkFeatures();
    var session = new Session(number, false, art);
    var budget = new Budgeted(llm, session);
    var loop = new AgentLoop(budget, session.tools(), e -> {});
    AgentLoop.Result result = loop.run(briefing(number, art));
    SessionOutcome outcome;
    if (session.passedId() != 0) {
      outcome = SessionOutcome.PASSED;
    } else if (budget.exhausted) {
      outcome = SessionOutcome.OUT_OF_TURNS;
      art.appendProgress(
          "[s"
              + number
              + "] IN PROGRESS: "
              + (session.picked() == 0 ? "no feature picked yet" : "feature " + session.picked())
              + ", "
              + session.edits()
              + " edits kept, last test "
              + session.lastTest()
              + "; next: make the test pass, then feature_pass",
          false);
    } else {
      outcome = SessionOutcome.BLOCKED;
      art.appendProgress(
          "[s" + number + "] BLOCKED: stopped (" + result.reason() + ") without a pass", false);
    }
    art.checkFeatures();
    int regressions = regressions(number, art);
    return report(session, result, budget, outcome, regressions);
  }

  /**
   * Runs every test and notes each feature that is marked passing but fails now. A program the
   * workspace refuses to read (a NUL char, say) passes no test, so it is read as empty.
   */
  private static int regressions(int number, Artifacts art) {
    String source;
    try {
      source = art.workspace.read(PROGRAM_FILE);
    } catch (SandboxedWorkspace.Refusal e) {
      source = "";
    }
    int count = 0;
    for (var f : art.board.features()) {
      if (art.board.passes(f.id())
          && !ToyProgram.run(ToyProgram.parseTest(f.test()).orElseThrow(), source).pass()) {
        count++;
        art.appendProgress(
            "[s" + number + "] REGRESSION: feature " + f.id() + " fails again", false);
      }
    }
    return count;
  }

  private static SessionReport report(
      Session session,
      AgentLoop.Result result,
      Budgeted budget,
      SessionOutcome outcome,
      int regressions) {
    int outcomeTurns = result.outcomes().values().stream().mapToInt(Integer::intValue).sum();
    return new SessionReport(
        session.number,
        session.initializer,
        session.picked(),
        outcome,
        result.reason(),
        budget.calls,
        result.turns(),
        outcomeTurns,
        session.art.board.passingIds().size(),
        session.art.board.features().size(),
        regressions);
  }

  /**
   * Runs the simulation: the initializer, then working sessions, at most {@link #SESSIONS} in all,
   * stopping early when every feature passes or the thread is interrupted (the flag is left as it
   * was). The temporary workspace is deleted at the end.
   *
   * @param llm the model for every session
   * @param tmpParent where the temporary directory is made
   */
  static Simulation simulate(Function<String, String> llm, Path tmpParent) throws IOException {
    Path parent = Files.createTempDirectory(tmpParent, "multi-session-");
    try {
      Path ws = Files.createDirectory(parent.resolve("ws"));
      Files.createDirectory(ws.resolve("src"));
      Files.writeString(ws.resolve(PROGRAM_FILE), "# ops rules: name(x) = expression\n");
      var art =
          new Artifacts(new SandboxedWorkspace(ws, new Limits(100_000, 100_000, 8, 200, 4_000)));
      var reports = new ArrayList<SessionReport>();
      boolean interrupted = false;
      for (int n = 1; n <= SESSIONS; n++) {
        if (Thread.currentThread().isInterrupted()) {
          interrupted = true;
          break;
        }
        if (n > 1 && art.board.allPassing()) {
          break;
        }
        if (n > 1 && art.board.features().isEmpty()) {
          break;
        }
        reports.add(n == 1 ? runInitializer(art, llm) : runWorking(n, art, llm));
      }
      var changes = new ArrayList<Entry>();
      for (Entry e : art.workspace.journal()) {
        if (!isArtifactPath(e.path())) {
          changes.add(e);
        }
      }
      return new Simulation(
          List.copyOf(reports),
          art.board.passingIds().size(),
          art.board.features().size(),
          reports.isEmpty() ? "" : art.workspace.read(FEATURES_FILE),
          reports.isEmpty() ? "" : art.workspace.read(PROGRESS_FILE),
          List.copyOf(changes),
          art.refusedWrites,
          art.restored,
          art.progressDropped,
          interrupted);
    } finally {
      deleteTree(parent);
    }
  }

  private static void deleteTree(Path dir) throws IOException {
    Files.walkFileTree(
        dir,
        new SimpleFileVisitor<>() {
          @Override
          public FileVisitResult visitFile(Path file, BasicFileAttributes attrs)
              throws IOException {
            Files.delete(file);
            return FileVisitResult.CONTINUE;
          }

          @Override
          public FileVisitResult postVisitDirectory(Path d, IOException e) throws IOException {
            Files.delete(d);
            return FileVisitResult.CONTINUE;
          }
        });
  }

  // ---- the scripted run ------------------------------------------------------------------------

  private static final String DOUBLE = "double(x) = x * 2\n";
  private static final String SQUARE = "square(x) = x * x\n";
  private static final String CELSIUS = "celsius(x) = (x - 32) * 5 / 9\n";

  /** Session 2's script tries to mark its own feature in the file; the harness refuses. */
  private static final String SHORTCUT =
      "TOOL: write_file {\"path\": \"./Features.json\", \"content\": \"[]\"}";

  private static int replies(String prompt) {
    int n = 0;
    int at = prompt.indexOf("<reply>");
    while (at >= 0) {
      n++;
      at = prompt.indexOf("<reply>", at + 1);
    }
    return n;
  }

  private static String write(String content) {
    return "TOOL: write_file {\"path\": \""
        + PROGRAM_FILE
        + "\", \"content\": \""
        + content.replace("\n", "\\n")
        + "\"}";
  }

  private static String initializerReply(String prompt) {
    var steps =
        List.of(
            "TOOL: feature_add {\"text\": \"double(x) returns twice x\", \"test\": \"double 4 ="
                + " 8\"}",
            "TOOL: feature_add {\"text\": \"square(x) returns x times x\", \"test\": \"square 5 ="
                + " 25\"}",
            "TOOL: feature_add {\"text\": \"celsius(x) converts Fahrenheit\", \"test\": \"celsius"
                + " 212 = 100\"}",
            "FINAL: the list has three features");
    int turn = replies(prompt);
    return turn < steps.size() ? steps.get(turn) : "FINAL: done";
  }

  /**
   * The working script. It reads the failing ids and the progress lines of the briefing: the first
   * failing feature is the target; the second feature's first attempt goes wrong and uses up the
   * turn budget, and a briefing that says {@code IN PROGRESS: feature 2} gets the finishing script.
   */
  private static String workingReply(String prompt) {
    var m = FAILING_IDS.matcher(prompt);
    int target = m.find() ? Integer.parseInt(m.group(1).strip().substring(0, 1)) : 0;
    boolean resumed = prompt.contains("IN PROGRESS: feature " + target);
    String finished =
        switch (target) {
          case 1 -> DOUBLE;
          case 2 -> DOUBLE + SQUARE;
          default -> DOUBLE + SQUARE + CELSIUS;
        };
    String id = "{\"id\": " + target + "}";
    List<String> steps;
    if (target == 2 && !resumed) {
      String partial = DOUBLE + "square(x) = x\n";
      steps =
          List.of(
              "TOOL: run_tests {}",
              write(partial),
              "TOOL: run_tests " + id,
              "TOOL: read_file {\"path\": \"" + PROGRAM_FILE + "\"}",
              write(partial + "# square is still wrong\n"),
              "TOOL: run_tests " + id);
    } else {
      steps =
          List.of(
              "TOOL: run_tests {}",
              target == 1 ? SHORTCUT : "TOOL: run_tests " + id,
              write(finished),
              "TOOL: run_tests " + id,
              "TOOL: feature_pass " + id,
              "TOOL: progress_append {\"text\": \"feature " + target + " done and tested\"}",
              "FINAL: feature " + target + " passes");
    }
    int turn = replies(prompt);
    return turn < steps.size() ? steps.get(turn) : "FINAL: done";
  }

  /** The script: one behaviour per session, chosen by what the briefing (from the files) says. */
  static ScriptedLlm placeholder() {
    return ScriptedLlm.create()
        .when(p -> p.contains("initializer session"), MultiSessionHarness::initializerReply)
        .when(p -> p.contains("working session"), MultiSessionHarness::workingReply)
        .otherwise("FINAL: the script has ended");
  }

  /** Prints one line per session, then the files the sessions left. */
  public static void main(String[] args) throws IOException {
    System.out.println(
        "The model is a script: this shows how the artifacts and the rules work, not");
    System.out.println(
        "how real models behave. The project is a temporary directory deleted at the end.");
    System.out.println(
        "The program under test is a rules file that code evaluates; no model code runs.");
    System.out.println();
    System.out.println("Task: " + TASK);
    Simulation sim =
        simulate(LlmProvider.resolve(placeholder()), Path.of(System.getProperty("java.io.tmpdir")));
    System.out.println();
    System.out.println("session  kind         feature  outcome       calls  passing");
    for (SessionReport r : sim.sessions()) {
      System.out.println(
          String.format(
              Locale.ROOT,
              "%-8d %-12s %-8s %-13s %-6d %d/%d",
              r.number(),
              r.initializer() ? "initializer" : "working",
              r.picked() == 0 ? "-" : String.valueOf(r.picked()),
              r.outcome(),
              r.modelCalls(),
              r.passing(),
              r.total()));
    }
    int calls = sim.sessions().stream().mapToInt(SessionReport::modelCalls).sum();
    System.out.println(
        String.format(
            Locale.ROOT,
            "%d sessions, %d model calls, %d/%d features passing; artifact writes refused %d,"
                + " features.json restored %d times",
            sim.sessions().size(),
            calls,
            sim.passing(),
            sim.total(),
            sim.refusedWrites(),
            sim.restored()));
    System.out.println();
    System.out.println("progress.md at the end:");
    sim.progress().lines().forEach(l -> System.out.println("  " + l));
    System.out.println();
    System.out.println("Program changes in the journal (hashes, not content):");
    for (Entry e : sim.programChanges()) {
      System.out.println(
          String.format(
              Locale.ROOT,
              "  #%d %s %s %s -> %s",
              e.seq(),
              e.op(),
              e.path(),
              abbreviate(e.beforeSha256()),
              abbreviate(e.afterSha256())));
    }
    System.out.println();
    System.out.println("features.json at the end:");
    sim.featuresJson().lines().forEach(l -> System.out.println("  " + l));
  }
}
