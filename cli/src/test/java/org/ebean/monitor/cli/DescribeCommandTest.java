package org.ebean.monitor.cli;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicReference;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;

import static org.assertj.core.api.Assertions.assertThat;

class DescribeCommandTest {

  @Test
  @ResourceLock("user.home")
  void fetchesTheOpenApiDocumentAndDescribesMatchingOperations(@TempDir Path home) throws IOException {
    var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    var requestMethod = new AtomicReference<String>();
    var acceptHeader = new AtomicReference<String>();
    var authorization = new AtomicReference<String>();
    server.createContext("/api/openapi.json", exchange -> {
      try (exchange) {
        requestMethod.set(exchange.getRequestMethod());
        acceptHeader.set(exchange.getRequestHeaders().getFirst("Accept"));
        authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
        var body = """
            {
              "paths": {
                "/v1/apps/{app}": {
                  "get": {
                    "operationId": "getApp",
                    "summary": "Application details",
                    "responses": {
                      "200": {
                        "description": "Application",
                        "content": {
                          "application/json": {
                            "schema": { "$ref": "#/components/schemas/App" }
                          }
                        }
                      }
                    }
                  }
                }
              },
              "components": {
                "schemas": {
                  "App": {
                    "type": "object",
                    "properties": {
                      "name": { "type": "string" }
                    }
                  }
                }
              }
            }
            """;
        var bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, bytes.length);
        exchange.getResponseBody().write(bytes);
      }
    });
    server.start();
    var previousHome = System.getProperty("user.home");
    try {
      System.setProperty("user.home", home.toString());
      new TokenStore(home.resolve(".insight/token.json")).save(
          new TokenData("test-token", null, null, "Bearer", Instant.now().getEpochSecond() + 3600, 0));
      var output = new StringWriter();
      var error = new StringWriter();
      var commandLine = InsightCli.commandLine();
      commandLine.setOut(new PrintWriter(new BufferedWriter(output)));
      commandLine.setErr(new PrintWriter(error, true));

      var exitCode = commandLine.execute(
          "describe", "application", "--url", "http://127.0.0.1:" + server.getAddress().getPort());

      assertThat(exitCode).isZero();
      assertThat(error).hasToString("");
      assertThat(output.toString())
          .contains("GET /v1/apps/{app} - Application details")
          .contains("name: string");
      assertThat(requestMethod).hasValue("GET");
      assertThat(acceptHeader).hasValue("application/json");
      assertThat(authorization).hasValue("Bearer test-token");
    } finally {
      if (previousHome == null) {
        System.clearProperty("user.home");
      } else {
        System.setProperty("user.home", previousHome);
      }
      server.stop(0);
    }
  }

  @Test
  void reportsHttpErrorsWithoutStackTrace() throws IOException {
    var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext("/api/openapi.json", exchange -> {
      try (exchange) {
        var bytes = "Access denied".getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(401, bytes.length);
        exchange.getResponseBody().write(bytes);
      }
    });
    server.start();
    try {
      var error = new StringWriter();
      var commandLine = InsightCli.commandLine();
      commandLine.setErr(new PrintWriter(error, true));

      var exitCode = commandLine.execute("describe", "--url",
          "http://127.0.0.1:" + server.getAddress().getPort());

      assertThat(exitCode).isEqualTo(2);
      assertThat(error.toString()).contains("HTTP 401: Access denied").doesNotContain("Exception");
    } finally {
      server.stop(0);
    }
  }
}
