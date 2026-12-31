package com.learning.agents.graph;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.bsc.langgraph4j.GraphInput;
import org.bsc.langgraph4j.RunnableConfig;
import org.junit.jupiter.api.Test;

/** Exercises the graph wiring with a fake LLM, so no Ollama server is needed. */
class WriterReviewerGraphTest {

  @Test
  void stopsWhenReviewerApproves() throws Exception {
    WriterState result =
        WriterReviewerGraph.build(
                prompt -> prompt.contains("strict editor") ? "APPROVED" : "a draft")
            .invoke(
                GraphInput.args(Map.of(WriterState.TOPIC, "testing")),
                RunnableConfig.builder().build())
            .orElseThrow();

    assertEquals(1, result.revisions());
    assertEquals("a draft", result.draft().orElseThrow());
    assertEquals(2, result.log().size());
  }

  @Test
  void stopsAtRevisionLimitWhenNeverApproved() throws Exception {
    AtomicInteger writerCalls = new AtomicInteger();
    WriterState result =
        WriterReviewerGraph.build(
                prompt -> {
                  if (prompt.contains("strict editor")) {
                    return "Needs more detail.";
                  }
                  return "draft " + writerCalls.incrementAndGet();
                })
            .invoke(
                GraphInput.args(Map.of(WriterState.TOPIC, "testing")),
                RunnableConfig.builder().build())
            .orElseThrow();

    assertEquals(WriterReviewerGraph.MAX_REVISIONS, result.revisions());
    assertEquals("draft " + WriterReviewerGraph.MAX_REVISIONS, result.draft().orElseThrow());
    // writer, reviewer, writer, reviewer: the repeated feedback line is logged both times.
    assertEquals(2 * WriterReviewerGraph.MAX_REVISIONS, result.log().size());
    assertEquals("reviewer: Needs more detail.", result.log().getLast());
  }

  @Test
  void onlyPlainApprovalEndsTheLoop() {
    for (String feedback :
        new String[] {
          "APPROVED",
          "APPROVED.",
          "**APPROVED**\nNice work",
          "APPROVED. The paragraph is clear and accurate.",
          "**APPROVED!** Good."
        }) {
      assertTrue(WriterReviewerGraph.isDone(reviewed(feedback)), feedback);
    }
    for (String feedback :
        new String[] {
          "Approved with changes: fix the date",
          "NOT APPROVED",
          "APPROVED. But fix the date.",
          "Approved, once the date is fixed."
        }) {
      assertFalse(WriterReviewerGraph.isDone(reviewed(feedback)), feedback);
    }
  }

  private static WriterState reviewed(String feedback) {
    return new WriterState(Map.of(WriterState.FEEDBACK, feedback));
  }
}
