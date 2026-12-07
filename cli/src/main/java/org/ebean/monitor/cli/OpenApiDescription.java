package org.ebean.monitor.cli;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import io.avaje.json.JsonException;
import io.avaje.jsonb.Jsonb;
import io.avaje.jsonb.Types;

final class OpenApiDescription {

  private static final int MAX_SCHEMA_DEPTH = 8;

  private OpenApiDescription() {
  }

  static String render(String json, List<String> query) {
    final Object parsed;
    try {
      parsed = Jsonb.builder().build()
          .type(Types.mapOf(Object.class))
          .fromJson(json);
    } catch (JsonException e) {
      throw new CliException("Invalid OpenAPI document: unable to parse JSON.", e);
    }
    if (!(parsed instanceof Map<?, ?>)) {
      throw new CliException("Invalid OpenAPI document: expected a JSON object.");
    }

    var document = map(parsed);
    if (!(document.get("paths") instanceof Map<?, ?> pathsObject)) {
      throw new CliException("Invalid OpenAPI document: expected a paths object.");
    }
    var paths = map(pathsObject);
    var matches = new ArrayList<Operation>();
    var search = String.join(" ", query).strip().toLowerCase(Locale.ROOT);
    var terms = search.isEmpty() ? List.<String>of() : Arrays.asList(search.split("\\s+"));

    for (var pathEntry : paths.entrySet()) {
      var path = String.valueOf(pathEntry.getKey());
      for (var operationEntry : map(pathEntry.getValue()).entrySet()) {
        var method = String.valueOf(operationEntry.getKey()).toUpperCase(Locale.ROOT);
        var operation = map(operationEntry.getValue());
        if (isHttpMethod(method) && matches(operation, path, terms)) {
          matches.add(new Operation(method, path, operation));
        }
      }
    }

    if (matches.isEmpty()) {
      return terms.isEmpty()
          ? "No API operations are documented.\n"
          : "No API operations matched query: " + String.join(" ", query) + "\n";
    }
    if (terms.isEmpty()) {
      return matches.stream()
          .map(operation -> operationLine(operation) + "\n")
          .collect(Collectors.joining());
    }

    var output = new StringBuilder();
    var components = map(document.get("components"));
    var schemas = map(components.get("schemas"));
    var responseComponents = map(components.get("responses"));
    for (var operation : matches) {
      appendOperation(output, operation, schemas, responseComponents);
    }
    return output.toString();
  }

  private static boolean isHttpMethod(String method) {
    return switch (method) {
      case "GET", "PUT", "POST", "DELETE", "OPTIONS", "HEAD", "PATCH", "TRACE" -> true;
      default -> false;
    };
  }

  private static boolean matches(Map<String, Object> operation, String path, List<String> terms) {
    var searchable = new StringBuilder(path)
        .append(' ')
        .append(string(operation.get("operationId")))
        .append(' ')
        .append(string(operation.get("summary")))
        .append(' ')
        .append(string(operation.get("description")));
    for (var tag : list(operation.get("tags"))) {
      searchable.append(' ').append(tag);
    }
    var normalized = searchable.toString().toLowerCase(Locale.ROOT);
    return terms.isEmpty() || terms.stream().allMatch(normalized::contains);
  }

  private static String operationLine(Operation operation) {
    var summary = string(operation.values().get("summary"));
    var suffix = summary.isBlank() ? "" : " - " + summary;
    return operation.method() + " " + operation.path() + suffix;
  }

  private static void appendOperation(
      StringBuilder output,
      Operation operation,
      Map<String, Object> schemas,
      Map<String, Object> responseComponents) {
    var values = operation.values();
    output.append("## ").append(operationLine(operation)).append('\n');
    var operationId = string(values.get("operationId"));
    if (!operationId.isBlank()) {
      output.append("operationId: ").append(operationId).append('\n');
    }

    var responses = map(values.get("responses"));
    if (responses.isEmpty()) {
      output.append("\nNo responses are documented.\n\n");
      return;
    }
    for (var responseEntry : responses.entrySet()) {
      var responseCode = String.valueOf(responseEntry.getKey());
      var response = map(responseEntry.getValue());
      var reference = string(response.get("$ref"));
      if (!reference.isBlank()) {
        response = map(responseComponents.get(componentName(reference)));
        if (response.isEmpty()) {
          output.append("\nResponse ").append(responseCode)
              .append("\n  unresolved response reference: ").append(reference).append('\n');
          continue;
        }
      }

      output.append("\nResponse ").append(responseCode);
      var description = string(response.get("description"));
      if (!description.isBlank()) {
        output.append(" - ").append(description);
      }
      output.append('\n');
      var content = map(response.get("content"));
      if (content.isEmpty()) {
        output.append("  No response schema documented.\n");
      }
      for (var mediaEntry : content.entrySet()) {
        var mediaType = String.valueOf(mediaEntry.getKey());
        var schema = map(map(mediaEntry.getValue()).get("schema"));
        output.append("  ").append(mediaType).append(":\n");
        appendSchema(output, schema, schemas, "    ", new LinkedHashSet<>(), 0);
      }
    }
    output.append('\n');
  }

  private static void appendSchema(
      StringBuilder output,
      Map<String, Object> schema,
      Map<String, Object> schemas,
      String indent,
      Set<String> visited,
      int depth) {
    if (depth >= MAX_SCHEMA_DEPTH) {
      output.append(indent).append("(schema nesting limit reached)\n");
      return;
    }
    var reference = string(schema.get("$ref"));
    if (!reference.isBlank()) {
      var name = componentName(reference);
      if (!visited.add(name)) {
        output.append(indent).append("see ").append(name).append('\n');
        return;
      }
      var component = map(schemas.get(name));
      if (component.isEmpty()) {
        output.append(indent).append("unresolved schema reference: ").append(reference).append('\n');
        return;
      }
      output.append(indent).append(name).append(":\n");
      appendSchema(output, component, schemas, indent + "  ", visited, depth + 1);
      return;
    }

    var type = string(schema.get("type"));
    var format = string(schema.get("format"));
    if (!type.isBlank()) {
      output.append(indent).append(type);
      if (!format.isBlank()) {
        output.append(" (").append(format).append(')');
      }
      output.append('\n');
    }

    var properties = map(schema.get("properties"));
    for (var property : properties.entrySet()) {
      var propertySchema = map(property.getValue());
      output.append(indent).append("  ").append(property.getKey()).append(": ")
          .append(schemaType(propertySchema)).append('\n');
      appendSchemaDetails(output, propertySchema, schemas, indent + "    ", visited, depth + 1);
    }

    var items = map(schema.get("items"));
    if (!items.isEmpty()) {
      output.append(indent).append("  items:\n");
      appendSchema(output, items, schemas, indent + "    ", visited, depth + 1);
    }
  }

  private static void appendSchemaDetails(
      StringBuilder output,
      Map<String, Object> schema,
      Map<String, Object> schemas,
      String indent,
      Set<String> visited,
      int depth) {
    var items = map(schema.get("items"));
    if (!items.isEmpty()) {
      output.append(indent).append("items:\n");
      appendSchema(output, items, schemas, indent + "  ", visited, depth + 1);
    } else if (!string(schema.get("$ref")).isBlank()
        || !map(schema.get("properties")).isEmpty()) {
      appendSchema(output, schema, schemas, indent, visited, depth);
    }
  }

  private static String schemaType(Map<String, Object> schema) {
    var reference = string(schema.get("$ref"));
    if (!reference.isBlank()) {
      return componentName(reference);
    }
    var type = string(schema.get("type"));
    var format = string(schema.get("format"));
    if (type.equals("array")) {
      var itemType = schemaType(map(schema.get("items")));
      return itemType.isBlank() ? "array" : "array of " + itemType;
    }
    if (!type.isBlank() && !format.isBlank()) {
      return type + " (" + format + ")";
    }
    return type;
  }

  private static String componentName(String reference) {
    return reference.substring(reference.lastIndexOf('/') + 1);
  }

  private static Map<String, Object> map(Object value) {
    if (value instanceof Map<?, ?> values) {
      var result = new LinkedHashMap<String, Object>();
      values.forEach((key, entry) -> result.put(String.valueOf(key), entry));
      return result;
    }
    return Map.of();
  }

  private static List<?> list(Object value) {
    return value instanceof List<?> values ? values : List.of();
  }

  private static String string(Object value) {
    return value instanceof String text ? text : "";
  }

  private record Operation(String method, String path, Map<String, Object> values) {
  }
}
