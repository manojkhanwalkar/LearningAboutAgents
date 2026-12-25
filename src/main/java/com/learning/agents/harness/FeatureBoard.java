package com.learning.agents.harness;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/**
 * The feature list of a multi-session task (chapter 84), owned by code. Each feature has an id, a
 * text and a test; once the initializer {@link #freeze freezes} the list, no feature can be added,
 * removed or reworded, and a feature's {@code passes} flag can only go from false to true, once,
 * and only right after a passing test run (see {@link #recordRun} and {@link #markPassed}).
 *
 * <p><b>The pass gate.</b> A counter, the <em>version</em>, goes up on every successful edit to the
 * program ({@link #bumpVersion}). A passing run of a feature's test is remembered with the version
 * it ran at. {@link #markPassed} accepts a feature only when its last passing run is at the current
 * version, so an edit after the test run, or no run at all, is refused.
 *
 * <p><b>The file.</b> {@code features.json} is rendered from this board by code. {@link #verify}
 * compares a copy read back from the workspace with the board, feature by feature, using a SHA-256
 * digest of the id, text and test taken when the list was frozen; a deleted, added, reworded or
 * flipped feature is reported by position and kind, never by echoing the file's text, and a file
 * whose rows match but that is not exactly the rendered text (text after the list, an extra key)
 * is reported too.
 *
 * <p>The board lives in the harness process. A harness restart would need the digests stored
 * somewhere the model's tools cannot write; this sample does not do that.
 */
public final class FeatureBoard {

  /** The most features one list holds. */
  public static final int MAX_FEATURES = 8;

  /** The longest feature text, in chars. */
  public static final int MAX_TEXT_CHARS = 100;

  /** The longest {@code features.json} that is parsed. */
  public static final int MAX_FILE_CHARS = 10_000;

  private static final ObjectMapper MAPPER =
      new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);

  /**
   * One feature.
   *
   * @param id 1-based position
   * @param text what the feature is, flattened and cut
   * @param test the test line, see {@link ToyProgram}
   * @param digest SHA-256 (hex) of the id, text and test
   */
  public record Feature(int id, String text, String test, String digest) {}

  /** A change to the list that the rules refuse. The message is safe to show to the model. */
  public static final class Refused extends RuntimeException {
    private static final long serialVersionUID = 1L;

    Refused(String message) {
      super(message);
    }
  }

  private final List<Feature> features = new ArrayList<>();
  private final TreeSet<Integer> passing = new TreeSet<>();
  private final Map<Integer, Long> passedAt = new HashMap<>();
  private long version;
  private boolean frozen;

  /**
   * Adds a feature while the list is still open.
   *
   * @return the new feature's id
   * @throws Refused when the list is frozen or full, the text is empty or the test line is not of
   *     the form {@code double 4 = 8}
   */
  public synchronized int add(String text, String test) {
    if (frozen) {
      throw new Refused("the feature list is frozen: features cannot be added or reworded");
    }
    if (features.size() == MAX_FEATURES) {
      throw new Refused("the list already has " + MAX_FEATURES + " features");
    }
    String clean = PermissionModes.clean(text, MAX_TEXT_CHARS);
    if (clean.isEmpty()) {
      throw new Refused("a feature needs a text");
    }
    if (ToyProgram.parseTest(test).isEmpty()) {
      throw new Refused("the test must look like 'double 4 = 8': a function, an input, a result");
    }
    int id = features.size() + 1;
    features.add(new Feature(id, clean, test, digest(id, clean, test)));
    return id;
  }

  /** Closes the list; from now on it cannot change. */
  public synchronized void freeze() {
    frozen = true;
  }

  /** Returns the features, in id order. */
  public synchronized List<Feature> features() {
    return List.copyOf(features);
  }

  /** Returns the feature with this id, or throws {@link Refused}. */
  public synchronized Feature feature(long id) {
    if (id < 1 || id > features.size()) {
      throw new Refused(
          features.isEmpty()
              ? "there are no features"
              : "there is no feature " + id + "; the ids are 1 to " + features.size());
    }
    return features.get((int) id - 1);
  }

  /** Counts a successful edit of the program; every earlier passing run goes stale. */
  public synchronized void bumpVersion() {
    version++;
  }

  /** Returns the edit counter. */
  public synchronized long version() {
    return version;
  }

  /** Records a test run of a feature at the current version. */
  public synchronized void recordRun(long id, boolean pass) {
    int key = feature(id).id();
    if (pass) {
      passedAt.put(key, version);
    } else {
      passedAt.remove(key);
    }
  }

  /**
   * Sets a feature's {@code passes} flag to true.
   *
   * @throws Refused when the id is unknown, the feature already passes, or its last passing test
   *     run is older than the last edit (or there is none)
   */
  public synchronized void markPassed(long id) {
    Feature f = feature(id);
    if (passing.contains(f.id())) {
      throw new Refused("feature " + f.id() + " already passes; a feature is flipped once");
    }
    Long at = passedAt.get(f.id());
    if (at == null || at != version) {
      throw new Refused(
          "feature "
              + f.id()
              + " has no passing test run since the last edit; run_tests {\"id\": "
              + f.id()
              + "} first");
    }
    passing.add(f.id());
  }

  /** Returns whether the feature's flag is true. */
  public synchronized boolean passes(int id) {
    return passing.contains(id);
  }

  /** Returns the ids whose flag is true, ascending. */
  public synchronized List<Integer> passingIds() {
    return List.copyOf(passing);
  }

  /** Returns the ids whose flag is false, ascending. */
  public synchronized List<Integer> failingIds() {
    var out = new ArrayList<Integer>();
    for (Feature f : features) {
      if (!passing.contains(f.id())) {
        out.add(f.id());
      }
    }
    return out;
  }

  /** Returns whether the list is frozen, not empty and every flag is true. */
  public synchronized boolean allPassing() {
    return frozen && !features.isEmpty() && passing.size() == features.size();
  }

  /** Renders {@code features.json}: an array of id, text, test and passes. */
  public synchronized String renderJson() {
    var rows = new ArrayList<Map<String, Object>>();
    for (Feature f : features) {
      var row = new LinkedHashMap<String, Object>();
      row.put("id", f.id());
      row.put("text", f.text());
      row.put("test", f.test());
      row.put("passes", passing.contains(f.id()));
      rows.add(row);
    }
    try {
      return MAPPER.writeValueAsString(rows) + "\n";
    } catch (JsonProcessingException e) {
      throw new IllegalStateException("cannot render the feature list", e);
    }
  }

  /**
   * Compares a copy of {@code features.json} with the board.
   *
   * @return the problems found, empty when the copy is exactly what the board would render
   */
  public synchronized List<String> verify(String fileText) {
    var problems = new ArrayList<String>();
    if (fileText.length() > MAX_FILE_CHARS) {
      problems.add("the file is over " + MAX_FILE_CHARS + " chars");
      return problems;
    }
    JsonNode root;
    try {
      root = MAPPER.readTree(fileText);
    } catch (JsonProcessingException e) {
      problems.add("the file is not valid JSON");
      return problems;
    }
    if (root == null || !root.isArray()) {
      problems.add("the file is not a list of features");
      return problems;
    }
    if (root.size() != features.size()) {
      problems.add("the list has " + root.size() + " features, expected " + features.size());
      return problems;
    }
    for (int i = 0; i < features.size(); i++) {
      Feature f = features.get(i);
      JsonNode row = root.get(i);
      String text = row.path("text").asText("");
      String test = row.path("test").asText("");
      if (row.path("id").asInt(-1) != f.id() || !digest(f.id(), text, test).equals(f.digest())) {
        problems.add("feature " + f.id() + " was reworded or replaced");
      } else if (!row.path("passes").isBoolean()
          || row.path("passes").asBoolean() != passing.contains(f.id())) {
        problems.add("feature " + f.id() + " has a passes flag the gate did not set");
      }
    }
    // The rows match; anything else (text after the list, extra keys, an id as a string) differs.
    if (problems.isEmpty() && !fileText.equals(renderJson())) {
      problems.add("the file differs from the rendered list");
    }
    return problems;
  }

  private static String digest(int id, String text, String test) {
    try {
      var md = MessageDigest.getInstance("SHA-256");
      return HexFormat.of()
          .formatHex(md.digest((id + "\n" + text + "\n" + test).getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 is always available", e);
    }
  }
}
