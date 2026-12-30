package com.learning.agents.coding;

import com.learning.agents.fakes.CodeHostService;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Clock;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.RebaseCommand;
import org.eclipse.jgit.api.RebaseResult;
import org.eclipse.jgit.api.ResetCommand.ResetType;
import org.eclipse.jgit.api.Status;
import org.eclipse.jgit.api.errors.GitAPIException;
import org.eclipse.jgit.diff.DiffEntry;
import org.eclipse.jgit.errors.ConfigInvalidException;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.NullProgressMonitor;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.PersonIdent;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.lib.RepositoryState;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.storage.file.FileBasedConfig;
import org.eclipse.jgit.transport.FetchResult;
import org.eclipse.jgit.transport.PushResult;
import org.eclipse.jgit.transport.RefSpec;
import org.eclipse.jgit.transport.RemoteRefUpdate;
import org.eclipse.jgit.transport.TagOpt;
import org.eclipse.jgit.transport.URIish;
import org.eclipse.jgit.treewalk.CanonicalTreeParser;
import org.eclipse.jgit.treewalk.FileTreeIterator;
import org.eclipse.jgit.treewalk.TreeWalk;
import org.eclipse.jgit.util.FS;

/**
 * A local clone of the one remote this agent may use, driven through JGit (chapter 105).
 *
 * <p><b>One remote.</b> The clone is made from a bare repository folder on this machine and its
 * only remote, {@code origin}, is that folder. Fetching reads the folder; pushing goes through the
 * code host's receive-pack ({@link CodeHostService#openPipe}), so the host's branch protection
 * decides. No method takes a remote, a URL or a command, so nothing here can reach the network, an
 * SSH server or another repository.
 *
 * <p><b>Nothing from the repository runs.</b> A commit is made with {@code noVerify} (no hook
 * runs), signing is off, and the clone's own configuration is the one JGit writes: no {@code
 * core.hooksPath}, no filter drivers. A tree that brings its own {@code .gitattributes} with a
 * {@code filter=} rule, a {@code .gitmodules} file or a symbolic link is refused when it is cloned,
 * before a remote branch is checked out and before a rebase checks out new upstream commits, because a filter driver is a command
 * the repository would choose.
 *
 * <p>Errors are {@link Failure}s whose messages say what happened without file system paths.
 */
public final class GitRepo implements AutoCloseable {

  /** The most characters of a diff returned; a longer one is cut and says so. */
  public static final int MAX_DIFF_CHARS = 20_000;

  /** The most entries a status or log lists. */
  public static final int MAX_LISTED = 20;

  /** The longest commit message. */
  public static final int MAX_MESSAGE_CHARS = 2_000;

  private static final Pattern BRANCH = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._/-]{0,59}");
  private static final String REMOTE = "origin";

  /** A Git operation that could not be done; the message is safe to show to a model. */
  public static final class Failure extends RuntimeException {
    private static final long serialVersionUID = 1L;

    /** Creates a failure with {@code message}. */
    public Failure(String message) {
      super(message);
    }
  }

  /**
   * What a rebase left.
   *
   * @param done whether the rebase finished
   * @param conflicts the conflicted paths when it stopped, in name order
   * @param message a short description
   */
  public record RebaseOutcome(boolean done, List<String> conflicts, String message) {}

  /**
   * What a push did.
   *
   * @param accepted whether the host accepted the update
   * @param message the host's own words for a refusal, or {@code ok}
   */
  public record PushOutcome(boolean accepted, String message) {}

  private final Git git;
  private final Path root;
  private final Path bare;
  private final CodeHostService host;
  private final Supplier<String> token;
  private final PersonIdent author;
  private final Clock clock;

  private GitRepo(
      Git git,
      Path root,
      Path bare,
      CodeHostService host,
      Supplier<String> token,
      String name,
      String email,
      Clock clock) {
    this.git = git;
    this.root = root;
    this.bare = bare;
    this.host = host;
    this.token = token;
    this.clock = clock;
    this.author = new PersonIdent(name, email, clock.instant(), ZoneOffset.UTC);
  }

  /**
   * Clones the bare repository into a new folder and checks out its default branch.
   *
   * @param bare the bare repository folder: the only remote
   * @param dir the new working folder (created if missing, must be empty)
   * @param host the code host that receives pushes for {@code bare}
   * @param token supplies the host token when a push needs it; never stored or printed
   * @param name the author name of the commits
   * @param email the author email
   * @param clock the clock for commit times
   * @throws Failure if the folder is not a repository or the tree is refused
   */
  public static GitRepo cloneFrom(
      Path bare,
      Path dir,
      CodeHostService host,
      Supplier<String> token,
      String name,
      String email,
      Clock clock) {
    Path realBare;
    try {
      realBare = bare.toRealPath();
      if (!Files.isDirectory(realBare) || !Files.isRegularFile(realBare.resolve("HEAD"))) {
        throw new Failure("the remote is not a bare repository");
      }
      Files.createDirectories(dir);
    } catch (IOException e) {
      throw new Failure("the remote or the working folder cannot be used");
    }
    Git git = null;
    try {
      git =
          Git.cloneRepository()
              .setURI(realBare.toString())
              .setRemote(REMOTE)
              .setDirectory(dir.toFile())
              .setNoCheckout(true)
              .setCloneAllBranches(true)
              .setTagOption(TagOpt.NO_TAGS)
              .call();
      Repository repo = git.getRepository();
      ObjectId head = repo.resolve("HEAD");
      if (head == null) {
        throw new Failure("the remote has no commits");
      }
      checkTree(repo, head);
      // Before the checkout: a user's core.autocrlf would otherwise rewrite every line ending.
      var config = repo.getConfig();
      config.setBoolean("commit", null, "gpgsign", false);
      config.setString("core", null, "autocrlf", "false");
      config.save();
      git.reset().setMode(ResetType.HARD).setRef("HEAD").call();
      return new GitRepo(git, dir.toRealPath(), realBare, host, token, name, email, clock);
    } catch (GitAPIException | IOException | RuntimeException e) {
      if (git != null) {
        git.close();
      }
      if (e instanceof Failure f) {
        throw f;
      }
      throw new Failure("cloning failed");
    }
  }

  private static final List<String[]> RISKY_CONFIG =
      List.of(
          new String[] {"core", "hooksPath"},
          new String[] {"core", "fsmonitor"},
          new String[] {"core", "attributesFile"},
          new String[] {"core", "sshCommand"},
          new String[] {"core", "editor"},
          new String[] {"gpg", "program"},
          new String[] {"include", "path"},
          new String[] {"includeIf", "path"});

  /** The settings JGit itself acts on, so they are refused wherever they are defined. */
  private static final List<String> EFFECTIVE_CONFIG = List.of("hooksPath", "attributesFile");

  /**
   * Refuses to go on when the repository could make Git run a command: a hook file in {@code
   * .git/hooks}, a filter driver or another command-running setting in its configuration. A clone
   * made here has none of them, so this only fires when something put them there. JGit skips the
   * pre-commit and commit-msg hooks with {@code noVerify} but still runs the others (post-commit,
   * post-checkout, post-rewrite), so a hook file is a reason to stop, not something to skip.
   */
  private void guard() {
    Path gitDir = git.getRepository().getDirectory().toPath();
    Path hooks = gitDir.resolve("hooks");
    if (Files.isDirectory(hooks)) {
      try (var files = Files.list(hooks)) {
        if (files.anyMatch(p -> !p.getFileName().toString().endsWith(".sample"))) {
          throw new Failure("refused: the repository has hook files");
        }
      } catch (IOException e) {
        throw new Failure("cannot check the hooks folder");
      }
    }
    if (Files.exists(gitDir.resolve("info").resolve("attributes"), LinkOption.NOFOLLOW_LINKS)) {
      throw new Failure("refused: the repository has its own attributes file");
    }
    // Command settings count when the repository's own file defines them. A user's global editor,
    // signing program or filter (git-lfs installs one in ~/.gitconfig) is not used here: JGit runs
    // a filter only for a path an attributes rule selects, and every attributes source is refused:
    // the tree (checkTree), info/attributes and core.attributesFile below.
    var own = new FileBasedConfig(gitDir.resolve("config").toFile(), FS.DETECTED);
    try {
      own.load();
    } catch (IOException | ConfigInvalidException e) {
      throw new Failure("cannot read the repository configuration");
    }
    if (!own.getSubsections("filter").isEmpty() || !own.getNames("alias").isEmpty()) {
      throw new Failure("refused: the repository configures a command");
    }
    for (String[] key : RISKY_CONFIG) {
      if (own.getString(key[0], null, key[1]) != null
          || own.getSubsections(key[0]).stream()
              .anyMatch(sub -> own.getString(key[0], sub, key[1]) != null)) {
        throw new Failure("refused: the repository configures a command");
      }
    }
    var config = git.getRepository().getConfig();
    for (String name : EFFECTIVE_CONFIG) {
      if (config.getString("core", null, name) != null) {
        throw new Failure("refused: your Git configuration sets core." + name);
      }
    }
  }

  /** The JGit repository, for tests in this package that drive a transport directly. */
  Repository repositoryForTest() {
    return git.getRepository();
  }

  /** The working folder. */
  public Path root() {
    return root;
  }

  /** The current branch name, or {@code HEAD} when detached. */
  public String branch() {
    try {
      return git.getRepository().getBranch();
    } catch (IOException e) {
      throw new Failure("cannot read the current branch");
    }
  }

  /** The commit HEAD points to. */
  public String headSha() {
    try {
      ObjectId head = git.getRepository().resolve(Constants.HEAD);
      return head == null ? "" : head.name();
    } catch (IOException e) {
      throw new Failure("cannot read HEAD");
    }
  }

  /** Whether a rebase is in progress. */
  public boolean rebasing() {
    return git.getRepository().getRepositoryState() != RepositoryState.SAFE;
  }

  /** The conflicted paths of the working tree, in name order. */
  public List<String> conflicts() {
    try {
      return List.copyOf(new TreeSet<>(git.status().call().getConflicting()));
    } catch (GitAPIException e) {
      throw new Failure("status failed");
    }
  }

  /** Whether nothing is changed, staged or untracked. */
  public boolean clean() {
    try {
      return git.status().call().isClean();
    } catch (GitAPIException e) {
      throw new Failure("status failed");
    }
  }

  /** A short status: branch, state and the changed paths (at most {@value #MAX_LISTED} each). */
  public String status() {
    try {
      Status s = git.status().call();
      var sb = new StringBuilder("branch " + branch());
      if (rebasing()) {
        sb.append(" (rebase in progress)");
      }
      sb.append(s.isClean() ? "; clean" : "; changes:");
      list(sb, "modified", s.getModified());
      list(sb, "changed", s.getChanged());
      list(sb, "added", s.getAdded());
      list(sb, "removed", s.getRemoved());
      list(sb, "missing", s.getMissing());
      list(sb, "untracked", s.getUntracked());
      list(sb, "conflicting", s.getConflicting());
      return sb.toString();
    } catch (GitAPIException e) {
      throw new Failure("status failed");
    }
  }

  private static void list(StringBuilder sb, String label, Set<String> paths) {
    if (paths.isEmpty()) {
      return;
    }
    var shown = new ArrayList<>(new TreeSet<>(paths));
    int extra = Math.max(0, shown.size() - MAX_LISTED);
    sb.append(' ')
        .append(label)
        .append(' ')
        .append(String.join(", ", shown.subList(0, shown.size() - extra)));
    if (extra > 0) {
      sb.append(" and ").append(extra).append(" more");
    }
    sb.append(';');
  }

  /** The unified diff of the working tree (new files included) against HEAD, cut at the cap. */
  public String diff() {
    try (var reader = git.getRepository().newObjectReader()) {
      var old = new CanonicalTreeParser();
      ObjectId head = git.getRepository().resolve("HEAD^{tree}");
      old.reset(reader, head);
      var out = new CappedOutput(MAX_DIFF_CHARS);
      git.diff()
          .setOldTree(old)
          .setNewTree(new FileTreeIterator(git.getRepository()))
          .setOutputStream(out)
          .call();
      return out.text();
    } catch (GitAPIException | IOException e) {
      throw new Failure("diff failed");
    }
  }

  /** The unified diff between two revisions (a commit id, branch or {@code origin/main}). */
  public String diffBetween(String from, String to) {
    try (var reader = git.getRepository().newObjectReader()) {
      var a = new CanonicalTreeParser();
      var b = new CanonicalTreeParser();
      a.reset(reader, treeOf(from));
      b.reset(reader, treeOf(to));
      var out = new CappedOutput(MAX_DIFF_CHARS);
      git.diff().setOldTree(a).setNewTree(b).setOutputStream(out).call();
      return out.text();
    } catch (GitAPIException | IOException e) {
      throw new Failure("diff failed");
    }
  }

  /** The unified diff of the last commit against its parent (empty for a root commit). */
  public String diffOfHead() {
    try (var reader = git.getRepository().newObjectReader();
        var walk = new RevWalk(git.getRepository())) {
      RevCommit head = walk.parseCommit(git.getRepository().resolve(Constants.HEAD));
      if (head.getParentCount() == 0) {
        return "";
      }
      var a = new CanonicalTreeParser();
      var b = new CanonicalTreeParser();
      a.reset(reader, walk.parseCommit(head.getParent(0)).getTree());
      b.reset(reader, head.getTree());
      var out = new CappedOutput(MAX_DIFF_CHARS);
      git.diff().setOldTree(a).setNewTree(b).setOutputStream(out).call();
      return out.text();
    } catch (GitAPIException | IOException e) {
      throw new Failure("diff failed");
    }
  }

  private ObjectId treeOf(String rev) throws IOException {
    if (!Pattern.matches("[A-Za-z0-9._/^~-]{1,100}", rev)) {
      throw new Failure("not a revision");
    }
    ObjectId id = git.getRepository().resolve(rev + "^{tree}");
    if (id == null) {
      throw new Failure("unknown revision");
    }
    return id;
  }

  /** The content of {@code path} at a revision, or {@code null} when it is not there. */
  public String fileAt(String rev, String path) {
    try (var walk = new RevWalk(git.getRepository())) {
      ObjectId id = git.getRepository().resolve(rev);
      if (id == null) {
        return null;
      }
      RevCommit commit = walk.parseCommit(id);
      try (var tw = TreeWalk.forPath(git.getRepository(), path, commit.getTree())) {
        if (tw == null) {
          return null;
        }
        var loader = git.getRepository().open(tw.getObjectId(0));
        if (loader.getSize() > MAX_DIFF_CHARS * 4L) {
          throw new Failure("file too large");
        }
        return new String(loader.getBytes(), StandardCharsets.UTF_8);
      }
    } catch (IOException e) {
      throw new Failure("cannot read the file");
    }
  }

  /**
   * Validates a branch name: letters, digits, dot, slash, dash and underscore, 60 chars at most.
   */
  public static boolean validBranch(String name) {
    return name != null
        && BRANCH.matcher(name).matches()
        && !name.contains("..")
        && !name.contains("//")
        && !name.endsWith("/")
        && !name.endsWith(".lock")
        && Repository.isValidRefName(Constants.R_HEADS + name);
  }

  /** Creates a branch at HEAD and checks it out. */
  public void createBranch(String name) {
    guard();
    if (!validBranch(name)) {
      throw new Failure("not a valid branch name");
    }
    try {
      if (git.getRepository().exactRef(Constants.R_HEADS + name) != null) {
        throw new Failure("branch " + name + " already exists");
      }
      git.checkout().setCreateBranch(true).setName(name).call();
    } catch (GitAPIException | IOException e) {
      throw new Failure("creating the branch failed");
    }
  }

  /**
   * Stages every change and commits it, without running any hook.
   *
   * @return the new commit id
   * @throws Failure if there is nothing to commit, the message is empty or too long, or a rebase is
   *     in progress
   */
  public String commit(String message) {
    guard();
    if (message == null || message.isBlank() || message.length() > MAX_MESSAGE_CHARS) {
      throw new Failure("the commit message is empty or too long");
    }
    if (rebasing()) {
      throw new Failure("a rebase is in progress");
    }
    try {
      git.add().addFilepattern(".").call();
      git.add().setUpdate(true).addFilepattern(".").call();
      if (git.status().call().getUncommittedChanges().isEmpty()
          && git.status().call().getAdded().isEmpty()) {
        throw new Failure("nothing to commit");
      }
      var ident = new PersonIdent(author, clock.instant());
      return git.commit()
          .setMessage(message)
          .setAuthor(ident)
          .setCommitter(ident)
          .setNoVerify(true)
          .setSign(false)
          .setAllowEmpty(false)
          .call()
          .name();
    } catch (GitAPIException e) {
      throw new Failure("commit failed");
    }
  }

  /** Checks out an existing remote branch as a local branch of the same name. */
  public void checkoutRemoteBranch(String name) {
    guard();
    if (!validBranch(name)) {
      throw new Failure("not a valid branch name");
    }
    String remote = Constants.R_REMOTES + REMOTE + "/" + name;
    try {
      Repository repo = git.getRepository();
      ObjectId tip = repo.resolve(remote);
      if (tip == null) {
        throw new Failure("unknown remote branch");
      }
      checkTree(repo, tip);
      git.checkout().setCreateBranch(true).setName(name).setStartPoint(remote).call();
    } catch (GitAPIException | IOException e) {
      throw new Failure("checking out the branch failed");
    }
  }

  /** Stages one path (used to mark a conflict resolved). */
  public void stage(String path) {
    try {
      git.add().addFilepattern(path).call();
    } catch (GitAPIException e) {
      throw new Failure("staging failed");
    }
  }

  /** The last {@code n} commits as {@code short-id subject} lines, newest first. */
  public List<String> log(int n) {
    var lines = new ArrayList<String>();
    try {
      for (RevCommit c : git.log().setMaxCount(Math.min(n, 50)).call()) {
        lines.add(c.abbreviate(7).name() + " " + c.getShortMessage());
      }
      return lines;
    } catch (GitAPIException e) {
      throw new Failure("log failed");
    }
  }

  /** Fetches the branches of the bare folder, never tags. */
  public void fetch() {
    guard();
    try {
      FetchResult result =
          git.fetch()
              // The bare folder itself, not the configured remote: its url, uploadpack command and
              // insteadOf rewrites in a configuration are never read.
              .setRemote(bare.toString())
              .setRefSpecs(new RefSpec("+refs/heads/*:refs/remotes/" + REMOTE + "/*"))
              .setTagOpt(TagOpt.NO_TAGS)
              .setCheckFetchedObjects(true)
              .setRemoveDeletedRefs(false)
              .call();
      if (result == null) {
        throw new Failure("fetch failed");
      }
    } catch (GitAPIException e) {
      throw new Failure("fetch failed");
    }
  }

  /** The commit a remote-tracking branch points to, or {@code null}. */
  public String remoteSha(String branch) {
    try {
      ObjectId id = git.getRepository().resolve(Constants.R_REMOTES + REMOTE + "/" + branch);
      return id == null ? null : id.name();
    } catch (IOException e) {
      throw new Failure("cannot read the remote branch");
    }
  }

  /**
   * Rebases the current branch onto {@code origin/<branch>}. The upstream tree is checked first
   * ({@link #checkTree}).
   */
  public RebaseOutcome rebaseOnto(String branch) {
    guard();
    if (!validBranch(branch)) {
      throw new Failure("not a valid branch name");
    }
    try {
      ObjectId upstream = git.getRepository().resolve(Constants.R_REMOTES + REMOTE + "/" + branch);
      if (upstream == null) {
        throw new Failure("unknown remote branch");
      }
      checkTree(git.getRepository(), upstream);
      return outcome(git.rebase().setUpstream(upstream.name()).call());
    } catch (GitAPIException | IOException e) {
      throw new Failure("rebase failed");
    }
  }

  /** Continues a stopped rebase after the conflicted files were resolved and staged. */
  public RebaseOutcome continueRebase() {
    guard();
    try {
      return outcome(git.rebase().setOperation(RebaseCommand.Operation.CONTINUE).call());
    } catch (GitAPIException e) {
      throw new Failure("continuing the rebase failed");
    }
  }

  /** Abandons a rebase and puts the branch back as it was. */
  public void abortRebase() {
    try {
      git.rebase().setOperation(RebaseCommand.Operation.ABORT).call();
    } catch (GitAPIException e) {
      throw new Failure("aborting the rebase failed");
    }
  }

  private RebaseOutcome outcome(RebaseResult r) throws GitAPIException {
    boolean done =
        r.getStatus().isSuccessful()
            && git.getRepository().getRepositoryState().equals(RepositoryState.SAFE);
    List<String> conflicts = new ArrayList<>(new TreeSet<>(git.status().call().getConflicting()));
    if (!done && conflicts.isEmpty() && !rebasing()) {
      throw new Failure("rebase failed: " + r.getStatus().name().toLowerCase(Locale.ROOT));
    }
    return new RebaseOutcome(done, conflicts, r.getStatus().name().toLowerCase(Locale.ROOT));
  }

  /**
   * Pushes a local branch to the host and returns what the host said.
   *
   * @param branch the local branch
   * @param to the branch name on the host
   */
  public PushOutcome push(String branch, String to) {
    guard();
    if (!validBranch(branch) || !validBranch(to)) {
      throw new Failure("not a valid branch name");
    }
    if (rebasing()) {
      throw new Failure("a rebase is in progress");
    }
    try {
      String name = token.get();
      var uri = new URIish("codehost://local/" + bare.getFileName());
      try (var transport = new HostTransport(git.getRepository(), uri, host, name)) {
        var specs = List.of(new RefSpec(Constants.R_HEADS + branch + ":" + Constants.R_HEADS + to));
        var updates = transport.findRemoteRefUpdatesFor(specs);
        PushResult result = transport.push(NullProgressMonitor.INSTANCE, updates);
        for (RemoteRefUpdate u : result.getRemoteUpdates()) {
          if (u.getStatus() == RemoteRefUpdate.Status.OK
              || u.getStatus() == RemoteRefUpdate.Status.UP_TO_DATE) {
            return new PushOutcome(true, "ok");
          }
          String why = u.getMessage() == null ? u.getStatus().name() : u.getMessage();
          return new PushOutcome(false, why.replace('\n', ' '));
        }
        return new PushOutcome(false, "the host answered nothing");
      }
    } catch (SecurityException e) {
      return new PushOutcome(false, "the host refused the credentials");
    } catch (IOException | java.net.URISyntaxException e) {
      throw new Failure("push failed");
    }
  }

  /**
   * Checks that a commit's tree has nothing that would make Git run a command or reach another
   * repository: no {@code .gitmodules}, no symbolic link and no {@code .gitattributes} that names a
   * {@code filter}.
   *
   * @throws Failure naming the first path that is refused
   */
  public static void checkTree(Repository repo, ObjectId commit) throws IOException {
    try (var walk = new RevWalk(repo);
        var tw = new TreeWalk(repo)) {
      tw.addTree(walk.parseCommit(commit).getTree());
      tw.setRecursive(true);
      int seen = 0;
      while (tw.next()) {
        if (++seen > 5_000) {
          throw new Failure("the tree has too many files");
        }
        String path = tw.getPathString();
        String leaf = path.substring(path.lastIndexOf('/') + 1).toLowerCase(Locale.ROOT);
        if (tw.getFileMode(0).getObjectType() == Constants.OBJ_COMMIT
            || leaf.equals(".gitmodules")) {
          throw new Failure("refused: submodules are not allowed (" + path + ")");
        }
        if (tw.getFileMode(0).equals(org.eclipse.jgit.lib.FileMode.SYMLINK)) {
          throw new Failure("refused: symbolic link " + path);
        }
        if (leaf.equals(".gitattributes")) {
          var loader = repo.open(tw.getObjectId(0));
          if (loader.getSize() > 20_000) {
            throw new Failure("refused: " + path + " is too large");
          }
          String text = new String(loader.getBytes(), StandardCharsets.UTF_8);
          if (text.toLowerCase(Locale.ROOT).contains("filter")) {
            throw new Failure("refused: " + path + " names a filter driver");
          }
        }
      }
    }
  }

  /** Whether a regular file at {@code path} (under the root) exists; links count as absent. */
  public boolean hasFile(String path) {
    Path p = root.resolve(path).normalize();
    return p.startsWith(root) && Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS);
  }

  /** The changed paths of the last commit, in name order. */
  public List<String> pathsOfHead() {
    try (var reader = git.getRepository().newObjectReader();
        var walk = new RevWalk(git.getRepository())) {
      RevCommit head = walk.parseCommit(git.getRepository().resolve(Constants.HEAD));
      if (head.getParentCount() == 0) {
        return List.of();
      }
      var a = new CanonicalTreeParser();
      var b = new CanonicalTreeParser();
      a.reset(reader, walk.parseCommit(head.getParent(0)).getTree());
      b.reset(reader, head.getTree());
      var paths = new TreeSet<String>();
      for (DiffEntry e : git.diff().setOldTree(a).setNewTree(b).call()) {
        paths.add(
            e.getChangeType() == DiffEntry.ChangeType.DELETE ? e.getOldPath() : e.getNewPath());
      }
      return List.copyOf(paths);
    } catch (GitAPIException | IOException e) {
      throw new Failure("diff failed");
    }
  }

  /** Closes the repository. */
  @Override
  public void close() {
    git.close();
  }

  /** An output stream that keeps the first bytes and notes how much was dropped. */
  private static final class CappedOutput extends OutputStream {
    private final ByteArrayOutputStream kept = new ByteArrayOutputStream();
    private final int cap;
    private long dropped;

    CappedOutput(int cap) {
      this.cap = cap;
    }

    @Override
    public void write(int b) {
      if (kept.size() < cap) {
        kept.write(b);
      } else {
        dropped++;
      }
    }

    @Override
    public void write(byte[] b, int off, int len) {
      int room = Math.max(0, cap - kept.size());
      int take = Math.min(room, len);
      kept.write(b, off, take);
      dropped += len - take;
    }

    String text() {
      String text = kept.toString(StandardCharsets.UTF_8);
      return dropped == 0 ? text : text + "\n[diff cut: " + dropped + " more bytes not shown]\n";
    }
  }
}
