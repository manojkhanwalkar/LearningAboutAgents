package com.learning.agents.browser;

import com.learning.agents.llm.PromptText;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Named secrets the agent types into a page on the model's behalf ({@code type_secret}). The model
 * only ever sees the name. {@link #scrub} removes any value from text on its way out, so a page
 * that echoes a password or an error message that includes one cannot leak it into a prompt or a
 * trace. Besides the value itself it removes the forms page text takes on its way into a prompt:
 * the value as {@link PageText#clean} writes it (quotes and brackets replaced, markup escaped) and
 * as it appears URL-encoded in an address, so a password with {@code <} or {@code "} in it is
 * scrubbed after cleaning too. Text that is cut is scrubbed before the cut ({@code cleaned} and
 * {@code truncated}), because a secret cut in two is no longer recognised.
 */
public final class Secrets {

  private static final Pattern NAME = Pattern.compile("[a-z][a-z0-9_]{0,31}");

  private final Map<String, String> values;
  private final List<String> forms;

  /**
   * Creates the store.
   *
   * @param values secret name to value; a name is lower-case letters, digits and underscores
   * @throws IllegalArgumentException for a bad name or an empty value
   */
  public Secrets(Map<String, String> values) {
    var copy = new LinkedHashMap<String, String>();
    values.forEach((name, value) -> {
      if (!NAME.matcher(name).matches() || value.isEmpty()) {
        throw new IllegalArgumentException("bad secret name or empty value");
      }
      copy.put(name, value);
    });
    this.values = Map.copyOf(copy);
    var all = new LinkedHashSet<String>();
    for (String value : copy.values()) {
      String encoded = URLEncoder.encode(value, StandardCharsets.UTF_8);
      for (String form : List.of(value, encoded)) {
        all.add(form);
        String flat = PageText.flat(form);
        if (!flat.isBlank()) {
          all.add(flat);
        }
        String cleaned = PageText.clean(form, form.length());
        if (!cleaned.isBlank()) {
          all.add(cleaned);
        }
      }
    }
    // Longest first, so a form that contains a shorter one is replaced whole.
    this.forms = all.stream().sorted(Comparator.comparingInt(String::length).reversed()).toList();
  }

  /** The value of a secret, for the agent's {@code type_secret} only. */
  Optional<String> reveal(String name) {
    return Optional.ofNullable(values.get(name));
  }

  /** True if a secret of that name exists. */
  public boolean has(String name) {
    return values.containsKey(name);
  }

  /**
   * Replaces every secret value in {@code text}, raw, cleaned for a prompt or URL-encoded, with
   * {@code [secret]}.
   */
  public String scrub(String text) {
    String out = text;
    for (String form : forms) {
      out = out.replace(form, "[secret]");
    }
    return out;
  }

  /** {@link PageText#clean} with the secrets removed before the cut. */
  String cleaned(String text, int maxChars) {
    return PageText.clean(text, maxChars, this::scrub);
  }

  /** {@link PromptText#truncate} with the secrets removed before the cut. */
  String truncated(String text, int maxChars) {
    return PromptText.truncate(scrub(String.valueOf(text)), maxChars);
  }

  @Override
  public String toString() {
    return "Secrets" + values.keySet();
  }
}
