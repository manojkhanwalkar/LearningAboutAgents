package com.learning.agents.chat;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.learning.agents.MainRunner;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ImageContent;
import dev.langchain4j.data.message.TextContent;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import java.io.ByteArrayInputStream;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;

class VisionAgentTest {

  @Test
  void chartIsValidPngOfTheExpectedSize() throws Exception {
    byte[] png = VisionAgent.drawChart(VisionAgent.TRUE_SALES);

    assertArrayEquals(
        new byte[] {(byte) 0x89, 'P', 'N', 'G'}, java.util.Arrays.copyOf(png, 4), "PNG magic");
    var image = ImageIO.read(new ByteArrayInputStream(png));
    assertEquals(VisionAgent.WIDTH, image.getWidth());
    assertEquals(VisionAgent.HEIGHT, image.getHeight());
  }

  @Test
  void comparisonFlagsTheMisreadValue() {
    var report = VisionAgent.run(VisionAgent.placeholder(), VisionAgent.TRUE_SALES);

    assertEquals(VisionAgent.drawChart(VisionAgent.TRUE_SALES).length, report.chartBytes());
    var wrong = report.comparisons().stream().filter(c -> c.error() != 0).toList();
    assertEquals(1, wrong.size());
    assertEquals("Q3", wrong.getFirst().quarter());
    assertEquals(-9.0, wrong.getFirst().error());
    assertEquals(2.25, report.meanAbsoluteError());
    assertEquals("Q4", report.growthTruth());
    assertEquals("Q4", report.growthAnswer());
  }

  @Test
  void malformedJsonGoesThroughTheRepairPath() {
    var prompts = new ArrayList<String>();
    VisionAgent.VisionLlm llm =
        (prompt, png) -> {
          prompts.add(prompt);
          if (prompt.equals(VisionAgent.GROWTH_PROMPT)) {
            return "Q2";
          }
          return prompts.size() == 1
              ? "Sure! Q1 is 120, Q2 is 145..."
              : "```json\n{\"Q1\": 120, \"Q2\": 145, \"Q3\": 98, \"Q4\": 170}\n```";
        };

    var report = VisionAgent.run(llm, VisionAgent.TRUE_SALES);

    assertEquals(2, report.attempts().size());
    assertTrue(prompts.get(1).contains("Your previous reply was invalid: not valid JSON"));
    assertEquals(0.0, report.meanAbsoluteError());
    assertEquals("Q2", report.growthAnswer(), "a wrong growth answer is reported, not fixed");
    assertEquals("WRONG", report.growthVerdict());
  }

  @Test
  void missingQuarterIsReportedNotIgnored() {
    var e =
        assertThrows(
            IllegalArgumentException.class,
            () -> VisionAgent.parse("{\"Q1\": 1, \"Q2\": \"two\", \"Q4\": 4}"));

    assertEquals("missing or non-numeric quarter(s): [Q2, Q3]", e.getMessage());
  }

  @Test
  void neverValidJsonLeavesNoReadingAfterMaxAttempts() {
    var report = VisionAgent.run((prompt, png) -> "[1, 2, 3, 4]", VisionAgent.TRUE_SALES);

    assertTrue(report.read().isEmpty());
    assertEquals(VisionAgent.MAX_ATTEMPTS, report.attempts().size());
    assertTrue(Double.isNaN(report.meanAbsoluteError()));
  }

  @Test
  void growthReplyWithPunctuationIsJudgedByTheQuarterItNames() {
    var values = "{\"Q1\": 120, \"Q2\": 145, \"Q3\": 98, \"Q4\": 170}";
    VisionAgent.VisionLlm llm =
        (prompt, png) -> prompt.equals(VisionAgent.GROWTH_PROMPT) ? "**Q4.**" : values;

    var report = VisionAgent.run(llm, VisionAgent.TRUE_SALES);

    assertEquals("**Q4.**", report.growthAnswer());
    assertEquals(java.util.Optional.of("Q4"), report.growthQuarter());
    assertEquals("correct", report.growthVerdict());
  }

  @Test
  void growthReplyNamingSeveralOrNoQuartersIsUnclear() {
    assertEquals(java.util.Optional.of("Q2"), VisionAgent.quarterIn("q2"));
    assertTrue(VisionAgent.quarterIn("Q4, because it grew more than Q3").isEmpty());
    assertTrue(VisionAgent.quarterIn("the last one").isEmpty());
    assertTrue(VisionAgent.quarterIn("Q44").isEmpty());

    VisionAgent.VisionLlm llm =
        (prompt, png) ->
            prompt.equals(VisionAgent.GROWTH_PROMPT)
                ? "Q4 over Q3"
                : "{\"Q1\": 120, \"Q2\": 145, \"Q3\": 98, \"Q4\": 170}";
    assertEquals("unclear reply", VisionAgent.run(llm, VisionAgent.TRUE_SALES).growthVerdict());
  }

  @Test
  void nonFiniteNumberIsReportedAsInvalid() {
    var e =
        assertThrows(
            IllegalArgumentException.class,
            () -> VisionAgent.parse("{\"Q1\": 1e400, \"Q2\": 2, \"Q3\": 3, \"Q4\": 4}"));

    assertEquals("missing or non-numeric quarter(s): [Q1]", e.getMessage());
  }

  @Test
  void largestGrowthUsesDifferencesBetweenQuarters() {
    assertEquals("Q4", VisionAgent.largestGrowth(VisionAgent.TRUE_SALES));
    assertEquals("Q2", VisionAgent.largestGrowth(Map.of("Q1", 1, "Q2", 50, "Q3", 60, "Q4", 70)));
  }

  @Test
  void ollamaAdapterSendsTextAndImageInOneMessage() {
    var sent = new ArrayList<UserMessage>();
    ChatModel model =
        new ChatModel() {
          @Override
          public ChatResponse doChat(ChatRequest request) {
            sent.add((UserMessage) request.messages().getFirst());
            return ChatResponse.builder().aiMessage(AiMessage.from("{}")).build();
          }
        };
    byte[] png = {1, 2, 3};

    String reply = VisionAgent.ollama(model).ask("look", png);

    assertEquals("{}", reply);
    var contents = sent.getFirst().contents();
    assertEquals("look", ((TextContent) contents.get(0)).text());
    var image = ((ImageContent) contents.get(1)).image();
    assertEquals(Base64.getEncoder().encodeToString(png), image.base64Data());
    assertEquals("image/png", image.mimeType());
  }

  @Test
  void mainPrintsErrorsAndGrowthCheck() throws Exception {
    String out = MainRunner.run(VisionAgent::main);

    assertTrue(out.contains("Q3         98     89.0    -9.0  <- misread"));
    assertTrue(out.contains("Mean absolute error: 2.25"));
    assertTrue(out.contains("Largest growth: model says Q4, truth is Q4 (correct)"));
    assertFalse(out.contains("never gave valid JSON"));
    assertTrue(List.of(out.split("\n")).size() > 5);
  }
}
