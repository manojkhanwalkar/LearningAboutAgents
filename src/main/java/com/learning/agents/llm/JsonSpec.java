package com.learning.agents.llm;

import dev.langchain4j.model.chat.request.json.JsonBooleanSchema;
import dev.langchain4j.model.chat.request.json.JsonEnumSchema;
import dev.langchain4j.model.chat.request.json.JsonIntegerSchema;
import dev.langchain4j.model.chat.request.json.JsonObjectSchema;
import dev.langchain4j.model.chat.request.json.JsonSchema;
import dev.langchain4j.model.chat.request.json.JsonSchemaElement;
import dev.langchain4j.model.chat.request.json.JsonStringSchema;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * A small JSON schema, defined once in code, that does three jobs: {@link #toJson()} prints it into
 * a prompt, {@link #validate(String)} checks a reply against it, and {@link
 * Obj#toLangChain4j(String)} turns it into the response format of a constrained model.
 *
 * <p>The subset is object, string ({@code maxLength}), integer ({@code minimum} and {@code
 * maximum}), boolean and enum. Every object is closed ({@code additionalProperties: false}): a
 * property the spec does not list is a violation. Properties named in {@code required} must be
 * present, and the others may be missing. Enums are case-sensitive. Integers must be integer tokens
 * (see {@link StrictJson}: {@code 1.0} is not one). A string's length counts Unicode code points.
 *
 * <p><b>What the constrained-model form leaves out.</b> LangChain4j's schema classes carry types,
 * enums, {@code required} and {@code additionalProperties}, but have no integer range and no string
 * length, so {@link Obj#toLangChain4j(String)} drops {@code minimum}, {@code maximum} and {@code
 * maxLength}. A constrained model can still break those, so the reply must always go through {@link
 * #validate(String)}.
 */
public sealed interface JsonSpec {

  /** The most violations one check reports; the rest are dropped so an error stays short. */
  int MAX_ERRORS = 5;

  /** A longer value or property name is cut to this many characters inside an error message. */
  int MAX_SHOWN = 40;

  /** A string of at most {@code maxLength} code points. */
  record Str(int maxLength) implements JsonSpec {
    /** Rejects a negative limit. */
    public Str {
      if (maxLength < 0) {
        throw new IllegalArgumentException("maxLength must be >= 0: " + maxLength);
      }
    }
  }

  /** An integer from {@code min} to {@code max}, both included. */
  record Int(long min, long max) implements JsonSpec {
    /** Rejects an empty range. */
    public Int {
      if (min > max) {
        throw new IllegalArgumentException("min must be <= max: " + min + " > " + max);
      }
    }
  }

  /** {@code true} or {@code false}. */
  record Bool() implements JsonSpec {}

  /** Exactly one of {@code values}, compared case-sensitively. */
  record OneOf(List<String> values) implements JsonSpec {
    /** Copies the values and rejects an empty list or a blank value. */
    public OneOf {
      values = List.copyOf(values);
      if (values.isEmpty() || values.stream().anyMatch(String::isBlank)) {
        throw new IllegalArgumentException("an enum needs one or more non-blank values");
      }
    }
  }

  /** A closed object: only {@code properties} may appear, and {@code required} must. */
  record Obj(Map<String, JsonSpec> properties, List<String> required) implements JsonSpec {
    /** Copies both and rejects a required name that is not a property. */
    public Obj {
      properties = Collections.unmodifiableMap(new LinkedHashMap<>(properties));
      required = List.copyOf(required);
      for (String name : required) {
        if (!properties.containsKey(name)) {
          throw new IllegalArgumentException("required property is not defined: " + name);
        }
      }
      if (properties.size() > StrictJson.MAX_PROPERTIES) {
        throw new IllegalArgumentException(
            "more than " + StrictJson.MAX_PROPERTIES + " properties");
      }
    }

    /**
     * The response format of a constrained model: types, enums, {@code required} and {@code
     * additionalProperties: false}, but not ranges or lengths (see {@link JsonSpec}).
     */
    public JsonSchema toLangChain4j(String name) {
      return JsonSchema.builder().name(name).rootElement(element(this)).build();
    }
  }

  /** The validation outcome: what was wrong first, and the parsed value if nothing was. */
  enum Kind {
    /** The reply is valid. */
    OK,
    /** The reply is not JSON of the subset (see {@link StrictJson}). */
    SYNTAX,
    /** The reply is JSON of the subset but breaks the schema. */
    SCHEMA
  }

  /**
   * The result of {@link #validate(String)}: {@code value} is set only for {@link Kind#OK}, and
   * {@code error} only otherwise.
   */
  record Result(Kind kind, Object value, String error) {}

  /** Starts a closed object. */
  static ObjectBuilder object() {
    return new ObjectBuilder();
  }

  /** Builds an {@link Obj}, keeping the order properties were added in. */
  final class ObjectBuilder {
    private final Map<String, JsonSpec> properties = new LinkedHashMap<>();
    private final List<String> required = new ArrayList<>();

    private ObjectBuilder() {}

    /** Adds a property that must be present. */
    public ObjectBuilder required(String name, JsonSpec spec) {
      optional(name, spec);
      required.add(name);
      return this;
    }

    /** Adds a property that may be missing. */
    public ObjectBuilder optional(String name, JsonSpec spec) {
      if (properties.putIfAbsent(Objects.requireNonNull(name), Objects.requireNonNull(spec))
          != null) {
        throw new IllegalArgumentException("property defined twice: " + name);
      }
      return this;
    }

    /** Builds the object. */
    public Obj build() {
      return new Obj(properties, required);
    }
  }

  /** The schema as compact JSON Schema text, for the prompt. */
  default String toJson() {
    return switch (this) {
      case Str s -> "{\"type\":\"string\",\"maxLength\":" + s.maxLength() + "}";
      case Int i ->
          "{\"type\":\"integer\",\"minimum\":" + i.min() + ",\"maximum\":" + i.max() + "}";
      case Bool b -> "{\"type\":\"boolean\"}";
      case OneOf e -> "{\"type\":\"string\",\"enum\":" + quoted(e.values()) + "}";
      case Obj o -> {
        var sb = new StringBuilder("{\"type\":\"object\",\"properties\":{");
        boolean first = true;
        for (var property : o.properties().entrySet()) {
          sb.append(first ? "" : ",")
              .append(quoted(property.getKey()))
              .append(':')
              .append(property.getValue().toJson());
          first = false;
        }
        yield sb.append("},\"required\":")
            .append(quoted(o.required()))
            .append(",\"additionalProperties\":false}")
            .toString();
      }
    };
  }

  /**
   * Parses {@code text} with {@link StrictJson} and checks it against this schema.
   *
   * @return {@link Kind#SYNTAX} with the parser's message, {@link Kind#SCHEMA} with up to {@value
   *     #MAX_ERRORS} violations joined by {@code "; "}, or {@link Kind#OK} with the value
   */
  default Result validate(String text) {
    Object value;
    try {
      value = StrictJson.parse(text);
    } catch (StrictJson.SyntaxException e) {
      return new Result(Kind.SYNTAX, null, e.getMessage());
    }
    return check(value)
        .map(error -> new Result(Kind.SCHEMA, null, error))
        .orElseGet(() -> new Result(Kind.OK, value, null));
  }

  /** Checks an already parsed value; empty when it is valid, else the violations. */
  default Optional<String> check(Object value) {
    var errors = new ArrayList<String>();
    collect(this, value, "$", errors);
    return errors.isEmpty() ? Optional.empty() : Optional.of(String.join("; ", errors));
  }

  private static void collect(JsonSpec spec, Object value, String path, List<String> errors) {
    if (errors.size() >= MAX_ERRORS) {
      return;
    }
    switch (spec) {
      case Str s -> {
        if (!(value instanceof String text)) {
          add(errors, path + ": expected a string");
        } else if (text.codePointCount(0, text.length()) > s.maxLength()) {
          add(
              errors,
              "%s: %d characters, the limit is %d"
                  .formatted(path, text.codePointCount(0, text.length()), s.maxLength()));
        }
      }
      case Int i -> {
        if (!(value instanceof Long number)) {
          add(errors, path + ": expected an integer");
        } else if (number < i.min() || number > i.max()) {
          add(errors, "%s: %d is outside %d to %d".formatted(path, number, i.min(), i.max()));
        }
      }
      case Bool b -> {
        if (!(value instanceof Boolean)) {
          add(errors, path + ": expected true or false");
        }
      }
      case OneOf e -> {
        if (!(value instanceof String text)) {
          add(errors, path + ": expected a string");
        } else if (!e.values().contains(text)) {
          add(
              errors,
              "%s: \"%s\" is not one of %s"
                  .formatted(path, shown(text), String.join(", ", e.values())));
        }
      }
      case Obj o -> collectObject(o, value, path, errors);
    }
  }

  /** Adds a violation unless {@value #MAX_ERRORS} are already recorded. */
  private static void add(List<String> errors, String message) {
    if (errors.size() < MAX_ERRORS) {
      errors.add(message);
    }
  }

  private static void collectObject(Obj spec, Object value, String path, List<String> errors) {
    if (!(value instanceof Map<?, ?> map)) {
      add(errors, path + ": expected an object");
      return;
    }
    for (Object key : map.keySet()) {
      if (!spec.properties().containsKey(key)) {
        add(errors, "%s: unexpected property \"%s\"".formatted(path, shown(String.valueOf(key))));
      }
    }
    for (String name : spec.required()) {
      if (!map.containsKey(name)) {
        add(errors, path + ": missing required property \"" + name + "\"");
      }
    }
    for (var property : spec.properties().entrySet()) {
      if (map.containsKey(property.getKey())) {
        collect(
            property.getValue(),
            map.get(property.getKey()),
            path + "." + property.getKey(),
            errors);
      }
    }
  }

  /** Cuts untrusted text for an error message and replaces control characters with spaces. */
  private static String shown(String text) {
    String cut = PromptText.truncate(text, MAX_SHOWN);
    var sb = new StringBuilder(cut.length() + 3);
    cut.chars().forEach(c -> sb.append(Character.isISOControl(c) ? ' ' : (char) c));
    return cut.length() < text.length() ? sb.append("...").toString() : sb.toString();
  }

  /** A JSON array of JSON strings, each escaped. */
  private static String quoted(List<String> values) {
    return values.stream().map(JsonSpec::quoted).collect(Collectors.joining(",", "[", "]"));
  }

  /** A JSON string literal: quotes, backslashes and control characters are escaped. */
  private static String quoted(String value) {
    var sb = new StringBuilder(value.length() + 2).append('"');
    value
        .chars()
        .forEach(c -> {
          if (c == '"' || c == '\\') {
            sb.append('\\').append((char) c);
          } else if (c < 0x20) {
            sb.append(String.format(Locale.ROOT, "\\u%04x", c));
          } else {
            sb.append((char) c);
          }
        });
    return sb.append('"').toString();
  }

  private static JsonSchemaElement element(JsonSpec spec) {
    return switch (spec) {
      case Str s -> JsonStringSchema.builder().build();
      case Int i -> JsonIntegerSchema.builder().build();
      case Bool b -> JsonBooleanSchema.builder().build();
      case OneOf e -> JsonEnumSchema.builder().enumValues(e.values()).build();
      case Obj o -> {
        var builder = JsonObjectSchema.builder();
        o.properties().forEach((name, child) -> builder.addProperty(name, element(child)));
        yield builder.required(o.required()).additionalProperties(false).build();
      }
    };
  }
}
