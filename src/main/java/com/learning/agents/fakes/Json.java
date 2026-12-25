package com.learning.agents.fakes;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * JSON for the fake services and their clients: one strict, size-limited Jackson mapper. A body
 * with duplicate keys, trailing text, deep nesting or long strings is rejected rather than guessed
 * at.
 */
public final class Json {

  private static final ObjectMapper MAPPER =
      new ObjectMapper(
              JsonFactory.builder()
                  .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
                  .streamReadConstraints(
                      StreamReadConstraints.builder()
                          .maxNestingDepth(8)
                          .maxStringLength(10_000)
                          .maxNumberLength(40)
                          .build())
                  .build())
          .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

  private Json() {}

  /** Writes {@code value} (maps, lists, strings, numbers, booleans) as compact JSON. */
  public static String write(Object value) {
    try {
      return MAPPER.writeValueAsString(value);
    } catch (JsonProcessingException e) {
      throw new IllegalArgumentException("value cannot be written as JSON", e);
    }
  }

  /**
   * Reads one JSON object.
   *
   * @return the object's fields in document order; an empty map for a blank body
   * @throws IllegalArgumentException if the text is not one JSON object
   */
  public static Map<String, Object> readObject(String text) {
    if (text == null || text.isBlank()) {
      return new LinkedHashMap<>();
    }
    try {
      Map<String, Object> map = MAPPER.readValue(text, new TypeReference<>() {});
      if (map == null) {
        throw new IllegalArgumentException("not a JSON object");
      }
      return map;
    } catch (JsonProcessingException e) {
      throw new IllegalArgumentException("not one valid JSON object", e);
    }
  }
}
