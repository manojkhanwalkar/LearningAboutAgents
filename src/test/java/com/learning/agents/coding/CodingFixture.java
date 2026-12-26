package com.learning.agents.coding;

import com.learning.agents.fakes.CodeHostService;
import com.learning.agents.fakes.ManualClock;
import com.learning.agents.fakes.TokenAuthority;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Set;

/** A seeded remote, a host, a client and a clone for the coding tests. */
final class CodingFixture implements AutoCloseable {

  static final TestRunner PASSING = root -> new TestResult(true, 12, 0, 0, false, List.of());
  static final TestRunner FAILING =
      root -> new TestResult(false, 11, 1, 0, false, List.of("parseAmount rejects letters"));

  final ManualClock clock = new ManualClock();
  final TokenAuthority authority = new TokenAuthority(clock);
  final Path bare;
  final Path work;
  final String token;
  final CodeHostService host;
  final CodeHostClient client;
  final GitRepo repo;
  final GitTools tools;

  CodingFixture(Path tmp, TestRunner runner) throws IOException {
    bare = tmp.resolve("remote.git");
    work = tmp.resolve("clone");
    CodingSeed.seed(bare);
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
    client = new CodeHostClient(host.baseUri(), () -> token, Duration.ofSeconds(5));
    repo =
        GitRepo.cloneFrom(bare, work, host, () -> token, "Agent", "agent@example.invalid", clock);
    tools = new GitTools(repo, client, runner, CodingSeed.MAIN);
  }

  @Override
  public void close() {
    repo.close();
    host.close();
  }
}
