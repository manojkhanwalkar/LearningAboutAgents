package com.learning.agents.browser;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

/** Runs the sample's {@code main} end to end; it uses a real browser only if one is installed. */
class WebNavigatorMainTest {

  @Test
  void theSampleRunsAndNeverPrintsThePassword() throws Exception {
    PrintStream original = System.out;
    var bytes = new ByteArrayOutputStream();
    try {
      System.setOut(new PrintStream(bytes, true, StandardCharsets.UTF_8));
      WebNavigatorAgent.main(new String[0]);
    } finally {
      System.setOut(original);
    }
    String out = bytes.toString(StandardCharsets.UTF_8);
    assertTrue(out.contains("status: DONE"), out);
    assertTrue(out.contains("computed in code: "), out);
    assertFalse(out.contains(FakeSite.PASSWORD));
  }
}
