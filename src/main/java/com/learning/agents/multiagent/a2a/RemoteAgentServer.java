package com.learning.agents.multiagent.a2a;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.learning.agents.llm.ScriptedLlm;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.StreamSupport;

/**
 * A tiny remote agent speaking A2A 1.0 over HTTP + JSON-RPC: a "currency agent". It publishes its
 * agent card at {@code /.well-known/agent-card.json} and answers the {@code SendMessage} method at
 * {@code /a2a} with a direct reply message, using its own model. It binds to the loopback address
 * on a free port, caps request bodies, and handles requests on a small fixed pool.
 */
public final class RemoteAgentServer implements AutoCloseable {

  static final String CARD_PATH = "/.well-known/agent-card.json";
  static final String RPC_PATH = "/a2a";
  static final String PROTOCOL_VERSION = "1.0";

  /** Requests larger than this are rejected before parsing. */
  static final int MAX_BODY_BYTES = 64 * 1024;

  /** At most this many requests are handled at once. */
  static final int WORKER_THREADS = 4;

  // JSON-RPC 2.0 error codes, as listed in the A2A 1.0 specification (section 9.5).
  static final int PARSE_ERROR = -32700;
  static final int INVALID_REQUEST = -32600;
  static final int METHOD_NOT_FOUND = -32601;
  static final int INVALID_PARAMS = -32602;
  static final int INTERNAL_ERROR = -32603;

  private static final ObjectMapper JSON = new ObjectMapper();

  private final HttpServer server;
  private final ExecutorService workers;
  private final Function<String, String> llm;

  private RemoteAgentServer(
      HttpServer server, ExecutorService workers, Function<String, String> llm) {
    this.server = server;
    this.workers = workers;
    this.llm = llm;
  }

  /** Starts the server on a free loopback port, answering with {@code llm}. */
  public static RemoteAgentServer start(Function<String, String> llm) throws IOException {
    var http = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    var workers = Executors.newFixedThreadPool(WORKER_THREADS);
    var agent = new RemoteAgentServer(http, workers, llm);
    http.createContext(CARD_PATH, agent::card);
    http.createContext(RPC_PATH, agent::rpc);
    http.setExecutor(workers);
    http.start();
    return agent;
  }

  /** The server's base URL, such as {@code http://127.0.0.1:41234}. */
  public String baseUrl() {
    return baseUrl(server.getAddress());
  }

  /** The base URL for {@code address}, with an IPv6 host in brackets. */
  static String baseUrl(InetSocketAddress address) {
    try {
      return new URI("http", null, address.getHostString(), address.getPort(), null, null, null)
          .toString();
    } catch (URISyntaxException e) {
      throw new IllegalArgumentException("Bad server address " + address, e);
    }
  }

  /** The agent card: who this agent is, where to reach it, and what it can do. */
  ObjectNode agentCard() {
    var card = JSON.createObjectNode();
    card.put("name", "Currency Agent");
    card.put("description", "Converts amounts between currencies at today's reference rates.");
    var iface = card.putArray("supportedInterfaces").addObject();
    iface.put("url", baseUrl() + RPC_PATH);
    iface.put("protocolBinding", "JSONRPC");
    iface.put("protocolVersion", PROTOCOL_VERSION);
    card.put("version", "1.0.0");
    var capabilities = card.putObject("capabilities");
    capabilities.put("streaming", false);
    capabilities.put("pushNotifications", false);
    card.putArray("defaultInputModes").add("text/plain");
    card.putArray("defaultOutputModes").add("text/plain");
    var skill = card.putArray("skills").addObject();
    skill.put("id", "convert-currency");
    skill.put("name", "Convert currency");
    skill.put("description", "Converts an amount from one currency to another, e.g. EUR to JPY.");
    skill.putArray("tags").add("currency").add("exchange-rate");
    skill.putArray("examples").add("Convert 500 EUR to JPY");
    return card;
  }

  private void card(HttpExchange exchange) throws IOException {
    try (exchange) {
      if (!isExactPath(exchange)) {
        send(exchange, 404, "{}");
        return;
      }
      if (!exchange.getRequestMethod().equals("GET")) {
        exchange.getResponseHeaders().set("Allow", "GET");
        send(exchange, 405, "{}");
        return;
      }
      send(exchange, 200, JSON.writeValueAsString(agentCard()));
    }
  }

  /** The JDK matches a context by prefix, so {@code /a2aXYZ} reaches the {@code /a2a} handler. */
  private static boolean isExactPath(HttpExchange exchange) {
    return exchange.getRequestURI().getPath().equals(exchange.getHttpContext().getPath());
  }

  /** True only for this server's own origin, under either loopback name. */
  private boolean isOwnOrigin(String origin) {
    int port = server.getAddress().getPort();
    return origin.equals("http://127.0.0.1:" + port) || origin.equals("http://localhost:" + port);
  }

  /**
   * Serves {@code POST /a2a}: 404 for another path, 403 for a foreign {@code Origin}, 405 for other
   * verbs, 413 for an oversized body, else 200 JSON-RPC.
   */
  private void rpc(HttpExchange exchange) throws IOException {
    try (exchange) {
      if (!isExactPath(exchange)) {
        send(exchange, 404, "{}");
        return;
      }
      String origin = exchange.getRequestHeaders().getFirst("Origin");
      if (origin != null && !isOwnOrigin(origin)) {
        send(exchange, 403, "{}"); // a browser page from another site
        return;
      }
      if (!exchange.getRequestMethod().equals("POST")) {
        exchange.getResponseHeaders().set("Allow", "POST");
        send(exchange, 405, "{}");
        return;
      }
      byte[] body = readCapped(exchange.getRequestBody());
      if (body == null) {
        send(exchange, 413, error(null, INVALID_REQUEST, "Request payload validation error"));
        return;
      }
      send(exchange, 200, handle(body));
    }
  }

  /**
   * Handles one JSON-RPC request body and returns the response body. Problems come back as JSON-RPC
   * errors ({@link #PARSE_ERROR}, {@link #INVALID_REQUEST}, {@link #METHOD_NOT_FOUND}, {@link
   * #INVALID_PARAMS}, or {@link #INTERNAL_ERROR} when the model throws), never as exceptions.
   */
  String handle(byte[] body) throws IOException {
    JsonNode request;
    try {
      request = JSON.readTree(body);
    } catch (IOException e) {
      return error(null, PARSE_ERROR, "Invalid JSON payload");
    }
    if (request == null || !request.isObject() || !"2.0".equals(request.path("jsonrpc").asText())) {
      return error(null, INVALID_REQUEST, "Request payload validation error");
    }
    JsonNode id = request.get("id");
    String method = request.path("method").asText("");
    if (!method.equals("SendMessage")) {
      return error(id, METHOD_NOT_FOUND, "Method not found");
    }
    JsonNode parts = request.path("params").path("message").path("parts");
    if (!parts.isArray() || parts.isEmpty()) {
      return error(id, INVALID_PARAMS, "Invalid parameters");
    }
    String text =
        StreamSupport.stream(parts.spliterator(), false)
            .map(p -> p.path("text").asText(""))
            .collect(Collectors.joining("\n"))
            .strip();
    if (text.isEmpty()) {
      return error(id, INVALID_PARAMS, "Invalid parameters");
    }
    String reply;
    try {
      reply = llm.apply(text);
    } catch (RuntimeException e) {
      return error(id, INTERNAL_ERROR, "Internal error");
    }
    var response = JSON.createObjectNode();
    response.put("jsonrpc", "2.0");
    response.set("id", id);
    var message = response.putObject("result").putObject("message");
    message.put("messageId", UUID.randomUUID().toString());
    message.put("role", "ROLE_AGENT");
    message.putArray("parts").addObject().put("text", reply);
    return JSON.writeValueAsString(response);
  }

  private static String error(JsonNode id, int code, String message) throws IOException {
    var response = JSON.createObjectNode();
    response.put("jsonrpc", "2.0");
    response.set("id", id);
    var error = response.putObject("error");
    error.put("code", code);
    error.put("message", message);
    return JSON.writeValueAsString(response);
  }

  /** Reads at most {@link #MAX_BODY_BYTES}; returns null if the body is longer. */
  private static byte[] readCapped(InputStream in) throws IOException {
    byte[] bytes = in.readNBytes(MAX_BODY_BYTES + 1);
    return bytes.length > MAX_BODY_BYTES ? null : bytes;
  }

  private static void send(HttpExchange exchange, int status, String json) throws IOException {
    byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
    exchange.getResponseHeaders().set("Content-Type", "application/json");
    exchange.sendResponseHeaders(status, bytes.length);
    exchange.getResponseBody().write(bytes);
  }

  /** The currency agent's own placeholder model, with a fixed demo rate. */
  static ScriptedLlm placeholder() {
    return ScriptedLlm.create()
        .when(
            p -> p.contains("EUR") && p.contains("JPY"),
            p -> "500 EUR is about 81,000 JPY at a reference rate of 162 JPY per EUR.")
        .otherwise("I can only convert currencies, for example: Convert 500 EUR to JPY.");
  }

  @Override
  public void close() {
    server.stop(0);
    workers.shutdownNow();
  }
}
