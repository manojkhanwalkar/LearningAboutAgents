package com.learning.agents.browser;

import com.learning.agents.llm.Replies;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * The actions a model may ask for, parsed strictly. A reply is accepted only if its {@code ACTION:}
 * line is one of the verbs below with exactly the right arguments: references are plain numbers,
 * texts are double-quoted (with {@code \"} and {@code \\} as the only escapes), control characters
 * are refused, and every text is capped. Anything else is a {@link ParseException}, and the agent
 * never guesses what was meant.
 *
 * <p>Verbs: {@code click REF}, {@code type REF "text"}, {@code select REF "option"}, {@code
 * navigate "url"}, {@code read_text REF}, {@code wait_for "text"} and {@code type_secret REF name}.
 */
public sealed interface WebAction {

  /** The longest text or address accepted. */
  int MAX_TEXT_CHARS = 500;

  /** Clicks the element. */
  record Click(int ref) implements WebAction {}

  /** Types text into a field. */
  record Type(int ref, String text) implements WebAction {}

  /** Chooses an option. */
  record Select(int ref, String option) implements WebAction {}

  /** Loads an address on the allowed origin. */
  record Navigate(String url) implements WebAction {}

  /** Reads one element's text. */
  record ReadText(int ref) implements WebAction {}

  /** Waits for text to appear. */
  record WaitFor(String text) implements WebAction {}

  /** Types a named secret into a password field. */
  record TypeSecret(int ref, String name) implements WebAction {}

  /** A reply that is not one allowed action. The message is safe to show the model. */
  final class ParseException extends Exception {
    private static final long serialVersionUID = 1L;

    /** Creates the exception. */
    public ParseException(String message) {
      super(message);
    }
  }

  /** The verbs, for the prompt. */
  String VERBS =
      "click REF | type REF \"text\" | select REF \"option\" | navigate \"url\" | read_text REF"
          + " | wait_for \"text\" | type_secret REF name";

  /**
   * Parses the line after {@code ACTION:} in a reply.
   *
   * @return the action, or empty if the reply has no {@code ACTION:} line
   * @throws ParseException if the line is not exactly one allowed action
   */
  static Optional<WebAction> fromReply(String reply) throws ParseException {
    Optional<String> line = Replies.lineAfter(reply, "ACTION:");
    return line.isEmpty() ? Optional.empty() : Optional.of(parse(line.get()));
  }

  /**
   * Parses one action line such as {@code type 15 "Fern Lamp"}.
   *
   * @throws ParseException if it is not exactly one allowed action
   */
  static WebAction parse(String line) throws ParseException {
    List<String> tokens = tokens(line.strip());
    if (tokens.isEmpty()) {
      throw new ParseException("empty action");
    }
    String verb = tokens.get(0);
    int args = tokens.size() - 1;
    return switch (verb) {
      case "click" -> new Click(ref(tokens, args, 1));
      case "read_text" -> new ReadText(ref(tokens, args, 1));
      case "type" -> new Type(ref(tokens, args, 2), text(tokens, 2));
      case "select" -> new Select(ref(tokens, args, 2), text(tokens, 2));
      case "navigate" -> new Navigate(textOnly(tokens, args));
      case "wait_for" -> new WaitFor(textOnly(tokens, args));
      case "type_secret" -> new TypeSecret(ref(tokens, args, 2), name(tokens, 2));
      default -> throw new ParseException("unknown action; use one of: " + VERBS);
    };
  }

  private static int ref(List<String> tokens, int args, int expected) throws ParseException {
    if (args != expected) {
      throw new ParseException("wrong number of arguments; use one of: " + VERBS);
    }
    String ref = tokens.get(1);
    if (!Pattern.matches("[0-9]{1,6}", ref)) {
      throw new ParseException("a reference is a plain number such as 12");
    }
    return Integer.parseInt(ref);
  }

  private static String text(List<String> tokens, int index) throws ParseException {
    String token = tokens.get(index);
    if (!token.startsWith("\"")) {
      throw new ParseException("the text must be in double quotes");
    }
    return token.substring(1);
  }

  private static String textOnly(List<String> tokens, int args) throws ParseException {
    if (args != 1) {
      throw new ParseException("wrong number of arguments; use one of: " + VERBS);
    }
    return text(tokens, 1);
  }

  private static String name(List<String> tokens, int index) throws ParseException {
    String name = tokens.get(index);
    if (!Pattern.matches("[a-z][a-z0-9_]{0,31}", name)) {
      throw new ParseException("a secret name is lower-case letters, digits and underscores");
    }
    return name;
  }

  /**
   * Splits a line into words and quoted texts. A quoted text comes back with its opening quote kept
   * as a marker, so {@link #text} can tell it from a bare word.
   */
  private static List<String> tokens(String line) throws ParseException {
    var out = new ArrayList<String>();
    int i = 0;
    while (i < line.length()) {
      char c = line.charAt(i);
      if (c == ' ') {
        i++;
      } else if (c == '"') {
        var text = new StringBuilder("\"");
        i++;
        boolean closed = false;
        while (i < line.length()) {
          char d = line.charAt(i++);
          if (d == '\\' && i < line.length() && (line.charAt(i) == '"' || line.charAt(i) == '\\')) {
            text.append(line.charAt(i++));
          } else if (d == '"') {
            closed = true;
            break;
          } else if (Character.isISOControl(d)) {
            throw new ParseException("control characters are not allowed");
          } else {
            text.append(d);
          }
        }
        if (!closed || text.length() - 1 > MAX_TEXT_CHARS) {
          throw new ParseException("a quoted text is unclosed or longer than " + MAX_TEXT_CHARS);
        }
        out.add(text.toString());
      } else {
        int start = i;
        while (i < line.length() && line.charAt(i) != ' ' && line.charAt(i) != '"') {
          i++;
        }
        if (i < line.length() && line.charAt(i) == '"') {
          throw new ParseException("a quote must start a new word");
        }
        out.add(line.substring(start, i));
      }
    }
    return out;
  }
}
