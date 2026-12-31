package com.learning.agents.graph;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.learning.agents.MainRunner;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.io.Reader;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.bsc.langgraph4j.GraphInput;
import org.bsc.langgraph4j.RunnableConfig;
import org.junit.jupiter.api.Test;

class HumanApprovalGraphTest {

  @Test
  void pausesBeforeReviewAndDoesNotActOnItsOwn() throws Exception {
    var llmCalls = new AtomicInteger();
    var graph =
        HumanApprovalGraph.build(prompt -> {
          llmCalls.incrementAndGet();
          return "ACTION: delete the logs";
        });
    var config = RunnableConfig.builder().threadId("t1").build();

    ApprovalState paused =
        graph
            .invoke(GraphInput.args(Map.of(ApprovalState.REQUEST, "clean up")), config)
            .orElseThrow();

    assertEquals("ACTION: delete the logs", paused.proposal());
    assertTrue(paused.result().isEmpty());
    assertEquals(HumanApprovalGraph.REVIEW_NODE, graph.getState(config).nextNodeId());
    assertEquals(1, llmCalls.get());
  }

  @Test
  void approvedActionIsExecutedAfterResume() throws Exception {
    ApprovalState result =
        HumanApprovalGraph.run(HumanApprovalGraph.placeholder(), "fix staging", proposal -> true);

    assertTrue(result.approved());
    // The result comes from the action code, not from the model claiming success.
    assertEquals(
        "Executed (simulated): Restart the staging web server (web-staging-1).",
        result.result().orElseThrow());
  }

  @Test
  void rejectedActionIsCancelled() throws Exception {
    ApprovalState result =
        HumanApprovalGraph.run(HumanApprovalGraph.placeholder(), "fix staging", proposal -> false);

    assertFalse(result.approved());
    assertTrue(result.result().orElseThrow().startsWith("Cancelled by reviewer"));
  }

  @Test
  void consoleReviewerOnlyAcceptsExplicitYes() {
    assertTrue(HumanApprovalGraph.consoleReviewer(reader(" YES \n")).test("p"));
    assertFalse(HumanApprovalGraph.consoleReviewer(reader("sure\n")).test("p"));
    assertFalse(HumanApprovalGraph.consoleReviewer(reader("")).test("p"));
    assertFalse(HumanApprovalGraph.consoleReviewer(new BufferedReader(failingReader())).test("p"));
  }

  @Test
  void mainExecutesOnYesAndCancelsOnEndOfInput() throws Exception {
    assertTrue(
        MainRunner.runWithInput(HumanApprovalGraph::main, "y\n").contains("Executed (simulated)"));
    assertTrue(
        MainRunner.runWithInput(HumanApprovalGraph::main, "").contains("Cancelled by reviewer"));
  }

  private static BufferedReader reader(String text) {
    return new BufferedReader(new StringReader(text));
  }

  private static Reader failingReader() {
    return new Reader() {
      @Override
      public int read(char[] buffer, int off, int len) throws IOException {
        throw new IOException("closed");
      }

      @Override
      public void close() {}
    };
  }

  @Test
  void theReviewerSeesNoEscapesAndNoCutProposal() {
    String esc = Character.toString(27);
    String shown =
        printed("ACTION: wipe the disk" + esc + "[2K\rThe agent wants to: restart", true);

    assertFalse(shown.contains(esc), shown);
    assertFalse(shown.contains("\r"), shown);
    String tooLong = "ACTION: " + "x".repeat(HumanApprovalGraph.MAX_PROPOSAL_CHARS);
    assertTrue(printed(tooLong, false).startsWith("Rejected:"));
  }

  @Test
  void replyThatIsNotOneActionLineNeverReachesTheReviewer() throws Exception {
    for (String reply :
        new String[] {"", "ACTION:", "restart it", "ACTION: restart\nACTION: wipe"}) {
      var asked = new AtomicInteger();

      ApprovalState result =
          HumanApprovalGraph.run(
              prompt -> reply,
              "fix",
              proposal -> {
                asked.incrementAndGet();
                return true;
              });

      assertEquals(0, asked.get(), reply);
      assertEquals(HumanApprovalGraph.NO_PROPOSAL, result.result().orElseThrow(), reply);
    }
  }

  @Test
  void decoratedActionLineReachesTheReviewerNormalised() throws Exception {
    for (String reply :
        new String[] {
          "**ACTION:** restart staging",
          "Action: restart staging",
          "Sure, here is my proposal:\nACTION: restart staging",
          "```\nACTION: restart staging\n```"
        }) {
      var seen = new StringBuilder();

      ApprovalState result =
          HumanApprovalGraph.run(
              prompt -> reply,
              "fix",
              proposal -> {
                seen.append(proposal);
                return true;
              });

      assertEquals("ACTION: restart staging", seen.toString(), reply);
      assertEquals(
          "Executed (simulated): restart staging", result.result().orElseThrow(), reply);
    }
  }

  private static String printed(String proposal, boolean expected) {
    var original = System.out;
    var buffer = new ByteArrayOutputStream();
    try (var out = new PrintStream(buffer, true, StandardCharsets.UTF_8)) {
      System.setOut(out);
      assertEquals(expected, HumanApprovalGraph.consoleReviewer(reader("y\n")).test(proposal));
    } finally {
      System.setOut(original);
    }
    return buffer.toString(StandardCharsets.UTF_8);
  }
}
