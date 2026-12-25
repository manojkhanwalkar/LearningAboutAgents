package com.learning.agents.ingest;

import java.io.IOException;

/** Turns the bytes of one file of one type into a {@link ParsedDocument}. */
public interface Extractor {

  /**
   * Extracts text and structure.
   *
   * @param name the file name, kept as the source
   * @param bytes the file content, already within the size cap
   * @param limits the caps to respect while parsing
   * @throws IOException when the file cannot be read as this type
   */
  ParsedDocument extract(String name, byte[] bytes, Limits limits) throws IOException;
}
