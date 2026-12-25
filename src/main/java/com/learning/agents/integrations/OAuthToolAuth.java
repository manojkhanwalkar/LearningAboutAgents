package com.learning.agents.integrations;

import com.learning.agents.fakes.FakeServices;
import com.learning.agents.fakes.Json;
import com.learning.agents.fakes.ManualClock;
import com.learning.agents.harness.core.AgentLoop;
import com.learning.agents.harness.core.Tool;
import com.learning.agents.harness.core.Tool.Param;
import com.learning.agents.harness.core.ToolRegistry;
import com.learning.agents.llm.LlmProvider;
import com.learning.agents.llm.PromptText;
import com.learning.agents.llm.ScriptedLlm;
import java.io.IOException;
import java.net.URI;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * OAuth, scopes and secrets (chapter 96). An agent that calls a service acts for a person, with a
 * token that carries only the rights the task needs, and the token lives in the tool layer, never
 * in the prompt, the trace or the model's reply.
 *
 * <p>The sample runs the agent loop of chapter 73 ({@link AgentLoop}) against the fake billing
 * service over real HTTP. It gets read-only consent first through the device authorization flow
 * ({@link DeviceFlowClient}); each tool declares the scope it needs, and when the refund tool hits
 * {@code 403 insufficient_scope} the {@link ToolLayer} runs a step-up consent for {@code
 * refunds:write} instead of handing the model an error to work around. {@link TokenStore} refreshes
 * the token shortly before it expires, and after the user revokes access the next call fails
 * cleanly and asks for consent again. The client secret comes from a {@link SecretStore}; every
 * trace line goes through a {@link Redactor}.
 */
// OAuth is a proper name with internal capitals, which the style guide allows (its YouTubeImporter
// example); Checkstyle's abbreviation rule is stricter than the guide here.
@SuppressWarnings("checkstyle:AbbreviationAsWordInName")
public final class OAuthToolAuth {

  /** The task: one read, then one write. */
  public static final String TASK = "Refund order 1042 in full: the customer was charged twice.";

  /** The follow-up task, run after the user revokes access. */
  public static final String CHECK_TASK = "How much has been refunded on order 1042?";

  /** The user the agent acts for. */
  public static final String USER = "u-avery";

  /** The scopes the agent starts with: read only. */
  public static final Set<String> START_SCOPES = Set.of("orders:read");

  private static final Pattern AMOUNT = Pattern.compile("\"amount_cents\":(\\d+)");
  private static final Pattern REFUNDED = Pattern.compile("\"refunded_cents\":(\\d+)");

  private OAuthToolAuth() {}

  /**
   * The tool layer: it holds the tokens, calls the service, and turns a missing scope or a revoked
   * token into a consent step. The model sees results and short error messages only.
   */
  public static final class ToolLayer {

    private final URI service;
    private final HttpJson http;
    private final DeviceFlowClient flow;
    private final TokenStore tokens;
    private final DeviceFlowClient.ConsentPrompt prompt;
    private final List<String> trace;
    private final Redactor redactor;
    private final List<Set<String>> consents = Collections.synchronizedList(new ArrayList<>());

    /**
     * Creates the layer.
     *
     * @param service the billing service's base address
     * @param http the HTTP client
     * @param flow the device-flow client
     * @param tokens the token store
     * @param prompt shows the user each consent request
     * @param trace receives one redacted line per call
     * @param redactor masks secrets in the trace
     */
    public ToolLayer(
        URI service,
        HttpJson http,
        DeviceFlowClient flow,
        TokenStore tokens,
        DeviceFlowClient.ConsentPrompt prompt,
        List<String> trace,
        Redactor redactor) {
      this.service = service;
      this.http = http;
      this.flow = flow;
      this.tokens = tokens;
      this.prompt = prompt;
      this.trace = trace;
      this.redactor = redactor;
    }

    /** The scope sets asked for, one per consent step, in order. */
    public List<Set<String>> consents() {
      synchronized (consents) {
        return List.copyOf(consents);
      }
    }

    /**
     * Asks the user to grant {@code scopes} and keeps the new tokens.
     *
     * @throws DeviceFlowClient.ConsentDeclinedException if the user declines
     */
    public void consent(Set<String> scopes) {
      Set<String> sorted = Collections.unmodifiableSortedSet(new TreeSet<>(scopes));
      consents.add(sorted);
      line("consent requested for " + sorted);
      tokens.store(flow.authorize(sorted, prompt));
      line("consent granted: " + new TreeSet<>(tokens.scopes()));
    }

    /**
     * Calls the service with a token that has {@code scope}. A 403 for a missing scope runs one
     * step-up consent and one more try; a 401 (revoked) clears the tokens and runs one consent for
     * the scopes held before. Any other failure is reported, not retried.
     *
     * @param scope the scope the tool declared
     * @param method the HTTP method
     * @param path the path, such as {@code /orders/1042}
     * @param body a JSON body, or {@code null}
     * @param idempotencyKey a key that makes a repeated write safe, or {@code null}
     * @return the response body
     * @throws IllegalStateException with a message safe to show the model
     */
    public String call(String scope, String method, String path, String body, String idempotencyKey)
        throws IOException, InterruptedException {
      for (int attempt = 0; ; attempt++) {
        String token;
        try {
          token = tokens.accessToken();
        } catch (TokenStore.ConsentNeededException e) {
          line("no usable token: " + e.getMessage());
          consentOrFail(withScope(scope), attempt);
          continue;
        }
        var headers = new LinkedHashMap<String, String>();
        headers.put("Authorization", "Bearer " + token);
        if (idempotencyKey != null) {
          headers.put("Idempotency-Key", idempotencyKey);
        }
        HttpJson.Reply reply =
            http.send(method, service.resolve(path), headers, body, "application/json");
        line(
            method
                + " "
                + path
                + " ["
                + scope
                + "] Authorization: Bearer "
                + token
                + " -> "
                + reply.status());
        if (reply.ok()) {
          return reply.body();
        }
        String error = String.valueOf(Json.readObject(reply.body()).get("error"));
        if (reply.status() == 403 && error.equals("insufficient_scope")) {
          line("needs scope " + scope + ": asking the user, not retrying");
          consentOrFail(withScope(scope), attempt);
        } else if (reply.status() == 401) {
          Set<String> held = tokens.scopes();
          tokens.clear();
          line("token rejected (revoked or expired): consent is needed again");
          consentOrFail(held.isEmpty() ? withScope(scope) : union(held, scope), attempt);
        } else {
          throw new IllegalStateException(
              "the service answered " + reply.status() + " (" + error + ")");
        }
      }
    }

    private void consentOrFail(Set<String> scopes, int attempt) {
      if (attempt > 0) {
        throw new IllegalStateException("still not allowed after consent; stop and tell the user");
      }
      try {
        consent(scopes);
      } catch (DeviceFlowClient.ConsentDeclinedException e) {
        line("consent not given: " + e.getMessage());
        throw new IllegalStateException(
            "the user did not grant " + new TreeSet<>(scopes) + "; do not retry, tell the user");
      }
    }

    private Set<String> withScope(String scope) {
      return union(tokens.scopes(), scope);
    }

    private static Set<String> union(Set<String> held, String scope) {
      var all = new TreeSet<>(held);
      all.add(scope);
      return all;
    }

    private void line(String text) {
      synchronized (trace) {
        trace.add(redactor.redact(text));
      }
    }
  }

  /** The tools, each declaring its scope in the layer's call. */
  public static ToolRegistry tools(ToolLayer layer) {
    return ToolRegistry.of(
        List.of(
            new Tool(
                "get_order",
                "Reads an order: amount, currency and how much was refunded",
                List.of(new Param("order_id", Tool.Type.INTEGER, true)),
                Tool.Tier.READ,
                args ->
                    layer.call("orders:read", "GET", "/orders/" + args.get("order_id"), null, null),
                true),
            new Tool(
                "refund_order",
                "Refunds part or all of an order, in cents",
                List.of(
                    new Param("order_id", Tool.Type.INTEGER, true),
                    new Param("amount_cents", Tool.Type.INTEGER, true)),
                Tool.Tier.WRITE,
                args -> {
                  long order = (Long) args.get("order_id");
                  long amount = (Long) args.get("amount_cents");
                  String body = Json.write(Map.of("order_id", order, "amount_cents", amount));
                  // The same refund asked twice carries the same key, so it happens once.
                  return layer.call(
                      "refunds:write", "POST", "/refunds", body, "refund-" + order + "-" + amount);
                })));
  }

  /** Scripted replies: read the order, refund its amount, then answer; or report the refund. */
  public static ScriptedLlm placeholder() {
    return ScriptedLlm.create()
        .when(
            p -> p.contains("How much has been refunded") && results(p) == 0,
            p -> "TOOL: get_order {\"order_id\": 1042}")
        .when(
            p -> p.contains("How much has been refunded"),
            p -> "FINAL: Order 1042 has " + dollars(last(REFUNDED, p)) + " refunded.")
        .when(p -> results(p) == 0, p -> "TOOL: get_order {\"order_id\": 1042}")
        .when(
            p -> results(p) == 1,
            p ->
                "TOOL: refund_order {\"order_id\": 1042, \"amount_cents\": "
                    + last(AMOUNT, p)
                    + "}")
        .otherwise("FINAL: Refunded order 1042 in full; the refund went through.");
  }

  private static int results(String prompt) {
    return prompt.split("<result>", -1).length - 1;
  }

  private static String last(Pattern pattern, String prompt) {
    Matcher m = pattern.matcher(prompt);
    String found = "0";
    while (m.find()) {
      found = m.group(1);
    }
    return found;
  }

  private static String dollars(String cents) {
    return String.format(Locale.ROOT, "$%.2f", Long.parseLong(cents) / 100.0);
  }

  /**
   * Writes the client secret to a file only its owner can read, the way an operator would.
   *
   * @return the directory, or {@code null} on a file system without POSIX permissions
   */
  static Path writeSecretFile(Path dir, String secret, String mode) throws IOException {
    if (!FileSystems.getDefault().supportedFileAttributeViews().contains("posix")) {
      return null;
    }
    Path file = dir.resolve(DeviceFlowClient.CLIENT_SECRET);
    Files.writeString(file, secret);
    Files.setPosixFilePermissions(file, PosixFilePermissions.fromString(mode));
    return dir;
  }

  /**
   * Runs the whole flow against fresh fake services and prints it: consent, calls with their
   * scopes, a refresh, a step-up for the write scope and a revocation.
   */
  public static void main(String[] args) throws Exception {
    Function<String, String> llm = LlmProvider.resolve(placeholder());
    var clock = new ManualClock();
    Path dir = Files.createTempDirectory("oauth-secrets");
    try (var fakes = FakeServices.start(clock)) {
      var redactor = new Redactor();
      var trace = Collections.synchronizedList(new ArrayList<String>());
      SecretStore secrets = secretStore(fakes, dir, redactor);
      var http = new HttpJson(Duration.ofSeconds(5));
      var flow =
          new DeviceFlowClient(
              fakes.oauth().baseUri(), http, secrets, clock, clock::advance, trace, redactor);
      var tokens = new TokenStore(flow, clock);
      DeviceFlowClient.ConsentPrompt console =
          (uri, code, scopes) -> {
            System.out.println(
                "  CONSENT: open " + uri + " and enter " + code + " to grant " + scopes);
            System.out.println("  (simulated: the user approves on the server)");
            fakes.oauth().approve(code, USER);
          };
      var layer =
          new ToolLayer(fakes.billing().baseUri(), http, flow, tokens, console, trace, redactor);

      System.out.println("1. Read-only consent through the device flow");
      layer.consent(START_SCOPES);
      // The user takes 14 minutes over the task, so the 15-minute token is near expiry.
      Function<String, String> slowUser =
          prompt -> {
            clock.advance(Duration.ofMinutes(7));
            return llm.apply(prompt);
          };
      System.out.println("2. The task: " + TASK);
      var run = new AgentLoop(slowUser, tools(layer), e -> {}).run(TASK);
      System.out.println("  answer: " + printable(run.answer()));
      System.out.println("  token refreshes so far: " + tokens.refreshes());

      System.out.println("3. The user revokes the agent's access");
      System.out.println("  revoked " + fakes.oauth().revokeAll(USER) + " token pair(s)");
      var check = new AgentLoop(llm, tools(layer), e -> {}).run(CHECK_TASK);
      System.out.println("  answer: " + printable(check.answer()));

      System.out.println("Trace (secrets redacted):");
      synchronized (trace) {
        trace.forEach(t -> System.out.println("  " + t));
      }
      System.out.println("Consent steps: " + layer.consents());
    } finally {
      try (var files = Files.list(dir)) {
        for (Path p : files.toList()) {
          Files.deleteIfExists(p);
        }
      }
      Files.deleteIfExists(dir);
    }
  }

  /** A secret file only the owner can read, after showing that a 644 file is refused. */
  private static SecretStore secretStore(FakeServices fakes, Path dir, Redactor redactor)
      throws IOException {
    // The fake server's secret is new each run, so the sample writes it where an operator would
    // (a real deployment could use SecretStore.environment(System.getenv()) instead).
    if (writeSecretFile(dir, fakes.clientSecret(), "rw-r--r--") != null) {
      try {
        new SecretStore.FileStore(dir).get(DeviceFlowClient.CLIENT_SECRET);
      } catch (SecurityException e) {
        System.out.println("Secrets: refused a 644 file: " + e.getMessage());
      }
      writeSecretFile(dir, fakes.clientSecret(), "rw-------");
      System.out.println("Secrets: reading the client secret from a 600 file");
      return new SecretStore.FileStore(dir).redactedBy(redactor);
    }
    System.out.println("Secrets: no POSIX permissions here; using an in-memory store");
    return SecretStore.environment(Map.of(DeviceFlowClient.CLIENT_SECRET, fakes.clientSecret()))
        .redactedBy(redactor);
  }

  private static String printable(String text) {
    return PromptText.truncate(text, 200).replaceAll("\\p{Cntrl}", "?");
  }
}
