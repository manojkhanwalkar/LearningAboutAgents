package com.learning.agents.chat;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.learning.agents.OllamaConfig;
import com.learning.agents.llm.LlmProvider;
import dev.langchain4j.data.message.ImageContent;
import dev.langchain4j.data.message.TextContent;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.ChatModel;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import javax.imageio.ImageIO;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Vision: send an image with the prompt and check what the model reads from it against the truth.
 * The sample draws its own bar chart, so it knows the right numbers and can measure how far off the
 * model is, value by value.
 *
 * <pre>
 *   true values -> draw PNG chart -> vision model ("values as JSON") -> parse, repair if needed
 *                                                                      -> compare with the truth
 *               -> vision model ("which quarter grew most?")          -> check against the truth
 * </pre>
 */
public class VisionAgent {

  /** A model that answers a text prompt about one PNG image. */
  @FunctionalInterface
  public interface VisionLlm {
    /** Returns the model's reply to {@code prompt} about the image {@code png}. */
    String ask(String prompt, byte[] png);
  }

  static final int WIDTH = 480;
  static final int HEIGHT = 320;
  static final int MAX_ATTEMPTS = 3;
  static final List<String> QUARTERS = List.of("Q1", "Q2", "Q3", "Q4");

  private static final Logger log = LoggerFactory.getLogger(VisionAgent.class);

  /** A quarter label as a whole word, so "Q4.", "**Q4**" and "q4" all count. */
  private static final Pattern QUARTER =
      Pattern.compile("\\bQ([1-4])\\b", Pattern.CASE_INSENSITIVE);

  /** Quarterly sales in thousands of euros: the truth the model's reading is scored against. */
  static final Map<String, Integer> TRUE_SALES = values(120, 145, 98, 170);

  /** Strict on types, like chapter 10: "145" or 145.5 are errors to repair, not silent guesses. */
  private static final ObjectMapper JSON =
      JsonMapper.builder().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();

  static final String VALUES_PROMPT =
      """
      The image is a bar chart of quarterly sales in thousands of euros.
      Read the value of each bar. Reply with JSON only, exactly:
      {"Q1": number, "Q2": number, "Q3": number, "Q4": number}\
      """;

  static final String GROWTH_PROMPT =
      """
      The image is a bar chart of quarterly sales. Which quarter had the largest increase over the
      quarter before it? Reply with Q2, Q3 or Q4 only.\
      """;

  /**
   * One quarter's reading against the truth.
   *
   * @param error {@code read - truth}: negative when the model read the bar too low
   */
  record Comparison(String quarter, int truth, double read, double error) {}

  /**
   * The readings, how they compare, and the growth question's result.
   *
   * @param read the parsed values, empty when no attempt gave valid JSON
   * @param attempts every raw reply to the values prompt, in order
   * @param comparisons one per quarter when {@code read} is present, otherwise none
   * @param chartBytes the size of the PNG sent to the model
   * @param growthAnswer the model's raw reply to the growth question, stripped
   * @param growthQuarter the one quarter label that reply names, empty when it names none or
   *     several
   * @param growthTruth the quarter with the largest increase in the true values
   */
  record Report(
      Optional<Map<String, Double>> read,
      List<String> attempts,
      List<Comparison> comparisons,
      int chartBytes,
      String growthAnswer,
      Optional<String> growthQuarter,
      String growthTruth) {

    /** Mean absolute error over the quarters read, or NaN when nothing parsed. */
    double meanAbsoluteError() {
      return comparisons.stream()
          .mapToDouble(c -> Math.abs(c.error()))
          .average()
          .orElse(Double.NaN);
    }

    /** "correct" or "WRONG" for the quarter the growth reply names, "unclear reply" without one. */
    String growthVerdict() {
      return growthQuarter
          .map(q -> q.equals(growthTruth) ? "correct" : "WRONG")
          .orElse("unclear reply");
    }
  }

  private VisionAgent() {}

  private static Map<String, Integer> values(int q1, int q2, int q3, int q4) {
    var m = new LinkedHashMap<String, Integer>();
    m.put("Q1", q1);
    m.put("Q2", q2);
    m.put("Q3", q3);
    m.put("Q4", q4);
    return m;
  }

  /**
   * Draws a labelled bar chart of {@code sales}, in map order with bars scaled to the largest
   * value, and encodes it as PNG bytes. Sets {@code java.awt.headless} so no display is needed.
   */
  static byte[] drawChart(Map<String, Integer> sales) {
    System.setProperty("java.awt.headless", "true");
    var image = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_INT_RGB);
    var g = image.createGraphics();
    try {
      g.setRenderingHint(
          RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
      g.setColor(Color.WHITE);
      g.fillRect(0, 0, WIDTH, HEIGHT);
      g.setColor(Color.BLACK);
      g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 16));
      g.drawString("Sales by quarter (k EUR)", 20, 28);
      int baseline = HEIGHT - 40;
      g.setStroke(new BasicStroke(2));
      g.drawLine(40, baseline, WIDTH - 20, baseline);
      int max = sales.values().stream().mapToInt(Integer::intValue).max().orElse(1);
      int slot = (WIDTH - 60) / sales.size();
      int i = 0;
      g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 14));
      for (var e : sales.entrySet()) {
        int barHeight = (int) Math.round((baseline - 60) * e.getValue() / (double) max);
        int x = 50 + i * slot;
        g.setColor(new Color(0x3B6EA8));
        g.fillRect(x, baseline - barHeight, slot - 30, barHeight);
        g.setColor(Color.BLACK);
        g.drawString(String.valueOf(e.getValue()), x + 8, baseline - barHeight - 6);
        g.drawString(e.getKey(), x + 12, baseline + 20);
        i++;
      }
    } finally {
      g.dispose();
    }
    var out = new ByteArrayOutputStream();
    try {
      ImageIO.write(image, "png", out);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    return out.toByteArray();
  }

  /**
   * Parses {@code {"Q1": n, ...}}; every quarter must be present and a finite number. Text around
   * the outermost braces (prose, a code fence) is ignored; extra keys are ignored.
   *
   * @throws IllegalArgumentException with a message to send back to the model
   */
  static Map<String, Double> parse(String reply) {
    int start = reply.indexOf('{');
    int end = reply.lastIndexOf('}');
    String json = start >= 0 && end > start ? reply.substring(start, end + 1) : reply.strip();
    JsonNode node;
    try {
      node = JSON.readTree(json);
    } catch (JsonProcessingException e) {
      throw new IllegalArgumentException("not valid JSON (" + e.getOriginalMessage() + ")");
    }
    if (node == null || !node.isObject()) {
      throw new IllegalArgumentException("expected a JSON object");
    }
    var read = new LinkedHashMap<String, Double>();
    var missing = new ArrayList<String>();
    for (String q : QUARTERS) {
      JsonNode v = node.get(q);
      if (v == null || !v.isNumber() || !Double.isFinite(v.asDouble())) {
        missing.add(q);
      } else {
        read.put(q, v.asDouble());
      }
    }
    if (!missing.isEmpty()) {
      throw new IllegalArgumentException("missing or non-numeric quarter(s): " + missing);
    }
    return read;
  }

  /**
   * The one quarter label a free-text reply names, or empty when it names none or several. Models
   * add punctuation and markdown ("Q4.", "**Q4**") even when told to reply with the label only.
   */
  static Optional<String> quarterIn(String reply) {
    var found = QUARTER.matcher(reply).results().map(m -> "Q" + m.group(1)).distinct().toList();
    return found.size() == 1 ? Optional.of(found.getFirst()) : Optional.empty();
  }

  /** The quarter with the largest increase over the one before it. */
  static String largestGrowth(Map<String, ? extends Number> sales) {
    String best = QUARTERS.get(1);
    double bestGrowth = Double.NEGATIVE_INFINITY;
    for (int i = 1; i < QUARTERS.size(); i++) {
      double growth =
          sales.get(QUARTERS.get(i)).doubleValue() - sales.get(QUARTERS.get(i - 1)).doubleValue();
      if (growth > bestGrowth) {
        bestGrowth = growth;
        best = QUARTERS.get(i);
      }
    }
    return best;
  }

  /**
   * Asks for the values, compares them with {@code truth}, then asks the growth question. Invalid
   * JSON is sent back with the parse error, up to {@link #MAX_ATTEMPTS} values prompts in all.
   * {@code truth} must hold exactly the {@link #QUARTERS}.
   */
  static Report run(VisionLlm llm, Map<String, Integer> truth) {
    byte[] png = drawChart(truth);
    var attempts = new ArrayList<String>();
    Optional<Map<String, Double>> read = Optional.empty();
    String prompt = VALUES_PROMPT;
    for (int i = 0; i < MAX_ATTEMPTS && read.isEmpty(); i++) {
      String reply = llm.ask(prompt, png);
      attempts.add(reply);
      try {
        read = Optional.of(parse(reply));
      } catch (IllegalArgumentException e) {
        prompt =
            VALUES_PROMPT
                + "\nYour previous reply was invalid: "
                + e.getMessage()
                + "\nReply again with only the corrected JSON object.";
      }
    }
    var comparisons = new ArrayList<Comparison>();
    read.ifPresent(r ->
        truth.forEach((q, v) -> comparisons.add(new Comparison(q, v, r.get(q), r.get(q) - v))));
    String growth = llm.ask(GROWTH_PROMPT, png).strip();
    return new Report(
        read, attempts, comparisons, png.length, growth, quarterIn(growth), largestGrowth(truth));
  }

  /** The Ollama vision model, sending the prompt and the image (base64 PNG) in one user message. */
  static VisionLlm ollama(ChatModel model) {
    return (prompt, png) ->
        model
            .chat(
                UserMessage.from(
                    TextContent.from(prompt),
                    ImageContent.from(Base64.getEncoder().encodeToString(png), "image/png")))
            .aiMessage()
            .text();
  }

  /**
   * A placeholder that "reads" the chart with one value off (Q3 as 89, not 98), so the comparison
   * has something to show, and answers the growth question.
   */
  static VisionLlm placeholder() {
    return (prompt, png) ->
        prompt.startsWith(VALUES_PROMPT)
            ? "{\"Q1\": 120, \"Q2\": 145, \"Q3\": 89, \"Q4\": 170}"
            : "Q4";
  }

  /** Runs the sample and prints the per-quarter error, the mean error and the growth check. */
  public static void main(String[] args) {
    var llm =
        LlmProvider.resolveBackend(
            placeholder(),
            () -> {
              log.info("Vision model: {}", OllamaConfig.visionModelName());
              return ollama(OllamaConfig.visionModel());
            });
    var report = run(llm, TRUE_SALES);

    System.out.printf(
        Locale.ROOT,
        "Chart: %dx%d PNG, %d bytes, true values %s%n",
        WIDTH,
        HEIGHT,
        report.chartBytes(),
        TRUE_SALES);
    if (report.read().isEmpty()) {
      System.out.println("The model never gave valid JSON: " + report.attempts());
      return;
    }
    System.out.println("quarter  true   read    error");
    for (var c : report.comparisons()) {
      System.out.printf(
          Locale.ROOT,
          "%-7s  %4d   %6.1f  %+6.1f%s%n",
          c.quarter(),
          c.truth(),
          c.read(),
          c.error(),
          c.error() == 0 ? "" : "  <- misread");
    }
    System.out.printf(Locale.ROOT, "Mean absolute error: %.2f%n", report.meanAbsoluteError());
    System.out.printf(
        Locale.ROOT,
        "Largest growth: model says %s, truth is %s (%s)%n",
        report.growthQuarter().orElse("no single quarter"),
        report.growthTruth(),
        report.growthVerdict());
  }
}
