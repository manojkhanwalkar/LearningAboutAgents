package com.learning.agents.coding;

import com.learning.agents.harness.ShapedText;
import java.util.ArrayList;
import java.util.List;

/**
 * Reads a CI log the way the agent does (chapter 106): the raw log (hundreds of lines) is shaped
 * first, through the harness result shaper (head and tail, long lines cut, control characters
 * masked), and only the shaped text is read for the failing tests and lint lines. What the model
 * sees is the shaped text, escaped and fenced by {@link Untrusted}.
 *
 * @param shaped the shaped log text
 * @param failedTests the names after {@code FAILED:} in the summary
 * @param lint the lines after {@code LINT:} in the summary
 * @param success whether the summary says {@code status: success}
 */
record CiLog(String shaped, List<String> failedTests, List<String> lint, boolean success) {

  /** The most characters of a shaped log. */
  static final int MAX_CHARS = 2_500;

  /** The most failing names or lint lines kept from a log. */
  static final int MAX_FINDINGS = 20;

  static CiLog of(String raw) {
    String shaped = ShapedText.shape(raw, MAX_CHARS, 40, 6, 28);
    var failed = new ArrayList<String>();
    var lint = new ArrayList<String>();
    boolean success = false;
    for (String line : shaped.lines().toList()) {
      if (line.startsWith("FAILED: ") && failed.size() < MAX_FINDINGS) {
        failed.add(line.substring("FAILED: ".length()).strip());
      } else if (line.startsWith("LINT: ") && lint.size() < MAX_FINDINGS) {
        lint.add(line.substring("LINT: ".length()).strip());
      } else if (line.strip().equals("status: success")) {
        success = true;
      }
    }
    return new CiLog(shaped, List.copyOf(failed), List.copyOf(lint), success);
  }
}
