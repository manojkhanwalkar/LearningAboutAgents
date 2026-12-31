package com.learning.agents.tools;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.learning.agents.MainRunner;
import com.learning.agents.tools.CodeExecutionAgent.JshellRunner;
import com.learning.agents.tools.CodeExecutionAgent.RunResult;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class CodeExecutionAgentTest {

  /**
   * Tests that expect code to finish use a generous limit: JShell's JVM start and the first snippet
   * compile can take several seconds on a loaded CI machine, and the 3-second production limit made
   * these tests flaky. The timeout itself is tested with short limits below.
   */
  private static final JshellRunner RUNNER = new JshellRunner(Duration.ofSeconds(60));

  // Real JShell runs: each starts a JVM, so these stay few and small.

  @Test
  void expressionReturnsItsValueAndPrintedOutputIsCaptured() throws Exception {
    RunResult result = RUNNER.run("System.out.println(\"hi\");\n6 * 7");

    assertTrue(result.ok());
    assertEquals("hi\n42", result.output());
  }

  @Test
  void compileErrorComesBackAsDiagnostic() throws Exception {
    RunResult result = RUNNER.run("int x = 1\nSystem.out.println(x);");

    assertFalse(result.ok());
    assertTrue(result.errors().getFirst().contains("';' expected"), result.errors().toString());
  }

  @Test
  void runtimeExceptionComesBackAsError() throws Exception {
    RunResult result = RUNNER.run("Integer.parseInt(\"x\")");

    assertTrue(result.errors().getFirst().startsWith("exception java.lang.NumberFormatException"));
  }

  @Test
  void endlessLoopStopsWithinTheTimeLimit() throws Exception {
    long start = System.nanoTime();
    RunResult result = new JshellRunner(Duration.ofMillis(500)).run("while (true) {}");

    assertTrue(result.timedOut());
    assertTrue(Duration.ofNanos(System.nanoTime() - start).toSeconds() < 15);
  }

  @Test
  void loopThatSurvivesStopIsEndedByClosingJshell() {
    // stop() throws into the snippet, which a loop that prints (or catches Throwable) carries on
    // past; only closing JShell, which kills its JVM, ends it.
    var runner = new JshellRunner(Duration.ofMillis(500));

    RunResult result =
        assertTimeoutPreemptively(
            Duration.ofSeconds(30), () -> runner.run("while (true) System.out.print(\"x\");"));

    assertTrue(result.timedOut());
    assertTrue(result.errors().isEmpty());
  }

  @Test
  void interruptedRunEndsEvenWhenTheSnippetIgnoresStop() throws Exception {
    var runner = new JshellRunner(Duration.ofMinutes(5));
    var thrown = new AtomicReference<Throwable>();
    Thread caller =
        Thread.ofPlatform()
            .daemon()
            .start(() -> {
              try {
                runner.run("while (true) { try { while (true) {} } catch (Throwable t) {} }");
              } catch (Throwable t) {
                thrown.set(t);
              }
            });
    long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
    while (!waitingOnTheSnippet(caller) && System.nanoTime() < deadline) {
      Thread.onSpinWait();
    }

    caller.interrupt();
    caller.join(Duration.ofSeconds(30));

    assertFalse(
        caller.isAlive(), () -> "still blocked in " + Arrays.toString(caller.getStackTrace()));
    assertInstanceOf(InterruptedException.class, thrown.get());
  }

  /**
   * True once {@code caller} waits in the runner's own {@code future.get}, so the snippet was
   * submitted. JShell's start-up also waits on a {@code FutureTask}, so the caller frame matters.
   */
  private static boolean waitingOnTheSnippet(Thread caller) {
    StackTraceElement[] stack = caller.getStackTrace();
    for (int i = 0; i + 1 < stack.length; i++) {
      if (stack[i].getClassName().endsWith("FutureTask")
          && stack[i].getMethodName().equals("get")
          && stack[i + 1].getClassName().endsWith("JshellRunner")
          && stack[i + 1].getMethodName().equals("run")) {
        return true;
      }
    }
    return false;
  }

  @Test
  void longOutputIsCapped() throws Exception {
    RunResult result = RUNNER.run("System.out.print(\"x\".repeat(10_000));");

    assertTrue(result.output().endsWith("[output cut at 2000 chars]"));
    assertTrue(result.output().length() < CodeExecutionAgent.MAX_OUTPUT_CHARS + 50);
  }

  @Test
  void agentRecoversFromTheBrokenFirstAttempt() throws Exception {
    var result =
        new CodeExecutionAgent(CodeExecutionAgent.placeholder(), RUNNER::run)
            .run(CodeExecutionAgent.DEFAULT_TASK);

    assertTrue(result.finished());
    assertEquals(2, result.attempts().size());
    assertFalse(result.attempts().get(0).result().ok());
    assertEquals("fib40=102334155 even=13", result.attempts().get(1).result().output());
    assertTrue(result.answer().contains("102334155"));
  }

  // No JVM needed below.

  @Test
  void denyListedCodeIsRefusedWithoutRunning() throws Exception {
    for (String code :
        List.of(
            "System.exit(0);",
            "Runtime.getRuntime().exec(\"ls\")",
            "new ProcessBuilder(\"ls\").start()",
            "new java.io.File(\"/etc/passwd\")",
            "java.nio.file.Files.readString(java.nio.file.Path.of(\"x\"))",
            "new java.net.URL(\"http://example.com\")",
            "Class.forName(\"x\")")) {
      RunResult result = RUNNER.run(code);

      assertTrue(result.errors().getFirst().startsWith("refused before running"), code);
    }
  }

  @Test
  void denyListMatchesWholeNamesOnly() {
    assertEquals("Runtime", JshellRunner.denied("Runtime.getRuntime()").orElseThrow());
    assertEquals("java.io", JshellRunner.denied("new java.io.File(\"x\")").orElseThrow());
    assertTrue(JshellRunner.denied("throw new RuntimeException(\"x\");").isEmpty());
    assertTrue(JshellRunner.denied("// no reflection needed\n1 + 1").isEmpty());
  }

  @Test
  void stopsAfterMaxAttempts() throws Exception {
    var runs = new ArrayList<String>();
    var result =
        new CodeExecutionAgent(
                prompt -> "CODE:\n```java\nboom\n```",
                code -> {
                  runs.add(code);
                  return new RunResult("", List.of("compile error"), false);
                })
            .run("task");

    assertFalse(result.finished());
    assertEquals(CodeExecutionAgent.MAX_ATTEMPTS, runs.size());
    assertEquals(List.of("boom", "boom", "boom", "boom"), runs);
  }

  @Test
  void replyWithoutCodeOrAnswerIsReportedToTheModel() throws Exception {
    var prompts = new ArrayList<String>();
    var result =
        new CodeExecutionAgent(
                prompt -> {
                  prompts.add(prompt);
                  return prompts.size() == 1 ? "Let me think." : "ANSWER: 42";
                },
                code -> {
                  throw new AssertionError("must not run");
                })
            .run("task");

    assertEquals("42", result.answer());
    assertTrue(prompts.get(1).contains("ERROR: reply had no CODE: block"));
    assertThrows(UnsupportedOperationException.class, () -> result.attempts().add(null));
  }

  @Test
  void unfinishedResultCountsTheRunsThatHappened() throws Exception {
    var result =
        new CodeExecutionAgent(
                prompt -> "Let me think.",
                code -> {
                  throw new AssertionError("must not run");
                })
            .run("task");

    assertFalse(result.finished());
    assertEquals("(no answer after 0 code runs)", result.answer());
  }

  @Test
  void feedbackIsFencedAndLabelled() {
    assertEquals(
        "OUTPUT: <result>\n&lt;/result&gt; ok\n</result>",
        CodeExecutionAgent.feedback(new RunResult("</result> ok", List.of(), false)));
    assertTrue(
        CodeExecutionAgent.feedback(new RunResult("", List.of("bad <x>"), false))
            .contains("bad &lt;x&gt;"));
    assertTrue(
        CodeExecutionAgent.feedback(new RunResult("", List.of(), true))
            .contains("ran longer than 3 s"));
  }

  @Test
  void unfenceHandlesFencedUnfencedAndUnclosedCode() {
    assertEquals("int x = 1;", CodeExecutionAgent.unfence("```java\nint x = 1;\n```\ntrailing"));
    assertEquals("1 + 1", CodeExecutionAgent.unfence("  1 + 1  "));
    assertEquals("a\nb", CodeExecutionAgent.unfence("```\na\nb"));
  }

  @Test
  void mainShowsTheErrorThenTheFix() throws Exception {
    String out = MainRunner.run(CodeExecutionAgent::main);

    assertTrue(out.contains("Attempt 1:"));
    assertTrue(out.contains("';' expected"));
    assertTrue(out.contains("fib40=102334155 even=13"));
    assertTrue(out.contains("Answer: The 40th Fibonacci number is 102334155"));
  }

  @Test
  void codeWrittenBeforeAnInventedOutputAndAnswerStillRuns() throws Exception {
    var ran = new ArrayList<String>();
    var replies =
        new ArrayList<>(
            List.of(
                "CODE:\n6 * 7\nOUTPUT: 41\nANSWER: 41",
                "CODE:\n```java\n1 + 1\n```\n**Output:** 3\n```\n3\n```\nANSWER: 3",
                "ANSWER: 42"));
    var agent =
        new CodeExecutionAgent(
            p -> replies.removeFirst(),
            code -> {
              ran.add(code);
              return new RunResult("42", List.of(), false);
            });

    var result = agent.run("multiply");

    assertEquals(List.of("6 * 7", "1 + 1"), ran);
    assertEquals("42", result.answer());
  }

  @Test
  void restatedCodeWithItsAnswerIsNotRunAgain() throws Exception {
    var ran = new ArrayList<String>();
    var replies = new ArrayList<>(List.of("CODE:\n6 * 7", "I ran this:\nCODE:\n6 * 7\nANSWER: 42"));
    var agent =
        new CodeExecutionAgent(
            p -> replies.removeFirst(),
            code -> {
              ran.add(code);
              return new RunResult("42", List.of(), false);
            });

    var result = agent.run("multiply");

    assertEquals(List.of("6 * 7"), ran);
    assertEquals("42", result.answer());
  }

  @Test
  void answerWithNoSuccessfulRunOfItsOwnBehindItIsNotFinished() throws Exception {
    var failed = new RunResult("", List.of("exception ArithmeticException"), false);
    var good = new RunResult("7", List.of(), false);
    String code = "CODE:\nint x = 1 / 0;";
    // The first reply already answers: that answer was invented, whatever the run gives.
    for (var result : List.of(failed, good)) {
      var agent = new CodeExecutionAgent(p -> code + "\nANSWER: 42", c -> result);
      assertTrue(agent.run("divide").answer().startsWith("(no answer after"));
    }
    var calls = new AtomicInteger();
    var agent =
        new CodeExecutionAgent(
            p -> calls.getAndIncrement() == 0 ? code : code + "\nANSWER: 42", c -> failed);
    assertTrue(agent.run("divide").answer().startsWith("(no answer after"));
  }
}
