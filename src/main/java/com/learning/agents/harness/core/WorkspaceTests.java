package com.learning.agents.harness.core;

import com.learning.agents.llm.PromptText;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import jdk.jshell.EvalException;
import jdk.jshell.JShell;
import jdk.jshell.Snippet;
import jdk.jshell.SnippetEvent;

/**
 * Runs the sample workspace's tests without Maven: it loads {@code src/*.java} and then {@code
 * tests/Tests.java} into a fresh JShell and reads the {@code PASS name} and {@code FAIL name} lines
 * the test file prints. So a coding-agent example can really pass or fail.
 *
 * <p><b>JShell is not a security sandbox.</b> It runs the snippets in a second JVM that has the
 * same file, network and process access as this one. Run it only on code you would run anyway: the
 * workspace's own files, or edits from an agent you are experimenting with on a throw-away copy.
 * Never run code from a source you do not trust. This class adds a time limit and an output cap,
 * which stop an endless loop and a flood of output, and nothing else.
 *
 * <p>Only regular files directly under {@code src/} that end in {@code .java} are loaded, in name
 * order, each at most {@value #MAX_FILE_BYTES} bytes; links and other entries are skipped and
 * counted. A source or test file that does not compile, or a test that throws, is reported as an
 * error and the run is not {@link Report#passed()}. Output over {@value #MAX_OUTPUT_CHARS} chars is
 * cut and reported as an error, never counted as a pass; while the snippets run, at most {@value
 * #MAX_OUTPUT_BYTES} bytes of it are kept and the rest is dropped, so a flood of output cannot fill
 * this JVM's memory before the time limit stops it. The runner trusts what the files print: an
 * edited test file, or a source file that prints {@code PASS ...}, can fake a pass.
 */
public final class WorkspaceTests {

  /** The largest source or test file that is loaded. */
  public static final int MAX_FILE_BYTES = 50_000;

  /** The most characters of output read from the run. */
  public static final int MAX_OUTPUT_CHARS = 4_000;

  /**
   * The most bytes of output kept while the snippets run: enough for {@link #MAX_OUTPUT_CHARS} + 1
   * chars of UTF-8 (4 bytes at most each), so kept output that was cut is always seen as cut.
   */
  public static final int MAX_OUTPUT_BYTES = (MAX_OUTPUT_CHARS + 1) * 4;

  /** The most failing test names or errors kept in a report. */
  public static final int MAX_LISTED = 20;

  private static final int MAX_LINE_CHARS = 200;

  private WorkspaceTests() {}

  /**
   * What a run found.
   *
   * @param passes tests that printed {@code PASS}
   * @param failures names of tests that printed {@code FAIL} (at most {@value #MAX_LISTED})
   * @param failureCount all tests that printed {@code FAIL}
   * @param errors compile errors, exceptions and refused files (at most {@value #MAX_LISTED})
   * @param skipped entries under {@code src/} that were not loaded
   * @param timedOut whether the time limit stopped the run
   */
  public record Report(
      int passes,
      List<String> failures,
      int failureCount,
      List<String> errors,
      int skipped,
      boolean timedOut) {

    /** True when something passed and nothing failed, errored or timed out. */
    public boolean passed() {
      return passes > 0 && failureCount == 0 && errors.isEmpty() && !timedOut;
    }
  }

  /**
   * Runs the tests of the workspace rooted at {@code root} in a new JShell, closed afterwards.
   *
   * @param timeout how long the snippets may run before JShell is stopped
   * @throws InterruptedException if the calling thread is interrupted while the tests run
   */
  public static Report run(Path root, Duration timeout) throws InterruptedException {
    var errors = new ArrayList<String>();
    int[] skipped = {0};
    var sources = new ArrayList<String>();
    try {
      List<Path> files = sourceFiles(root.resolve("src"), skipped);
      for (Path file : files) {
        sources.add(read(file));
      }
      sources.add(read(root.resolve("tests").resolve("Tests.java")));
    } catch (IOException e) {
      errors.add("could not load the workspace: " + e.getMessage());
      return new Report(0, List.of(), 0, errors, skipped[0], false);
    }
    var printed = new CappedOutput(MAX_OUTPUT_BYTES);
    // Written by the runner thread, which may still be running when a timed-out run reports.
    List<String> evalErrors = Collections.synchronizedList(new ArrayList<>());
    try (var out = new PrintStream(printed, true, StandardCharsets.UTF_8);
        var executor = Executors.newVirtualThreadPerTaskExecutor();
        JShell shell = JShell.builder().out(out).err(out).build()) {
      Future<?> future =
          executor.submit(() -> {
            for (String source : sources) {
              evalAll(shell, source, evalErrors);
            }
            return null;
          });
      boolean timedOut = false;
      try {
        future.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
      } catch (TimeoutException e) {
        timedOut = true;
        shell.stop();
        if (!endsSoon(future)) {
          shell.close();
          endsSoon(future);
        }
      } catch (ExecutionException e) {
        evalErrors.add("the runner failed: " + e.getCause().getClass().getSimpleName());
      }
      List<String> errorsSoFar;
      synchronized (evalErrors) {
        errorsSoFar = List.copyOf(evalErrors);
      }
      return report(printed.text(), errorsSoFar, skipped[0], timedOut);
    }
  }

  /**
   * Lists regular, non-link {@code .java} files of {@code dir} in name order, counting the rest.
   */
  private static List<Path> sourceFiles(Path dir, int[] skipped) throws IOException {
    var found = new ArrayList<Path>();
    try (var entries = Files.list(dir)) {
      for (Path p : entries.sorted().toList()) {
        BasicFileAttributes attrs =
            Files.readAttributes(p, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (attrs.isRegularFile() && p.getFileName().toString().endsWith(".java")) {
          found.add(p);
        } else {
          skipped[0]++;
        }
      }
    }
    return found;
  }

  private static String read(Path file) throws IOException {
    BasicFileAttributes attrs =
        Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
    if (!attrs.isRegularFile() || attrs.size() > MAX_FILE_BYTES) {
      throw new IOException(
          "%s is not a regular file of at most %d bytes"
              .formatted(file.getFileName(), MAX_FILE_BYTES));
    }
    return Files.readString(file, StandardCharsets.UTF_8);
  }

  private static boolean endsSoon(Future<?> future) throws InterruptedException {
    try {
      future.get(2, TimeUnit.SECONDS);
      return true;
    } catch (ExecutionException e) {
      return true;
    } catch (TimeoutException e) {
      return false;
    }
  }

  /** Evaluates one file snippet by snippet; stops at the first rejected snippet or exception. */
  private static void evalAll(JShell shell, String code, List<String> errors) {
    String rest = code;
    int before = errors.size();
    while (!rest.isBlank() && errors.size() == before) {
      var info = shell.sourceCodeAnalysis().analyzeCompletion(rest);
      boolean complete = info.completeness().isComplete();
      String source = complete ? info.source() : rest;
      rest = complete ? info.remaining() : "";
      for (SnippetEvent event : shell.eval(source)) {
        record(shell, event, errors);
      }
    }
  }

  private static void record(JShell shell, SnippetEvent event, List<String> errors) {
    Snippet snippet = event.snippet();
    if (event.status() == Snippet.Status.REJECTED
        || event.status() == Snippet.Status.RECOVERABLE_DEFINED
        || event.status() == Snippet.Status.RECOVERABLE_NOT_DEFINED) {
      // A snippet that refers to something missing is "recoverable" in JShell, not rejected; in a
      // test run nothing will define it later, so it is an error too.
      shell
          .diagnostics(snippet)
          .forEach(d -> errors.add("compile error: " + d.getMessage(Locale.ROOT)));
      if (shell.diagnostics(snippet).findAny().isEmpty()) {
        errors.add("compile error: the snippet refers to something that is not defined");
      }
    } else if (event.exception() != null) {
      var ex = event.exception();
      errors.add(
          "exception "
              + (ex instanceof EvalException eval
                  ? eval.getExceptionClassName()
                  : ex.getClass().getName()));
    }
  }

  /** An output stream that keeps its first {@code cap} bytes and drops the rest. Thread-safe. */
  static final class CappedOutput extends OutputStream {
    private final ByteArrayOutputStream kept = new ByteArrayOutputStream();
    private final int cap;

    CappedOutput(int cap) {
      this.cap = cap;
    }

    @Override
    public synchronized void write(int b) {
      if (kept.size() < cap) {
        kept.write(b);
      }
    }

    @Override
    public synchronized void write(byte[] b, int off, int len) {
      int room = cap - kept.size();
      if (room > 0) {
        kept.write(b, off, Math.min(len, room));
      }
    }

    /** Returns how many bytes were kept. */
    synchronized int size() {
      return kept.size();
    }

    /** Returns the kept bytes as UTF-8 text. */
    synchronized String text() {
      return kept.toString(StandardCharsets.UTF_8);
    }
  }

  /** Reads the PASS and FAIL lines out of the printed output. */
  static Report report(String output, List<String> evalErrors, int skipped, boolean timedOut) {
    String text = PromptText.truncate(output, MAX_OUTPUT_CHARS);
    var cutNote = new ArrayList<String>();
    if (text.length() < output.length()) {
      cutNote.add("output cut at " + MAX_OUTPUT_CHARS + " chars; not every result was read");
    }
    int passes = 0;
    int failureCount = 0;
    var failures = new ArrayList<String>();
    for (String line : text.lines().toList()) {
      if (line.startsWith("PASS ")) {
        passes++;
      } else if (line.startsWith("FAIL ")) {
        failureCount++;
        if (failures.size() < MAX_LISTED) {
          failures.add(PromptText.truncate(line.substring(5), MAX_LINE_CHARS));
        }
      }
    }
    var errors = new ArrayList<>(cutNote);
    for (String e : evalErrors) {
      if (errors.size() < MAX_LISTED) {
        errors.add(PromptText.truncate(e, MAX_LINE_CHARS));
      }
    }
    return new Report(
        passes, List.copyOf(failures), failureCount, List.copyOf(errors), skipped, timedOut);
  }
}
