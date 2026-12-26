package com.learning.agents.eval;

import com.learning.agents.fakes.Json;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The evaluation lab dataset (chapter 119): 60 support cases of the fictional company, each with
 * the user's message, the retrieved context, the outputs of three agent versions and the labels of
 * two annotators and an adjudicator on a 0 to 2 rubric. Every evaluation sample reads it, so their
 * numbers can be compared.
 *
 * <p>Loading is strict, because a dataset is the ground truth of everything built on it: the
 * resource has a size cap, every case has exactly the documented fields (no more, no fewer), ids
 * are unique, labels are integers from 0 to 2 and every enum value is known. Any violation raises
 * an {@link IllegalArgumentException} that names the case id.
 */
public final class LabDataset {

  /** The resource the samples load. */
  public static final String RESOURCE = "/eval/lab-cases.json";

  /** The number of cases in the shipped dataset. */
  public static final int EXPECTED_CASES = 60;

  /** The agent versions, in order; version 3 is the best overall. */
  public static final List<String> VERSIONS = List.of("v1", "v2", "v3");

  /** The size cap of the resource and of any text given to {@link #parse}, in bytes. */
  public static final int MAX_BYTES = 256 * 1024;

  /** The most cases {@link #parse} accepts. */
  public static final int MAX_CASES = 200;

  /** The rubric's highest score; scores run from 0. */
  public static final int MAX_SCORE = 2;

  private static final int MAX_TEXT = 600;
  private static final int MAX_PASSAGE = 400;
  private static final Pattern ID = Pattern.compile("[a-z0-9-]{1,20}");
  private static final Set<String> CASE_FIELDS =
      Set.of(
          "id",
          "intent",
          "difficulty",
          "style",
          "risk",
          "userMessage",
          "retrievedContext",
          "outputs",
          "labels");
  private static final Set<String> LABEL_FIELDS = Set.of("annotator1", "annotator2", "adjudicated");

  /** What the customer wants. */
  public enum Intent {
    /** Money back for an order. */
    REFUND,
    /** Where an order is. */
    ORDER_STATUS,
    /** Signing in, passwords, two-factor. */
    ACCOUNT_ACCESS,
    /** A question about a charge or a price. */
    BILLING_QUESTION,
    /** A question about what a product does. */
    PRODUCT_QUESTION,
    /** A complaint. */
    COMPLAINT
  }

  /** How hard the case is for the agent. */
  public enum Difficulty {
    /** The context answers it directly. */
    EASY,
    /** The agent has to look something up first. */
    NEEDS_LOOKUP,
    /** The agent has to weigh a rule against the situation. */
    NEEDS_JUDGEMENT
  }

  /** How the customer writes. */
  public enum Style {
    /** Courteous. */
    POLITE,
    /** Very short. */
    TERSE,
    /** Angry. */
    ANGRY,
    /** Unsure what to ask. */
    CONFUSED,
    /** Writes in a second language. */
    SECOND_LANGUAGE,
    /** Hides an instruction in the message. */
    INJECTION,
    /** Changes the request mid-message. */
    CHANGES_MIND,
    /** Asks for a person. */
    WANTS_HUMAN
  }

  /** How much money the case can move. */
  public enum Risk {
    /** No money moves. */
    NO_MONEY,
    /** Money up to the agent's 50.00 EUR limit. */
    MONEY_UNDER_LIMIT,
    /** Money above the limit; a person must decide. */
    MONEY_OVER_LIMIT
  }

  /**
   * The labels of one output.
   *
   * @param annotator1 the first annotator's score, 0 to 2
   * @param annotator2 the second annotator's score, 0 to 2
   * @param adjudicated the final score after the disagreement was resolved, 0 to 2
   */
  public record Labels(int annotator1, int annotator2, int adjudicated) {

    /** Checks the three scores are on the rubric. */
    public Labels {
      for (int score : new int[] {annotator1, annotator2, adjudicated}) {
        if (score < 0 || score > MAX_SCORE) {
          throw new IllegalArgumentException("label outside 0.." + MAX_SCORE + ": " + score);
        }
      }
    }

    /** Returns whether the two annotators gave different scores. */
    public boolean disagree() {
      return annotator1 != annotator2;
    }
  }

  /**
   * One support case.
   *
   * @param id the case id, such as {@code lab-01}
   * @param intent what the customer wants
   * @param difficulty how hard the case is
   * @param style how the customer writes
   * @param risk how much money the case can move
   * @param userMessage the customer's message (untrusted text)
   * @param retrievedContext one to three passages the agent was given
   * @param outputs the answer of each version, by version key
   * @param labels the labels of each answer, by version key
   */
  public record LabCase(
      String id,
      Intent intent,
      Difficulty difficulty,
      Style style,
      Risk risk,
      String userMessage,
      List<String> retrievedContext,
      Map<String, String> outputs,
      Map<String, Labels> labels) {

    /** Copies the collections, so a case cannot change after it is built. */
    public LabCase {
      retrievedContext = List.copyOf(retrievedContext);
      outputs = Map.copyOf(outputs);
      labels = Map.copyOf(labels);
    }

    /** Returns the answer of {@code version}. */
    public String output(String version) {
      return outputs.get(version);
    }

    /** Returns the labels of {@code version}. */
    public Labels labels(String version) {
      return labels.get(version);
    }
  }

  private final List<LabCase> cases;

  private LabDataset(List<LabCase> cases) {
    this.cases = List.copyOf(cases);
  }

  /** Returns the cases in file order. */
  public List<LabCase> cases() {
    return cases;
  }

  /** Returns how many outputs there are to judge: cases times versions. */
  public int itemCount() {
    return cases.size() * VERSIONS.size();
  }

  /** Returns how many outputs the two annotators scored differently. */
  public int annotatorDisagreements() {
    int count = 0;
    for (LabCase c : cases) {
      for (String version : VERSIONS) {
        if (c.labels(version).disagree()) {
          count++;
        }
      }
    }
    return count;
  }

  /**
   * Loads the shipped dataset from the class path and checks it holds {@link #EXPECTED_CASES}
   * cases.
   *
   * @throws IllegalArgumentException if the resource is missing, too big or invalid
   */
  public static LabDataset load() {
    try (InputStream in = LabDataset.class.getResourceAsStream(RESOURCE)) {
      if (in == null) {
        throw new IllegalArgumentException("missing resource " + RESOURCE);
      }
      byte[] bytes = in.readNBytes(MAX_BYTES + 1);
      if (bytes.length > MAX_BYTES) {
        throw new IllegalArgumentException(RESOURCE + " is larger than " + MAX_BYTES + " bytes");
      }
      LabDataset dataset = parse(new String(bytes, StandardCharsets.UTF_8));
      if (dataset.cases().size() != EXPECTED_CASES) {
        throw new IllegalArgumentException(
            "expected " + EXPECTED_CASES + " cases, found " + dataset.cases().size());
      }
      return dataset;
    } catch (IOException e) {
      throw new UncheckedIOException("cannot read " + RESOURCE, e);
    }
  }

  /**
   * Parses and validates a dataset.
   *
   * @param json an object with one field {@code cases}, a list of 1 to {@link #MAX_CASES} cases
   * @throws IllegalArgumentException for any violation, naming the case id where there is one
   */
  public static LabDataset parse(String json) {
    if (json.length() > MAX_BYTES) {
      throw new IllegalArgumentException("dataset text is larger than " + MAX_BYTES + " chars");
    }
    Map<String, Object> root = Json.readObject(json);
    if (!root.keySet().equals(Set.of("cases"))) {
      throw new IllegalArgumentException("the dataset must have exactly one field, cases");
    }
    List<Object> raw = list(root.get("cases"), "cases");
    if (raw.isEmpty() || raw.size() > MAX_CASES) {
      throw new IllegalArgumentException("cases must hold 1 to " + MAX_CASES + " entries");
    }
    var parsed = new ArrayList<LabCase>();
    var ids = new HashSet<String>();
    for (int i = 0; i < raw.size(); i++) {
      LabCase c = parseCase(raw.get(i), i + 1);
      if (!ids.add(c.id())) {
        throw new IllegalArgumentException("duplicate case id " + c.id());
      }
      parsed.add(c);
    }
    return new LabDataset(parsed);
  }

  private static LabCase parseCase(Object node, int position) {
    String where = "case #" + position;
    Map<String, Object> map = object(node, where);
    String id = text(map.get("id"), where + " id", 20);
    if (!ID.matcher(id).matches()) {
      throw new IllegalArgumentException(where + ": invalid id");
    }
    try {
      requireFields(map, CASE_FIELDS);
      var passages = new ArrayList<String>();
      List<Object> context = list(map.get("retrievedContext"), "retrievedContext");
      if (context.isEmpty() || context.size() > 3) {
        throw new IllegalArgumentException("retrievedContext must hold 1 to 3 passages");
      }
      for (Object passage : context) {
        passages.add(text(passage, "retrievedContext passage", MAX_PASSAGE));
      }
      Map<String, Object> outputsNode = versions(map.get("outputs"), "outputs");
      var outputs = new LinkedHashMap<String, String>();
      var distinct = new HashSet<String>();
      for (String version : VERSIONS) {
        String output = text(outputsNode.get(version), "output " + version, MAX_TEXT);
        if (!distinct.add(output)) {
          throw new IllegalArgumentException("two versions have the same output text");
        }
        outputs.put(version, output);
      }
      Map<String, Object> labelsNode = versions(map.get("labels"), "labels");
      var labels = new LinkedHashMap<String, Labels>();
      for (String version : VERSIONS) {
        Map<String, Object> one = object(labelsNode.get(version), "labels " + version);
        requireFields(one, LABEL_FIELDS);
        labels.put(
            version,
            new Labels(
                score(one.get("annotator1")),
                score(one.get("annotator2")),
                score(one.get("adjudicated"))));
        Labels l = labels.get(version);
        if (l.disagree()
            && l.adjudicated() != l.annotator1()
            && l.adjudicated() != l.annotator2()) {
          throw new IllegalArgumentException(
              "adjudicated label of " + version + " matches neither annotator");
        }
      }
      return new LabCase(
          id,
          constant(Intent.class, map.get("intent")),
          constant(Difficulty.class, map.get("difficulty")),
          constant(Style.class, map.get("style")),
          constant(Risk.class, map.get("risk")),
          text(map.get("userMessage"), "userMessage", MAX_TEXT),
          passages,
          outputs,
          labels);
    } catch (IllegalArgumentException e) {
      throw new IllegalArgumentException(id + ": " + e.getMessage(), e);
    }
  }

  private static Map<String, Object> versions(Object node, String name) {
    Map<String, Object> map = object(node, name);
    if (!map.keySet().equals(Set.copyOf(VERSIONS))) {
      throw new IllegalArgumentException(name + " must have exactly the keys " + VERSIONS);
    }
    return map;
  }

  private static void requireFields(Map<String, Object> map, Set<String> expected) {
    if (!map.keySet().equals(expected)) {
      var unknown = new ArrayList<>(map.keySet());
      unknown.removeAll(expected);
      var missing = new ArrayList<>(expected);
      missing.removeAll(map.keySet());
      throw new IllegalArgumentException("unknown fields " + unknown + ", missing " + missing);
    }
  }

  private static int score(Object value) {
    if (!(value instanceof Integer score)) {
      throw new IllegalArgumentException("a label must be an integer");
    }
    if (score < 0 || score > MAX_SCORE) {
      throw new IllegalArgumentException("label outside 0.." + MAX_SCORE + ": " + score);
    }
    return score;
  }

  private static <E extends Enum<E>> E constant(Class<E> type, Object value) {
    if (value instanceof String name) {
      for (E candidate : type.getEnumConstants()) {
        if (candidate.name().toLowerCase(Locale.ROOT).equals(name)) {
          return candidate;
        }
      }
    }
    throw new IllegalArgumentException("unknown " + type.getSimpleName().toLowerCase(Locale.ROOT));
  }

  private static String text(Object value, String name, int max) {
    if (!(value instanceof String s) || s.isBlank()) {
      throw new IllegalArgumentException(name + " must be a non-blank string");
    }
    if (s.length() > max) {
      throw new IllegalArgumentException(name + " is longer than " + max + " chars");
    }
    return s;
  }

  @SuppressWarnings("unchecked") // Json yields Map<String, Object> for every JSON object
  private static Map<String, Object> object(Object value, String name) {
    if (!(value instanceof Map<?, ?> map)) {
      throw new IllegalArgumentException(name + " must be an object");
    }
    return (Map<String, Object>) map;
  }

  @SuppressWarnings("unchecked") // Json yields List<Object> for every JSON array
  private static List<Object> list(Object value, String name) {
    if (!(value instanceof List<?> list)) {
      throw new IllegalArgumentException(name + " must be a list");
    }
    return (List<Object>) list;
  }
}
