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
 *   <li>email addresses, including ones with non-ASCII letters, with {@code [EMAIL]};
 *   <li>IBAN-like account ids (two capital letters, two digits, then 10 to 30 letters or digits,
 *       compact or in groups of four) with {@code [ACCOUNT]};
 *   <li>card-like digit runs (13 to 19 digits, with any one space, tab, line break, dot or dash
 *       between) with {@code [CARD]}; invisible format characters are removed first;
 *   <li>phone-like numbers (7 or more digits in groups, an optional country code) with {@code
 *       [PHONE]}; a real ISO date such as {@code 2026-03-02} is left alone unless it follows a
 *       {@code )}, or a digit and one separator that is not another date's;
 *   <li>any other run of 7 or more digits without separators, with an optional {@code +}, with
 *       {@code [PHONE]} up to 15 digits and {@code [NUMBER]} beyond;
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

  /** One separator between groups: any space (also no-break), tab, line break, dot or dash. */
  private static final String SEP = "[\\p{Zs}\\t\\r\\n.\\p{Pd}]";

  private static final Pattern FORMAT = Pattern.compile("\\p{Cf}");
  private static final Pattern EMAIL =
      Pattern.compile(
          "[\\p{L}\\p{N}._%+-]{1,64}@[\\p{L}\\p{N}-]{1,63}(?:\\.[\\p{L}\\p{N}-]{1,63}){1,5}");
  private static final Pattern IBAN =
      Pattern.compile(
          "(?<![\\p{L}\\p{N}])[A-Z]{2}\\d{2}(?:[A-Z0-9]{10,30}|(?:"
              + SEP
              + "[A-Z0-9]{4}){2,7}(?:"
              + SEP
              + "[A-Z0-9]{1,4})?)(?![\\p{L}\\p{N}])");
  private static final Pattern CARD =
      Pattern.compile("(?<!\\d)(?:\\d" + SEP + "?){12,18}\\d(?!\\d)");
  private static final Pattern PHONE =
      Pattern.compile(
          "(?<![\\w+])(?:\\+\\d{1,3}"
              + SEP
              + "?)?(?:\\(\\d{2,4}\\)"
              + SEP
              + "?)?\\d{2,4}(?:"
              + SEP
              + "\\d{2,4}){1,4}(?!\\w)");
  private static final Pattern DIGIT_RUN =
      Pattern.compile("(?<![\\p{L}\\p{N}+])\\+?\\d{7,}(?![\\p{L}\\p{N}])");
  private static final int MAX_PHONE_RUN = 15;

  /** A real {@code yyyy-mm-dd} date (years 1900 to 2099), not part of a longer number. */
  private static final Pattern ISO_DATE =
      Pattern.compile(
          "(?<![\\d\\p{Pd}+])(?:19|20)\\d{2}\\p{Pd}(?:0[1-9]|1[0-2])"
              + "\\p{Pd}(?:0[1-9]|[12]\\d|3[01])(?![\\d\\p{Pd}])");

  private static final Pattern SEPARATORS = Pattern.compile(SEP + "*+");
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
   * Returns {@code text} with emails, account ids, card-like numbers, phone-like numbers, long
   * digit runs and known names replaced by placeholders.
   */
  public String redact(String text) {
    String out = EMAIL.matcher(visible(text)).replaceAll("[EMAIL]");
    // ISO dates stay; numbers are looked for between them, so two dates never add up to a card.
    var numbers = new StringBuilder();
    var date = ISO_DATE.matcher(out);
    var between = SEPARATORS.matcher(out);
    int from = 0;
    while (date.find()) {
      boolean afterDate = from > 0 && between.region(from, date.start()).matches();
      if (!afterDate && continuesNumber(out, date.start())) {
        continue;
      }
      numbers.append(redactNumbers(out.substring(from, date.start()))).append(date.group());
      from = date.end();
    }
    numbers.append(redactNumbers(out.substring(from)));
    return names.matcher(numbers).replaceAll("[NAME]");
  }

  /**
   * Whether the date-shaped text at {@code at} follows a {@code )}, or a digit and one separator:
   * then it may be a group of a phone or card number, and is redacted with it.
   */
  private static boolean continuesNumber(String text, int at) {
    int i = at - 1;
    if (i >= 0 && SEPARATORS.matcher(text.substring(i, at)).matches()) {
      i--;
    }
    return i >= 0 && (text.charAt(i) == ')' || (i < at - 1 && Character.isDigit(text.charAt(i))));
  }

  private static String redactNumbers(String text) {
    String out = IBAN.matcher(text).replaceAll("[ACCOUNT]");
    out =
        CARD.matcher(out)
            .replaceAll(
                m -> digits(m.group()) >= 13 ? "[CARD]" : Matcher.quoteReplacement(m.group()));
    out =
        PHONE
            .matcher(out)
            .replaceAll(m ->
                digits(m.group()) >= MIN_PHONE_DIGITS
                    ? "[PHONE]"
                    : Matcher.quoteReplacement(m.group()));
    return DIGIT_RUN
        .matcher(out)
        .replaceAll(m -> digits(m.group()) <= MAX_PHONE_RUN ? "[PHONE]" : "[NUMBER]");
  }

  /** True when {@code text} still holds something this redactor would replace. */
  public boolean containsPersonalData(String text) {
    return !redact(text).equals(visible(text));
  }

  private static String visible(String text) {
    return FORMAT.matcher(text).replaceAll("");
  }

  private static int digits(String s) {
    return (int) s.chars().filter(Character::isDigit).count();
  }
}
