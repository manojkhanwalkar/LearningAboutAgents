package com.learning.agents.browser;

import java.util.List;
import java.util.Optional;

/**
 * The few things a browser agent needs from a browser, so the logic above it (snapshot, references,
 * allowlist, secrets, approval, downloads) is the same on a real browser ({@link PlaywrightDriver})
 * and on an in-memory page model ({@link FakeBrowserDriver}).
 *
 * <p>Elements are addressed by the opaque {@link PageElement#id()} the driver gave out. An id stays
 * valid while the page does not reload; {@link #generation()} changes whenever it does, and the
 * agent refuses references from an older generation. Implementations throw {@link BrowserException}
 * with a short safe message and are used from one thread.
 */
public interface BrowserDriver extends AutoCloseable {

  /** The current address. */
  String url();

  /** The current page title. */
  String title();

  /** A number that changes every time the page loads or reloads, and not otherwise. */
  long generation();

  /** The page's elements in document order (headings, text, controls and table rows). */
  List<PageElement> elements();

  /** Clicks an element. A link or a submit button may load a new page or start a download. */
  void click(String id);

  /** Replaces the text of a text field. */
  void type(String id, String text);

  /** Chooses an option of a combobox by its visible label. */
  void select(String id, String option);

  /** Loads an address. The caller has already checked it against the allowed origin. */
  void navigate(String url);

  /** The text of one element, for {@code read_text}. */
  String text(String id);

  /**
   * Returns the file the last action downloaded, once.
   *
   * @throws BrowserException if the file is larger than {@code maxBytes} or comes from outside the
   *     allowed origin
   */
  Optional<DownloadedFile> takeDownload(long maxBytes);

  /** Closes the browser. */
  @Override
  void close();

  /**
   * A downloaded file.
   *
   * @param name a safe file name (letters, digits, dot, dash, underscore)
   * @param content the bytes, at most the cap given to {@link #takeDownload}
   */
  // A file's bytes are naturally an array; the record is only passed to the CSV parser.
  @SuppressWarnings("ArrayRecordComponent")
  record DownloadedFile(String name, byte[] content) {}
}
