package org.ebean.monitor.web;

import io.avaje.http.client.HttpClient;
import io.avaje.inject.test.InjectTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.net.http.HttpResponse;

import static org.assertj.core.api.Assertions.assertThat;

@InjectTest
class OpenApiControllerTest {

  @Inject
  HttpClient httpClient;

  @Test
  void servesOpenApiYaml() {
    HttpResponse<String> response = httpClient.request()
        .path("api/openapi.yaml")
        .GET().asString();

    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(response.headers().firstValue("content-type")).hasValue("application/yaml");
    assertThat(response.body())
        .contains("title: ebean-insight v1 API")
        .contains("/v1/apps:");
  }

  @Test
  void servesOpenApiJson() {
    HttpResponse<String> response = httpClient.request()
        .path("api/openapi.json")
        .GET().asString();

    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(response.headers().firstValue("content-type")).hasValue("application/json");
    assertThat(response.body())
        .contains("\"title\"")
        .contains("\"/v1/apps\"");
  }
}
