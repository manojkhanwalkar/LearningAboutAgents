package com.learning.agents.ingest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TesseractOcrTest {

  @TempDir Path dir;

  @Test
  void theProbeFindsAnExecutableOnThePath() throws IOException {
    assertTrue(TesseractOcr.find(dir + File.pathSeparator).isEmpty());
    Path binary = Files.createFile(dir.resolve("tesseract"));
    assertTrue(binary.toFile().setExecutable(true));
    assertEquals(Optional.of(binary), TesseractOcr.find(dir.toString()));
    assertTrue(TesseractOcr.find(null).isEmpty());
  }

  @Test
  void nonExecutableFileIsNotTaken() throws IOException {
    Path binary = Files.createFile(dir.resolve("tesseract"));
    assertTrue(binary.toFile().setExecutable(false));
    assertTrue(TesseractOcr.find(dir.toString()).isEmpty());
  }

  @Test
  void detectUsesTheInjectedProbe() {
    assertEquals("none", TesseractOcr.detect(Optional::empty, null).name());
    var found = TesseractOcr.detect(() -> Optional.of(Path.of("/bin/tesseract")), null);
    assertInstanceOf(TesseractOcr.class, found);
    assertEquals("tesseract", found.name());
  }

  @Test
  void theCommandHasFixedArgumentsAndNoShell() {
    var commands = new ArrayList<List<String>>();
    var ocr =
        new TesseractOcr(
            Path.of("/usr/bin/tesseract"),
            (command, timeout, cap) -> {
              commands.add(command);
              assertEquals(TesseractOcr.TIMEOUT, timeout);
              assertEquals(TesseractOcr.MAX_OUTPUT_BYTES, cap);
              return Optional.of(" page text\n".getBytes(StandardCharsets.UTF_8));
            });
    var text = ocr.recognize(new BufferedImage(4, 4, BufferedImage.TYPE_INT_RGB));
    assertEquals(Optional.of("page text"), text);
    var command = commands.get(0);
    assertEquals(3, command.size());
    assertEquals("/usr/bin/tesseract", command.get(0));
    assertEquals("stdout", command.get(2));
    assertFalse(Files.exists(Path.of(command.get(1))));
  }

  @Test
  void failedRunGivesNoText() {
    var ocr = new TesseractOcr(Path.of("/x"), (c, t, m) -> Optional.empty());
    assertTrue(ocr.recognize(new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB)).isEmpty());
    var blank = new TesseractOcr(Path.of("/x"), (c, t, m) -> Optional.of(new byte[] {' '}));
    assertTrue(blank.recognize(new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB)).isEmpty());
  }

  @Test
  void theRealRunnerReportsMissingProgramWithoutStartingOne() {
    var runner = TesseractOcr.processRunner();
    assertTrue(
        runner
            .run(List.of(dir.resolve("no-such-program").toString()), Duration.ofSeconds(1), 10)
            .isEmpty());
  }

  @Test
  void theRealRunnerStopsProgramsThatOutliveTheTimeout() {
    Path sleep = Path.of("/bin/sleep");
    Assumptions.assumeTrue(Files.isExecutable(sleep), "needs /bin/sleep");
    long start = System.nanoTime();
    var out =
        TesseractOcr.processRunner()
            .run(List.of(sleep.toString(), "20"), Duration.ofMillis(300), 10);
    long millis = (System.nanoTime() - start) / 1_000_000;
    assertTrue(out.isEmpty());
    assertTrue(millis < 5_000, "took " + millis + " ms");
  }
}
