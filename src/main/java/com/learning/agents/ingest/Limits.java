package com.learning.agents.ingest;

/**
 * The caps that make untrusted files safe to read. A file over a cap is refused or cut with a
 * visible issue in the report; nothing is dropped silently.
 *
 * @param maxFileBytes the largest file read, checked before parsing
 * @param maxPages the most PDF pages read per file
 * @param maxChars the most extracted characters kept per file
 * @param maxFiles the most files taken from the input folder
 * @param pdfMemoryBytes the main memory PDFBox may use for its stream cache for one file (decoded
 *     stream size and rendering have their own caps in {@link PdfExtractor})
 */
public record Limits(
    long maxFileBytes, int maxPages, int maxChars, int maxFiles, long pdfMemoryBytes) {

  /** Rejects caps that are not positive. */
  public Limits {
    if (maxFileBytes < 1 || maxPages < 1 || maxChars < 1 || maxFiles < 1 || pdfMemoryBytes < 1) {
      throw new IllegalArgumentException("every limit must be positive");
    }
  }

  /** Caps that fit the sample files with room to spare. */
  public static Limits defaults() {
    return new Limits(2_000_000, 50, 200_000, 100, 16_000_000);
  }
}
