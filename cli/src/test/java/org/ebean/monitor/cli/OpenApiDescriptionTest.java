package org.ebean.monitor.cli;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class OpenApiDescriptionTest {

  @Test
  void describesOperationsFromThePackagedOpenApiDocument() throws IOException {
    try (var input = getClass().getResourceAsStream("/openapi.json")) {
      assertThat(input).isNotNull();
      var json = new String(input.readAllBytes(), StandardCharsets.UTF_8);

      var result = OpenApiDescription.render(json, List.of("list", "applications"));

      assertThat(result)
          .contains("GET /v1/apps - List applications")
          .contains("App:");
    }
  }

  @Test
  void searchesOperationsAndExpandsResponseAndSchemaReferences() {
    var json = """
        {
          "paths": {
            "/v1/apps/{app}": {
              "get": {
                "operationId": "getApp",
                "summary": "Application details",
                "tags": ["apps"],
                "responses": {
                  "200": {
                    "description": "Application",
                    "content": {
                      "application/json": {
                        "schema": { "$ref": "#/components/schemas/App" }
                      }
                    }
                  },
                  "400": { "$ref": "#/components/responses/BadRequest" }
                }
              }
            },
            "/v1/envs": {
              "get": {
                "operationId": "listEnvs",
                "summary": "List environments",
                "responses": {}
              }
            }
          },
          "components": {
            "responses": {
              "BadRequest": {
                "description": "Invalid request"
              }
            },
            "schemas": {
              "App": {
                "type": "object",
                "properties": {
                  "name": { "type": "string" },
                  "envs": {
                    "type": "array",
                    "items": { "$ref": "#/components/schemas/Env" }
                  }
                }
              },
              "Env": {
                "type": "object",
                "properties": {
                  "name": { "type": "string" }
                }
              }
            }
          }
        }
        """;

    var result = OpenApiDescription.render(json, List.of("apps", "details"));

    assertThat(result)
        .contains("GET /v1/apps/{app} - Application details")
        .contains("getApp")
        .contains("Response 400 - Invalid request")
        .contains("App:")
        .contains("envs: array of Env")
        .contains("Env:")
        .contains("name: string")
        .doesNotContain("listEnvs");
  }

  @Test
  void listsOperationsWhenQueryIsEmptyAndReportsNoMatches() {
    var json = """
        {
          "paths": {
            "/v1/apps": {
              "get": {
                "operationId": "listApps",
                "summary": "List applications",
                "responses": {}
              }
            }
          }
        }
        """;

    assertThat(OpenApiDescription.render(json, List.of()))
        .isEqualTo("GET /v1/apps - List applications\n");
    assertThat(OpenApiDescription.render(json, List.of("not-found")))
        .isEqualTo("No API operations matched query: not-found\n");
  }
}
