package com.learning.agents.fakes;

import java.io.IOException;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.FileMode;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.Ref;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.storage.file.FileRepositoryBuilder;
import org.eclipse.jgit.transport.ReceiveCommand;
import org.eclipse.jgit.transport.ReceivePack;
import org.eclipse.jgit.treewalk.TreeWalk;

/**
 * The fake code host (chapters 105 and 106): a bare Git repository in a temporary folder plus the
 * parts of a hosting service an agent meets: protected branches, pull requests, review threads,
 * commit statuses and CI logs.
 *
 * <p><b>Where protection is enforced.</b> A push does not go through a client-side rule. It lands
 * in {@link #receivePack}, a JGit {@code ReceivePack} on the bare repository with a pre-receive
 * hook, and the hook refuses a protected branch, a branch delete, a non-fast-forward update and any
 * ref outside {@code refs/heads/}, with a message the client prints. After an accepted push the
 * host runs the {@link CiJob} on a checked-out copy of each pushed commit and records a status and
 * a log. The CI job runs inside the push call, so a status is ready when the push returns (a real
 * host runs it later; the API still has a {@code pending} state a client must handle).
 *
 * <p>HTTP routes (JSON; scopes {@code code:read} and {@code code:write}):
 *
 * <ul>
 *   <li>{@code POST /pulls} ({@code code:write}, idempotent): {@code {"head", "base", "title",
 *       "body"}}; the head branch must exist and differ from the base
 *   <li>{@code GET /pulls/{id}} and {@code GET /pulls/{id}/threads} ({@code code:read})
 *   <li>{@code POST /pulls/{id}/threads/{tid}/replies} {@code {"body"}} and {@code POST
 *       /pulls/{id}/threads/{tid}/resolve} ({@code code:write})
 *   <li>{@code GET /branches/{name}} ({@code code:read}): whether the branch is protected
 *   <li>{@code GET /commits/{sha}/status}, {@code GET /commits/{sha}/ci-log} ({@code code:read})
 *   <li>{@code POST /commits/{sha}/ci-runs} ({@code code:write}): runs CI again on the commit, at
 *       most {@value #MAX_RERUNS} times
 * </ul>
 *
 * <p>Everything is bounded: pull requests, threads, replies, kept commits, text sizes, the number
 * and size of files exported for CI, and the size of a pushed object. The host never runs hooks of
 * the repository and never serves the network: it is a loopback fake.
 */
public final class CodeHostService extends FakeService {

  /** The scope that reads pull requests, statuses and logs. */
  public static final String READ = "code:read";

  /** The scope that opens pull requests, replies, resolves threads and re-runs CI. */
  public static final String WRITE = "code:write";

  /** The most pull requests kept. */
  public static final int MAX_PULLS = 200;

  /** The most review threads on one pull request. */
  public static final int MAX_THREADS = 50;

  /** The most replies on one thread. */
  public static final int MAX_REPLIES = 20;

  /** The most commits whose CI runs are kept. */
  public static final int MAX_COMMITS = 200;

  /** The most re-runs of CI on one commit (after the run the push started). */
  public static final int MAX_RERUNS = 3;

  /** The longest title, body, reply or comment, in chars. */
  public static final int MAX_TEXT = 10_000;

  /** The most files exported for one CI run. */
  public static final int MAX_TREE_FILES = 200;

  /** The largest file exported for CI; a larger one is left out and named in the log. */
  public static final int MAX_TREE_FILE_BYTES = 100_000;

  /** The largest object a push may carry. */
  public static final long MAX_OBJECT_BYTES = 1_000_000;

  private static final Pattern SHA = Pattern.compile("[0-9a-f]{40}");
  private static final Pattern BRANCH = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._/-]{0,99}");

  /** The result of one CI run. */
  public record CiResult(boolean success, String log) {}

  /** Runs CI on a checked-out commit. */
  @FunctionalInterface
  public interface CiJob {
    /**
     * Runs the job.
     *
     * @param tree the folder the commit was exported to
     * @param sha the commit
     * @param attempt 1 for the run a push started, 2 for the first re-run, and so on
     * @return the status and the log
     */
    CiResult run(Path tree, String sha, int attempt);
  }

  /** One kept CI run. */
  public record CiRun(int attempt, boolean success, String log) {}

  private static final class ReviewThread {
    final String id;
    final String path;
    final String text;
    final String commit;
    final List<String> replies = new ArrayList<>();
    boolean resolved;

    ReviewThread(String id, String path, String text, String commit) {
      this.id = id;
      this.path = path;
      this.text = text;
      this.commit = commit;
    }
  }

  private static final class Pull {
    final int id;
    final String head;
    final String base;
    final String title;
    final String body;
    final Map<String, ReviewThread> threads = new LinkedHashMap<>();

    Pull(int id, String head, String base, String title, String body) {
      this.id = id;
      this.head = head;
      this.base = base;
      this.title = title;
      this.body = body;
    }
  }

  private final TokenAuthority authority;
  private final Repository repo;
  private final Set<String> protectedBranches = new LinkedHashSet<>();
  private final Map<Integer, Pull> pulls = new LinkedHashMap<>();
  private final Map<String, List<CiRun>> ci = new LinkedHashMap<>();
  private final Object ciLock = new Object();
  private CiJob ciJob;
  private int pushes;
  private int rejectedPushes;

  /**
   * Starts the host on an existing bare repository.
   *
   * @param authority checks bearer tokens
   * @param clock the service clock
   * @param bareRepository the bare repository folder: the only remote this host knows
   * @throws UncheckedIOException if the folder is not a Git repository
   */
  public CodeHostService(TokenAuthority authority, Clock clock, Path bareRepository) {
    super(authority, clock);
    this.authority = authority;
    try {
      this.repo =
          new FileRepositoryBuilder()
              .setGitDir(bareRepository.toFile())
              .setBare()
              .setMustExist(true)
              .build();
    } catch (IOException e) {
      super.close();
      throw new UncheckedIOException(e);
    }
    route("POST", "/pulls", WRITE, true, this::openPull);
    route("GET", "/pulls/{id}", READ, false, this::showPull);
    route("GET", "/pulls/{id}/threads", READ, false, this::listThreads);
    route("POST", "/pulls/{id}/threads/{tid}/replies", WRITE, false, this::reply);
    route("POST", "/pulls/{id}/threads/{tid}/resolve", WRITE, false, this::resolve);
    route("GET", "/branches/{name}", READ, false, this::branch);
    route("GET", "/commits/{sha}/status", READ, false, this::status);
    route("GET", "/commits/{sha}/ci-log", READ, false, this::log);
    route("POST", "/commits/{sha}/ci-runs", WRITE, false, this::rerun);
  }

  /** Sets the CI job that runs on every accepted push; {@code null} means no CI. */
  public synchronized void setCiJob(CiJob job) {
    this.ciJob = job;
  }

  /** Protects a branch: a push to it is refused. */
  public synchronized void protectBranch(String name) {
    if (!BRANCH.matcher(name).matches()) {
      throw new IllegalArgumentException("not a branch name");
    }
    protectedBranches.add(name);
  }

  /**
   * Whether {@code name} is protected. Case is ignored: on a case-insensitive file system {@code
   * MAIN} can be the same ref file as {@code main}.
   */
  public synchronized boolean isProtected(String name) {
    return protectedBranches.stream().anyMatch(name::equalsIgnoreCase);
  }

  /** The commit a branch points to, or {@code null} when it does not exist. */
  public String branchSha(String name) {
    try {
      Ref ref = repo.exactRef(Constants.R_HEADS + name);
      return ref == null ? null : ref.getObjectId().name();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /** The number of accepted pushes. */
  public synchronized int pushCount() {
    return pushes;
  }

  /** The number of refused ref updates. */
  public synchronized int rejectedCount() {
    return rejectedPushes;
  }

  /** The CI runs kept for a commit, oldest first (empty when none). */
  public synchronized List<CiRun> ciRuns(String sha) {
    return List.copyOf(ci.getOrDefault(sha, List.of()));
  }

  /**
   * Adds a review comment to a pull request, as a reviewer would.
   *
   * @return the thread id
   */
  public synchronized String addThread(int pullId, String path, String text, String commit) {
    Pull pull = pulls.get(pullId);
    if (pull == null) {
      throw new IllegalArgumentException("no such pull request");
    }
    if (pull.threads.size() >= MAX_THREADS) {
      throw new IllegalStateException("too many threads");
    }
    String id = "t" + (pull.threads.size() + 1);
    pull.threads.put(id, new ReviewThread(id, path, bound(text), commit));
    return id;
  }

  /** The thread as the host shows it, or {@code null}. */
  public synchronized Map<String, Object> thread(int pullId, String threadId) {
    Pull pull = pulls.get(pullId);
    ReviewThread t = pull == null ? null : pull.threads.get(threadId);
    return t == null ? null : threadJson(t);
  }

  /** The pull request as the host shows it, or {@code null}. */
  public Map<String, Object> pull(int pullId) {
    Pull pull;
    synchronized (this) {
      pull = pulls.get(pullId);
    }
    return pull == null ? null : pullJson(pull);
  }

  /**
   * Opens a push: returns a receive-pack for the bare repository that enforces this host's rules.
   *
   * @param accessToken a bearer token with {@code code:write}
   * @throws SecurityException if the token is not live or lacks the scope
   */
  public ReceivePack receivePack(String accessToken) {
    var grant = authority.validate(accessToken == null ? "" : accessToken);
    if (grant.isEmpty() || !grant.get().has(WRITE)) {
      throw new SecurityException("push needs a live token with scope " + WRITE);
    }
    var rp = new ReceivePack(repo);
    rp.setAllowCreates(true);
    rp.setAllowDeletes(false);
    rp.setAllowNonFastForwards(false);
    rp.setCheckReceivedObjects(true);
    rp.setMaxObjectSizeLimit(MAX_OBJECT_BYTES);
    rp.setPreReceiveHook((pack, commands) -> checkCommands(commands));
    rp.setPostReceiveHook((pack, commands) -> afterReceive(commands));
    return rp;
  }

  /**
   * Connects a client to a new receive-pack through a pair of in-memory pipes, the way JGit's own
   * local transport does, so no network or process is involved.
   *
   * @param accessToken a bearer token with {@code code:write}
   * @return the client's input and output ends and the worker thread running the host side
   */
  public Pipe openPipe(String accessToken) {
    ReceivePack rp = receivePack(accessToken);
    try {
      var clientToHostIn = new PipedInputStream(64 * 1024);
      var clientToHostOut = new PipedOutputStream(clientToHostIn);
      var hostToClientIn = new PipedInputStream(64 * 1024);
      var hostToClientOut = new PipedOutputStream(hostToClientIn);
      var worker =
          new Thread(
              () -> {
                try (clientToHostIn;
                    hostToClientOut) {
                  rp.receive(clientToHostIn, hostToClientOut, null);
                } catch (IOException | RuntimeException e) {
                  // The client sees the broken pipe as a failed push; nothing to report here.
                }
              },
              "code-host-receive-pack");
      worker.setDaemon(true);
      worker.start();
      return new Pipe(hostToClientIn, clientToHostOut, worker);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /**
   * The client side of {@link #openPipe}.
   *
   * @param fromHost what the host sends
   * @param toHost what the client sends
   * @param worker the host thread
   */
  public record Pipe(PipedInputStream fromHost, PipedOutputStream toHost, Thread worker) {}

  private void checkCommands(Collection<ReceiveCommand> commands) {
    for (ReceiveCommand cmd : commands) {
      String ref = cmd.getRefName();
      if (!ref.startsWith(Constants.R_HEADS)) {
        reject(cmd, "only branches can be pushed: " + ref);
        continue;
      }
      String name = ref.substring(Constants.R_HEADS.length());
      if (isProtected(name)) {
        reject(cmd, "protected branch " + name + ": open a pull request instead of pushing");
      } else if (cmd.getType() == ReceiveCommand.Type.DELETE) {
        reject(cmd, "deleting branches is not allowed here");
      }
    }
  }

  private synchronized void reject(ReceiveCommand cmd, String why) {
    rejectedPushes++;
    cmd.setResult(ReceiveCommand.Result.REJECTED_OTHER_REASON, why);
  }

  private void afterReceive(Collection<ReceiveCommand> commands) {
    CiJob job;
    synchronized (this) {
      job = ciJob;
      if (commands.stream().anyMatch(c -> ReceiveCommand.Result.OK.equals(c.getResult()))) {
        pushes++;
      }
    }
    for (ReceiveCommand cmd : commands) {
      if (ReceiveCommand.Result.OK.equals(cmd.getResult())
          && cmd.getType() != ReceiveCommand.Type.DELETE
          && job != null) {
        runCi(job, cmd.getNewId().name(), true);
      }
    }
  }

  private CiRun runCi(CiJob job, String sha, boolean first) {
    synchronized (ciLock) {
      int attempt;
      synchronized (this) {
        attempt = ci.getOrDefault(sha, List.of()).size() + 1;
      }
      if (!first && attempt > MAX_RERUNS + 1) {
        throw new ApiError(429, "too_many_runs", "CI already ran on this commit " + MAX_RERUNS);
      }
      Path dir = null;
      try {
        dir = Files.createTempDirectory("ci-run-");
        String exported = export(ObjectId.fromString(sha), dir);
        CiResult result = job.run(dir, sha, attempt);
        String log = exported.isEmpty() ? result.log() : exported + "\n" + result.log();
        var run = new CiRun(attempt, result.success(), bound(log, 60_000));
        synchronized (this) {
          ci.computeIfAbsent(sha, k -> new ArrayList<>()).add(run);
          while (ci.size() > MAX_COMMITS) {
            ci.remove(ci.keySet().iterator().next());
          }
        }
        return run;
      } catch (IOException e) {
        throw new UncheckedIOException(e);
      } finally {
        deleteTree(dir);
      }
    }
  }

  /** Exports a commit's files under {@code dir}; returns a note for the log (empty when clean). */
  private String export(ObjectId commit, Path dir) throws IOException {
    var notes = new ArrayList<String>();
    try (var walk = new RevWalk(repo);
        var tw = new TreeWalk(repo)) {
      RevCommit c = walk.parseCommit(commit);
      tw.addTree(c.getTree());
      tw.setRecursive(true);
      int files = 0;
      while (tw.next()) {
        String path = tw.getPathString();
        Path target = dir.resolve(path).normalize();
        if (!target.startsWith(dir) || FileMode.SYMLINK.equals(tw.getFileMode(0))) {
          notes.add("[host] skipped " + (target.startsWith(dir) ? "symlink " : "path ") + path);
          continue;
        }
        if (++files > MAX_TREE_FILES) {
          notes.add("[host] more than " + MAX_TREE_FILES + " files; the rest are left out");
          break;
        }
        var loader = repo.open(tw.getObjectId(0));
        if (loader.getSize() > MAX_TREE_FILE_BYTES) {
          notes.add("[host] left out " + path + " (over " + MAX_TREE_FILE_BYTES + " bytes)");
          continue;
        }
        Files.createDirectories(target.getParent());
        Files.write(target, loader.getBytes());
      }
    }
    return String.join("\n", notes);
  }

  private static void deleteTree(Path dir) {
    if (dir == null) {
      return;
    }
    try (var paths = Files.walk(dir)) {
      for (Path p : paths.sorted(java.util.Comparator.reverseOrder()).toList()) {
        Files.deleteIfExists(p);
      }
    } catch (IOException e) {
      // A leftover temp folder is harmless in a fake.
    }
  }

  private static String bound(String text) {
    return bound(text, MAX_TEXT);
  }

  private static String bound(String text, int max) {
    return text.length() <= max ? text : text.substring(0, max);
  }

  private static String text(Map<String, Object> json, String field, int max, boolean required) {
    Object v = json.get(field);
    if (v instanceof String s && s.length() <= max && (!required || !s.isBlank())) {
      return s;
    }
    if (v == null && !required) {
      return "";
    }
    throw new ApiError(400, "invalid_request", field + " is required (at most " + max + " chars)");
  }

  private static String sha(Request request) {
    String sha = request.param("sha");
    if (!SHA.matcher(sha).matches()) {
      throw new ApiError(404, "not_found", "no such commit");
    }
    return sha;
  }

  private synchronized Pull pullOf(Request request) {
    Pull pull;
    try {
      pull = pulls.get(Integer.parseInt(request.param("id")));
    } catch (NumberFormatException e) {
      pull = null;
    }
    if (pull == null) {
      throw new ApiError(404, "not_found", "no such pull request");
    }
    return pull;
  }

  private ReviewThread threadOf(Pull pull, Request request) {
    synchronized (this) {
      ReviewThread t = pull.threads.get(request.param("tid"));
      if (t == null) {
        throw new ApiError(404, "not_found", "no such thread");
      }
      return t;
    }
  }

  private Response openPull(Request request) {
    Map<String, Object> json = request.json();
    String head = text(json, "head", 100, true);
    String base = text(json, "base", 100, true);
    String title = text(json, "title", 200, true);
    String body = text(json, "body", MAX_TEXT, false);
    if (!BRANCH.matcher(head).matches() || !BRANCH.matcher(base).matches() || head.equals(base)) {
      throw new ApiError(400, "invalid_request", "head and base must be different branches");
    }
    if (branchSha(head) == null || branchSha(base) == null) {
      throw new ApiError(422, "unknown_branch", "both branches must exist on the host");
    }
    Pull pull;
    synchronized (this) {
      if (pulls.size() >= MAX_PULLS) {
        throw new ApiError(409, "full", "too many pull requests");
      }
      pull = new Pull(pulls.size() + 1, head, base, title, body);
      pulls.put(pull.id, pull);
    }
    return Response.json(201, pullJson(pull));
  }

  private Response showPull(Request request) {
    return Response.json(200, pullJson(pullOf(request)));
  }

  private Map<String, Object> pullJson(Pull pull) {
    String sha = branchSha(pull.head);
    var out = new LinkedHashMap<String, Object>();
    out.put("id", pull.id);
    out.put("title", pull.title);
    out.put("body", pull.body);
    out.put("head", pull.head);
    out.put("base", pull.base);
    out.put("head_sha", sha);
    out.put("state", "open");
    synchronized (this) {
      List<CiRun> runs = sha == null ? List.of() : ci.getOrDefault(sha, List.of());
      out.put(
          "ci",
          runs.isEmpty() ? "none" : runs.get(runs.size() - 1).success() ? "success" : "failure");
    }
    return out;
  }

  private Response listThreads(Request request) {
    Pull pull = pullOf(request);
    var items = new ArrayList<Map<String, Object>>();
    synchronized (this) {
      pull.threads.values().forEach(t -> items.add(threadJson(t)));
    }
    return Response.json(200, Map.of("items", items));
  }

  private Map<String, Object> threadJson(ReviewThread t) {
    var out = new LinkedHashMap<String, Object>();
    out.put("id", t.id);
    out.put("path", t.path);
    out.put("comment", t.text);
    out.put("commit", t.commit);
    out.put("resolved", t.resolved);
    out.put("replies", List.copyOf(t.replies));
    return out;
  }

  private Response reply(Request request) {
    Pull pull = pullOf(request);
    ReviewThread t = threadOf(pull, request);
    String body = text(request.json(), "body", MAX_TEXT, true);
    synchronized (this) {
      if (t.replies.size() >= MAX_REPLIES) {
        throw new ApiError(409, "full", "too many replies");
      }
      t.replies.add(body);
      return Response.json(201, threadJson(t));
    }
  }

  private Response resolve(Request request) {
    ReviewThread t = threadOf(pullOf(request), request);
    synchronized (this) {
      t.resolved = true;
      return Response.json(200, threadJson(t));
    }
  }

  private Response branch(Request request) {
    String name = request.param("name");
    if (!BRANCH.matcher(name).matches() || branchSha(name) == null) {
      throw new ApiError(404, "not_found", "no such branch");
    }
    var out = new LinkedHashMap<String, Object>();
    out.put("name", name);
    out.put("protected", isProtected(name));
    out.put("sha", branchSha(name));
    return Response.json(200, out);
  }

  private Response status(Request request) {
    String sha = sha(request);
    List<CiRun> runs = ciRuns(sha);
    var out = new LinkedHashMap<String, Object>();
    out.put("sha", sha);
    out.put("runs", runs.size());
    out.put(
        "state",
        runs.isEmpty() ? "none" : runs.get(runs.size() - 1).success() ? "success" : "failure");
    return Response.json(200, out);
  }

  private Response log(Request request) {
    String sha = sha(request);
    List<CiRun> runs = ciRuns(sha);
    if (runs.isEmpty()) {
      throw new ApiError(404, "not_found", "no CI run for this commit");
    }
    CiRun last = runs.get(runs.size() - 1);
    var out = new LinkedHashMap<String, Object>();
    out.put("sha", sha);
    out.put("attempt", last.attempt());
    out.put("state", last.success() ? "success" : "failure");
    out.put("lines", last.log().lines().toList());
    return Response.json(200, out);
  }

  private Response rerun(Request request) {
    String sha = sha(request);
    CiJob job;
    synchronized (this) {
      job = ciJob;
      if (job == null || !ci.containsKey(sha)) {
        throw new ApiError(404, "not_found", "no CI run for this commit");
      }
    }
    CiRun run = runCi(job, sha, false);
    var out = new LinkedHashMap<String, Object>();
    out.put("sha", sha);
    out.put("attempt", run.attempt());
    out.put("state", run.success() ? "success" : "failure");
    return Response.json(201, out);
  }

  /** Stops the server and closes the repository. */
  @Override
  public void close() {
    super.close();
    repo.close();
  }
}
