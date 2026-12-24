package com.learning.agents.llm;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * A strict parser for the small JSON subset that model replies are checked against: objects,
 * strings, integers and booleans. It fails closed: anything it does not understand is an error,
 * never skipped, repaired or guessed.
 *
 * <p>It rejects, with a {@link SyntaxException} that never repeats the reply's text:
 *
 * <ul>
 *   <li>anything before or after the one value (a Markdown fence, a sentence, a second value, a
 *       trailing comma, a byte-order mark). Only space, tab, CR and LF may surround it;
 *   <li>a duplicate key in one object (the first and the last value would disagree);
 *   <li>numbers that are not integers: {@code 1.0}, {@code 1e3}, {@code +1}, {@code 01}, and
 *       integers of more than 18 digits;
 *   <li>{@code null}, arrays and any other literal, which this subset does not have;
 *   <li>bad escapes, raw control characters and unpaired surrogates in strings;
 *   <li>text over {@value #MAX_CHARS} characters, objects nested deeper than {@value #MAX_DEPTH}
 *       levels (the top object is level 1) and objects of more than {@value #MAX_PROPERTIES}
 *       properties.
 * </ul>
 *
 * <p>The result holds {@link Map} (insertion order kept), {@link String}, {@link Long} and {@link
 * Boolean} values. Parsing looks at each character a bounded number of times, and recursion stops
 * at {@value #MAX_DEPTH} levels.
 */
public final class StrictJson {

  /** The longest text that is parsed at all. */
  public static final int MAX_CHARS = 4_000;

  /** The deepest nesting of objects allowed; the top-level object is level 1. */
  public static final int MAX_DEPTH = 4;

  /** The most properties one object may have. */
  public static final int MAX_PROPERTIES = 32;

  private static final int MAX_DIGITS = 18;

  private StrictJson() {}

  /** Thrown when the text is not valid input for this subset; the message has a position. */
  public static final class SyntaxException extends IllegalArgumentException {
    private static final long serialVersionUID = 1L;

    SyntaxException(String message) {
      super(message);
    }
  }

  /**
   * Parses one value.
   *
   * @return a {@code Map<String, Object>}, {@code String}, {@code Long} or {@code Boolean}
   * @throws SyntaxException if {@code text} is not exactly one value of the subset
   */
  public static Object parse(String text) {
    Objects.requireNonNull(text, "text");
    if (text.length() > MAX_CHARS) {
      throw new SyntaxException(
          "reply is %d characters, over the %d limit".formatted(text.length(), MAX_CHARS));
    }
    var parser = new Parser(text);
    parser.skipWhitespace();
    Object value = parser.value(1);
    parser.skipWhitespace();
    if (parser.pos != text.length()) {
      throw parser.error("unexpected text after the value");
    }
    return value;
  }

  /** One pass over the text; {@code pos} is the next character to read. */
  private static final class Parser {
    private final String src;
    private int pos;

    Parser(String text) {
      this.src = text;
    }

    SyntaxException error(String what) {
      return new SyntaxException(what + " at position " + pos);
    }

    void skipWhitespace() {
      while (pos < src.length()) {
        char c = src.charAt(pos);
        if (c != ' ' && c != '\t' && c != '\n' && c != '\r') {
          return;
        }
        pos++;
      }
    }

    Object value(int depth) {
      if (pos >= src.length()) {
        throw error("expected a value but the text ended");
      }
      char c = src.charAt(pos);
      if (c == '{') {
        return object(depth);
      }
      if (c == '"') {
        return string();
      }
      if (c == '-' || isDigit(c)) {
        return integer();
      }
      if (src.startsWith("true", pos)) {
        pos += 4;
        return true;
      }
      if (src.startsWith("false", pos)) {
        pos += 5;
        return false;
      }
      throw error("not a value of this subset (object, string, integer or boolean)");
    }

    Map<String, Object> object(int depth) {
      if (depth > MAX_DEPTH) {
        throw error("objects nested deeper than " + MAX_DEPTH);
      }
      pos++; // the opening brace
      var result = new LinkedHashMap<String, Object>();
      skipWhitespace();
      if (peek() == '}') {
        pos++;
        return result;
      }
      while (true) {
        skipWhitespace();
        if (peek() != '"') {
          throw error("expected a property name in double quotes");
        }
        int keyStart = pos;
        String key = string();
        if (result.containsKey(key)) {
          pos = keyStart;
          throw error("duplicate property name");
        }
        skipWhitespace();
        if (peek() != ':') {
          throw error("expected ':'");
        }
        pos++;
        skipWhitespace();
        Object value = value(depth + 1);
        if (result.size() >= MAX_PROPERTIES) {
          throw error("more than " + MAX_PROPERTIES + " properties");
        }
        result.put(key, value);
        skipWhitespace();
        char next = peek();
        pos++;
        if (next == '}') {
          return result;
        }
        if (next != ',') {
          pos--;
          throw error("expected ',' or '}'");
        }
      }
    }

    /** The current character, or NUL at the end of the text (never valid inside this subset). */
    char peek() {
      return pos < src.length() ? src.charAt(pos) : '\0';
    }

    String string() {
      pos++; // the opening quote
      var out = new StringBuilder();
      while (pos < src.length()) {
        char c = src.charAt(pos);
        if (c == '"') {
          pos++;
          checkSurrogates(out);
          return out.toString();
        }
        if (c < 0x20) {
          throw error("raw control character in a string");
        }
        if (c == '\\') {
          pos++;
          out.append(escape());
        } else {
          out.append(c);
          pos++;
        }
      }
      throw error("unterminated string");
    }

    char escape() {
      char c = peek();
      pos++;
      return switch (c) {
        case '"', '\\', '/' -> c;
        case 'b' -> '\b';
        case 'f' -> '\f';
        case 'n' -> '\n';
        case 'r' -> '\r';
        case 't' -> '\t';
        case 'u' -> unicode();
        default -> {
          pos--;
          throw error("invalid escape");
        }
      };
    }

    char unicode() {
      int code = 0;
      for (int i = 0; i < 4; i++) {
        int digit = hex(peek());
        if (digit < 0) {
          throw error("invalid \\u escape");
        }
        code = code * 16 + digit;
        pos++;
      }
      return (char) code;
    }

    void checkSurrogates(CharSequence text) {
      for (int i = 0; i < text.length(); i++) {
        char c = text.charAt(i);
        if (Character.isHighSurrogate(c)
            && i + 1 < text.length()
            && Character.isLowSurrogate(text.charAt(i + 1))) {
          i++;
        } else if (Character.isSurrogate(c)) {
          throw error("unpaired surrogate in a string");
        }
      }
    }

    Long integer() {
      boolean negative = peek() == '-';
      if (negative) {
        pos++;
      }
      int digitsStart = pos;
      while (pos < src.length() && isDigit(src.charAt(pos))) {
        pos++;
      }
      int digits = pos - digitsStart;
      if (digits == 0) {
        throw error("a minus sign needs digits");
      }
      if (digits > 1 && src.charAt(digitsStart) == '0') {
        pos = digitsStart;
        throw error("leading zero");
      }
      if (digits > MAX_DIGITS) {
        pos = digitsStart;
        throw error("integer over " + MAX_DIGITS + " digits");
      }
      char c = peek();
      if (c == '.' || c == 'e' || c == 'E') {
        throw error("fractions and exponents are not integers");
      }
      return Long.parseLong(src.substring(negative ? digitsStart - 1 : digitsStart, pos));
    }

    /** The value of an ASCII hex digit, or -1. */
    static int hex(char c) {
      if (isDigit(c)) {
        return c - '0';
      }
      if (c >= 'a' && c <= 'f') {
        return c - 'a' + 10;
      }
      return c >= 'A' && c <= 'F' ? c - 'A' + 10 : -1;
    }

    /** ASCII digits only: {@link Character#isDigit} would accept fullwidth and Arabic digits. */
    static boolean isDigit(char c) {
      return c >= '0' && c <= '9';
    }
  }
}
