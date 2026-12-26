package com.learning.agents.local;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.learning.agents.local.ModelPortability.Check;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Per-model-family adjustments kept in configuration rather than in code (chapter 118): whether the
 * family supports a system prompt, its stop sequences, extra format reminders per check, and
 * whether native tool calling is used. The shipped set is {@code local/model-adapters.json} on the
 * classpath; {@link #parse} reads any such file strictly (every field required, no unknown field,
 * bounded sizes), so a typo fails loudly instead of silently turning an option off.
 *
 * @param family the adapter's name, {@code [a-z][a-z0-9_-]{0,31}}
 * @param match model-name prefixes this adapter serves (see {@link #select}); may be empty
 * @param systemPrompt whether to send a system message; when false it is folded into the user turn
 * @param stop stop sequences, also applied to every reply on the client side
 * @param reminders text appended to the user turn of a check's cases
 * @param nativeTools whether the native tool-calling check uses native calls or the text protocol
 */
public record ModelAdapter(
    String family,
    List<String> match,
    boolean systemPrompt,
    List<String> stop,
    Map<Check, String> reminders,
    boolean nativeTools) {

  /** The classpath resource with the shipped adapters. */
  public static final String RESOURCE = "local/model-adapters.json";

  /** A config file over this many chars is refused. */
  public static final int MAX_CONFIG_CHARS = 64 * 1024;

  /** At most this many adapters in one file. */
  public static final int MAX_ADAPTERS = 32;

  /** At most this many prefixes per adapter. */
  public static final int MAX_MATCH = 8;

  /** At most this many stop sequences per adapter. */
  public static final int MAX_STOP = 4;

  /** A stop sequence is at most this many chars. */
  public static final int MAX_STOP_CHARS = 32;

  /** A reminder is at most this many chars. */
  public static final int MAX_REMINDER_CHARS = 300;

  private static final Pattern FAMILY = Pattern.compile("[a-z][a-z0-9_-]{0,31}");
  private static final Pattern PREFIX = Pattern.compile("[a-z0-9][a-z0-9._-]{0,63}");
  private static final Set<String> FIELDS =
      Set.of("family", "match", "systemPrompt", "stop", "reminders", "nativeTools");
  // A repeated key would otherwise keep its last value silently, and text after the array would be
  // ignored; both are refused, like any other typo.
  private static final ObjectMapper JSON =
      JsonMapper.builder()
          .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
          .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
          .build();

  /**
   * The baseline used when no adapter matches, and for every model in the run without adapters:
   * system prompt on, no stops, no reminders, native tool calls.
   */
  public static final ModelAdapter GENERIC =
      new ModelAdapter("generic", List.of(), true, List.of(), Map.of(), true);

  /** Validates every field and copies the collections. */
  public ModelAdapter {
    if (family == null || !FAMILY.matcher(family).matches()) {
      throw new IllegalArgumentException("family must match " + FAMILY.pattern());
    }
    match = List.copyOf(match);
    if (match.size() > MAX_MATCH) {
      throw new IllegalArgumentException(family + ": more than " + MAX_MATCH + " prefixes");
    }
    for (String prefix : match) {
      if (!PREFIX.matcher(prefix).matches()) {
        throw new IllegalArgumentException(family + ": a prefix must match " + PREFIX.pattern());
      }
    }
    stop = List.copyOf(stop);
    if (stop.size() > MAX_STOP) {
      throw new IllegalArgumentException(family + ": more than " + MAX_STOP + " stop sequences");
    }
    for (String s : stop) {
      if (s.isBlank() || s.length() > MAX_STOP_CHARS || hasControl(s)) {
        throw new IllegalArgumentException(
            family + ": a stop sequence must be 1 to " + MAX_STOP_CHARS + " visible chars");
      }
    }
    reminders = reminders.isEmpty() ? Map.of() : Map.copyOf(new EnumMap<>(reminders));
    for (String r : reminders.values()) {
      if (r.isBlank() || r.length() > MAX_REMINDER_CHARS || hasControl(r)) {
        throw new IllegalArgumentException(
            family + ": a reminder must be 1 to " + MAX_REMINDER_CHARS + " chars on one line");
      }
    }
  }

  private static boolean hasControl(String s) {
    return s.chars()
        .anyMatch(c ->
            Character.isISOControl(c)
                || Character.getType(c) == Character.LINE_SEPARATOR
                || Character.getType(c) == Character.PARAGRAPH_SEPARATOR);
  }

  /** The reminder for {@code check}, or empty text. */
  public String reminder(Check check) {
    return reminders.getOrDefault(check, "");
  }

  /**
   * The family part of a model name: lower-cased, without a registry or namespace path (the part up
   * to the last {@code /}) and without the tag after {@code :} (size and quantization), so {@code
   * library/llama3.1:8b-instruct-q4_K_M} and {@code llama3.1:8b-instruct-q8_0} both give {@code
   * llama3.1}. The path is removed first, so a registry with a port ({@code
   * localhost:5000/llama3.1:8b}) is not mistaken for the tag.
   */
  public static String baseName(String modelName) {
    String name = modelName.strip().toLowerCase(Locale.ROOT);
    name = name.substring(name.lastIndexOf('/') + 1);
    int colon = name.indexOf(':');
    return colon >= 0 ? name.substring(0, colon) : name;
  }

  /**
   * Picks the adapter for {@code modelName}: the one with the longest prefix of its {@link
   * #baseName}, or {@link #GENERIC} when none matches. Two quantizations of one model share an
   * adapter, because the tag is not part of the base name.
   */
  public static ModelAdapter select(List<ModelAdapter> adapters, String modelName) {
    String base = baseName(modelName);
    ModelAdapter best = GENERIC;
    int bestLength = 0;
    for (ModelAdapter adapter : adapters) {
      for (String prefix : adapter.match()) {
        if (base.startsWith(prefix) && prefix.length() > bestLength) {
          best = adapter;
          bestLength = prefix.length();
        }
      }
    }
    return best;
  }

  /** Loads the shipped adapters from {@value #RESOURCE}. */
  public static List<ModelAdapter> loadDefault() {
    try (InputStream in = ModelAdapter.class.getClassLoader().getResourceAsStream(RESOURCE)) {
      if (in == null) {
        throw new IllegalStateException("missing resource " + RESOURCE);
      }
      byte[] bytes = in.readNBytes(MAX_CONFIG_CHARS * 4 + 1);
      return parse(new String(bytes, StandardCharsets.UTF_8));
    } catch (IOException e) {
      throw new IllegalStateException("cannot read " + RESOURCE, e);
    }
  }

  /**
   * Parses an adapter file: a JSON array of objects with exactly the six fields of this record.
   * Families and prefixes must be unique across the file, so selection is never ambiguous.
   *
   * @throws IllegalArgumentException for anything else, with a message that names the problem
   */
  public static List<ModelAdapter> parse(String json) {
    if (json.length() > MAX_CONFIG_CHARS) {
      throw new IllegalArgumentException("adapter config over " + MAX_CONFIG_CHARS + " chars");
    }
    JsonNode root;
    try {
      root = JSON.readTree(json);
    } catch (JsonProcessingException e) {
      throw new IllegalArgumentException("adapter config is not valid JSON", e);
    }
    if (root == null || !root.isArray()) {
      throw new IllegalArgumentException("adapter config must be a JSON array");
    }
    if (root.size() > MAX_ADAPTERS) {
      throw new IllegalArgumentException("more than " + MAX_ADAPTERS + " adapters");
    }
    List<ModelAdapter> adapters = new ArrayList<>();
    Set<String> families = new HashSet<>();
    Set<String> prefixes = new HashSet<>();
    for (JsonNode node : root) {
      ModelAdapter adapter = fromNode(node, adapters.size());
      if (!families.add(adapter.family())) {
        throw new IllegalArgumentException("duplicate family " + adapter.family());
      }
      for (String prefix : adapter.match()) {
        if (!prefixes.add(prefix)) {
          throw new IllegalArgumentException("prefix " + prefix + " is used twice");
        }
      }
      adapters.add(adapter);
    }
    return List.copyOf(adapters);
  }

  private static ModelAdapter fromNode(JsonNode node, int index) {
    String where = "adapter " + index;
    if (!node.isObject()) {
      throw new IllegalArgumentException(where + " is not an object");
    }
    for (Iterator<String> names = node.fieldNames(); names.hasNext(); ) {
      String name = names.next();
      if (!FIELDS.contains(name)) {
        throw new IllegalArgumentException(where + " has an unknown field");
      }
    }
    if (node.size() != FIELDS.size()) {
      throw new IllegalArgumentException(where + " must have the fields " + FIELDS);
    }
    var reminders = new EnumMap<Check, String>(Check.class);
    JsonNode reminderNode = node.get("reminders");
    if (!reminderNode.isObject()) {
      throw new IllegalArgumentException(where + ": reminders must be an object");
    }
    for (Iterator<String> names = reminderNode.fieldNames(); names.hasNext(); ) {
      String name = names.next();
      Check check;
      try {
        check = Check.valueOf(name);
      } catch (IllegalArgumentException e) {
        throw new IllegalArgumentException(where + ": unknown check in reminders", e);
      }
      reminders.put(check, text(reminderNode.get(name), where + ": reminder"));
    }
    return new ModelAdapter(
        text(node.get("family"), where + ": family"),
        strings(node.get("match"), where + ": match"),
        bool(node.get("systemPrompt"), where + ": systemPrompt"),
        strings(node.get("stop"), where + ": stop"),
        reminders,
        bool(node.get("nativeTools"), where + ": nativeTools"));
  }

  private static String text(JsonNode node, String what) {
    if (!node.isTextual()) {
      throw new IllegalArgumentException(what + " must be a string");
    }
    return node.textValue();
  }

  private static boolean bool(JsonNode node, String what) {
    if (!node.isBoolean()) {
      throw new IllegalArgumentException(what + " must be true or false");
    }
    return node.booleanValue();
  }

  private static List<String> strings(JsonNode node, String what) {
    if (!node.isArray()) {
      throw new IllegalArgumentException(what + " must be an array of strings");
    }
    if (node.size() > Math.max(MAX_MATCH, MAX_STOP)) {
      throw new IllegalArgumentException(what + " has too many entries");
    }
    List<String> out = new ArrayList<>();
    for (JsonNode item : node) {
      out.add(text(item, what));
    }
    return out;
  }
}
