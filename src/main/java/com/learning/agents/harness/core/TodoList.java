package com.learning.agents.harness.core;

import com.learning.agents.llm.PromptText;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * The model's todo list, kept and policed by code. The model writes the <em>whole</em> list in each
 * {@code todo_write} call, and {@link #write} compares the proposal with the list it already holds
 * before it changes anything. A proposal that breaks a rule is refused with a message the model can
 * read, and the list stays as it was.
 *
 * <p><b>Identity.</b> Items have no ids: item {@code i} of a proposal is the same item as item
 * {@code i} of the stored list. That is simple, and it has a consequence the rules below turn into
 * a feature: a list can only grow at the end, so "removing" or "reordering" a finished item cannot
 * pass as an edit of another one.
 *
 * <p><b>The rules, checked on every write, in this order.</b>
 *
 * <ol>
 *   <li>At most {@value #MAX_ITEMS} items, each with text (cleaned, see below) and a total of at
 *       most {@value #MAX_TOTAL_CHARS} chars of text.
 *   <li>No item is removed: a proposal is never shorter than the stored list. (There is no
 *       "cancelled" status; an item the model no longer wants stays, and the person sees it.)
 *   <li>A {@code done} item is final: its text and status cannot change, so it cannot be reopened
 *       and it cannot be edited. Reopening is refused on purpose: a model that could quietly reopen
 *       finished items could also rewrite history.
 *   <li>An item cannot jump from {@code pending} to {@code done}, and a new item cannot start
 *       {@code done}: it must be {@code in_progress} in some write first.
 *   <li>At most one item is {@code in_progress}; none is fine.
 * </ol>
 *
 * <p>Text of items that are not done may be edited freely, which also means a model can reorder its
 * pending items by rewriting them. An item's text written back exactly as {@link #render} showed it
 * (escaped with {@link PromptText#escape}) counts as the stored text, not as an edit: otherwise a
 * done item holding {@code &}, {@code <} or {@code >} could never be copied back, and every later
 * write would be refused.
 *
 * <p><b>The list is untrusted text.</b> {@link #clean} turns every item's text into one line (any
 * control character or line separator becomes a space, a backtick becomes an apostrophe) cut to
 * {@value #MAX_ITEM_CHARS} chars. {@link #render} escapes it with {@link PromptText#escape} and
 * puts it in a fence that no item can close. A line such as {@code FINAL: done} inside an item is
 * only text on a numbered line; replies are read from the model's own reply, never from the prompt.
 *
 * <p><b>What it does not do.</b> The list is what the model says it is doing. Nothing here checks
 * that an item marked {@code done} was done.
 *
 * <p>Not thread-safe; a run uses one list on one thread.
 */
public final class TodoList {

  /** The most items a list holds. */
  public static final int MAX_ITEMS = 20;

  /** The longest text of one item, after cleaning. */
  public static final int MAX_ITEM_CHARS = 120;

  /** The most text, in chars, all items hold together. */
  public static final int MAX_TOTAL_CHARS = 1_200;

  /** The state of an item. */
  public enum Status {
    /** Not started. */
    PENDING("pending"),
    /** Being worked on. */
    IN_PROGRESS("in_progress"),
    /** Finished; final. */
    DONE("done");

    private final String label;

    Status(String label) {
      this.label = label;
    }

    /** Returns the word the model uses for this status. */
    public String label() {
      return label;
    }

    /** Returns the status with this exact label, or empty. */
    public static Optional<Status> parse(String label) {
      for (Status s : values()) {
        if (s.label.equals(label)) {
          return Optional.of(s);
        }
      }
      return Optional.empty();
    }
  }

  /**
   * One item.
   *
   * @param text the text, already cleaned
   * @param status the status
   */
  public record Item(String text, Status status) {}

  /** What a write did. */
  public sealed interface WriteResult {}

  /**
   * The write was valid.
   *
   * @param changed whether the stored list is different now
   */
  public record Accepted(boolean changed) implements WriteResult {}

  /**
   * The write broke a rule; the list was not changed.
   *
   * @param reason a fixed message safe to show the model
   */
  public record Rejected(String reason) implements WriteResult {}

  private List<Item> items = List.of();

  /** Returns the stored list, immutable. */
  public List<Item> items() {
    return items;
  }

  /**
   * Makes untrusted text one safe line: control characters and Unicode line and paragraph
   * separators become spaces, a backtick becomes an apostrophe, runs of spaces collapse, and the
   * result is cut to {@value #MAX_ITEM_CHARS} chars.
   */
  public static String clean(String raw) {
    var sb = new StringBuilder(Math.min(raw.length(), MAX_ITEM_CHARS * 2));
    boolean space = true;
    for (int i = 0; i < raw.length() && sb.length() <= MAX_ITEM_CHARS; i++) {
      char c = raw.charAt(i);
      int type = Character.getType(c);
      boolean blank =
          Character.isWhitespace(c)
              || type == Character.CONTROL
              || type == Character.LINE_SEPARATOR
              || type == Character.PARAGRAPH_SEPARATOR
              || type == Character.SPACE_SEPARATOR;
      if (blank) {
        if (!space) {
          sb.append(' ');
        }
        space = true;
      } else {
        sb.append(c == '`' ? '\'' : c);
        space = false;
      }
    }
    return PromptText.truncate(sb.toString(), MAX_ITEM_CHARS).strip();
  }

  /**
   * Applies a proposed whole list if it obeys the rules.
   *
   * @param proposed the list the model wants; each text is cleaned first
   * @return {@link Accepted} (with whether anything changed) or {@link Rejected}
   */
  public WriteResult write(List<Item> proposed) {
    if (proposed.size() > MAX_ITEMS) {
      return new Rejected("the list has more than " + MAX_ITEMS + " items");
    }
    var next = new ArrayList<Item>(proposed.size());
    int total = 0;
    for (int i = 0; i < proposed.size(); i++) {
      String text = clean(proposed.get(i).text());
      if (text.isEmpty()) {
        return new Rejected("item " + (i + 1) + " has no text");
      }
      if (i < items.size() && text.equals(clean(PromptText.escape(items.get(i).text())))) {
        // The model copied the item as render() showed it, escaped: that is the stored text.
        text = items.get(i).text();
      }
      total += text.length();
      next.add(new Item(text, proposed.get(i).status()));
    }
    if (total > MAX_TOTAL_CHARS) {
      return new Rejected("the items hold more than " + MAX_TOTAL_CHARS + " chars of text");
    }
    if (next.size() < items.size()) {
      return new Rejected(
          "items cannot be removed: the list must keep its "
              + items.size()
              + " items and may add new ones at the end");
    }
    int inProgress = 0;
    for (int i = 0; i < next.size(); i++) {
      Item now = next.get(i);
      Status before = i < items.size() ? items.get(i).status() : Status.PENDING;
      if (before == Status.DONE && !items.get(i).equals(now)) {
        return new Rejected("item " + (i + 1) + " is done: it cannot be edited or reopened");
      }
      if (before == Status.PENDING && now.status() == Status.DONE) {
        return new Rejected(
            "item " + (i + 1) + " cannot go from pending to done: mark it in_progress first");
      }
      if (now.status() == Status.IN_PROGRESS) {
        inProgress++;
      }
    }
    if (inProgress > 1) {
      return new Rejected("more than one item is in_progress; finish or pause one first");
    }
    boolean changed = !next.equals(items);
    items = List.copyOf(next);
    return new Accepted(changed);
  }

  /** A one-line summary: counts per status. */
  public String summary() {
    long done = items.stream().filter(i -> i.status() == Status.DONE).count();
    long active = items.stream().filter(i -> i.status() == Status.IN_PROGRESS).count();
    return String.format(
        Locale.ROOT,
        "%d done, %d in progress, %d pending",
        done,
        active,
        items.size() - done - active);
  }

  /**
   * Renders the list for a prompt: a fenced block, one numbered line per item, text escaped. The
   * fence cannot be closed from inside because cleaned text holds no backtick.
   */
  public String render() {
    var sb = new StringBuilder("```todo\n");
    if (items.isEmpty()) {
      sb.append("(empty)\n");
    }
    for (int i = 0; i < items.size(); i++) {
      Item item = items.get(i);
      sb.append(i + 1)
          .append(". [")
          .append(item.status().label())
          .append("] ")
          .append(PromptText.escape(item.text()))
          .append('\n');
    }
    return sb.append("```").toString();
  }
}
