package com.learning.agents.multiagent.a2a;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.StreamSupport;

/**
 * A minimal A2A 1.0 client over HTTP + JSON-RPC. It only contacts origins on its allow-list (both
 * the card's URL and the endpoint the card points to), puts a timeout on every call, caps response
 * sizes, and records each exchange's method, path and status, never its content.
 */
public final class A2aClient {

  /** The most bytes read from any response. */
  static final int MAX_RESPONSE_BYTES = 256 * 1024;

  /** One remote skill, as the agent card describes it. */
  public record Skill(String id, String name, String description) {}

  /** The parts of an agent card this client uses. */
  public record AgentCard(String name, String description, String rpcUrl, List<Skill> skills) {}

  /** One HTTP exchange, for the demo's log: method, path and status only. */
  public record Exchange(String method, String path, int status) {}

  /** A JSON-RPC error returned by the remote agent. */
  public static final class A2aException extends IOException {
    private final int code;

    A2aException(int code, String message) {
      super("A2A error " + code + ": " + message);
      this.code = code;
    }

    /** The JSON-RPC error code. */
    public int code() {
      return code;
    }
  }

  private static final ObjectMapper JSON = new ObjectMapper();

  private final HttpClient http;
  private final Set<String> allowedOrigins;
  private final Duration timeout;
  private final List<Exchange> exchanges = new ArrayList<>();

  /**
   * Creates a client that only talks to {@code allowedOrigins} (such as {@code
   * http://127.0.0.1:41234}) and waits at most {@code timeout} for each call.
   */
  public A2aClient(Set<String> allowedOrigins, Duration timeout) {
    this.allowedOrigins = Set.copyOf(allowedOrigins);
    this.timeout = timeout;
    this.http = HttpClient.newBuilder().connectTimeout(timeout).build();
  }

  /** The origin ({@code scheme://host:port}) of {@code uri}, lower-cased. */
  static String origin(URI uri) {
    return (uri.getScheme() + "://" + uri.getHost() + ":" + uri.getPort()).toLowerCase(Locale.ROOT);
  }

  private URI allowed(String url) {
    URI uri = URI.create(url);
    if (uri.getScheme() == null || uri.getHost() == null || !allowedOrigins.contains(origin(uri))) {
      throw new SecurityException("Refusing to contact " + url + ": not on the allow-list");
    }
    return uri;
  }

  /** Fetches and parses the agent card published under {@code baseUrl}. */
  public AgentCard fetchCard(String baseUrl) throws IOException, InterruptedException {
    URI uri = allowed(baseUrl + RemoteAgentServer.CARD_PATH);
    var request = HttpRequest.newBuilder(uri).timeout(timeout).GET().build();
    JsonNode card = JSON.readTree(call(request));
    JsonNode iface = card.path("supportedInterfaces").path(0);
    if (!"JSONRPC".equals(iface.path("protocolBinding").asText())) {
      throw new IOException("The agent offers no JSONRPC interface");
    }
    var skills =
        StreamSupport.stream(card.path("skills").spliterator(), false)
            .map(s ->
                new Skill(
                    s.path("id").asText(), s.path("name").asText(), s.path("description").asText()))
            .toList();
    return new AgentCard(
        card.path("name").asText(),
        card.path("description").asText(),
        iface.path("url").asText(),
        skills);
  }

  /** Sends {@code text} to the agent with {@code SendMessage} and returns its reply text. */
  public String send(AgentCard card, String text) throws IOException, InterruptedException {
    return send(card.rpcUrl(), "SendMessage", text);
  }

  /** Calls {@code method} with a one-part text message; package-private so tests can misuse it. */
  String send(String rpcUrl, String method, String text) throws IOException, InterruptedException {
    var body = JSON.createObjectNode();
    body.put("jsonrpc", "2.0");
    body.put("id", UUID.randomUUID().toString());
    body.put("method", method);
    var message = body.putObject("params").putObject("message");
    message.put("messageId", UUID.randomUUID().toString());
    message.put("role", "ROLE_USER");
    message.putArray("parts").addObject().put("text", text);
    // Checked before anything is sent: the card may point its endpoint at another origin.
    URI uri = allowed(rpcUrl);
    var request =
        HttpRequest.newBuilder(uri)
            .timeout(timeout)
            .header("Content-Type", "application/json")
            .header("A2A-Version", RemoteAgentServer.PROTOCOL_VERSION)
            .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body)))
            .build();
    JsonNode response = JSON.readTree(call(request));
    if (response.has("error")) {
      throw new A2aException(
          response.path("error").path("code").asInt(),
          response.path("error").path("message").asText());
    }
    return StreamSupport.stream(
            response.path("result").path("message").path("parts").spliterator(), false)
        .map(p -> p.path("text").asText(""))
        .collect(Collectors.joining("\n"));
  }

  private byte[] call(HttpRequest request) throws IOException, InterruptedException {
    HttpResponse<InputStream> response =
        http.send(request, HttpResponse.BodyHandlers.ofInputStream());
    synchronized (exchanges) {
      exchanges.add(new Exchange(request.method(), request.uri().getPath(), response.statusCode()));
    }
    try (InputStream in = response.body()) {
      byte[] bytes = in.readNBytes(MAX_RESPONSE_BYTES + 1);
      if (bytes.length > MAX_RESPONSE_BYTES) {
        throw new IOException("Response larger than " + MAX_RESPONSE_BYTES + " bytes");
      }
      if (response.statusCode() != 200) {
        throw new IOException("HTTP " + response.statusCode() + " from " + request.uri());
      }
      return bytes;
    }
  }

  /** Every exchange so far, oldest first. */
  public List<Exchange> exchanges() {
    synchronized (exchanges) {
      return List.copyOf(exchanges);
    }
  }
}
