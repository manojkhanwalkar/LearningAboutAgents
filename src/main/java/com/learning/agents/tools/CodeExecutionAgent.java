package com.learning.agents.tools;

import com.learning.agents.llm.LlmProvider;
import com.learning.agents.llm.PromptText;
import com.learning.agents.llm.Replies;
import com.learning.agents.llm.ScriptedLlm;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;
import java.util.regex.Pattern;
import jdk.jshell.EvalException;
import jdk.jshell.JShell;
import jdk.jshell.Snippet;
import jdk.jshell.SnippetEvent;

/**
 * Code execution. Instead of calling tools someone wrote in advance, the model writes a small Java
 * program; JShell runs it with a time limit and an output cap, and the model reads the output or
 * the real compiler and runtime errors and tries again.
 *
 * <p><b>JShell is not a security sandbox.</b> It runs the snippets in a separate JVM, but that JVM
 * has the same file, network and process access as this one. The deny list below is a teaching aid
 * that a determined program gets around easily. Real systems run untrusted code in a container or
 * microVM with no network, a read-only file system and CPU and memory limits.
 */
public class CodeExecutionAgent {

  /** The most code runs per task; after the last one the model gets one more reply to answer. */
  static final int MAX_ATTEMPTS = 4;

  /** How long one run's snippets may execute before JShell is stopped. */
  static final Duration TIMEOUT = Duration.ofSeconds(3);

  /** The most characters of output (and errors) handed back to the model. */
  static final int MAX_OUTPUT_CHARS = 2000;

  static final String DEFAULT_TASK =
      "What is the 40th Fibonacci number, and how many of the first 40 are even?";

  /**
   * Teaching-level deny list: code mentioning any of these as a whole name is refused before it
   * runs. It stops honest mistakes, not attackers.
   */
  static final List<String> DENIED =
      List.of(
          "System.exit",
          "Runtime",
          "ProcessBuilder",
          "java.io",
          "java.nio.file",
          "java.net",
          "reflect",
          "Class.forName",
          "setAccessible",
          "jdk.jshell");

  /**
   * {@link #DENIED} as whole-name patterns, so {@code RuntimeException} or the word "reflection" in
   * a comment are not refused.
   */
  private static final List<Pattern> DENIED_PATTERNS =
      DENIED.stream()
          .map(name -> Pattern.compile("(?<![\\w.])" + Pattern.quote(name) + "(?!\\w)"))
          .toList();

  private static final Pattern FENCE = Pattern.compile("^\\s*```");

  /** What one run produced: printed output and values, errors, and whether it timed out. */
  record RunResult(String output, List<String> errors, boolean timedOut) {

    boolean ok() {
      return errors.isEmpty() && !timedOut;
    }
  }

  /** One attempt as printed: the code the model wrote and what happened. */
  record Attempt(String code, RunResult result) {}

  /** The agent's answer (or a note that it ran out of attempts) and every attempt. */
  record Result(String answer, boolean finished, List<Attempt> attempts) {}

  /**
   * Runs Java snippets in a fresh JShell per run, with a time limit and an output cap. Thread-safe:
   * it holds only the timeout, and every run has its own JShell, JVM and worker thread.
   */
  static final class JshellRunner {

    private final Duration timeout;

    JshellRunner(Duration timeout) {
      this.timeout = timeout;
    }

    /** Returns the first deny-list entry {@code code} names as a whole name, if any. */
    static Optional<String> denied(String code) {
      for (int i = 0; i < DENIED.size(); i++) {
        if (DENIED_PATTERNS.get(i).matcher(code).find()) {
          return Optional.of(DENIED.get(i));
        }
      }
      return Optional.empty();
    }

    /**
     * Runs {@code code}, snippet by snippet, in a new JShell that is closed afterwards. A rejected
     * snippet's diagnostics and an exception's message are errors, not exceptions thrown here.
     *
     * <p>On timeout the runner calls {@code stop()}, and if the snippet carries on (it caught what
     * {@code stop()} threw, or was printing), closes JShell, which kills its JVM. JShell is
     * declared after the executor so it is also closed first when the caller is interrupted: the
     * executor's {@code close()} waits for the worker, and only closing JShell ends a snippet that
     * won't stop.
     */
    RunResult run(String code) throws InterruptedException {
      var deny = denied(code);
      if (deny.isPresent()) {
        return new RunResult(
            "", List.of("refused before running: the code mentions " + deny.get()), false);
      }
      var printed = new ByteArrayOutputStream();
      var values = new StringBuilder();
      var errors = new ArrayList<String>();
      try (var out = new PrintStream(printed, true, StandardCharsets.UTF_8);
          var executor = Executors.newVirtualThreadPerTaskExecutor();
          JShell shell = JShell.builder().out(out).err(out).build()) {
        var future = executor.submit(() -> evalAll(shell, code, values, errors));
        try {
          future.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
          shell.stop();
          if (!endsSoon(future)) {
            shell.close();
            endsSoon(future);
          }
          // The worker may still be writing values and errors; the synchronized stream is safe.
          return new RunResult(
              cap(printed.toString(StandardCharsets.UTF_8).strip()), List.of(), true);
        } catch (ExecutionException e) {
          errors.add("the runner failed: " + e.getCause());
        }
        String output = (printed.toString(StandardCharsets.UTF_8).strip() + values).strip();
        return new RunResult(cap(output), List.copyOf(errors), false);
      }
    }

    /** Waits up to two seconds for {@code future}; true if it ended, however it ended. */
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

    /**
     * Splits {@code code} into complete snippets and evaluates each one; an incomplete rest (for
     * example a missing semicolon) is evaluated as is, so JShell reports the real compiler error.
     */
    private static Void evalAll(
        JShell shell, String code, StringBuilder values, List<String> errors) {
      String rest = code;
      while (!rest.isBlank() && errors.isEmpty()) {
        var info = shell.sourceCodeAnalysis().analyzeCompletion(rest);
        boolean complete = info.completeness().isComplete();
        String source = complete ? info.source() : rest;
        rest = complete ? info.remaining() : "";
        for (SnippetEvent event : shell.eval(source)) {
          record(shell, event, values, errors);
        }
      }
      return null;
    }

    /**
     * Files one snippet event: a rejected snippet's diagnostics and a thrown exception go to {@code
     * errors}, and an expression's value (not a declaration's) is appended to {@code values}.
     */
    private static void record(
        JShell shell, SnippetEvent event, StringBuilder values, List<String> errors) {
      Snippet snippet = event.snippet();
      if (event.status() == Snippet.Status.REJECTED) {
        shell
            .diagnostics(snippet)
            .forEach(d ->
                errors.add(
                    "compile error in `"
                        + snippet.source().strip()
                        + "`: "
                        + d.getMessage(Locale.ROOT)));
      } else if (event.exception() != null) {
        var ex = event.exception();
        String type =
            ex instanceof EvalException eval
                ? eval.getExceptionClassName()
                : ex.getClass().getName();
        errors.add("exception " + type + ": " + ex.getMessage());
      } else if (snippet != null
          && snippet.subKind() == Snippet.SubKind.TEMP_VAR_EXPRESSION_SUBKIND
          && event.value() != null) {
        values.append('\n').append(event.value());
      }
    }
  }

  private static String cap(String text) {
    return text.length() <= MAX_OUTPUT_CHARS
        ? text
        : PromptText.truncate(text, MAX_OUTPUT_CHARS)
            + "\n[output cut at "
            + MAX_OUTPUT_CHARS
            + " chars]";
  }

  /** A runner seam so tests of the loop needn't start JVMs. */
  interface Runner {
    RunResult run(String code) throws InterruptedException;
  }

  /** Told to the model when it wrote an answer before the result it depends on. */
  static final String EARLY_ANSWER_NOTE =
      "NOTE: the ANSWER: written before this result was ignored. If you are done, reply with"
          + " ANSWER: only.";

  private final Function<String, String> llm;
  private final Runner runner;

  CodeExecutionAgent(Function<String, String> llm, Runner runner) {
    this.llm = llm;
    this.runner = runner;
  }

  /**
   * Lets the model write and fix code until it answers, or {@link #MAX_ATTEMPTS} runs. A reply with
   * neither {@code ANSWER:} nor a {@code CODE:} block uses up a turn and is reported back to the
   * model.
   *
   * @return the answer and every attempt, or a note saying how many runs happened and no answer
   * @throws InterruptedException if the thread is interrupted while code runs
   */
  Result run(String task) throws InterruptedException {
    var attempts = new ArrayList<Attempt>();
    var history = new ArrayList<String>();
    var invented = new HashSet<String>();
    for (int step = 0; step <= MAX_ATTEMPTS; step++) {
      String reply = llm.apply(prompt(task, history));
      // The first label decides (but see below): an ANSWER: written after a CODE: block is
      // invented.
      String next = Replies.fromFirstLabel(reply, "CODE:", "ANSWER:");
      if (Replies.startsWith(next, "ANSWER:")) {
        Optional<String> answer = Replies.after(next, "ANSWER:");
        if (answer.isPresent()) {
          return new Result(answer.get(), true, List.copyOf(attempts));
        }
      }
      Optional<String> code =
          Replies.after(next, "CODE:")
              .map(block -> Replies.upToLabel(block, "ROWS:", "OUTPUT:", "ANSWER:"))
              .map(CodeExecutionAgent::unfence);
      // Code that already ran without an error, restated with an answer, is not an invented answer,
      // unless it is the very answer written before the code had run.
      Optional<String> late = Replies.after(next, "ANSWER:");
      if (late.isPresent()
          && !invented.contains(late.get())
          && attempts.stream()
              .anyMatch(a -> code.equals(Optional.of(a.code())) && a.result().ok())) {
        return new Result(late.get(), true, List.copyOf(attempts));
      }
      if (attempts.size() == MAX_ATTEMPTS) {
        break;
      }
      if (code.isEmpty() || code.get().isBlank()) {
        history.add("ERROR: reply had no CODE: block or ANSWER: line; try again");
        continue;
      }
      RunResult result = runner.run(code.get());
      attempts.add(new Attempt(code.get(), result));
      history.add("CODE:\n" + PromptText.escape(code.get()));
      history.add(feedback(result));
      if (late.isPresent()) {
        invented.add(late.get());
        history.add(EARLY_ANSWER_NOTE);
      }
    }
    return new Result(
        "(no answer after " + attempts.size() + " code runs)", false, List.copyOf(attempts));
  }

  /** The run's result as the model sees it: {@code OUTPUT:} or {@code ERROR:}, fenced. */
  static String feedback(RunResult result) {
    if (result.timedOut()) {
      return "ERROR: <result>the code ran longer than "
          + TIMEOUT.toSeconds()
          + " s and was stopped</result>";
    }
    if (!result.ok()) {
      return "ERROR: <result>\n"
          + PromptText.escape(cap(String.join("\n", result.errors())))
          + "\n</result>";
    }
    return "OUTPUT: <result>\n" + PromptText.escape(result.output()) + "\n</result>";
  }

  /** The code inside a Markdown fence, or the text itself when there is no fence. */
  static String unfence(String text) {
    var lines = text.lines().toList();
    int open = -1;
    for (int i = 0; i < lines.size(); i++) {
      if (FENCE.matcher(lines.get(i)).find()) {
        if (open < 0) {
          open = i;
        } else {
          return String.join("\n", lines.subList(open + 1, i));
        }
      }
    }
    return open < 0 ? text.strip() : String.join("\n", lines.subList(open + 1, lines.size()));
  }

  /**
   * The prompt for the next reply: the {@code CODE:}/{@code ANSWER:} protocol, the escaped task and
   * every earlier code block and its fenced result.
   */
  static String prompt(String task, List<String> history) {
    return String.format(
        Locale.ROOT,
        """
        You solve tasks by writing Java code that JShell runs. Print the numbers you need.
        Reply with either
        CODE:
        ```java
        <statements or expressions; no class or main method needed>
        ```
        or, once the output answers the task:
        ANSWER: <the answer>
        Task: <task>%s</task>
        So far:
        %s
        Your next reply:\
        """,
        PromptText.escape(task),
        history.isEmpty() ? "(nothing yet)" : String.join("\n", history));
  }

  private static final String BROKEN =
      """
      CODE:
      ```java
      long a = 0;
      long b = 1;
      int even = 0
      for (int i = 1; i <= 40; i++) { long next = a + b; a = b; b = next; if (a % 2 == 0) even++; }
      System.out.println("fib40=" + a + " even=" + even);
      ```\
      """;

  private static final String FIXED = BROKEN.replace("int even = 0\n", "int even = 0;\n");

  /**
   * Canned replies: code with a missing semicolon, then the corrected code once an error comes
   * back, then the answer once the output is in.
   */
  static ScriptedLlm placeholder() {
    return ScriptedLlm.create()
        .when(
            "OUTPUT: <result>",
            "ANSWER: The 40th Fibonacci number is 102334155, and 13 of the first 40 are even.")
        .when("ERROR: <result>", FIXED)
        .otherwise(BROKEN);
  }

  /** Runs the task and prints every attempt's code outcome, then the answer. */
  public static void main(String[] args) throws InterruptedException {
    String task = args.length > 0 ? String.join(" ", args) : DEFAULT_TASK;
    var agent =
        new CodeExecutionAgent(LlmProvider.resolve(placeholder()), new JshellRunner(TIMEOUT)::run);
    var result = agent.run(task);
    System.out.println("Task: " + task);
    int n = 1;
    for (var attempt : result.attempts()) {
      System.out.println();
      System.out.println("Attempt " + n++ + ":");
      System.out.println(attempt.code().indent(2).stripTrailing());
      System.out.println(feedback(attempt.result()));
    }
    System.out.println();
    System.out.println("Answer: " + result.answer());
  }
}
