package com.learning.agents.coding;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.learning.agents.fakes.CodeHostService;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import org.eclipse.jgit.api.Git;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GitRepoTest {

  @TempDir Path tmp;

  private static void write(Path file, String text) throws IOException {
    Files.writeString(file, text);
  }

  @Test
  void cloneStartsCleanOnMain() throws Exception {
    try (var f = new CodingFixture(tmp, CodingFixture.PASSING)) {
      assertEquals("main", f.repo.branch());
      assertTrue(f.repo.clean());
      assertTrue(f.repo.status().startsWith("branch main; clean"));
      assertEquals(40, f.repo.headSha().length());
      assertFalse(f.repo.rebasing());
      assertEquals(
          List.of("Seed the workspace"), f.repo.log(5).stream().map(l -> l.substring(8)).toList());
      assertTrue(f.repo.hasFile("src/Amounts.java"));
      assertFalse(f.repo.hasFile("../outside"));
    }
  }

  @Test
  void folderThatIsNotBareRepositoryIsRefused() throws Exception {
    Path notRepo = Files.createDirectory(tmp.resolve("plain"));
    var e =
        assertThrows(
            GitRepo.Failure.class,
            () ->
                GitRepo.cloneFrom(
                    notRepo,
                    tmp.resolve("c"),
                    null,
                    () -> "t",
                    "A",
                    "a@b.c",
                    new com.learning.agents.fakes.ManualClock()));
    assertEquals("the remote is not a bare repository", e.getMessage());
    var missing =
        assertThrows(
            GitRepo.Failure.class,
            () ->
                GitRepo.cloneFrom(
                    tmp.resolve("none"),
                    tmp.resolve("c2"),
                    null,
                    () -> "t",
                    "A",
                    "a@b.c",
                    new com.learning.agents.fakes.ManualClock()));
    assertEquals("the remote or the working folder cannot be used", missing.getMessage());
  }

  @Test
  void treeWithFilterDriverSubmoduleOrLinkIsRefusedBeforeCheckout() throws Exception {
    for (String[] bad :
        new String[][] {
          {".gitattributes", "* filter=evil\n"},
          {"sub/.GitAttributes", "*.java FILTER=evil\n"},
          {".gitmodules", "[submodule \"x\"]\n"}
        }) {
      Path dir =
          Files.createDirectory(tmp.resolve("t" + Math.abs(bad[0].hashCode() + bad[1].length())));
      Path bare = dir.resolve("r.git");
      CodingSeed.seed(bare, List.<String[]>of(new String[] {bad[0], bad[1]}));
      var e =
          assertThrows(
              GitRepo.Failure.class,
              () ->
                  GitRepo.cloneFrom(
                      bare,
                      dir.resolve("c"),
                      null,
                      () -> "t",
                      "A",
                      "a@b.c",
                      new com.learning.agents.fakes.ManualClock()));
      assertTrue(e.getMessage().startsWith("refused:"), e.getMessage());
      assertFalse(Files.exists(dir.resolve("c/src")), "nothing was checked out");
    }
  }

  @Test
  void symbolicLinkInTheTreeIsRefused() throws Exception {
    Path bare = tmp.resolve("r.git");
    CodingSeed.seed(bare);
    Path scratch = tmp.resolve("scratch");
    try (Git git =
        Git.cloneRepository().setURI(bare.toString()).setDirectory(scratch.toFile()).call()) {
      Files.createSymbolicLink(scratch.resolve("link"), Path.of("/etc/passwd"));
      git.add().addFilepattern("link").call();
      git.commit().setMessage("link").setNoVerify(true).setSign(false).call();
      git.push().setRemote(bare.toString()).add("main").call();
    }
    var e =
        assertThrows(
            GitRepo.Failure.class,
            () ->
                GitRepo.cloneFrom(
                    bare,
                    tmp.resolve("c"),
                    null,
                    () -> "t",
                    "A",
                    "a@b.c",
                    new com.learning.agents.fakes.ManualClock()));
    assertEquals("refused: symbolic link link", e.getMessage());
  }

  @Test
  void branchNamesAreChecked() {
    for (String ok : List.of("feature/x", "a", "v1.2", "fix_it-now")) {
      assertTrue(GitRepo.validBranch(ok), ok);
    }
    for (String bad :
        List.of(
            "",
            "-x",
            "/x",
            "a..b",
            "a//b",
            "a/",
            "x.lock",
            "a b",
            "a~1",
            "a:b",
            "a@{b",
            "x".repeat(61))) {
      assertFalse(GitRepo.validBranch(bad), bad);
    }
    assertFalse(GitRepo.validBranch(null));
  }

  @Test
  void createBranchCommitAndDiff() throws Exception {
    try (var f = new CodingFixture(tmp, CodingFixture.PASSING)) {
      f.repo.createBranch("feature/x");
      assertEquals("feature/x", f.repo.branch());
      assertThrows(GitRepo.Failure.class, () -> f.repo.createBranch("feature/x"));
      assertThrows(GitRepo.Failure.class, () -> f.repo.createBranch("bad name"));
      assertThrows(GitRepo.Failure.class, () -> f.repo.commit("nothing here"));
      write(f.work.resolve("src/Amounts.java"), "class Amounts {}\n");
      write(f.work.resolve("notes.txt"), "new\n");
      assertTrue(f.repo.status().contains("modified src/Amounts.java"));
      assertTrue(f.repo.status().contains("untracked notes.txt"));
      String diff = f.repo.diff();
      assertTrue(diff.contains("+class Amounts {}"), diff);
      assertTrue(diff.contains("notes.txt"));
      String sha = f.repo.commit("Change things\n\nBody");
      assertEquals(sha, f.repo.headSha());
      assertTrue(f.repo.clean());
      assertEquals(List.of("notes.txt", "src/Amounts.java"), f.repo.pathsOfHead());
      assertTrue(f.repo.diffOfHead().contains("+new"));
      assertTrue(f.repo.diffBetween("main", "HEAD").contains("notes.txt"));
      assertEquals("new\n", f.repo.fileAt("HEAD", "notes.txt"));
      assertNull(f.repo.fileAt("HEAD", "missing.txt"));
      assertNull(f.repo.fileAt("nonexistent-rev", "x"));
      assertThrows(GitRepo.Failure.class, () -> f.repo.diffBetween("no such rev!", "HEAD"));
      assertThrows(GitRepo.Failure.class, () -> f.repo.diffBetween("nonexistent", "HEAD"));
      assertThrows(GitRepo.Failure.class, () -> f.repo.commit(" "));
      assertThrows(
          GitRepo.Failure.class, () -> f.repo.commit("x".repeat(GitRepo.MAX_MESSAGE_CHARS + 1)));
    }
  }

  @Test
  void deletedFileIsCommitted() throws Exception {
    try (var f = new CodingFixture(tmp, CodingFixture.PASSING)) {
      Files.delete(f.work.resolve("tasks.md"));
      assertTrue(f.repo.status().contains("missing tasks.md"));
      f.repo.commit("Remove the task list");
      assertEquals(List.of("tasks.md"), f.repo.pathsOfHead());
    }
  }

  @Test
  void longDiffIsCutAndSaysSo() throws Exception {
    try (var f = new CodingFixture(tmp, CodingFixture.PASSING)) {
      write(f.work.resolve("big.txt"), "line of text\n".repeat(5_000));
      String diff = f.repo.diff();
      assertTrue(diff.contains("[diff cut:"), diff.substring(Math.max(0, diff.length() - 100)));
      assertTrue(diff.length() < GitRepo.MAX_DIFF_CHARS + 100);
    }
  }

  @Test
  void longStatusListIsCut() throws Exception {
    try (var f = new CodingFixture(tmp, CodingFixture.PASSING)) {
      for (int i = 0; i < 25; i++) {
        write(f.work.resolve("f" + i + ".txt"), "x");
      }
      assertTrue(f.repo.status().contains("and 5 more"));
    }
  }

  @Test
  void hookFileMakesEveryChangingCallRefuseSoNoHookRuns() throws Exception {
    try (var f = new CodingFixture(tmp, CodingFixture.PASSING)) {
      Path hooks = f.work.resolve(".git/hooks");
      Files.createDirectories(hooks);
      write(hooks.resolve("pre-commit.sample"), "ignored sample");
      write(f.work.resolve("a.txt"), "a");
      f.repo.commit("A commit with only a sample hook");
      Path marker = tmp.resolve("hook-ran");
      for (String name : List.of("pre-commit", "commit-msg", "post-commit", "post-checkout")) {
        Path hook = hooks.resolve(name);
        write(hook, "#!/bin/sh\ntouch " + marker + "\n");
        Files.setPosixFilePermissions(hook, PosixFilePermissions.fromString("rwxr-xr-x"));
      }
      write(f.work.resolve("b.txt"), "b");
      var commit = assertThrows(GitRepo.Failure.class, () -> f.repo.commit("B"));
      assertEquals("refused: the repository has hook files", commit.getMessage());
      assertThrows(GitRepo.Failure.class, () -> f.repo.createBranch("x"));
      assertThrows(GitRepo.Failure.class, () -> f.repo.fetch());
      assertThrows(GitRepo.Failure.class, () -> f.repo.rebaseOnto("main"));
      assertThrows(GitRepo.Failure.class, () -> f.repo.continueRebase());
      assertThrows(GitRepo.Failure.class, () -> f.repo.push("main", "x"));
      assertFalse(Files.exists(marker), "no hook may run");
    }
  }

  @Test
  void commandSettingInTheConfigurationMakesEveryChangingCallRefuse() throws Exception {
    for (String[] setting :
        new String[][] {
          {"core", "hooksPath", "/tmp/hooks"},
          {"core", "fsmonitor", "evil"},
          {"core", "sshCommand", "evil"},
          {"gpg", "program", "evil"}
        }) {
      Path dir = Files.createDirectory(tmp.resolve("s" + setting[1]));
      try (var f = new CodingFixture(dir, CodingFixture.PASSING)) {
        var config =
            org.eclipse.jgit.lib.StoredConfig.class.cast(
                org.eclipse.jgit.storage.file.FileRepositoryBuilder.create(
                        f.work.resolve(".git").toFile())
                    .getConfig());
        config.setString(setting[0], null, setting[1], setting[2]);
        config.save();
        write(f.work.resolve("a.txt"), "a");
        var e = assertThrows(GitRepo.Failure.class, () -> f.repo.commit("A"));
        assertEquals("refused: the repository configures a command", e.getMessage());
      }
    }
    Path dir = Files.createDirectory(tmp.resolve("filters"));
    try (var f = new CodingFixture(dir, CodingFixture.PASSING)) {
      var config =
          org.eclipse.jgit.storage.file.FileRepositoryBuilder.create(
                  f.work.resolve(".git").toFile())
              .getConfig();
      config.setString("filter", "evil", "clean", "touch x");
      config.save();
      assertThrows(GitRepo.Failure.class, () -> f.repo.fetch());
    }
  }

  @Test
  void globalFilterDriverOfTheUserDoesNotStopTheAgentButInfoAttributesDoes() throws Exception {
    // git-lfs puts exactly this in ~/.gitconfig; it must not make every call refuse.
    Path userConfig = tmp.resolve("user.gitconfig");
    write(userConfig, "[filter \"lfs\"]\n\tclean = git-lfs clean -- %f\n\trequired = true\n");
    var previous = org.eclipse.jgit.util.SystemReader.getInstance();
    org.eclipse.jgit.util.SystemReader.setInstance(
        new org.eclipse.jgit.util.SystemReader.Delegate(previous) {
          @Override
          public org.eclipse.jgit.storage.file.FileBasedConfig openUserConfig(
              org.eclipse.jgit.lib.Config parent, org.eclipse.jgit.util.FS fs) {
            return new org.eclipse.jgit.storage.file.FileBasedConfig(
                parent, userConfig.toFile(), fs);
          }
        });
    try (var f = new CodingFixture(tmp, CodingFixture.PASSING)) {
      assertEquals(
          "git-lfs clean -- %f",
          f.repo.repositoryForTest().getConfig().getString("filter", "lfs", "clean"));
      f.repo.createBranch("feature/x");
      write(f.work.resolve("a.txt"), "a");
      assertNotNull(f.repo.commit("A"));
      Files.createDirectories(f.work.resolve(".git/info"));
      write(f.work.resolve(".git/info/attributes"), "* filter=lfs\n");
      write(f.work.resolve("b.txt"), "b");
      var e = assertThrows(GitRepo.Failure.class, () -> f.repo.commit("B"));
      assertEquals("refused: the repository has its own attributes file", e.getMessage());
    } finally {
      org.eclipse.jgit.util.SystemReader.setInstance(previous);
    }
  }

  @Test
  void fetchReadsTheBareFolderNeverTheConfiguredUrlOrCommand() throws Exception {
    Path marker = tmp.resolve("upload-pack-ran");
    for (String[] remote :
        new String[][] {
          {null, "touch " + marker + "; git-upload-pack"}, {"ssh://203.0.113.1/remote.git", null}
        }) {
      Path dir = Files.createDirectory(tmp.resolve("f" + (remote[0] == null ? "cmd" : "url")));
      try (var f = new CodingFixture(dir, CodingFixture.PASSING)) {
        var config = f.repo.repositoryForTest().getConfig();
        if (remote[0] != null) {
          config.setString("remote", "origin", "url", remote[0]);
        }
        if (remote[1] != null) {
          config.setString("remote", "origin", "uploadpack", remote[1]);
        }
        config.save();
        String teammate = CodingSeed.teammateCommit(f.bare, dir.resolve("teammate"));
        f.repo.fetch();
        assertEquals(teammate, f.repo.remoteSha("main"));
        assertFalse(Files.exists(marker), "no configured command may run");
      }
    }
  }

  @Test
  void rebaseConflictIsStoppedResolvedAndContinued() throws Exception {
    try (var f = new CodingFixture(tmp, CodingFixture.PASSING)) {
      f.repo.createBranch("feature/x");
      write(f.work.resolve("src/Amounts.java"), GitWorkflowAgent.VALIDATED);
      f.repo.commit("Validate");
      CodingSeed.teammateCommit(f.bare, tmp.resolve("teammate"));
      f.repo.fetch();
      assertNotNull(f.repo.remoteSha("main"));
      assertNull(f.repo.remoteSha("nope"));
      var outcome = f.repo.rebaseOnto("main");
      assertFalse(outcome.done());
      assertEquals(List.of("src/Amounts.java"), outcome.conflicts());
      assertTrue(f.repo.rebasing());
      assertTrue(f.repo.status().contains("rebase in progress"));
      assertTrue(f.repo.status().contains("conflicting src/Amounts.java"));
      assertTrue(Files.readString(f.work.resolve("src/Amounts.java")).contains("<<<<<<<"));
      assertThrows(GitRepo.Failure.class, () -> f.repo.commit("during rebase"));
      assertThrows(GitRepo.Failure.class, () -> f.repo.push("feature/x", "feature/x"));
      write(f.work.resolve("src/Amounts.java"), GitWorkflowAgent.MERGED);
      f.repo.stage("src/Amounts.java");
      var done = f.repo.continueRebase();
      assertTrue(done.done(), done.message());
      assertFalse(f.repo.rebasing());
      assertEquals(
          List.of("Validate", "Trim spaces around amounts", "Seed the workspace"),
          f.repo.log(5).stream().map(l -> l.substring(8)).toList());
    }
  }

  @Test
  void rebaseCanBeAbortedAndAnUnknownUpstreamIsRefused() throws Exception {
    try (var f = new CodingFixture(tmp, CodingFixture.PASSING)) {
      f.repo.createBranch("feature/x");
      write(f.work.resolve("src/Amounts.java"), GitWorkflowAgent.VALIDATED);
      f.repo.commit("Validate");
      CodingSeed.teammateCommit(f.bare, tmp.resolve("teammate"));
      f.repo.fetch();
      assertThrows(GitRepo.Failure.class, () -> f.repo.rebaseOnto("nope"));
      assertThrows(GitRepo.Failure.class, () -> f.repo.rebaseOnto("bad name"));
      String before = f.repo.headSha();
      assertFalse(f.repo.rebaseOnto("main").done());
      f.repo.abortRebase();
      assertEquals(before, f.repo.headSha());
      assertFalse(f.repo.rebasing());
    }
  }

  @Test
  void rebaseOntoAnUnchangedMainFinishesAtOnce() throws Exception {
    try (var f = new CodingFixture(tmp, CodingFixture.PASSING)) {
      f.repo.createBranch("feature/x");
      write(f.work.resolve("a.txt"), "a");
      f.repo.commit("A");
      f.repo.fetch();
      assertTrue(f.repo.rebaseOnto("main").done());
    }
  }

  @Test
  void upstreamCommitWithFilterDriverIsRefusedBeforeTheRebaseChecksItOut() throws Exception {
    try (var f = new CodingFixture(tmp, CodingFixture.PASSING)) {
      f.repo.createBranch("feature/x");
      write(f.work.resolve("a.txt"), "a");
      final String before = f.repo.commit("A");
      Path teammate = tmp.resolve("teammate");
      try (Git git =
          Git.cloneRepository().setURI(f.bare.toString()).setDirectory(teammate.toFile()).call()) {
        write(teammate.resolve(".gitattributes"), "*.java filter=evil\n");
        git.add().addFilepattern(".gitattributes").call();
        git.commit().setMessage("attrs").setNoVerify(true).setSign(false).call();
        git.push().setRemote(f.bare.toString()).add("main").call();
      }
      f.repo.fetch();
      var e = assertThrows(GitRepo.Failure.class, () -> f.repo.rebaseOnto("main"));
      assertEquals("refused: .gitattributes names a filter driver", e.getMessage());
      assertFalse(f.repo.rebasing());
      assertEquals(before, f.repo.headSha());
      assertFalse(Files.exists(f.work.resolve(".gitattributes")), "nothing was checked out");
    }
  }

  @Test
  void branchPushLandsAndPushToMainIsRefusedByTheHost() throws Exception {
    try (var f = new CodingFixture(tmp, CodingFixture.PASSING)) {
      f.repo.createBranch("feature/x");
      write(f.work.resolve("a.txt"), "a");
      String sha = f.repo.commit("A");
      var ok = f.repo.push("feature/x", "feature/x");
      assertTrue(ok.accepted(), ok.message());
      assertEquals(sha, f.host.branchSha("feature/x"));
      var refused = f.repo.push("feature/x", "main");
      assertFalse(refused.accepted());
      assertTrue(refused.message().contains("protected branch main"), refused.message());
      assertEquals(1, f.host.rejectedCount());
      assertNotNull(f.host.branchSha("main"));
      assertFalse(sha.equals(f.host.branchSha("main")));
      assertThrows(GitRepo.Failure.class, () -> f.repo.push("bad name", "main"));
      assertThrows(GitRepo.Failure.class, () -> f.repo.push("feature/x", "../x"));
    }
  }

  @Test
  void pushWithBadTokenIsRefusedBeforeAnythingIsSent() throws Exception {
    try (var f = new CodingFixture(tmp, CodingFixture.PASSING)) {
      var noScope =
          f.authority.issue(
              "r", "c", java.util.Set.of(CodeHostService.READ), java.time.Duration.ofHours(1));
      try (var reader =
          GitRepo.cloneFrom(
              f.bare, tmp.resolve("c2"), f.host, noScope::accessToken, "A", "a@b.c", f.clock)) {
        reader.createBranch("x");
        write(tmp.resolve("c2/a.txt"), "a");
        reader.commit("A");
        var outcome = reader.push("x", "x");
        assertFalse(outcome.accepted());
        assertEquals("the host refused the credentials", outcome.message());
      }
      assertNull(f.host.branchSha("x"));
    }
  }

  /** Runs {@code body} with a user-level Git configuration of {@code text}. */
  private void withUserConfig(String text, org.junit.jupiter.api.function.Executable body)
      throws Throwable {
    Path userConfig = tmp.resolve("user.gitconfig");
    write(userConfig, text);
    var previous = org.eclipse.jgit.util.SystemReader.getInstance();
    org.eclipse.jgit.util.SystemReader.setInstance(
        new org.eclipse.jgit.util.SystemReader.Delegate(previous) {
          @Override
          public org.eclipse.jgit.storage.file.FileBasedConfig openUserConfig(
              org.eclipse.jgit.lib.Config parent, org.eclipse.jgit.util.FS fs) {
            return new org.eclipse.jgit.storage.file.FileBasedConfig(
                parent, userConfig.toFile(), fs);
          }
        });
    try {
      body.execute();
    } finally {
      org.eclipse.jgit.util.SystemReader.setInstance(previous);
    }
  }

  @Test
  void globalEditorIsIgnoredAndRepositoryOneRefused() throws Throwable {
    withUserConfig(
        "[core]\n\teditor = vim\n",
        () -> {
          try (var f = new CodingFixture(tmp, CodingFixture.PASSING)) {
            f.repo.createBranch("feature/x");
            var config = f.repo.repositoryForTest().getConfig();
            config.setString("core", null, "editor", "vim");
            config.save();
            write(f.work.resolve("a.txt"), "a");
            var e = assertThrows(GitRepo.Failure.class, () -> f.repo.commit("A"));
            assertEquals("refused: the repository configures a command", e.getMessage());
          }
        });
  }

  @Test
  void globalHooksPathIsRefusedByName() throws Throwable {
    withUserConfig(
        "[core]\n\thooksPath = /nowhere\n",
        () -> {
          try (var f = new CodingFixture(tmp, CodingFixture.PASSING)) {
            var e = assertThrows(GitRepo.Failure.class, () -> f.repo.createBranch("feature/x"));
            assertEquals("refused: your Git configuration sets core.hooksPath", e.getMessage());
          }
        });
  }

  @Test
  void repositoryAliasIsRefused() throws Exception {
    try (var f = new CodingFixture(tmp, CodingFixture.PASSING)) {
      var config = f.repo.repositoryForTest().getConfig();
      config.setString("alias", null, "st", "!sh evil");
      config.save();
      assertThrows(GitRepo.Failure.class, () -> f.repo.createBranch("feature/x"));
    }
  }

  @Test
  void globalAutocrlfDoesNotDirtyTheFreshClone() throws Throwable {
    withUserConfig(
        "[core]\n\tautocrlf = true\n",
        () -> {
          try (var f = new CodingFixture(tmp, CodingFixture.PASSING)) {
            assertTrue(f.repo.clean(), f.repo.status());
          }
        });
  }

  @Test
  void remoteBranchWithLinkIsRefusedAndNotCheckedOut() throws Exception {
    try (var f = new CodingFixture(tmp, CodingFixture.PASSING)) {
      Path other = tmp.resolve("other");
      try (var git =
          Git.cloneRepository()
              .setURI(f.bare.toString())
              .setDirectory(other.toFile())
              .call()) {
        git.checkout().setCreateBranch(true).setName("evil").call();
        Files.createSymbolicLink(other.resolve("src/Link.java"), Path.of("/etc/passwd"));
        git.add().addFilepattern(".").call();
        git.commit().setMessage("link").setSign(false).call();
        git.push().call();
      }
      f.repo.fetch();
      var e = assertThrows(GitRepo.Failure.class, () -> f.repo.checkoutRemoteBranch("evil"));
      assertTrue(e.getMessage().contains("symbolic link"), e.getMessage());
      assertEquals("main", f.repo.branch());
      assertFalse(Files.exists(f.work.resolve("src/Link.java"), java.nio.file.LinkOption.NOFOLLOW_LINKS));
      var unknown =
          assertThrows(GitRepo.Failure.class, () -> f.repo.checkoutRemoteBranch("nope"));
      assertEquals("unknown remote branch", unknown.getMessage());
    }
  }

  @Test
  void pushToProtectedBranchInAnotherCaseIsRefused() throws Exception {
    try (var f = new CodingFixture(tmp, CodingFixture.PASSING)) {
      f.repo.createBranch("feature/x");
      write(f.work.resolve("a.txt"), "a");
      f.repo.commit("A");
      var outcome = f.repo.push("feature/x", "MAIN");
      assertFalse(outcome.accepted());
      assertTrue(outcome.message().contains("protected"), outcome.message());
    }
  }
}
