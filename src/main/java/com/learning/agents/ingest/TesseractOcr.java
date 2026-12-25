package com.learning.agents.ingest;

import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import javax.imageio.ImageIO;

/**
 * OCR through the {@code tesseract} command line program when it is on the PATH. The command has
 * fixed arguments and no shell, the run has a timeout and the output is capped. The binary lookup
 * and the command runner are injected, so tests never start a process.
 */
public final class TesseractOcr implements Ocr {

  /** How long one page may take. */
  static final Duration TIMEOUT = Duration.ofSeconds(30);

  /** The most output bytes read from one run. */
  static final int MAX_OUTPUT_BYTES = 200_000;

  /** Runs a command with a timeout and returns its standard output, capped. */
  public interface CommandRunner {

    /** The output bytes, or empty on a timeout, a failure or a non-zero exit. */
    Optional<byte[]> run(List<String> command, Duration timeout, int maxOutputBytes);
  }

  private static final Pattern PATH_SPLIT = Pattern.compile(Pattern.quote(File.pathSeparator));

  private final Path binary;
  private final CommandRunner runner;

  /** Uses {@code binary} through {@code runner}. */
  public TesseractOcr(Path binary, CommandRunner runner) {
    this.binary = binary;
    this.runner = runner;
  }

  /**
   * Finds Tesseract with {@code probe}: the engine when the probe finds a binary, else {@link
   * Ocr#absent()}.
   */
  public static Ocr detect(Supplier<Optional<Path>> probe, CommandRunner runner) {
    return probe.get().<Ocr>map(path -> new TesseractOcr(path, runner)).orElseGet(Ocr::absent);
  }

  /** Looks for an executable named {@code tesseract} in the directories of a PATH string. */
  public static Optional<Path> find(String pathEnv) {
    if (pathEnv == null) {
      return Optional.empty();
    }
    for (String dir : PATH_SPLIT.splitAsStream(pathEnv).toList()) {
      if (dir.isBlank()) {
        continue;
      }
      try {
        Path candidate = Path.of(dir).resolve("tesseract");
        if (Files.isRegularFile(candidate) && Files.isExecutable(candidate)) {
          return Optional.of(candidate);
        }
      } catch (RuntimeException e) {
        // An invalid path entry is skipped.
      }
    }
    return Optional.empty();
  }

  @Override
  public Optional<String> recognize(BufferedImage image) {
    Path png = null;
    try {
      png = Files.createTempFile("ocr-page", ".png");
      ImageIO.write(image, "png", png.toFile());
      List<String> command = List.of(binary.toString(), png.toString(), "stdout");
      return runner
          .run(command, TIMEOUT, MAX_OUTPUT_BYTES)
          .map(out -> new String(out, StandardCharsets.UTF_8).strip())
          .filter(text -> !text.isEmpty());
    } catch (IOException e) {
      return Optional.empty();
    } finally {
      if (png != null) {
        try {
          Files.deleteIfExists(png);
        } catch (IOException e) {
          // The temporary file is left for the operating system to clean up.
        }
      }
    }
  }

  @Override
  public String name() {
    return "tesseract";
  }

  /** The real runner: {@link ProcessBuilder}, no shell, a timeout and a cap on the output. */
  public static CommandRunner processRunner() {
    return (command, timeout, maxOutputBytes) -> {
      Process process = null;
      try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
        process =
            new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.DISCARD).start();
        process.getOutputStream().close();
        var running = process;
        var reader = executor.submit(() -> running.getInputStream().readNBytes(maxOutputBytes));
        byte[] out = reader.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        boolean done = process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS);
        return done && process.exitValue() == 0 ? Optional.of(out) : Optional.empty();
      } catch (TimeoutException | ExecutionException | IOException e) {
        return Optional.empty();
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        return Optional.empty();
      } finally {
        if (process != null) {
          process.destroyForcibly();
        }
      }
    };
  }
}
