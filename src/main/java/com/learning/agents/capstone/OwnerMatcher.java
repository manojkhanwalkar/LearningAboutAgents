package com.learning.agents.capstone;

import com.learning.agents.fakes.DirectoryService.User;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Matches the name a speaker used for an owner against the task tracker's users. A name that does
 * not point at exactly one user is never resolved by guessing.
 *
 * <p>Names are normalised first (Unicode compatibility form, lower case, control characters and
 * runs of spaces collapsed). Then: a full name that equals exactly one user's name matches; a
 * single word that is exactly one user's first name matches; two or more users that fit make the
 * name {@link Ambiguous}; a name that fits nobody, including a full name whose surname is wrong, is
 * {@link Unknown}.
 */
public final class OwnerMatcher {

  private OwnerMatcher() {}

  /** The outcome of one match. */
  public sealed interface Match permits Matched, Ambiguous, Unknown {}

  /** Exactly one user. */
  public record Matched(User user) implements Match {}

  /** Several users fit; a person must choose. */
  public record Ambiguous(List<User> candidates) implements Match {
    /** Copies the candidates. */
    public Ambiguous {
      candidates = List.copyOf(candidates);
    }
  }

  /** Nobody fits. */
  public record Unknown() implements Match {}

  /** Lower-cases, flattens control characters and collapses whitespace. */
  public static String normalise(String name) {
    return Normalizer.normalize(name == null ? "" : name, Normalizer.Form.NFKC)
        .replaceAll("[\\p{Cc}\\p{Zl}\\p{Zp}\\s]+", " ")
        .strip()
        .toLowerCase(Locale.ROOT);
  }

  /** Matches {@code name} against {@code users}. */
  public static Match match(String name, List<User> users) {
    String wanted = normalise(name);
    if (wanted.isEmpty()) {
      return new Unknown();
    }
    List<User> hits = new ArrayList<>();
    for (User u : users) {
      if (normalise(u.name()).equals(wanted)) {
        hits.add(u);
      }
    }
    if (hits.isEmpty() && wanted.indexOf(' ') < 0) {
      for (User u : users) {
        String full = normalise(u.name());
        int space = full.indexOf(' ');
        if ((space < 0 ? full : full.substring(0, space)).equals(wanted)) {
          hits.add(u);
        }
      }
    }
    if (hits.isEmpty()) {
      return new Unknown();
    }
    return hits.size() == 1 ? new Matched(hits.get(0)) : new Ambiguous(hits);
  }
}
