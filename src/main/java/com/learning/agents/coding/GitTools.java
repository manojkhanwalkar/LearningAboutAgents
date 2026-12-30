package com.learning.agents.coding;

import com.learning.agents.harness.SandboxedWorkspace;
import com.learning.agents.harness.core.Tool;
import com.learning.agents.harness.core.Tool.Param;
import com.learning.agents.harness.core.ToolRegistry;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * The tools of the git workflow agent (chapter 105): {@code git_status}, {@code git_diff}, {@code
 * create_branch}, {@code commit}, {@code push} and {@code create_pull_request}, plus {@code
 * read_file}, {@code write_file} and {@code run_tests}. The rules live in the tools, not in the
 * prompt:
 *
 * <ul>
 *   <li><b>Edits</b> go through a {@link SandboxedWorkspace} on the clone's folder (paths under the
 *       root, no links, size caps, journal). On top of that, no path may have a segment that starts
 *       with {@code .git}, so the agent cannot touch the repository's own files, its attributes or
 *       its submodule list.
 *   <li><b>A commit</b> needs a test run of exactly the files being committed (a digest of the tree
 *       must match the run) and a message that passes {@link CommitChecks}.
 *   <li><b>A push</b> runs the tests again on the committed tree and sends nothing when they fail;
 *       it never force-pushes; only the current branch can be pushed; protected branches are
 *       refused by the host, and the host's words are returned.
 *   <li><b>A pull request</b> needs the branch pushed at its current commit and a description that
 *       passes {@link CommitChecks} against the test run of that push.
 * </ul>
 *
 * <p>Every refusal is returned to the caller as a {@link Result} with {@code ok == false}; a tool
 * never throws to the model. The registry is built from harness.core {@link Tool}s so a model loop
 * can drive them; {@link Tool#validate} caps a string at 500 characters, so the sample agent calls
 * {@link #call} with arguments it has already checked, and {@link #callJson} shows the capped path.
 */
public final class GitTools {

  /** The most characters of a file the read tool returns. */
  public static final int MAX_READ_CHARS = 20_000;

  /** One tool call's outcome. */
  public record Result(boolean ok, String text) {}

  private static final Pattern GIT_SEGMENT = Pattern.compile("(?i)^\\.git.*");

  private final GitRepo repo;
  private final SandboxedWorkspace workspace;
  private final CodeHostClient host;
  private final TestRunner runner;
  private final String baseBranch;
  private TestResult lastTests;
  private String testedDigest = "";
  private TestResult pushedTests;
  private String pushedSha = "";
  private String pushedBranch = "";
  private int pullNumber;

  /**
   * Creates the tools.
   *
   * @param repo the clone
   * @param host the host client
   * @param runner runs the workspace tests
   * @param baseBranch the branch pull requests target
   * @throws IOException if the clone's folder cannot be opened as a workspace
   */
  public GitTools(GitRepo repo, CodeHostClient host, TestRunner runner, String baseBranch)
      throws IOException {
    this.repo = repo;
    this.host = host;
    this.runner = runner;
    this.baseBranch = baseBranch;
    this.workspace =
        new SandboxedWorkspace(
            repo.root(), new SandboxedWorkspace.Limits(100_000, 100_000, 10, 100, 8_000));
  }

  /** The workspace the file tools use. */
  public SandboxedWorkspace workspace() {
    return workspace;
  }

  /** The most recent test run, or {@code null}. */
  public synchronized TestResult lastTests() {
    return lastTests;
  }

  /** The test run of the last accepted push, or {@code null}. */
  public synchronized TestResult pushedTests() {
    return pushedTests;
  }

  /** The number of the pull request this agent opened, or 0. */
  public synchronized int pullNumber() {
    return pullNumber;
  }

  /** The tools as harness.core tools. */
  public ToolRegistry registry() {
    return ToolRegistry.of(
        List.of(
            tool("git_status", "Shows the branch and the changed files", List.of(), Tool.Tier.READ),
            tool(
                "git_diff", "Shows the changes against the last commit", List.of(), Tool.Tier.READ),
            tool(
                "create_branch",
                "Creates a branch and switches to it",
                List.of(new Param("name", Tool.Type.STRING, true)),
                Tool.Tier.WRITE),
            tool(
                "commit",
                "Commits every change; the message must name the test result",
                List.of(new Param("message", Tool.Type.STRING, true)),
                Tool.Tier.WRITE),
            tool(
                "push",
                "Pushes a branch after the tests pass; main is protected",
                List.of(
                    new Param("branch", Tool.Type.STRING, true),
                    new Param("to", Tool.Type.STRING, false)),
                Tool.Tier.EXECUTE),
            tool(
                "create_pull_request",
                "Opens a pull request for the pushed branch",
                List.of(
                    new Param("title", Tool.Type.STRING, true),
                    new Param("body", Tool.Type.STRING, true)),
                Tool.Tier.WRITE),
            tool(
                "read_file",
                "Reads a text file",
                List.of(new Param("path", Tool.Type.STRING, true)),
                Tool.Tier.READ),
            tool(
                "write_file",
                "Writes a text file",
                List.of(
                    new Param("path", Tool.Type.STRING, true),
                    new Param("content", Tool.Type.STRING, true)),
                Tool.Tier.WRITE),
            tool("run_tests", "Runs the workspace tests", List.of(), Tool.Tier.EXECUTE)));
  }

  private Tool tool(String name, String description, List<Param> params, Tool.Tier tier) {
    return new Tool(name, description, params, tier, args -> dispatch(name, args));
  }

  /**
   * Validates the JSON arguments against the tool's schema (so a string over 500 characters is
   * refused) and runs the tool.
   */
  public Result callJson(String name, String argsText) {
    var tool = registry().find(name);
    if (tool.isEmpty()) {
      return new Result(false, "unknown tool");
    }
    var checked = tool.get().validate(argsText);
    return checked.ok() ? call(name, checked.args()) : new Result(false, checked.error());
  }

  /** Runs a tool with arguments the caller has already checked. */
  public Result call(String name, Map<String, Object> args) {
    if (registry().find(name).isEmpty()) {
      return new Result(false, "unknown tool");
    }
    try {
      return new Result(true, dispatch(name, args));
    } catch (Refused e) {
      return new Result(false, "refused: " + e.getMessage());
    } catch (GitRepo.Failure | SandboxedWorkspace.Refusal | CodeHostClient.HostError e) {
      return new Result(false, "refused: " + e.getMessage());
    } catch (IllegalArgumentException e) {
      return new Result(false, "refused: bad arguments");
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return new Result(false, "interrupted");
    }
  }

  /** A refusal by a rule of these tools. */
  private static final class Refused extends RuntimeException {
    private static final long serialVersionUID = 1L;

    Refused(String message) {
      super(message);
    }
  }

  private String dispatch(String name, Map<String, Object> args) throws InterruptedException {
    return switch (name) {
      case "git_status" -> repo.status();
      case "git_diff" -> {
        String diff = repo.diff();
        yield diff.isEmpty() ? "no changes" : diff;
      }
      case "create_branch" -> {
        repo.createBranch(text(args, "name"));
        yield "on new branch " + repo.branch();
      }
      case "commit" -> commit(text(args, "message"));
      case "push" -> push(text(args, "branch"), args.get("to") == null ? null : text(args, "to"));
      case "create_pull_request" -> openPull(text(args, "title"), text(args, "body"));
      case "read_file" -> read(text(args, "path"));
      case "write_file" -> write(text(args, "path"), text(args, "content"));
      case "run_tests" -> runTests().evidence();
      default -> throw new Refused("unknown tool");
    };
  }

  private static String text(Map<String, Object> args, String key) {
    if (args.get(key) instanceof String s) {
      return s;
    }
    throw new IllegalArgumentException(key);
  }

  private static void checkPath(String path) {
    for (String segment : path.split("/", -1)) {
      if (GIT_SEGMENT.matcher(segment).matches()) {
        throw new Refused("paths that start with .git are the repository's, not the agent's");
      }
    }
  }

  private String read(String path) {
    checkPath(path);
    String content = workspace.read(path);
    return content.length() <= MAX_READ_CHARS
        ? content
        : content.substring(0, MAX_READ_CHARS) + "\n[cut at " + MAX_READ_CHARS + " chars]";
  }

  /** The refusal of {@link #readWhole} for a file over the cap. */
  public static final String TOO_LARGE = "refused: the file is too large to rewrite whole";

  /**
   * Reads a file that will be written back whole. A file over {@value #MAX_READ_CHARS} characters is
   * refused ({@link #TOO_LARGE}) instead of cut, so its unseen tail cannot be deleted.
   */
  public Result readWhole(String path) {
    try {
      checkPath(path);
      String content = workspace.read(path);
      return content.length() <= MAX_READ_CHARS
          ? new Result(true, content)
          : new Result(false, TOO_LARGE);
    } catch (Refused | SandboxedWorkspace.Refusal e) {
      return new Result(false, "refused: " + e.getMessage());
    }
  }

  private String write(String path, String content) {
    checkPath(path);
    return workspace.write(path, content);
  }

  private static final Pattern MARKER = Pattern.compile("(?m)^(<{7}|={7}|>{7})(\\s.*)?$");

  /** The most characters of a resolved file. */
  public static final int MAX_RESOLVED_CHARS = 20_000;

  /**
   * Writes a resolution for one conflicted file and stages it. The resolution is refused when the
   * path is not a conflicted file of the rebase in progress, when it is empty or too long, when any
   * conflict marker is left, or when writing it would change any other file.
   *
   * @return the unified diff from the conflicted text to the resolution
   */
  public synchronized Result resolveConflict(String path, String content) {
    try {
      checkPath(path);
      if (!repo.rebasing() || !repo.conflicts().contains(path)) {
        throw new Refused("that file is not conflicted");
      }
      if (content.isBlank() || content.length() > MAX_RESOLVED_CHARS) {
        throw new Refused("the resolution is empty or over " + MAX_RESOLVED_CHARS + " chars");
      }
      if (MARKER.matcher(content).find()) {
        throw new Refused("the resolution still has conflict markers");
      }
      String others = digestExcept(repo.root(), path);
      workspace.write(path, content);
      if (!others.equals(digestExcept(repo.root(), path))) {
        throw new Refused("another file changed");
      }
      repo.stage(path);
      var journal = workspace.journal();
      return new Result(true, journal.get(journal.size() - 1).diff());
    } catch (Refused | GitRepo.Failure | SandboxedWorkspace.Refusal e) {
      return new Result(false, "refused: " + e.getMessage());
    }
  }

  private static String digestExcept(Path root, String path) {
    return digest(root, path);
  }

  /** Runs the tests now and remembers the result for the next commit. */
  public synchronized TestResult runTests() throws InterruptedException {
    TestResult result = runner.run(repo.root());
    lastTests = result;
    testedDigest = digest(repo.root());
    return result;
  }

  private synchronized String commit(String message) {
    if (lastTests == null || !testedDigest.equals(digest(repo.root()))) {
      throw new Refused("run the tests first: the files changed since the last run");
    }
    List<String> problems = CommitChecks.commitMessage(message, lastTests);
    if (!problems.isEmpty()) {
      throw new Refused("commit message: " + String.join("; ", problems));
    }
    String sha = repo.commit(message);
    return "committed " + sha.substring(0, 7);
  }

  private synchronized String push(String branch, String to) throws InterruptedException {
    if (!branch.equals(repo.branch())) {
      throw new Refused("only the current branch can be pushed");
    }
    if (repo.rebasing()) {
      throw new Refused("a rebase is in progress");
    }
    if (!repo.clean()) {
      throw new Refused("uncommitted changes: commit them first");
    }
    TestResult tests = runner.run(repo.root());
    lastTests = tests;
    testedDigest = digest(repo.root());
    if (!tests.passed()) {
      throw new Refused("the tests fail, so nothing was pushed. " + tests.evidence());
    }
    String target = to == null ? branch : to;
    GitRepo.PushOutcome outcome = repo.push(branch, target);
    if (!outcome.accepted()) {
      throw new Refused("the host refused the push: " + outcome.message());
    }
    if (target.equals(branch)) {
      pushedTests = tests;
      pushedSha = repo.headSha();
      pushedBranch = branch;
    }
    return "pushed " + branch + " to " + target + " at " + repo.headSha().substring(0, 7);
  }

  private synchronized String openPull(String title, String body) {
    String branch = repo.branch();
    if (pushedTests == null || !pushedSha.equals(repo.headSha()) || !pushedBranch.equals(branch)) {
      throw new Refused("push the branch at its current commit first");
    }
    List<String> problems = CommitChecks.pullRequest(title, body, pushedTests);
    if (!problems.isEmpty()) {
      throw new Refused("pull request text: " + String.join("; ", problems));
    }
    var pull = host.createPull(branch, baseBranch, title, body);
    pullNumber = ((Number) pull.get("id")).intValue();
    return "opened pull request #" + pullNumber;
  }

  /**
   * A digest of every file under {@code root} outside {@code .git}: names and bytes, in name order.
   */
  static String digest(Path root) {
    return digest(root, null);
  }

  private static String digest(Path root, String skip) {
    try (Stream<Path> paths = Files.walk(root)) {
      var md = MessageDigest.getInstance("SHA-256");
      for (Path p :
          paths
              .filter(q -> !root.relativize(q).startsWith(".git"))
              .filter(q -> skip == null || !root.relativize(q).toString().equals(skip))
              .filter(q -> Files.isRegularFile(q, LinkOption.NOFOLLOW_LINKS))
              .sorted()
              .toList()) {
        md.update(root.relativize(p).toString().getBytes(StandardCharsets.UTF_8));
        md.update((byte) 0);
        md.update(Files.readAllBytes(p));
        md.update((byte) 0);
      }
      return HexFormat.of().formatHex(md.digest());
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
