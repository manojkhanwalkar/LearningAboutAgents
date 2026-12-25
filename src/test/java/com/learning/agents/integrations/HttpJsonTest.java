package com.learning.agents.integrations;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import com.sun.net.httpserver.HttpServer;
import java.io.StringReader;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class HttpJsonTest {

  private HttpServer server;
  private ExecutorService executor;

  @AfterEach
  void stop() {
    if (server != null) {
      server.stop(0);
      executor.shutdownNow();
    }
  }

  /** A server whose body is one char over the cap and then never ends. */
  private URI endlessOversizedBody() throws Exception {
    server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    executor = Executors.newCachedThreadPool();
    server.setExecutor(executor);
    server.createContext(
        "/",
        exchange -> {
          exchange.sendResponseHeaders(200, 0);
          var out = exchange.getResponseBody();
          out.write("x".repeat(HttpJson.MAX_RESPONSE_CHARS + 1).getBytes(StandardCharsets.UTF_8));
          out.flush();
          try {
            Thread.sleep(30_000);
          } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
          }
          exchange.close();
        });
    server.start();
    return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/");
  }

  @Test
  void oversizedBodyIsRefusedWithoutReadingToTheEnd() throws Exception {
    URI uri = endlessOversizedBody();
    var http = new HttpJson(Duration.ofSeconds(2));
    assertTimeoutPreemptively(
        Duration.ofSeconds(10),
        () ->
            assertThrows(
                HttpJson.ResponseTooLargeException.class,
                () -> http.send("GET", uri, Map.of(), null, "application/json")));
  }

  @Test
  void readCappedAllowsExactlyTheCap() throws Exception {
    String atCap = "y".repeat(HttpJson.MAX_RESPONSE_CHARS);
    assertEquals(atCap, HttpJson.readCapped(new StringReader(atCap)));
    assertThrows(
        HttpJson.ResponseTooLargeException.class,
        () -> HttpJson.readCapped(new StringReader(atCap + "y")));
  }
}
