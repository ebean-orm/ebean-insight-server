package org.ebean.monitor.web;

import io.avaje.http.api.Controller;
import io.avaje.http.api.Get;
import io.avaje.http.api.Path;
import io.avaje.jex.http.Context;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;

@Controller
@Path("/api")
final class OpenApiController {

  @Get("/openapi.yaml")
  void yaml(Context context) {
    sendResource("openapi.yaml", "application/yaml", context);
  }

  @Get("/openapi.json")
  void json(Context context) {
    sendResource("openapi.json", "application/json", context);
  }

  private void sendResource(String resource, String contentType, Context context) {
    try (InputStream input = getClass().getResourceAsStream("/" + resource)) {
      if (input == null) {
        context.status(500);
        context.contentType("text/plain");
        context.write("OpenAPI resource not found: " + resource);
        return;
      }
      context.status(200);
      context.contentType(contentType);
      context.write(new String(input.readAllBytes(), StandardCharsets.UTF_8));
    } catch (IOException e) {
      throw new UncheckedIOException("Unable to read OpenAPI resource: " + resource, e);
    }
  }
}
