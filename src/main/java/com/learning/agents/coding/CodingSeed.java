package com.learning.agents.coding;

import com.learning.agents.harness.core.SampleWorkspace;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.errors.GitAPIException;
import org.eclipse.jgit.lib.PersonIdent;

/**
 * Builds the remote the coding samples work against, on this machine only: a bare repository in a
 * temporary folder seeded with the sample workspace plus {@code src/Amounts.java}, a money parser
 * the sample workspace does not have, written here in code so the shared workspace files stay as
 * they are. It also plays the part of a teammate who commits to {@code main} behind the agent's
 * back. Setup code like this pushes straight into the bare repository (it stands for people with
 * rights the agent does not have); the agent never does.
 */
public final class CodingSeed {

  /** The branch pull requests target. */
  public static final String MAIN = "main";

  /** The file the task changes. */
  public static final String AMOUNTS = "src/Amounts.java";

  /** The base version of {@code parseAmount}: no validation, and {@code "12.5"} is 12.05. */
  static final String AMOUNTS_BASE =
      """
      /** Money helpers. */
      class Amounts {

        /** Parses an amount such as "12.50" into cents. */
        static long parseAmount(String text) {
          String[] parts = text.split("\\\\.");
          long whole = Long.parseLong(parts[0]);
          long fraction = parts.length > 1 ? Long.parseLong(parts[1]) : 0;
          return whole * 100 + fraction;
        }
      }
      """;

  /** What the teammate changes in the same lines the agent edits. */
  static final String AMOUNTS_TEAMMATE =
      """
      /** Money helpers. */
      class Amounts {

        /** Parses an amount such as "12.50" or " 12.50 " into cents; spaces are ignored. */
        static long parseAmount(String text) {
          String[] parts = text.trim().split("\\\\.");
          long whole = Long.parseLong(parts[0]);
          long fraction = parts.length > 1 ? Long.parseLong(parts[1]) : 0;
          return whole * 100 + fraction;
        }
      }
      """;

  /**
   * The sample workspace ships {@code countWords} broken (another example's task), which would make
   * the baseline red. The coding seed replaces the file with a fixed one, in code, so the shared
   * resource stays as it is.
   */
  static final String TEXT_UTIL =
      """
      /** Small text helpers. */
      class TextUtil {

        /** The text backwards. */
        static String reverse(String s) {
          return new StringBuilder(s).reverse().toString();
        }

        /** How many words the text has, where words are separated by any amount of white space. */
        static int countWords(String s) {
          String t = s.strip();
          return t.isEmpty() ? 0 : t.split("\\s+").length;
        }
      }
      """;

  private static final PersonIdent SEEDER =
      new PersonIdent(
          "Seed Bot",
          "seed@example.invalid",
          Instant.parse("2026-03-02T08:00:00Z"),
          ZoneOffset.UTC);
  private static final PersonIdent TEAMMATE =
      new PersonIdent(
          "Taylor Teammate",
          "taylor@example.invalid",
          Instant.parse("2026-03-02T09:30:00Z"),
          ZoneOffset.UTC);

  private CodingSeed() {}

  /**
   * Creates the bare repository at {@code bare} (a new, empty or missing folder) with {@code main}
   * holding the sample workspace and {@code src/Amounts.java}, then {@code extra} files on top.
   *
   * @param extra relative paths and contents added to the seed (overriding a sample file of the
   *     same name), in pairs
   */
  public static void seed(Path bare, List<String[]> extra) {
    try (var sample = SampleWorkspace.copy()) {
      Files.writeString(sample.root().resolve(AMOUNTS), AMOUNTS_BASE, StandardCharsets.UTF_8);
      Files.writeString(
          sample.root().resolve("src/TextUtil.java"), TEXT_UTIL, StandardCharsets.UTF_8);
      for (String[] file : extra) {
        Path target = sample.root().resolve(file[0]).normalize();
        if (!target.startsWith(sample.root())) {
          throw new IllegalArgumentException("seed path leaves the workspace");
        }
        Files.createDirectories(target.getParent());
        Files.writeString(target, file[1], StandardCharsets.UTF_8);
      }
      Git.init().setBare(true).setDirectory(bare.toFile()).setInitialBranch(MAIN).call().close();
      try (Git work =
          Git.init().setDirectory(sample.root().toFile()).setInitialBranch(MAIN).call()) {
        work.add().addFilepattern(".").call();
        work.commit()
            .setMessage("Seed the workspace")
            .setAuthor(SEEDER)
            .setCommitter(SEEDER)
            .setNoVerify(true)
            .setSign(false)
            .call();
        work.push().setRemote(bare.toRealPath().toString()).add(MAIN).call();
      }
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    } catch (GitAPIException e) {
      throw new IllegalStateException("seeding failed", e);
    }
  }

  /** Seeds the standard remote for chapter 105. */
  public static void seed(Path bare) {
    seed(bare, List.of());
  }

  /**
   * A teammate changes {@code src/Amounts.java} on {@code main} (trims the input), so a branch that
   * changes the same lines conflicts when it is rebased.
   *
   * @param work an empty folder for the teammate's clone
   * @return the new commit id
   */
  public static String teammateCommit(Path bare, Path work) {
    try (Git git =
        Git.cloneRepository()
            .setURI(bare.toRealPath().toString())
            .setDirectory(work.toFile())
            .call()) {
      Files.writeString(work.resolve(AMOUNTS), AMOUNTS_TEAMMATE, StandardCharsets.UTF_8);
      git.add().addFilepattern(AMOUNTS).call();
      String sha =
          git.commit()
              .setMessage("Trim spaces around amounts")
              .setAuthor(TEAMMATE)
              .setCommitter(TEAMMATE)
              .setNoVerify(true)
              .setSign(false)
              .call()
              .name();
      git.push().setRemote(bare.toRealPath().toString()).add(MAIN).call();
      return sha;
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    } catch (GitAPIException e) {
      throw new IllegalStateException("the teammate's commit failed", e);
    }
  }
}
