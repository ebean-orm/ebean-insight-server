package org.ebean.monitor.cli;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;

import io.avaje.http.client.HttpException;
import picocli.CommandLine.Command;
import picocli.CommandLine.Mixin;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.Spec;

@Command(
    name = "describe",
    mixinStandardHelpOptions = true,
    description = "Find API operations and show their response schemas.",
    footerHeading = "%nExamples:%n",
    footer = {
        "  insight describe",
        "  insight describe query timeseries",
        "  insight describe --url http://localhost:8091 missing-plans"
    })
final class DescribeCommand implements Callable<Integer> {

  @Mixin
  private ConnectionOptions conn = new ConnectionOptions();

  @Parameters(
      index = "0",
      arity = "0..*",
      paramLabel = "QUERY",
      description = "Words to match against operation names, paths, tags and summaries.")
  private List<String> query = new ArrayList<>();

  @Spec
  private CommandSpec spec;

  @Override
  public Integer call() {
    try (Insight insight = Insight.open(conn)) {
      var response = insight.getOpenApiJson();
      if (response.statusCode() < 200 || response.statusCode() >= 300) {
        var body = response.body();
        var message = body == null || body.isBlank() ? "request failed" : body.strip();
        throw new CliException("HTTP " + response.statusCode() + ": " + message);
      }
      var description = OpenApiDescription.render(response.body(), query);
      var out = spec.commandLine().getOut();
      out.print(description);
      out.flush();
    } catch (HttpException e) {
      if (e.statusCode() == 499 && e.getCause() != null) {
        throw new CliException("Unable to retrieve OpenAPI document from the Insight server: "
            + HttpErrors.describe(e), e);
      }
      var body = e.bodyAsString();
      var message = body == null || body.isBlank() ? "request failed" : body.strip();
      throw new CliException("HTTP " + e.statusCode() + ": " + message, e);
    }
    return 0;
  }
}
