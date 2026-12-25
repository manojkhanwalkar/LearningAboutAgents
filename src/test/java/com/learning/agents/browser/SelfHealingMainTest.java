package com.learning.agents.browser;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/** Runs the sample's {@code main} end to end; it uses a real browser only if one is installed. */
class SelfHealingMainTest {

  @Test
  void theSampleComparesFourApproachesAndTheSecondHybridRunNeedsNoModel() throws Exception {
    PrintStream original = System.out;
    var bytes = new ByteArrayOutputStream();
    try {
      System.setOut(new PrintStream(bytes, true, StandardCharsets.UTF_8));
      SelfHealingWebAgent.main(new String[0]);
    } finally {
      System.setOut(original);
    }
    String out = bytes.toString(StandardCharsets.UTF_8);
    assertTrue(out.contains("approach"), out);
    assertTrue(out.contains("script alone"), out);
    assertTrue(out.contains("failed at step 8"), out);
    assertTrue(Pattern.compile("(?m)^hybrid, second run +8 +0 +0 ").matcher(out).find(), out);
    assertTrue(Pattern.compile("(?m)^hybrid, first run +7 +1 +1 ").matcher(out).find(), out);
    assertTrue(out.contains("computed in code: "), out);
    assertFalse(out.contains(FakeSite.PASSWORD));
  }
}
