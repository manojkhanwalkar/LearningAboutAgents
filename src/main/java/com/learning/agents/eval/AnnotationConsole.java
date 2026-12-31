package com.learning.agents.eval;

import com.learning.agents.llm.PromptText;
import java.io.IOException;
import java.io.Reader;
import java.io.UncheckedIOException;
import java.io.Writer;
import java.time.Clock;
import java.util.List;
import java.util.regex.Pattern;

/**
 * The console labelling tool: one answer at a time, a score (or a skip with a reason), an optional
 * note and the time taken, saved after each answer. Question, context and answer are untrusted
 * text, so control characters and terminal escape sequences are removed and the length is capped
 * before anything is printed. A known-answer check looks exactly like any other answer.
 */
public final class AnnotationConsole {

  /** The most characters of one question, context passage or answer that are shown. */
  public static final int MAX_SHOWN = 600;

  private static final int MAX_LINE = 1000;
  private static final int MAX_TRIES = 3;
  private static final Pattern ESCAPES =
      Pattern.compile(
          Character.toString(27)
              + "(\\[[0-?]*[ -/]*[@-~]|\\][^"
              + Character.toString(7)
              + Character.toString(27)
              + "]*("
              + Character.toString(7)
              + "|"
              + Character.toString(27)
              + "\\\\)|.)");
  private static final String REMOVED = " [control sequence removed]";
  private static final Pattern CONTROLS = Pattern.compile("[\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}]+");

  private final Reader in;
  private final Writer out;
  private final Clock clock;

  /** Creates the tool over the given input, output and clock. */
  public AnnotationConsole(Reader in, Writer out, Clock clock) {
    this.in = in;
    this.out = out;
    this.clock = clock;
  }

  /**
   * One answer to label.
   *
   * @param key the answer, such as {@code lab-01/v2}
   * @param question the customer's message (untrusted)
   * @param context the passages the agent saw (untrusted)
   * @param answer the answer to score (untrusted)
   * @param heading a line of the program's own shown before the answer, or empty; kept apart so it
   *     does not use up the answer's cap
   */
  public record Screen(
      String key, String question, List<String> context, String answer, String heading) {

    /** A screen with no heading. */
    public Screen(String key, String question, List<String> context, String answer) {
      this(key, question, context, answer, "");
    }
  }

  /**
   * Shows every screen {@code labeller} has not yet answered and saves each reply. It ends at
   * {@code q}, at the end of the input, or after three unusable replies to one question.
   *
   * @return how many of the screens are answered (scored or skipped), including earlier sessions
   */
  public int run(String labeller, List<Screen> screens, AnnotationStore store, String guidelines) {
    return session(labeller, screens, store, guidelines, false);
  }

  /**
   * Like {@link #run}, for the final scores of the adjudicator: the reason is required and nothing
   * can be skipped.
   *
   * @return how many of the screens have a ruling, including earlier sessions
   */
  public int adjudicate(
      String adjudicator, List<Screen> screens, AnnotationStore store, String guidelines) {
    return session(adjudicator, screens, store, guidelines, true);
  }

  private int session(
      String labeller,
      List<Screen> screens,
      AnnotationStore store,
      String guidelines,
      boolean ruling) {
    int done = 0;
    for (Screen screen : screens) {
      if (store.label(labeller, screen.key()) != null) {
        done++;
      }
    }
    print(guidelines + "\n");
    for (Screen screen : screens) {
      if (store.label(labeller, screen.key()) != null) {
        continue;
      }
      print("\n--- " + (done + 1) + " of " + screens.size() + " ---\n");
      print("Question: " + clean(screen.question()) + "\n");
      for (String passage : screen.context()) {
        print("Context:  " + clean(passage) + "\n");
      }
      if (!screen.heading().isEmpty()) {
        print("Scores:   " + clean(screen.heading()) + "\n");
      }
      print("Answer:   " + clean(screen.answer()) + "\n");
      if (!(ruling ? rule(labeller, screen.key(), store) : ask(labeller, screen.key(), store))) {
        break;
      }
      done++;
    }
    print("\n" + done + " of " + screens.size() + " answered; labels are saved.\n");
    return done;
  }

  private boolean ask(String labeller, String key, AnnotationStore store) {
    long shown = clock.millis();
    for (int tries = 0; tries < MAX_TRIES; tries++) {
      print("Score 0, 1 or 2, s to skip, q to stop: ");
      String reply = readLine();
      if (reply == null || reply.strip().equals("q")) {
        return false;
      }
      reply = reply.strip();
      if (reply.equals("s")) {
        print("Reason for skipping: ");
        String reason = readLine();
        if (reason == null) {
          return false;
        }
        if (!note(reason).isBlank()) {
          save(store, labeller, key, AnnotationStore.SKIPPED, note(reason), shown);
          return true;
        }
      } else if (reply.matches("[012]")) {
        long millis = Math.max(0, clock.millis() - shown);
        print("Note (optional): ");
        String note = readLine();
        store.add(
            new AnnotationStore.Label(
                labeller, key, Integer.parseInt(reply), note(note == null ? "" : note), millis));
        return true;
      }
    }
    print("No usable reply; stopping.\n");
    return false;
  }

  private boolean rule(String adjudicator, String key, AnnotationStore store) {
    long shown = clock.millis();
    for (int tries = 0; tries < MAX_TRIES; tries++) {
      print("Final score 0, 1 or 2, q to stop: ");
      String reply = readLine();
      if (reply == null || reply.strip().equals("q")) {
        return false;
      }
      if (reply.strip().matches("[012]")) {
        print("Reason (required): ");
        String reason = readLine();
        if (reason == null) {
          return false;
        }
        if (!note(reason).isBlank()) {
          save(store, adjudicator, key, Integer.parseInt(reply.strip()), note(reason), shown);
          return true;
        }
      }
    }
    print("No usable reply; stopping.\n");
    return false;
  }

  private void save(
      AnnotationStore store, String labeller, String key, int score, String note, long shown) {
    store.add(
        new AnnotationStore.Label(labeller, key, score, note, Math.max(0, clock.millis() - shown)));
  }

  private static String note(String raw) {
    String clean = flatten(raw);
    return PromptText.truncate(clean, AnnotationStore.MAX_NOTE);
  }

  private static String flatten(String text) {
    return CONTROLS.matcher(ESCAPES.matcher(text).replaceAll("")).replaceAll(" ").strip();
  }

  /**
   * Returns {@code text} safe to print: one line, no escape sequences, capped. A marker says when a
   * sequence was removed, so text cannot vanish unnoticed; an operating system command with no
   * terminator loses only its introducer, and the rest stays visible.
   */
  static String clean(String text) {
    String flat = flatten(text);
    String shown =
        flat.length() > MAX_SHOWN ? PromptText.truncate(flat, MAX_SHOWN) + " [cut]" : flat;
    return ESCAPES.matcher(text).find() ? shown + REMOVED : shown;
  }

  private String readLine() {
    var line = new StringBuilder();
    try {
      int c = in.read();
      if (c < 0) {
        return null;
      }
      while (c >= 0 && c != '\n') {
        if (line.length() < MAX_LINE) {
          line.append((char) c);
        }
        c = in.read();
      }
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    return line.toString();
  }

  private void print(String text) {
    try {
      out.write(text);
      out.flush();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
