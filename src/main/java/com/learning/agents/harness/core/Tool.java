package com.learning.agents.harness.core;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.learning.agents.llm.PromptText;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.regex.Pattern;

/**
 * A tool the model may call: a name, a description for the model, an argument schema, a tier and a
 * handler. The harness validates arguments against the schema before the handler is called.
 *
 * <p>The schema is deliberately small: a flat object whose properties are strings, integers,
 * numbers or booleans. Arrays, nested objects and {@code null} are never valid argument values.
 *
 * @param name lower-case letters, digits and underscores, starting with a letter, at most 32 chars
 * @param description what the tool does, written for the model (code-authored, so trusted)
 * @param params the properties of the argument object
 * @param tier how much harm the tool can do; <b>example 41 records it and does not enforce it</b>
 *     (later examples gate on it)
 * @param handler the code that runs
 * @param idempotent whether running the tool again with the same arguments is safe even when the
 *     first run's outcome is unknown (a read is; "send an email" is not unless it takes an
 *     idempotency key). Only a hint the harness's recovery code reads: {@link RecoveringLoop}
 *     re-runs a timed-out tool only when this is {@code true}. The tool's author asserts it;
 *     nothing checks it. {@link AgentLoop} never reads it.
 */
public record Tool(
    String name,
    String description,
    List<Param> params,
    Tier tier,
    ToolHandler handler,
    boolean idempotent) {

  /** The longest argument text that is parsed at all; checked before any parsing. */
  public static final int MAX_ARGS_CHARS = 1_000;

  /** The longest string value an argument may hold. */
  public static final int MAX_STRING_CHARS = 500;

  /** The most properties a tool may declare. */
  public static final int MAX_PARAMS = 8;

  static final Pattern NAME = Pattern.compile("[a-z][a-z0-9_]{0,31}");

  private static final int MAX_NESTING = 4;
  private static final int MAX_NUMBER_CHARS = 40;
  private static final int MAX_KEY_ECHO = 40;

  /**
   * Strict parsing: a duplicate key is an error, text after the object is an error, and Jackson's
   * own limits (nesting, string and number length) are set far below its defaults (a string's is
   * the argument-text cap; {@link #validate} applies the lower {@value #MAX_STRING_CHARS}).
   */
  private static final ObjectMapper MAPPER =
      new ObjectMapper(
              JsonFactory.builder()
                  .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
                  .streamReadConstraints(
                      StreamReadConstraints.builder()
                          .maxNestingDepth(MAX_NESTING)
                          .maxStringLength(MAX_ARGS_CHARS)
                          .maxNumberLength(MAX_NUMBER_CHARS)
                          .build())
                  .build())
          .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

  /** How risky a tool is. */
  public enum Tier {
    /** Reads only. */
    READ,
    /** Changes state that can be undone. */
    WRITE,
    /** Runs code or does something that cannot be undone. */
    EXECUTE
  }

  /** The type of one argument. */
  public enum Type {
    /** A JSON string of at most {@link Tool#MAX_STRING_CHARS} chars. */
    STRING("string"),
    /** A JSON integer that fits in a {@code long}; {@code 1.0} and {@code 1e3} are not integers. */
    INTEGER("integer"),
    /** Any finite JSON number; it reaches the handler as a {@code Double}. */
    NUMBER("number"),
    /** {@code true} or {@code false}. */
    BOOLEAN("boolean");

    private final String label;

    Type(String label) {
      this.label = label;
    }

    /** Returns the name shown to the model. */
    public String label() {
      return label;
    }
  }

  /**
   * One property of the argument object.
   *
   * @param name the key
   * @param type the value type
   * @param required whether the key must be present
   */
  public record Param(String name, Type type, boolean required) {

    /** Checks the name and type. */
    public Param {
      Objects.requireNonNull(type, "type");
      if (name == null || !NAME.matcher(name).matches()) {
        throw new IllegalArgumentException("bad parameter name");
      }
    }
  }

  /** The code behind a tool. It receives validated arguments: String, Long, Double or Boolean. */
  @FunctionalInterface
  public interface ToolHandler {
    /**
     * Runs the tool.
     *
     * @param args the validated arguments, a {@link Long} for INTEGER, a {@link Double} for NUMBER
     * @return the result text
     * @throws Exception anything; the harness reports it to the model and counts it
     */
    String run(Map<String, Object> args) throws Exception;
  }

  /**
   * The outcome of validating an argument text: the arguments, or the reason they were refused.
   *
   * @param args the validated arguments in schema order, or {@code null} on error
   * @param error a fixed message, or {@code null} when valid
   */
  public record Validated(Map<String, Object> args, String error) {
    /** Returns whether the arguments are valid. */
    public boolean ok() {
      return error == null;
    }
  }

  /** Creates a tool that is not idempotent, the safe default. */
  public Tool(String name, String description, List<Param> params, Tier tier, ToolHandler handler) {
    this(name, description, params, tier, handler, false);
  }

  /** Checks the pieces and copies the parameter list. */
  public Tool {
    if (name == null || !NAME.matcher(name).matches()) {
      throw new IllegalArgumentException("bad tool name");
    }
    Objects.requireNonNull(description, "description");
    Objects.requireNonNull(tier, "tier");
    Objects.requireNonNull(handler, "handler");
    params = List.copyOf(params);
    if (params.size() > MAX_PARAMS) {
      throw new IllegalArgumentException("more than " + MAX_PARAMS + " parameters");
    }
    var names = new HashSet<String>();
    for (Param p : params) {
      if (!names.add(p.name())) {
        throw new IllegalArgumentException("duplicate parameter " + p.name());
      }
    }
  }

  /** The one-line form shown to the model, for example {@code add(a: number, b: number): ...}. */
  public String signature() {
    var parts = new ArrayList<String>();
    for (Param p : params) {
      parts.add(p.name() + (p.required() ? "" : "?") + ": " + p.type().label());
    }
    return name + "(" + String.join(", ", parts) + "): " + description;
  }

  /**
   * Parses {@code argsText} and checks it against the schema. Nothing runs here. The text is size
   * checked first, so a huge argument string never reaches the parser.
   *
   * <p>Refused: text over {@value #MAX_ARGS_CHARS} chars, invalid JSON (comments, single quotes,
   * {@code NaN}), a duplicate key, anything after the object, a top level that is not an object, a
   * key the schema does not list, a missing required key, and any value of the wrong type
   * (including {@code null}, arrays and objects). Messages are fixed text and never repeat the
   * model's argument text, except a rejected key's first {@value #MAX_KEY_ECHO} chars.
   */
  public Validated validate(String argsText) {
    if (argsText.length() > MAX_ARGS_CHARS) {
      return fail(
          "arguments are " + argsText.length() + " chars, over the " + MAX_ARGS_CHARS + " limit");
    }
    JsonNode root;
    try {
      root = MAPPER.readTree(argsText);
    } catch (JsonProcessingException e) {
      return fail("arguments are not one valid JSON object");
    }
    if (root == null || !root.isObject()) {
      return fail("arguments must be one JSON object");
    }
    var byName = new LinkedHashMap<String, Param>();
    params.forEach(p -> byName.put(p.name(), p));
    for (var it = root.fieldNames(); it.hasNext(); ) {
      String key = it.next();
      if (!byName.containsKey(key)) {
        return fail("unknown argument '" + PromptText.truncate(key, MAX_KEY_ECHO) + "'");
      }
    }
    var out = new LinkedHashMap<String, Object>();
    for (Param p : params) {
      JsonNode value = root.get(p.name());
      if (value == null) {
        if (p.required()) {
          return fail("missing required argument '" + p.name() + "'");
        }
        continue;
      }
      if (p.type() == Type.STRING
          && value.isTextual()
          && value.textValue().length() > MAX_STRING_CHARS) {
        return fail("argument '" + p.name() + "' is over " + MAX_STRING_CHARS + " chars");
      }
      Object converted = convert(value, p.type());
      if (converted == null) {
        return fail("argument '" + p.name() + "' must be " + p.type().label());
      }
      out.put(p.name(), converted);
    }
    return new Validated(java.util.Collections.unmodifiableMap(out), null);
  }

  private static Validated fail(String message) {
    return new Validated(null, message);
  }

  /** Returns the typed value, or {@code null} when the node is not of {@code type}. */
  private static Object convert(JsonNode node, Type type) {
    return switch (type) {
      case STRING -> node.isTextual() ? node.textValue() : null;
      case INTEGER ->
          node.isIntegralNumber() && node.canConvertToLong() ? (Object) node.longValue() : null;
      case NUMBER ->
          node.isNumber() && Double.isFinite(node.doubleValue())
              ? (Object) normalize(node.doubleValue())
              : null;
      case BOOLEAN -> node.isBoolean() ? (Object) node.booleanValue() : null;
    };
  }

  /** Turns {@code -0.0} into {@code 0.0}, so two spellings of zero are one value. */
  private static double normalize(double d) {
    return d == 0 ? 0.0 : d;
  }

  /**
   * Returns the identity of a call for the no-progress check: the tool's name and its validated
   * arguments with keys sorted, each value rendered in its declared type. Key order, spacing,
   * {@code 8} against {@code 8.0} for a number and {@code -0.0} against {@code 0.0} do not make
   * calls differ; a different value does.
   */
  public static String canonical(String toolName, Map<String, Object> args) {
    var sorted = new TreeMap<>(args);
    var sb = new StringBuilder(toolName).append('(');
    boolean first = true;
    for (var e : sorted.entrySet()) {
      if (!first) {
        sb.append(',');
      }
      first = false;
      sb.append(e.getKey()).append('=');
      if (e.getValue() instanceof String s) {
        sb.append('"').append(s.replace("\\", "\\\\").replace("\"", "\\\"")).append('"');
      } else {
        sb.append(e.getValue());
      }
    }
    return sb.append(')').toString();
  }
}
