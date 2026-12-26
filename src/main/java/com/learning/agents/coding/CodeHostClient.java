package com.learning.agents.coding;

import com.learning.agents.fakes.Json;
import com.learning.agents.integrations.HttpJson;
import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * A small HTTP client for the fake code host (chapters 105 and 106). It talks only to a loopback
 * address, sends the bearer token from a supplier (read at each call, never kept or printed), puts
 * a timeout on every call, sends an {@code Idempotency-Key} when it opens a pull request (so an
 * unknown outcome can be asked again safely) and never retries: the one retry layer, if any, is the
 * caller's.
 *
 * <p>Failures are a {@link HostError} with the status and the host's short message, never a stack
 * trace or the request.
 */
public final class CodeHostClient {

  /** A call the host refused or that did not complete. */
  public static final class HostError extends RuntimeException {
    private static final long serialVersionUID = 1L;

    private final int status;

    /** Creates an error; {@code status} is 0 when no answer came. */
    public HostError(int status, String message) {
      super(message);
      this.status = status;
    }

    /** The HTTP status, or 0. */
    public int status() {
      return status;
    }
  }

  private final HttpJson http;
  private final URI base;
  private final Supplier<String> token;

  /**
   * Creates a client.
   *
   * @param base the host's address; its host must be a loopback address
   * @param token supplies the bearer token
   * @param timeout the timeout of each call
   * @throws IllegalArgumentException if {@code base} is not a loopback http address
   */
  public CodeHostClient(URI base, Supplier<String> token, Duration timeout) {
    boolean loopback;
    try {
      loopback =
          "http".equals(base.getScheme())
              && base.getHost() != null
              && InetAddress.getByName(base.getHost()).isLoopbackAddress();
    } catch (IOException e) {
      loopback = false;
    }
    if (!loopback || base.getUserInfo() != null) {
      throw new IllegalArgumentException("the code host must be a loopback http address");
    }
    this.base = base;
    this.token = token;
    this.http = new HttpJson(timeout);
  }

  /** Opens a pull request and returns the host's view of it. */
  public Map<String, Object> createPull(String head, String baseBranch, String title, String body) {
    var json = new HashMap<String, Object>();
    json.put("head", head);
    json.put("base", baseBranch);
    json.put("title", title);
    json.put("body", body);
    String key = key(head + "\n" + baseBranch + "\n" + title + "\n" + body);
    return call("POST", "/pulls", Json.write(json), key);
  }

  /** A pull request by number. */
  public Map<String, Object> pull(int id) {
    return call("GET", "/pulls/" + id, null, null);
  }

  /** The review threads of a pull request. */
  @SuppressWarnings("unchecked")
  public List<Map<String, Object>> threads(int id) {
    Object items = call("GET", "/pulls/" + id + "/threads", null, null).get("items");
    return items instanceof List<?> list ? (List<Map<String, Object>>) list : List.of();
  }

  /** Replies to a thread. */
  public Map<String, Object> reply(int id, String thread, String body) {
    return call(
        "POST",
        "/pulls/" + id + "/threads/" + thread + "/replies",
        Json.write(Map.of("body", body)),
        null);
  }

  /** Marks a thread resolved. */
  public Map<String, Object> resolve(int id, String thread) {
    return call("POST", "/pulls/" + id + "/threads/" + thread + "/resolve", "{}", null);
  }

  /** The commit status: {@code none}, {@code success} or {@code failure}, and the run count. */
  public Map<String, Object> status(String sha) {
    return call("GET", "/commits/" + sha + "/status", null, null);
  }

  /** The log of the latest CI run of a commit, as the host's {@code lines} joined by newlines. */
  public String ciLog(String sha) {
    Object lines = call("GET", "/commits/" + sha + "/ci-log", null, null).get("lines");
    return lines instanceof List<?> list
        ? String.join("\n", list.stream().map(String::valueOf).toList())
        : "";
  }

  /** Runs CI again on a commit; returns the new run's state. */
  public Map<String, Object> rerun(String sha) {
    return call("POST", "/commits/" + sha + "/ci-runs", "{}", null);
  }

  /** Whether the host protects {@code branch}. */
  public boolean isProtected(String branch) {
    return Boolean.TRUE.equals(call("GET", "/branches/" + branch, null, null).get("protected"));
  }

  /** The commit {@code branch} points to on the host, or {@code null} if it is not there. */
  public String branchSha(String branch) {
    try {
      return String.valueOf(call("GET", "/branches/" + branch, null, null).get("sha"));
    } catch (HostError e) {
      if (e.status() == 404) {
        return null;
      }
      throw e;
    }
  }

  private Map<String, Object> call(String method, String path, String body, String idemKey) {
    var headers = new HashMap<String, String>();
    headers.put("Authorization", "Bearer " + token.get());
    if (idemKey != null) {
      headers.put("Idempotency-Key", idemKey);
    }
    try {
      HttpJson.Reply reply =
          http.send(method, URI.create(base + path), headers, body, "application/json");
      Map<String, Object> json;
      try {
        json = Json.readObject(reply.body());
      } catch (IllegalArgumentException e) {
        throw new HostError(reply.status(), "the host sent something that is not JSON");
      }
      if (!reply.ok()) {
        Object why = json.get("error_description");
        throw new HostError(reply.status(), why == null ? "refused" : String.valueOf(why));
      }
      return json;
    } catch (IOException e) {
      throw new HostError(0, "the host did not answer");
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new HostError(0, "interrupted");
    }
  }

  private static String key(String text) {
    try {
      byte[] hash =
          MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
      return "pr-" + HexFormat.of().formatHex(hash, 0, 16);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
