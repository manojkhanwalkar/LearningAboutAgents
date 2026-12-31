package com.learning.agents.coding;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Code-side checks of text the model drafts for a commit or a pull request (chapter 105). The model
 * writes from the real diff and the real test result; these checks decide whether the draft may be
 * used. A draft is refused, with every problem listed, when:
 *
 * <ul>
 *   <li>the subject is empty, has more than {@value #MAX_SUBJECT} characters or spans lines;
 *   <li>a body is not separated from the subject by a blank line;
 *   <li>it holds a control, format or line-separator character (except a newline), so it cannot
 *       hide text from a reviewer;
 *   <li>it does not contain the exact evidence line of the real test run ({@link
 *       TestResult#evidence()});
 *   <li>it holds a second, different test result line (a forged {@code -> PASSED} next to the real
 *       {@code -> FAILED}, or the other way round);
 *   <li>it claims that tests pass while the real run failed.
 * </ul>
 */
public final class CommitChecks {

  /** The longest commit subject or pull request title, in characters. */
  public static final int MAX_SUBJECT = 72;

  /** The longest pull request description. */
  public static final int MAX_BODY = 4_000;

  private static final Pattern BAD = Pattern.compile("[\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}&&[^\\n]]");
  private static final Pattern CLAIM =
      Pattern.compile(
          "(?i)\\b(all\\s+)?(the\\s+)?tests?\\s+(are\\s+|were\\s+|have\\s+|now\\s+)*"
              + "(pass(ed|es|ing)?|green|succe(ed|eded|ss(ful(ly)?)?))\\b"
              + "|\\b(no|zero)\\s+(test\\s+)?failures\\b|\\ball\\s+green\\b"
              + "|->\\s*passed\\b|\\b(0|no|zero)\\s+(tests?\\s+)?failed\\b");

  private CommitChecks() {}

  /**
   * Checks a commit message: a subject, an optional body, and the evidence line in the body.
   *
   * @return the problems, empty when the message is fine
   */
  public static List<String> commitMessage(String message, TestResult tests) {
    var problems = new ArrayList<String>();
    if (message == null || message.isBlank()) {
      problems.add("the message is empty");
      return problems;
    }
    if (message.length() > GitRepo.MAX_MESSAGE_CHARS) {
      problems.add("the message is over " + GitRepo.MAX_MESSAGE_CHARS + " characters");
    }
    String[] lines = message.strip().split("\n", -1);
    subject(lines[0], "subject", problems);
    if (lines.length > 1 && !lines[1].isEmpty()) {
      problems.add("the second line must be blank");
    }
    text(message, tests, problems);
    return problems;
  }

  /**
   * Checks a pull request title and description.
   *
   * @return the problems, empty when both are fine
   */
  public static List<String> pullRequest(String title, String body, TestResult tests) {
    var problems = new ArrayList<String>();
    String head = title == null ? "" : title;
    subject(head, "title", problems);
    hidden(head, problems);
    claim(head, tests, problems);
    if (body == null || body.isBlank()) {
      problems.add("the description is empty");
      return problems;
    }
    if (body.length() > MAX_BODY) {
      problems.add("the description is over " + MAX_BODY + " characters");
    }
    text(body, tests, problems);
    return problems;
  }

  private static void subject(String subject, String what, List<String> problems) {
    if (subject.isBlank()) {
      problems.add("the " + what + " is empty");
    } else if (subject.codePointCount(0, subject.length()) > MAX_SUBJECT) {
      problems.add("the " + what + " is over " + MAX_SUBJECT + " characters");
    }
    if (subject.contains("\n")) {
      problems.add("the " + what + " must be one line");
    }
  }

  private static void hidden(String text, List<String> problems) {
    if (BAD.matcher(text).find()) {
      problems.add("it holds a control or invisible character");
    }
  }

  private static void claim(String text, TestResult tests, List<String> problems) {
    if (!tests.passed() && CLAIM.matcher(text).find()) {
      problems.add("it says the tests pass, but the real run failed");
    }
  }

  private static void text(String text, TestResult tests, List<String> problems) {
    hidden(text, problems);
    boolean named = text.contains(tests.evidence());
    if (!named) {
      problems.add("it must contain this line exactly: " + tests.evidence());
    }
    // The evidence line itself may say PASSED; a claim is judged on the rest of the text.
    String rest = text.replace(tests.evidence(), "");
    if (named && rest.contains(TestResult.COMMAND)) {
      problems.add("it holds a second test result line; only the real run may be named");
    }
    claim(rest, tests, problems);
  }
}
