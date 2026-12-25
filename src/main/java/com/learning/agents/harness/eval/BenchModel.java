package com.learning.agents.harness.eval;

import com.learning.agents.harness.eval.HarnessBench.Config;
import com.learning.agents.harness.eval.HarnessBench.Feature;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * The scripted model of the benchmark. It wraps the environment's own placeholder script and
 * decides, for each (environment, seed, trial), whether this run is one the model gets right.
 *
 * <p><b>These numbers only show how the bench works.</b> The decision is a fixed draw from 0 to 1
 * (a hash of the environment, the seed and the trial) compared with a success rate that a table
 * raises for each feature ({@link #successRate}). The table is an invention of this sample: it is
 * not a measurement of what the features do. The same draw is used under every configuration, so a
 * configuration with more features succeeds on a superset of the runs. A run the draw rejects gives
 * up after its first tool call. Real comparisons need {@code LLM_BACKEND=ollama}.
 *
 * <p>The model still reacts to the real harness pieces: with the todo feature its first reply
 * writes a plan; with the verify feature, a finish blocked by the stop check is followed by one
 * read-only tool call. The script counts the tool results in the prompt to know where it is, so the
 * extra results of those two moves are hidden from the script.
 */
final class BenchModel implements Function<String, String> {

  /** The success rate of the plain loop. */
  static final double BASE_RATE = 0.40;

  /** What each feature adds to the success rate in the table; invented, see the class text. */
  static final Map<Feature, Double> BONUS =
      Map.of(Feature.SHAPING, 0.10, Feature.TODO, 0.15, Feature.VERIFY, 0.20);

  private static final Pattern RESULT = Pattern.compile("<result>(.*?)</result>", Pattern.DOTALL);

  /** The read-only check call after a blocked finish; support-desk's needs the task's customer. */
  private static final Map<String, String> CHECK_TOOL =
      Map.of(
          "bug-fix", "run_visible_tests {}",
          "support-desk", "list_charges {\"customer\": %s}",
          "scheduling", "show_calendar {}");

  private static final Pattern TASK_CUSTOMER = Pattern.compile("customer (\\d+)");

  private final Function<String, String> script;
  private final String environment;
  private final boolean capable;
  private final boolean todo;
  private final boolean verify;

  private BenchModel(
      Function<String, String> script, String environment, boolean capable, Set<Feature> features) {
    this.script = script;
    this.environment = environment;
    this.capable = capable;
    this.todo = features.contains(Feature.TODO);
    this.verify = features.contains(Feature.VERIFY);
  }

  /** Returns the success rate of a configuration's features, at most 1. */
  static double successRate(Set<Feature> features) {
    double rate = BASE_RATE;
    for (Feature f : features) {
      rate += BONUS.get(f);
    }
    return Math.min(1.0, rate);
  }

  /** Returns the fixed draw, from 0 up to but not including 1, of one run. */
  static double draw(String environment, long seed, int trial) {
    long h = environment.hashCode() * 0x9E3779B97F4A7C15L + seed * 0xBF58476D1CE4E5B9L + trial;
    h = (h ^ (h >>> 30)) * 0xBF58476D1CE4E5B9L;
    h = (h ^ (h >>> 27)) * 0x94D049BB133111EBL;
    h ^= h >>> 31;
    return (h >>> 11) * 0x1.0p-53;
  }

  /** Creates the scripted model of one run; the same arguments give the same behaviour. */
  static Function<String, String> create(
      String environment, Function<String, String> script, long seed, int trial, Config config) {
    boolean capable = draw(environment, seed, trial) < successRate(config.features());
    return new BenchModel(script, environment, capable, config.features());
  }

  @Override
  public String apply(String prompt) {
    List<String> results = results(prompt);
    if (todo && results.isEmpty()) {
      return todoCall();
    }
    var hidden = new ArrayList<Integer>();
    if (todo) {
      hidden.add(0);
    }
    int blocked = indexOfBlock(results);
    if (blocked >= 0) {
      if (blocked == results.size() - 1) {
        var customer = TASK_CUSTOMER.matcher(prompt);
        String arg = customer.find() ? customer.group(1) : "0";
        return "TOOL: " + CHECK_TOOL.get(environment).replace("%s", arg);
      }
      hidden.add(blocked);
      hidden.add(blocked + 1);
    }
    String view = hide(prompt, hidden);
    if (!capable && results.size() - hidden.size() >= 1) {
      return "FINAL: I could not finish this task.";
    }
    return script.apply(view);
  }

  private String todoCall() {
    if (verify) {
      return "TOOL: todo_write {\"plan\": \"in_progress:read the task;pending:make the change;"
          + "pending:check the result\"}";
    }
    return "TOOL: todo_write {\"items\": [{\"text\": \"read the task\", \"status\":"
        + " \"in_progress\"}, {\"text\": \"make the change\", \"status\": \"pending\"},"
        + " {\"text\": \"check the result\", \"status\": \"pending\"}]}";
  }

  private int indexOfBlock(List<String> results) {
    if (!verify) {
      return -1;
    }
    for (int i = 0; i < results.size(); i++) {
      if (results.get(i).startsWith("FINISH BLOCKED")) {
        return i;
      }
    }
    return -1;
  }

  private static List<String> results(String prompt) {
    var found = new ArrayList<String>();
    var m = RESULT.matcher(prompt);
    while (m.find()) {
      found.add(m.group(1));
    }
    return found;
  }

  /** Removes the result items with these indexes from the prompt. */
  private static String hide(String prompt, List<Integer> hidden) {
    if (hidden.isEmpty()) {
      return prompt;
    }
    var out = new StringBuilder();
    var m = RESULT.matcher(prompt);
    int last = 0;
    int i = 0;
    while (m.find()) {
      out.append(prompt, last, m.start());
      if (!hidden.contains(i)) {
        out.append(m.group());
      }
      last = m.end();
      i++;
    }
    return out.append(prompt.substring(last)).toString();
  }
}
