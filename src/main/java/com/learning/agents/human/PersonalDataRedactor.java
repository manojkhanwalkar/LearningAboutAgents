package com.learning.agents.human;

import com.learning.agents.fakes.Company;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A small, documented redactor that removes personal data from text before it is stored as an eval
 * case (a stand-in until the privacy chapter builds a full one). It replaces:
 *
 * <ul>
 *   <li>email addresses with {@code [EMAIL]};
 *   <li>card-like digit runs (13 to 19 digits, with spaces or hyphens between) with {@code [CARD]};
 *   <li>phone-like numbers (7 or more digits in groups, an optional country code) with {@code
 *       [PHONE]}; ISO dates such as {@code 2026-03-02} are left alone;
 *   <li>the names of the fictional company's customers and staff ({@link Company#seeded()}), as
 *       full names and as single name parts of four or more letters, whole words, any case, with
 *       {@code [NAME]}.
 * </ul>
 *
 * <p>It is a pattern-based filter, not a guarantee: a name that is not in the list, a number
 * written out in words, or an address passes through. It errs toward over-redaction (a name part
 * that is also an ordinary word is removed too). Run it before the text reaches a model and again
 * before it is stored.
 */
public final class PersonalDataRedactor {

  private static final Pattern EMAIL =
      Pattern.compile("[A-Za-z0-9._%+-]{1,64}@[A-Za-z0-9-]{1,63}(?:\\.[A-Za-z0-9-]{1,63}){1,5}");
  private static final Pattern CARD = Pattern.compile("(?<!\\d)(?:\\d[ -]?){12,18}\\d(?!\\d)");
  private static final Pattern PHONE =
      Pattern.compile(
          "(?<![\\w+])(?:\\+\\d{1,3}[ .-]?)?(?:\\(\\d{2,4}\\)[ .-]?)?\\d{2,4}(?:["
              + " .-]\\d{2,4}){1,4}(?!\\w)");
  private static final Pattern ISO_DATE = Pattern.compile("\\d{4}-\\d{2}-\\d{2}");
  private static final Pattern SPACES = Pattern.compile(" +");
  private static final int MIN_NAME_PART = 4;
  private static final int MIN_PHONE_DIGITS = 7;

  private final Pattern names;

  /** A redactor for the names in {@link Company#seeded()}. */
  public PersonalDataRedactor() {
    this(Company.seeded());
  }

  /** A redactor for the customers and staff of {@code company}. */
  public PersonalDataRedactor(Company company) {
    var words = new LinkedHashSet<String>();
    List<String> full = new ArrayList<>();
    company.customers().forEach(c -> full.add(c.name()));
    company.staff().forEach(s -> full.add(s.name()));
    for (String name : full) {
      words.add(name);
      SPACES.splitAsStream(name).filter(p -> p.length() >= MIN_NAME_PART).forEach(words::add);
    }
    var sorted = new ArrayList<>(words);
    sorted.sort((a, b) -> Integer.compare(b.length(), a.length()));
    var alternatives = new ArrayList<String>();
    sorted.forEach(w -> alternatives.add(Pattern.quote(w)));
    names =
        Pattern.compile(
            "(?<![\\p{L}\\p{N}])(?:" + String.join("|", alternatives) + ")(?![\\p{L}\\p{N}])",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
  }

  /**
   * Returns {@code text} with emails, card-like numbers, phone-like numbers and known names
   * replaced by placeholders.
   */
  public String redact(String text) {
    String out = EMAIL.matcher(text).replaceAll("[EMAIL]");
    out =
        CARD.matcher(out)
            .replaceAll(
                m -> digits(m.group()) >= 13 ? "[CARD]" : Matcher.quoteReplacement(m.group()));
    out =
        PHONE
            .matcher(out)
            .replaceAll(m ->
                digits(m.group()) >= MIN_PHONE_DIGITS && !ISO_DATE.matcher(m.group()).matches()
                    ? "[PHONE]"
                    : Matcher.quoteReplacement(m.group()));
    return names.matcher(out).replaceAll("[NAME]");
  }

  /** True when {@code text} still holds something this redactor would replace. */
  public boolean containsPersonalData(String text) {
    return !redact(text).equals(text);
  }

  private static int digits(String s) {
    return (int) s.chars().filter(Character::isDigit).count();
  }
}
