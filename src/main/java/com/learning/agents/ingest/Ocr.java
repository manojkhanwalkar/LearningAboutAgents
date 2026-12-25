package com.learning.agents.ingest;

import java.awt.image.BufferedImage;
import java.util.Optional;

/** Reads the text in a page image. The pipeline works without one: pages are then flagged. */
public interface Ocr {

  /** The text in the image, or empty when this engine could not read it. */
  Optional<String> recognize(BufferedImage image);

  /** A short name for the report. */
  String name();

  /** Whether this engine can read anything; when not, pages are flagged without being rendered. */
  default boolean available() {
    return true;
  }

  /** No OCR engine: pages without a text layer are only flagged. */
  static Ocr absent() {
    return new Ocr() {
      @Override
      public Optional<String> recognize(BufferedImage image) {
        return Optional.empty();
      }

      @Override
      public String name() {
        return "none";
      }

      @Override
      public boolean available() {
        return false;
      }
    };
  }
}
