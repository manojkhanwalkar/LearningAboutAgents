package com.learning.agents.privacy;

import com.learning.agents.llm.ScriptedLlm;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The labelled sentences behind chapter 115's precision and recall, and the arithmetic. A detection
 * counts as correct when its type and its exact text equal a label; a detection with no label is a
 * false alarm for its type, and a label with no detection is a miss. The sentences are fictional.
 */
public final class PiiEvaluation {

  /** One expected value in a sentence. */
  public record Label(PiiRedaction.Type type, String text) {}

  /** A sentence with the values a perfect detector would find. */
  public record Sentence(String text, List<Label> labels) {}

  /**
   * Counts for one type.
   *
   * @param type the type
   * @param truePositives correct detections
   * @param falseAlarms detections with no matching label
   * @param misses labels with no matching detection
   */
  public record Score(PiiRedaction.Type type, int truePositives, int falseAlarms, int misses) {

    /** Correct detections over all detections; 0 when nothing was detected. */
    public double precision() {
      return ratio(truePositives, truePositives + falseAlarms);
    }

    /** Correct detections over all labels; 0 when there were no labels. */
    public double recall() {
      return ratio(truePositives, truePositives + misses);
    }
  }

  /**
   * The outcome of a run.
   *
   * @param scores per type
   * @param missed one line per miss
   * @param falseAlarmLines one line per false alarm
   */
  public record Result(
      Map<PiiRedaction.Type, Score> scores, List<String> missed, List<String> falseAlarmLines) {}

  /** The text used by {@code PiiRedaction.main}. */
  public static final String DEMO_TEXT =
      "Hi, I am Priya Raman. My email is priya.raman@fernhill.example and card 4111 1111 1111 1111"
          + " was charged twice. I live at 14 Elm Street, Leeds.";

  /** The 30 labelled sentences. */
  public static final List<Sentence> SENTENCES =
      List.of(
          sentence(
              "Please email maria.keller@fernhill.example about the refund.",
              "EMAIL=maria.keller@fernhill.example"),
          sentence(
              "Write to dev_ops+alerts@mail.fernhill.example or support@fernhill.example.",
              "EMAIL=dev_ops+alerts@mail.fernhill.example",
              "EMAIL=support@fernhill.example"),
          sentence("My login is j.doe@example.org and it fails.", "EMAIL=j.doe@example.org"),
          sentence("The alias a@b is not a real address."),
          sentence("Call me on +44 20 7946 0958 after five.", "PHONE=+44 20 7946 0958"),
          sentence("My mobile is 555-010-4477 if you need it.", "PHONE=555-010-4477"),
          sentence("The desk number is 020 7946 0321.", "PHONE=020 7946 0321"),
          sentence("Order 12345678 shipped on 2026-03-02."),
          sentence("Charge card 4111 1111 1111 1111 please.", "CARD=4111 1111 1111 1111"),
          sentence("The amex 378282246310005 is on file.", "CARD=378282246310005"),
          sentence("The number 4111 1111 1111 1112 was mistyped."),
          sentence("Pay with 5500-0000-0000-0004 this time.", "CARD=5500-0000-0000-0004"),
          sentence(
              "Refund to DE89 3704 0044 0532 0130 00 today.", "IBAN=DE89 3704 0044 0532 0130 00"),
          sentence("Account gb82west12345698765432 is closed.", "IBAN=gb82west12345698765432"),
          sentence(
              "Send it to FR1420041010050500013M02606 please.", "IBAN=FR1420041010050500013M02606"),
          sentence("Reference DE89 1234 is an internal code."),
          sentence("My NI number is AB 12 34 56 C.", "NATIONAL_ID=AB 12 34 56 C"),
          sentence("NINO JG103759A was entered twice.", "NATIONAL_ID=JG103759A"),
          sentence("Part code BG123456A is a product."),
          sentence("Ask Priya Raman to approve the refund.", "PERSON=Priya Raman"),
          sentence("Hello, this is Tomas Berg from the Lyon office.", "PERSON=Tomas Berg"),
          sentence("Thanks for the help, Amara.", "PERSON=Amara"),
          sentence("Please tell Wei Ling Soo that I called.", "PERSON=Wei Ling Soo"),
          sentence("Ask Mercury Support to reset it."),
          sentence("I live at 14 Elm Street, Leeds.", "ADDRESS=14 Elm Street, Leeds"),
          sentence("Ship to 221 Baker Road, London.", "ADDRESS=221 Baker Road, London"),
          sentence("Our office is at 9 Mill Lane.", "ADDRESS=9 Mill Lane"),
          sentence(
              "Greta Holm (greta.holm@fernhill.example, +1 555 010 9999) lives at 3 Quay Street.",
              "PERSON=Greta Holm",
              "EMAIL=greta.holm@fernhill.example",
              "PHONE=+1 555 010 9999",
              "ADDRESS=3 Quay Street"),
          sentence(
              "Card 4111111111111111 and IBAN DE89370400440532013000 for Tomas Berg.",
              "CARD=4111111111111111",
              "IBAN=DE89370400440532013000",
              "PERSON=Tomas Berg"),
          sentence("Nothing personal here, just a question about invoice terms."));

  private PiiEvaluation() {}

  private static Sentence sentence(String text, String... labels) {
    var parsed = new ArrayList<Label>();
    for (String label : labels) {
      int eq = label.indexOf('=');
      parsed.add(
          new Label(PiiRedaction.Type.valueOf(label.substring(0, eq)), label.substring(eq + 1)));
    }
    return new Sentence(text, List.copyOf(parsed));
  }

  private static double ratio(int numerator, int denominator) {
    return denominator == 0 ? 0.0 : (double) numerator / denominator;
  }

  /**
   * The scripted detector: the model finds every labelled name and address except one (a miss, "Wei
   * Ling Soo") and flags one word that is not a person ("Mercury", a false alarm). Scripted, so the
   * numbers show the arithmetic, not how a real model does.
   */
  public static ScriptedLlm scriptedDetector() {
    var llm =
        ScriptedLlm.create()
            .when("Priya Raman. My email", "PERSON|Priya Raman\nADDRESS|14 Elm Street, Leeds");
    for (Sentence sentence : SENTENCES) {
      var lines = new ArrayList<String>();
      for (Label label : sentence.labels()) {
        boolean modelType =
            label.type() == PiiRedaction.Type.PERSON || label.type() == PiiRedaction.Type.ADDRESS;
        if (modelType && !label.text().equals("Wei Ling Soo")) {
          lines.add(label.type() + "|" + label.text());
        }
      }
      if (sentence.text().contains("Mercury")) {
        lines.add("PERSON|Mercury");
      }
      llm = llm.when(sentence.text(), lines.isEmpty() ? "NONE" : String.join("\n", lines));
    }
    return llm.otherwise("NONE");
  }

  /** Runs {@code redaction.detect} on every sentence and scores it against the labels. */
  public static Result evaluate(PiiRedaction redaction) {
    var tp = new EnumMap<PiiRedaction.Type, Integer>(PiiRedaction.Type.class);
    var fp = new EnumMap<PiiRedaction.Type, Integer>(PiiRedaction.Type.class);
    var fn = new EnumMap<PiiRedaction.Type, Integer>(PiiRedaction.Type.class);
    var missed = new ArrayList<String>();
    var alarms = new ArrayList<String>();
    int index = 0;
    for (Sentence sentence : SENTENCES) {
      index++;
      var unmatched = new ArrayList<>(sentence.labels());
      for (PiiRedaction.Span span : redaction.detect(sentence.text())) {
        var found = new Label(span.type(), sentence.text().substring(span.start(), span.end()));
        if (unmatched.remove(found)) {
          tp.merge(span.type(), 1, Integer::sum);
        } else {
          fp.merge(span.type(), 1, Integer::sum);
          alarms.add("#" + index + " " + found.type() + " false alarm: " + found.text());
        }
      }
      for (Label label : unmatched) {
        fn.merge(label.type(), 1, Integer::sum);
        missed.add("#" + index + " " + label.type() + " missed: " + label.text());
      }
    }
    var scores = new EnumMap<PiiRedaction.Type, Score>(PiiRedaction.Type.class);
    for (PiiRedaction.Type type : PiiRedaction.Type.values()) {
      scores.put(
          type,
          new Score(
              type, tp.getOrDefault(type, 0), fp.getOrDefault(type, 0), fn.getOrDefault(type, 0)));
    }
    return new Result(scores, List.copyOf(missed), List.copyOf(alarms));
  }

  /** A fixed-width table plus the misses and false alarms. */
  public static String format(Result result) {
    var out = new StringBuilder();
    out.append(String.format(Locale.ROOT, "%-12s %9s %7s%n", "type", "precision", "recall"));
    for (Score score : result.scores().values()) {
      out.append(
          String.format(
              Locale.ROOT, "%-12s %9.2f %7.2f%n", score.type(), score.precision(), score.recall()));
    }
    result.missed().forEach(line -> out.append("  ").append(line).append('\n'));
    result.falseAlarmLines().forEach(line -> out.append("  ").append(line).append('\n'));
    return out.toString();
  }
}
