package com.learning.agents.browser;

import java.text.Normalizer;
import java.util.regex.Pattern;

/**
 * Button and link names that submit, pay or delete, so a script never clicks them and the agent
 * asks first. The name is normalised (NFKC) and its format characters are removed, so an invisible
 * character inside a word does not hide it. The list is English only.
 */
final class SubmitNames {

  private static final Pattern FORMAT = Pattern.compile("\\p{Cf}");
  private static final Pattern SUBMITS =
      Pattern.compile("(?i)\\b(submit|confirm|pay|purchase|delete|place order|subscribe)\\b");

  private SubmitNames() {}

  static boolean matches(String name) {
    String plain = FORMAT.matcher(Normalizer.normalize(name, Normalizer.Form.NFKC)).replaceAll("");
    return SUBMITS.matcher(plain).find();
  }
}
