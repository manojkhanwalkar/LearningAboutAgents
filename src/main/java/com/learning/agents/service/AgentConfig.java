package com.learning.agents.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * One immutable version of an agent's configuration: prompt layers, model name, tool set and
 * parameters. Changing any of them is a deployment, so a config is a value: the lists are copied
 * (tools are sorted and de-duplicated, because a tool set has no order) and the {@link #hash()} is
 * a SHA-256 over a canonical text, so equal configs always have the same hash and different configs
 * cannot.
 *
 * <p>The canonical text writes every field as {@code name=length:text}, so no value can imitate the
 * end of a field or the start of the next one, and numbers are formatted with {@link Locale#ROOT}.
 * The hash is the version's identity in the registry and in every trace.
 *
 * @param promptLayers the system prompt as layers, in order (1 to 8 layers of at most 4,000
 *     characters, with no unpaired surrogate: UTF-8 would turn one into {@code ?}, and two
 *     different configs would then hash alike)
 * @param model the model name, for example {@code llama3.1}
 * @param tools the enabled tool names (at most 16)
 * @param temperature sampling temperature from 0 to 2
 * @param maxOutputTokens the output cap, from 1 to 100,000
 */
public record AgentConfig(
    List<String> promptLayers,
    String model,
    List<String> tools,
    double temperature,
    int maxOutputTokens) {

  /** Most prompt layers in one config. */
  public static final int MAX_LAYERS = 8;

  /** Longest prompt layer, in characters. */
  public static final int MAX_LAYER_CHARS = 4_000;

  /** Most tools in one config. */
  public static final int MAX_TOOLS = 16;

  private static final Pattern NAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._:-]{0,63}");

  /**
   * Validates and copies the fields.
   *
   * @throws IllegalArgumentException if any field is out of range or malformed
   */
  public AgentConfig {
    if (promptLayers == null || promptLayers.isEmpty() || promptLayers.size() > MAX_LAYERS) {
      throw new IllegalArgumentException("1 to " + MAX_LAYERS + " prompt layers required");
    }
    for (String layer : promptLayers) {
      if (layer == null || layer.length() > MAX_LAYER_CHARS || hasUnpairedSurrogate(layer)) {
        throw new IllegalArgumentException("a prompt layer is missing or too long");
      }
    }
    if (model == null || !NAME.matcher(model).matches()) {
      throw new IllegalArgumentException("invalid model name");
    }
    if (tools == null || tools.size() > MAX_TOOLS) {
      throw new IllegalArgumentException("at most " + MAX_TOOLS + " tools");
    }
    for (String tool : tools) {
      if (tool == null || !NAME.matcher(tool).matches()) {
        throw new IllegalArgumentException("invalid tool name");
      }
    }
    if (!(temperature >= 0.0 && temperature <= 2.0)) {
      throw new IllegalArgumentException("temperature must be from 0 to 2");
    }
    if (maxOutputTokens < 1 || maxOutputTokens > 100_000) {
      throw new IllegalArgumentException("maxOutputTokens must be from 1 to 100000");
    }
    promptLayers = List.copyOf(promptLayers);
    tools = tools.stream().distinct().sorted().toList();
    temperature = temperature + 0.0; // turns -0.0 into 0.0 so both hash alike
  }

  private static boolean hasUnpairedSurrogate(String text) {
    // codePoints() yields a lone surrogate as its own value; a valid pair becomes one code point.
    return text.codePoints()
        .anyMatch(cp -> cp >= Character.MIN_SURROGATE && cp <= Character.MAX_SURROGATE);
  }

  /**
   * The canonical text the hash is computed over.
   *
   * @return a stable, unambiguous serialisation of this config
   */
  public String canonical() {
    var out = new StringBuilder("agent-config/1\n");
    out.append("layers=").append(promptLayers.size()).append('\n');
    for (String layer : promptLayers) {
      field(out, "layer", layer);
    }
    field(out, "model", model);
    out.append("tools=").append(tools.size()).append('\n');
    for (String tool : tools) {
      field(out, "tool", tool);
    }
    field(out, "temperature", String.format(Locale.ROOT, "%s", temperature));
    field(out, "maxOutputTokens", String.format(Locale.ROOT, "%d", maxOutputTokens));
    return out.toString();
  }

  private static void field(StringBuilder out, String name, String value) {
    out.append(name).append('=').append(value.length()).append(':').append(value).append('\n');
  }

  /**
   * The content hash: SHA-256 of the canonical text, as 64 lowercase hex characters.
   *
   * @return the hash that names this version
   */
  public String hash() {
    try {
      var digest = MessageDigest.getInstance("SHA-256");
      return HexFormat.of().formatHex(digest.digest(canonical().getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 is required by every Java platform", e);
    }
  }
}
