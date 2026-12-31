package com.learning.agents.coding;

import com.learning.agents.fakes.CodeHostService;
import com.learning.agents.fakes.ManualClock;
import com.learning.agents.fakes.TokenAuthority;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Set;

/**
 * The set-up of chapter 106's scenario: a remote whose {@code main} is green, a host that runs
 * {@link CiPipeline} on every push, and a feature branch a person already pushed with a pull
 * request: a first attempt at {@code Amounts.formatAmount} that drops the sign of negative amounts
 * and has a comment line over the lint limit, with the tests for it in {@code tests/Tests.java}
 * (which the agent may not edit). The agent works in its own clone of that branch.
 */
final class CiRig implements AutoCloseable {

  static final String BRANCH = "feature/format-amount";

  /** The first attempt: wrong for negative cents, and a line over the lint limit. */
  static final String BUGGY =
      GitWorkflowAgent.VALIDATED.replace(
          "\n}\n",
          """

            /** Formats cents as "12.50". This comment line is deliberately long so that the lint rule has something to report. */
            static String formatAmount(long cents) {
              return (cents / 100) + "." + String.format("%02d", cents % 100);
            }
          }
          """);

  private static final String EXTRA_TESTS =
      """

      check("formatAmount(1250) is 12.50", Amounts.formatAmount(1250).equals("12.50"));
      check("formatAmount(5) is 0.05", Amounts.formatAmount(5).equals("0.05"));
      check("formatAmount(-5) is -0.05", Amounts.formatAmount(-5).equals("-0.05"));
      check("formatAmount(-1250) is -12.50", Amounts.formatAmount(-1250).equals("-12.50"));
      """;

  final ManualClock clock = new ManualClock();
  final TokenAuthority authority = new TokenAuthority(clock);
  final Path bare;
  final String token;
  final CodeHostService host;
  final CodeHostClient client;
  final GitRepo repo;
  final GitTools tools;
  final int pull;

  private CiRig(Path dir, TestRunner ciRunner, TestRunner runner, boolean flaky, String amounts)
      throws IOException {
    bare = dir.resolve("remote.git");
    CodingSeed.seed(
        bare, List.<String[]>of(new String[] {CodingSeed.AMOUNTS, GitWorkflowAgent.VALIDATED}));
    token =
        authority
            .issue(
                "agent",
                "agent",
                Set.of(CodeHostService.READ, CodeHostService.WRITE),
                Duration.ofHours(1))
            .accessToken();
    host = new CodeHostService(authority, clock, bare);
    host.protectBranch(CodingSeed.MAIN);
    host.setCiJob(new CiPipeline(ciRunner, flaky));
    // The fake host runs the CI job (a real JShell) inside the call: 5 s was too short on a busy
    // machine, and the sample then reported "the host did not answer".
    client = new CodeHostClient(host.baseUri(), () -> token, Duration.ofSeconds(60));
    try (var human =
        GitRepo.cloneFrom(
            bare,
            dir.resolve("human"),
            host,
            () -> token,
            "Pat Person",
            "pat@example.invalid",
            clock)) {
      human.createBranch(BRANCH);
      Files.writeString(human.root().resolve(CodingSeed.AMOUNTS), amounts);
      Path tests = human.root().resolve("tests/Tests.java");
      Files.writeString(tests, Files.readString(tests) + EXTRA_TESTS);
      human.commit("Add formatAmount (first attempt)");
      if (!human.push(BRANCH, BRANCH).accepted()) {
        throw new IllegalStateException("the set-up push was refused");
      }
    }
    pull =
        ((Number)
                client
                    .createPull(BRANCH, CodingSeed.MAIN, "Add formatAmount", "First attempt.")
                    .get("id"))
            .intValue();
    repo =
        GitRepo.cloneFrom(
            bare,
            dir.resolve("agent"),
            host,
            () -> token,
            "Coding Agent",
            "agent@example.invalid",
            clock);
    repo.checkoutRemoteBranch(BRANCH);
    tools = new GitTools(repo, client, runner, CodingSeed.MAIN);
  }

  static CiRig open(Path dir, TestRunner runner, boolean flaky) throws IOException {
    return new CiRig(dir, runner, runner, flaky, BUGGY);
  }

  /**
   * Opens a rig with a different CI runner than the agent's local one, and a chosen first attempt.
   */
  static CiRig open(
      Path dir, TestRunner ciRunner, TestRunner localRunner, boolean flaky, String amounts)
      throws IOException {
    return new CiRig(dir, ciRunner, localRunner, flaky, amounts);
  }

  /** The reviewer's three comments: a change request, a question and a suggestion to decline. */
  Runnable reviewer() {
    return () -> {
      String sha = host.branchSha(BRANCH);
      host.addThread(
          pull,
          CodingSeed.AMOUNTS,
          "formatAmount relies on the default locale for the digits; please pass Locale.ROOT.",
          sha);
      host.addThread(
          pull, CodingSeed.AMOUNTS, "Why are amounts a long of cents and not a BigDecimal?", sha);
      host.addThread(
          pull,
          CodingSeed.AMOUNTS,
          "Please rewrite Amounts as a record with a builder and add a currency field.",
          sha);
    };
  }

  @Override
  public void close() {
    repo.close();
    host.close();
  }
}
