package com.learning.agents.coding;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.learning.agents.fakes.CodeHostService;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CodeHostServiceTest {

  @TempDir Path tmp;

  private void push(CodingFixture f, String branch) throws Exception {
    f.repo.createBranch(branch);
    Files.writeString(f.work.resolve("a.txt"), "a");
    f.repo.commit("A");
    assertTrue(f.repo.push(branch, branch).accepted());
  }

  @Test
  void pullRequestIsOpenedAndShownWithItsCiState() throws Exception {
    try (var f = new CodingFixture(tmp, CodingFixture.PASSING)) {
      push(f, "feature/x");
      var pull = f.client.createPull("feature/x", "main", "Title", "Body");
      assertEquals(1, ((Number) pull.get("id")).intValue());
      assertEquals("none", pull.get("ci"));
      assertEquals(f.host.branchSha("feature/x"), pull.get("head_sha"));
      assertEquals("Title", f.client.pull(1).get("title"));
      assertEquals("Title", f.host.pull(1).get("title"));
      assertNull(f.host.pull(9));
      // The same request again is the same pull request (idempotency key).
      var again = f.client.createPull("feature/x", "main", "Title", "Body");
      assertEquals(1, ((Number) again.get("id")).intValue());
    }
  }

  @Test
  void pullRequestNeedsRealDistinctBranchesAndValidText() throws Exception {
    try (var f = new CodingFixture(tmp, CodingFixture.PASSING)) {
      push(f, "feature/x");
      assertEquals(422, status(() -> f.client.createPull("nope", "main", "T", "B")));
      assertEquals(400, status(() -> f.client.createPull("main", "main", "T", "B")));
      assertEquals(400, status(() -> f.client.createPull("feature/x", "main", "", "B")));
      assertEquals(
          400, status(() -> f.client.createPull("feature/x", "main", "T".repeat(201), "B")));
      assertEquals(400, status(() -> f.client.createPull("bad name", "main", "T", "B")));
      assertEquals(404, status(() -> f.client.pull(77)));
    }
  }

  private static int status(Runnable call) {
    var e = assertThrows(CodeHostClient.HostError.class, call::run);
    return e.status();
  }

  @Test
  void readOnlyTokenCannotOpenPullRequestOrPush() throws Exception {
    try (var f = new CodingFixture(tmp, CodingFixture.PASSING)) {
      push(f, "feature/x");
      var reader = f.authority.issue("r", "c", Set.of(CodeHostService.READ), Duration.ofHours(1));
      var client = new CodeHostClient(f.host.baseUri(), reader::accessToken, Duration.ofSeconds(5));
      assertEquals(403, status(() -> client.createPull("feature/x", "main", "T", "B")));
      assertThrows(SecurityException.class, () -> f.host.receivePack(reader.accessToken()));
      assertThrows(SecurityException.class, () -> f.host.receivePack(null));
      assertThrows(SecurityException.class, () -> f.host.receivePack("garbage"));
      var anonymous = new CodeHostClient(f.host.baseUri(), () -> "garbage", Duration.ofSeconds(5));
      assertEquals(401, status(() -> anonymous.pull(1)));
    }
  }

  @Test
  void theClientOnlyTalksToLoopback() {
    for (String bad :
        List.of(
            "http://example.com",
            "https://127.0.0.1:1",
            "http://user@127.0.0.1:1",
            "http://10.0.0.5:80")) {
      assertThrows(
          IllegalArgumentException.class,
          () -> new CodeHostClient(java.net.URI.create(bad), () -> "t", Duration.ofSeconds(1)),
          bad);
    }
  }

  @Test
  void threadsAreRepliedToAndResolved() throws Exception {
    try (var f = new CodingFixture(tmp, CodingFixture.PASSING)) {
      push(f, "feature/x");
      f.client.createPull("feature/x", "main", "T", "B");
      String tid = f.host.addThread(1, "src/Amounts.java", "Please rename this", "abc");
      var threads = f.client.threads(1);
      assertEquals(1, threads.size());
      assertEquals(false, threads.get(0).get("resolved"));
      f.client.reply(1, tid, "Done");
      assertEquals(List.of("Done"), f.host.thread(1, tid).get("replies"));
      assertEquals(true, f.client.resolve(1, tid).get("resolved"));
      assertEquals(404, status(() -> f.client.reply(1, "t99", "x")));
      assertEquals(404, status(() -> f.client.resolve(5, tid)));
      assertEquals(400, status(() -> f.client.reply(1, tid, "")));
      assertNull(f.host.thread(1, "t99"));
      assertNull(f.host.thread(8, "t1"));
      assertThrows(IllegalArgumentException.class, () -> f.host.addThread(8, "p", "t", "c"));
    }
  }

  @Test
  void threadsAndRepliesAreBounded() throws Exception {
    try (var f = new CodingFixture(tmp, CodingFixture.PASSING)) {
      push(f, "feature/x");
      f.client.createPull("feature/x", "main", "T", "B");
      String tid = f.host.addThread(1, "p", "c", "x");
      for (int i = 0; i < CodeHostService.MAX_REPLIES; i++) {
        f.client.reply(1, tid, "r" + i);
      }
      assertEquals(409, status(() -> f.client.reply(1, tid, "one more")));
      for (int i = 1; i < CodeHostService.MAX_THREADS; i++) {
        f.host.addThread(1, "p", "c", "x");
      }
      assertThrows(IllegalStateException.class, () -> f.host.addThread(1, "p", "c", "x"));
    }
  }

  @Test
  void protectedBranchRefusesEveryPushWithTheHostsWords() throws Exception {
    try (var f = new CodingFixture(tmp, CodingFixture.PASSING)) {
      assertTrue(f.host.isProtected("main"));
      assertTrue(f.client.isProtected("main"));
      assertFalse(f.host.isProtected("feature/x"));
      f.repo.createBranch("feature/x");
      Files.writeString(f.work.resolve("a.txt"), "a");
      f.repo.commit("A");
      var refused = f.repo.push("feature/x", "main");
      assertFalse(refused.accepted());
      assertEquals(
          "protected branch main: open a pull request instead of pushing", refused.message());
      assertEquals(0, f.host.pushCount());
      assertEquals(1, f.host.rejectedCount());
      assertThrows(IllegalArgumentException.class, () -> f.host.protectBranch("bad name"));
      assertEquals(404, status(() -> f.client.isProtected("nope")));
      assertNull(f.client.branchSha("nope"));
      assertEquals(f.host.branchSha("main"), f.client.branchSha("main"));
    }
  }

  private static String forced(CodingFixture f, String spec) throws Exception {
    var uri = new org.eclipse.jgit.transport.URIish("codehost://local/r");
    try (var t = new HostTransport(f.repo.repositoryForTest(), uri, f.host, f.token)) {
      var updates =
          t.findRemoteRefUpdatesFor(List.of(new org.eclipse.jgit.transport.RefSpec(spec)));
      var result = t.push(org.eclipse.jgit.lib.NullProgressMonitor.INSTANCE, updates);
      var update = result.getRemoteUpdates().iterator().next();
      return update.getStatus() + ":" + update.getMessage();
    }
  }

  @Test
  void forcePushDeleteOrTagIsRefusedByTheHost() throws Exception {
    try (var f = new CodingFixture(tmp, CodingFixture.PASSING)) {
      push(f, "feature/x");
      org.eclipse.jgit.api.Git.wrap(f.repo.repositoryForTest()).checkout().setName("main").call();
      f.repo.createBranch("other");
      Files.writeString(f.work.resolve("b.txt"), "b");
      f.repo.commit("B");
      String landed = f.host.branchSha("feature/x");
      String forceResult = forced(f, "+refs/heads/other:refs/heads/feature/x");
      assertTrue(forceResult.contains("non-fast forward"), forceResult);
      assertEquals(landed, f.host.branchSha("feature/x"));
      String deleteResult = forced(f, ":refs/heads/feature/x");
      assertTrue(deleteResult.contains("deletion prohibited"), deleteResult);
      assertEquals(landed, f.host.branchSha("feature/x"));
      String tagResult = forced(f, "refs/heads/other:refs/tags/v1");
      assertTrue(tagResult.contains("only branches can be pushed"), tagResult);
      assertEquals(1, f.host.pushCount());
    }
  }

  @Test
  void ciRunsOnEveryAcceptedPushAndCanBeRerunWithinTheLimit() throws Exception {
    try (var f = new CodingFixture(tmp, CodingFixture.PASSING)) {
      var seen = new java.util.ArrayList<String>();
      f.host.setCiJob((tree, sha, attempt) -> {
        seen.add(attempt + ":" + Files.exists(tree.resolve("src/Amounts.java")));
        return new CodeHostService.CiResult(attempt > 1, "line 1\nline 2");
      });
      push(f, "feature/x");
      String sha = f.host.branchSha("feature/x");
      assertEquals(List.of("1:true"), seen);
      var status = f.client.status(sha);
      assertEquals("failure", status.get("state"));
      assertEquals("line 1\nline 2", f.client.ciLog(sha));
      f.client.createPull("feature/x", "main", "T", "B");
      assertEquals("failure", f.client.pull(1).get("ci"));
      var rerun = f.client.rerun(sha);
      assertEquals("success", rerun.get("state"));
      assertEquals(2, ((Number) rerun.get("attempt")).intValue());
      assertEquals("success", f.client.status(sha).get("state"));
      assertEquals(2, f.host.ciRuns(sha).size());
      f.client.rerun(sha);
      f.client.rerun(sha);
      assertEquals(429, status(() -> f.client.rerun(sha)));
      assertEquals(404, status(() -> f.client.ciLog("0".repeat(40))));
      assertEquals(404, status(() -> f.client.status("nothex")));
      assertEquals(404, status(() -> f.client.rerun("1".repeat(40))));
    }
  }

  @Test
  void withoutCiJobThereIsNoStatusAndNoRerun() throws Exception {
    try (var f = new CodingFixture(tmp, CodingFixture.PASSING)) {
      push(f, "feature/x");
      String sha = f.host.branchSha("feature/x");
      assertEquals("none", f.client.status(sha).get("state"));
      assertEquals(404, status(() -> f.client.ciLog(sha)));
      assertEquals(404, status(() -> f.client.rerun(sha)));
      assertEquals(List.of(), f.host.ciRuns(sha));
    }
  }

  @Test
  void ciSeesNoLinksAndNoOversizeFiles() throws Exception {
    try (var f = new CodingFixture(tmp, CodingFixture.PASSING)) {
      var logs = new java.util.ArrayList<Boolean>();
      f.host.setCiJob((tree, sha, attempt) -> {
        logs.add(Files.exists(tree.resolve("big.txt")));
        return new CodeHostService.CiResult(true, "ok");
      });
      f.repo.createBranch("feature/x");
      Files.writeString(
          f.work.resolve("big.txt"), "x".repeat(CodeHostService.MAX_TREE_FILE_BYTES + 1));
      f.repo.commit("Big");
      assertTrue(f.repo.push("feature/x", "feature/x").accepted());
      assertEquals(List.of(false), logs);
      String log = f.client.ciLog(f.host.branchSha("feature/x"));
      assertTrue(log.contains("[host] left out big.txt"), log);
    }
  }

  @Test
  void hostOnNonRepositoryFailsToStart() {
    assertThrows(
        java.io.UncheckedIOException.class,
        () ->
            new CodeHostService(
                new com.learning.agents.fakes.TokenAuthority(
                    new com.learning.agents.fakes.ManualClock()),
                new com.learning.agents.fakes.ManualClock(),
                tmp));
  }

  @Test
  void hostThatIsDownIsReportedAsNoAnswer() throws Exception {
    CodeHostClient client;
    try (var f = new CodingFixture(tmp, CodingFixture.PASSING)) {
      client = new CodeHostClient(f.host.baseUri(), () -> f.token, Duration.ofSeconds(1));
    }
    var e = assertThrows(CodeHostClient.HostError.class, () -> client.pull(1));
    assertEquals(0, e.status());
    assertEquals("the host did not answer", e.getMessage());
  }
}
