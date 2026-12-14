package org.ebean.monitor.v1.web;

import io.avaje.http.client.HttpClient;
import io.avaje.inject.test.InjectTest;
import io.avaje.jsonb.Jsonb;
import io.ebean.Database;
import jakarta.inject.Inject;
import org.ebean.monitor.domain.query.QDGaugeEntry;
import org.ebean.monitor.domain.query.QDTimedEntry;
import org.ebean.monitor.domain.DApp;
import org.ebean.monitor.rollup.Rollup;
import org.ebean.monitor.rollup.RollupM10;
import org.ebean.monitor.rollup.RollupM60;
import org.ebean.monitor.v1.MetricsApi;
import org.ebean.monitor.v1.model.MetricTimeBucket;
import org.ebean.monitor.v1.model.MetricTimeseriesTop;
import org.ebean.monitor.v1.model.MetricTimeseriesTopSeries;
import org.ebean.monitor.v1.model.TopGroup;
import org.ebean.monitor.v1.web.V1QueryService.MetricSeriesTableRow;
import org.ebean.monitor.v1.web.V1QueryService.HttpServerMetricGroup;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;

import java.net.http.HttpResponse;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Exercises {@code /v1/apps/{app}/metrics/top/timeseries}: top-N label ranking,
 * dense per-bucket zero-fill, and the synthetic "Other" remainder series (which
 * also picks up metrics with no {@code label} tag).
 *
 * <p>Ordered: the orderBy=value rejection is only reachable once the app
 * exists (an unknown app short-circuits before parameter validation, matching
 * the existing {@code topAppMetrics} convention), so the seeding test runs first.
 */
@InjectTest
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class TopTimeseriesQueryTest {

  private static final String APP = "tsapp";
  private static final String ENV = "tsenv";

  @Inject
  HttpClient httpClient;

  @Inject
  Database database;

  @Inject
  V1QueryService queryService;

  private final Instant eventMinute = Instant.now().truncatedTo(ChronoUnit.MINUTES);
  private final Instant prevMinute = eventMinute.minus(1, ChronoUnit.MINUTES);

  @Test
  @Order(1)
  void topSeriesWithOtherRemainder() {
    seedMinute(prevMinute, """
      {"name": "ebean.query", "tags": "kind:orm,label:X,type:Foo", "count": 1, "total": 1000, "mean": 1000, "max": 1000, "hash": "tstshash0000000000000000000000X", "loc": "x.java:1", "sql": "select x"},
      {"name": "ebean.query", "tags": "kind:orm,label:Y,type:Foo", "count": 1, "total": 800, "mean": 800, "max": 800, "hash": "tstshash0000000000000000000000Y", "loc": "x.java:2", "sql": "select y"},
      {"name": "ebean.query", "tags": "kind:orm,label:Z,type:Foo", "count": 1, "total": 100, "mean": 100, "max": 100, "hash": "tstshash0000000000000000000000Z", "loc": "x.java:3", "sql": "select z"},
      {"name": "ebean.query", "tags": "kind:orm,label:W,type:Foo", "count": 1, "total": 50, "mean": 50, "max": 50, "hash": "tstshash0000000000000000000000W", "loc": "x.java:4", "sql": "select w"}
      """);
    seedMinute(eventMinute, """
      {"name": "ebean.query", "tags": "kind:orm,label:X,type:Foo", "count": 1, "total": 1200, "mean": 1200, "max": 1200, "hash": "tstshash0000000000000000000000X", "loc": "x.java:1", "sql": "select x"},
      {"name": "ebean.query", "tags": "kind:orm,label:Y,type:Foo", "count": 1, "total": 900, "mean": 900, "max": 900, "hash": "tstshash0000000000000000000000Y", "loc": "x.java:2", "sql": "select y"},
      {"name": "ebean.query", "tags": "kind:orm,type:Foo", "count": 1, "total": 40, "mean": 40, "max": 40, "hash": "tstshash0000000000000000000000N", "loc": "x.java:5", "sql": "select n"}
      """);
    awaitTimedEntries(APP, "ebean.query", 7);
    new Rollup(database, prevMinute).rollup();
    new Rollup(database, eventMinute).rollup();

    final MetricsApi metrics = httpClient.create(MetricsApi.class);

    final MetricTimeseriesTop result =
      metrics.topAppMetricsTimeseries(APP, null, null, null, "total", null, null, 2, null, ENV);

    assertThat(result.app()).isEqualTo(APP);
    assertThat(result.bucketMinutes()).isEqualTo(1L);
    assertThat(result.series()).extracting(MetricTimeseriesTopSeries::group)
      .containsExactly("X", "Y", "Other");

    final MetricTimeseriesTopSeries seriesX = result.series().get(0);
    assertThat(seriesX.other()).isFalse();
    assertThat(seriesX.hashCount()).isEqualTo(1L);
    assertThat(seriesX.totalMicros()).isEqualTo(2200L);
    assertThat(bucketTotal(seriesX, prevMinute)).isEqualTo(1000L);
    assertThat(bucketTotal(seriesX, eventMinute)).isEqualTo(1200L);

    final MetricTimeseriesTopSeries seriesY = result.series().get(1);
    assertThat(seriesY.other()).isFalse();
    assertThat(seriesY.hashCount()).isEqualTo(1L);
    assertThat(seriesY.totalMicros()).isEqualTo(1700L);
    assertThat(bucketTotal(seriesY, prevMinute)).isEqualTo(800L);
    assertThat(bucketTotal(seriesY, eventMinute)).isEqualTo(900L);

    // Other = Z + W (prevMinute only) + N (no label tag, eventMinute only).
    final MetricTimeseriesTopSeries other = result.series().get(2);
    assertThat(other.other()).isTrue();
    assertThat(other.hashCount()).isEqualTo(3L);
    assertThat(other.totalMicros()).isEqualTo(190L);
    assertThat(bucketTotal(other, prevMinute)).isEqualTo(150L);
    assertThat(bucketTotal(other, eventMinute)).isEqualTo(40L);

    final var historical = queryService.getTopAppMetricsTimeseries(APP, "ebean.query", null, null,
      "total", 2, null, ENV, prevMinute.minusSeconds(60), prevMinute);
    assertThat(historical.series()).filteredOn(MetricTimeseriesTopSeries::other)
      .extracting(MetricTimeseriesTopSeries::hashCount).containsExactly(2L);

    // Dense zero-fill: a bucket outside the seeded minutes is present with zero total for every series.
    final Instant farBucket = eventMinute.minus(30, ChronoUnit.MINUTES);
    assertThat(bucketTotal(seriesX, farBucket)).isEqualTo(0L);
    assertThat(bucketTotal(other, farBucket)).isEqualTo(0L);
  }

  @Test
  void dashboardRatesUseTheWholeRollupForAOneSecondSelection() {
    final String app = "rate-" + System.nanoTime();
    seedMinute(app, ENV, eventMinute, """
      {"name":"ebean.query","tags":"kind:orm,label:X","count":60,"total":420000,"mean":7000,"max":7000,"hash":"ratehash000000000000000000000001"}
      """);
    awaitTimedEntries(app, "ebean.query", 1);
    new Rollup(database, eventMinute).rollup();
    final String params = "?app=" + app + "&env=" + ENV + "&from=" + eventMinute.minusSeconds(1) + "&to=" + eventMinute;
    final var dashboard = httpClient.request().path("ux/top/data" + params).GET().asString();
    assertThat(dashboard.body()).contains("\"queryRate\":\"1.00\"", "\"rate\":\"1.00\"", "\"avgMs\":\"7\"");
    final var table = httpClient.request().path("ux/top/table" + params).GET().asString();
    assertThat(table.body()).contains("\"elapsedSeconds\":60");
  }

  @Test
  @Order(2)
  void orderByValue_isRejected() {
    final MetricsApi metrics = httpClient.create(MetricsApi.class);
    assertThatThrownBy(() ->
      metrics.topAppMetricsTimeseries(APP, null, null, null, "value", null, null, null, null, null))
      .hasMessageContaining("400");
  }

  @Test
  @Order(3)
  void unknownApp_returnsEmptySeries() {
    final MetricsApi metrics = httpClient.create(MetricsApi.class);
    final MetricTimeseriesTop result =
      metrics.topAppMetricsTimeseries("no-such-app", null, null, null, null, null, null, null, null, null);
    assertThat(result.series()).isEmpty();
  }

  @Test
  @Order(4)
  void dmlFamily_usesLabelSeries() {
    seedMinute(eventMinute, """
      {"name": "ebean.dml", "tags": "label:Customer.insert", "count": 3, "total": 900, "mean": 300, "max": 400, "hash": "dmlhash000000000000000000000001", "loc": "x.java:6"},
      {"name": "ebean.dml", "tags": "label:Order.update", "count": 2, "total": 500, "mean": 250, "max": 300, "hash": "dmlhash000000000000000000000002", "loc": "x.java:7"}
      """);
    awaitTimedEntries(APP, "ebean.dml", 2);
    new Rollup(database, eventMinute).rollup();

    final MetricsApi metrics = httpClient.create(MetricsApi.class);
    final MetricTimeseriesTop result = metrics.topAppMetricsTimeseries(
      APP, "ebean.dml", null, null, "total", null, null, 10, null, ENV);

    assertThat(result.series()).extracting(MetricTimeseriesTopSeries::group)
      .contains("Customer.insert", "Order.update");
    assertThat(result.series()).allSatisfy(series ->
      assertThat(series.other()).isFalse());

    final HttpResponse<String> tableResponse = httpClient.request()
      .path("ux/top/table?app=" + APP + "&env=" + ENV + "&range=1h&family=dml")
      .GET()
      .asString();
    assertThat(tableResponse.statusCode()).isEqualTo(200);
    assertThat(tableResponse.body())
      .contains("\"label\":\"Customer.insert\"")
      .contains("\"label\":\"Order.update\"");
  }

  @Test
  @Order(5)
  void appComponentFamily_usesLabelSeries() {
    seedMinute(eventMinute, """
      {"name": "app.component", "tags": "label:OrderService.placeOrder", "count": 4, "total": 1200, "mean": 300, "max": 450, "hash": "componenthash00000000000000000001", "loc": "x.java:8"},
      {"name": "app.component", "tags": "label:BillingClient.charge", "count": 2, "total": 900, "mean": 450, "max": 600, "hash": "componenthash00000000000000000002", "loc": "x.java:9"}
      """);
    awaitTimedEntries(APP, "app.component", 2);
    new Rollup(database, eventMinute).rollup();

    final MetricsApi metrics = httpClient.create(MetricsApi.class);
    final MetricTimeseriesTop result = metrics.topAppMetricsTimeseries(
      APP, "app.component", null, null, "total", null, null, 10, null, ENV);

    assertThat(result.series()).extracting(MetricTimeseriesTopSeries::group)
      .contains("OrderService.placeOrder", "BillingClient.charge");
    assertThat(result.series()).allSatisfy(series ->
      assertThat(series.other()).isFalse());
  }

  @Test
  void sixtyDaySeriesTableIncludesHourlyDataFromTheLastPartialDay() {
    final String app = APP + "-hourly-table-" + System.nanoTime();
    final Instant noon = eventMinute.minus(1, ChronoUnit.DAYS).truncatedTo(ChronoUnit.DAYS).plus(12, ChronoUnit.HOURS);
    final Instant minute = noon.minus(1, ChronoUnit.MINUTES);
    seedMinute(app, ENV, minute, """
      {"name":"ebean.query","tags":"label:X","count":1,"total":30000,"mean":30000,"max":30000,"hash":"hourlytablehash00000000000000001"}
      """);
    awaitTimedEntries(app, "ebean.query", 1);
    new Rollup(database, minute).rollup();
    new RollupM10(noon).run();
    new RollupM60(noon).run();
    final Instant from = noon.minus(60, ChronoUnit.DAYS);
    final var page = queryService.getMetricSeriesTable(app, "ebean.query", ENV, from, noon, null, "total", true, 0, 10);
    assertThat(page.rows()).extracting(MetricSeriesTableRow::totalMicros).containsExactly(30_000L);
  }

  @Test
  void hashPageUsesMinuteRowsWithinTheSelectedWindow() {
    final String app = APP + "-hash-page-" + System.nanoTime();
    final Instant to = eventMinute.truncatedTo(ChronoUnit.HOURS).minus(1, ChronoUnit.HOURS).plus(7, ChronoUnit.MINUTES);
    final Instant from = to.minus(4, ChronoUnit.HOURS);
    final String metric = """
      {"name":"ebean.query","tags":"label:Order.find","hash":"detailHash","count":1,"total":%d,"mean":%d,"max":%d}
      """;
    seedMinute(app, ENV, from, metric.formatted(9000, 9000, 9000));
    seedMinute(app, ENV, to, metric.formatted(750, 750, 750));
    seedMinute(app, ENV, to.plusSeconds(60), metric.formatted(6000, 6000, 6000));
    awaitTimedEntries(app, "ebean.query", 3);
    for (Instant minute : List.of(from, to, to.plusSeconds(60))) {
      new Rollup(database, minute).rollup();
    }

    final String path = "ux/query-hash?app=" + app + "&env=" + ENV + "&hash=detailHash";
    final var historical = httpClient.request().path(path + "&from=" + from + "&to=" + to).GET().asString();
    assertThat(historical.statusCode()).isEqualTo(200);
    assertThat(historical.body()).contains("<small>Count</small><p>1</p>", "<small>Total</small><p>0.75 ms</p>",
      "<small>Mean</small><p>0.75 ms</p>", "<small>Max</small><p>0.75 ms</p>");

    final var preset = httpClient.request().path(path + "&range=4h").GET().asString();
    assertThat(preset.statusCode()).isEqualTo(200);
    assertThat(preset.body()).contains("<small>Count</small><p>2</p>", "<small>Total</small><p>6.75 ms</p>",
      "<small>Mean</small><p>3.375 ms</p>", "<small>Max</small><p>6 ms</p>");
  }

  @Test
  void metricDetailIncludesHashBreakdownAndFamilyBeforeTheTenMinuteRollup() {
    final String app = APP + "-detail-" + System.nanoTime();
    final Instant to = eventMinute.truncatedTo(ChronoUnit.HOURS).minus(1, ChronoUnit.HOURS).plus(7, ChronoUnit.MINUTES);
    seedMinute(app, ENV, to, """
      {"name":"ebean.query","tags":"label:Order.find","hash":"detailRoot","count":1,"total":9000,"mean":9000,"max":9000},
      {"name":"ebean.query","tags":"label:Order.find.items","hash":"detailItems","sql":"select 1","count":2,"total":1500,"mean":750,"max":750}
      """);
    awaitTimedEntries(app, "ebean.query", 2);
    new Rollup(database, to).rollup();
    for (String range : List.of("range=4h", "from=" + to.minus(4, ChronoUnit.HOURS) + "&to=" + to)) {
      final var response = httpClient.request()
        .path("ux/metric-detail/data?app=" + app + "&env=" + ENV + "&label=Order.find.items&tz=utc&" + range)
        .GET().asString();
      assertThat(response.statusCode()).isEqualTo(200);
      final var detail = Jsonb.builder().build().type(Object.class).map().fromJson(response.body());
      assertThat(detail.get("hasData")).isEqualTo(true);
      final var datasets = (List<?>) ((Map<?, ?>) detail.get("total")).get("datasets");
      assertThat(datasets).extracting(d -> (String) ((Map<?, ?>) d).get("label")).containsExactly("detailItems");
      assertThat((List<?>) detail.get("hashBreakdown")).singleElement().satisfies(row -> {
        assertThat(((Map<?, ?>) row).get("hash")).isEqualTo("detailItems");
        assertThat(((Map<?, ?>) row).get("totalMs")).isEqualTo("1.5");
        assertThat(((Map<?, ?>) row).get("meanMs")).isEqualTo("0.75");
        assertThat((String) ((Map<?, ?>) row).get("hashUrl")).endsWith("&tz=utc");
      });
      assertThat((List<?>) detail.get("family")).extracting(row -> (String) ((Map<?, ?>) row).get("label"))
        .containsExactly("Order.find", "Order.find.items");
    }
  }

  @Test
  void dashboardRankingsIncludeMinutesBeforeTheNextTenMinuteRollup() {
    final String app = APP + "-rank-" + System.nanoTime();
    final Instant to = eventMinute.truncatedTo(ChronoUnit.HOURS).minus(1, ChronoUnit.HOURS).plus(7, ChronoUnit.MINUTES);
    final Instant from = to.minus(4, ChronoUnit.HOURS);
    seedMinute(app, ENV, to, """
      {"name":"ebean.query","tags":"label:A","hash":"rankqueryA","count":4,"total":12000,"mean":3000,"max":3000},
      {"name":"ebean.query","tags":"label:B","hash":"rankqueryB","count":1,"total":8000,"mean":8000,"max":8000},
      {"name":"web.server.request","tags":"method:GET,route:/a,status:200","hash":"rankrouteA","count":4,"total":12000,"mean":3000,"max":3000},
      {"name":"web.server.request","tags":"method:GET,route:/b,status:200","hash":"rankrouteB","count":1,"total":8000,"mean":8000,"max":8000}
      """);
    awaitTimedEntries(app, "ebean.query", 2);
    awaitTimedEntries(app, "web.server.request", 2);
    new Rollup(database, to).rollup();
    final var fixture = database.find(DApp.class).where().eq("name", app).findOne();
    fixture.setHttpServerDashboardEnabled(true);
    database.save(fixture);

    for (String range : List.of("range=4h", "from=" + from + "&to=" + to)) {
      final var response = httpClient.request().path("ux/top/data?app=" + app + "&env=" + ENV + "&" + range)
        .GET().asString();
      assertThat(response.statusCode()).isEqualTo(200);
      final var charts = Jsonb.builder().build().type(Object.class).map().fromJson(response.body());
      assertThat(((Map<?, ?>) charts.get("topByTime")).get("labels")).isEqualTo(List.of("A", "B"));
      assertThat(((Map<?, ?>) charts.get("topByMean")).get("labels")).isEqualTo(List.of("B", "A"));
      assertThat(((Map<?, ?>) charts.get("httpRouteTopByTime")).get("labels")).isEqualTo(List.of("GET /a", "GET /b"));
      assertThat(((Map<?, ?>) charts.get("httpRouteTopByMean")).get("labels")).isEqualTo(List.of("GET /b", "GET /a"));
    }
    assertThat(queryService.topAppMetrics(app, "label", "ebean.query", null, null, null, "total",
      10, null, ENV, from, to)).isEmpty();
  }

  @Test
  @Order(6)
  void seriesTableIncludesAllLabelsAndSupportsSearchAndPagination() {
    final String tableApp = APP + "-table-" + System.nanoTime();
    final Instant tableEventMinute = Instant.now().truncatedTo(ChronoUnit.MINUTES);
    final Instant tablePrevMinute = tableEventMinute.minus(1, ChronoUnit.MINUTES);
    seedMinute(tableApp, ENV, tablePrevMinute, """
      {"name": "ebean.query", "tags": "label:X", "count": 1, "total": 1000, "mean": 1000, "max": 1000, "hash": "tableserieshash00000000000000000001"},
      {"name": "ebean.query", "tags": "label:Y", "count": 1, "total": 800, "mean": 800, "max": 800, "hash": "tableserieshash00000000000000000002"},
      {"name": "ebean.query", "tags": "label:Z", "count": 1, "total": 100, "mean": 100, "max": 100, "hash": "tableserieshash00000000000000000003"},
      {"name": "ebean.query", "tags": "label:W", "count": 1, "total": 50, "mean": 50, "max": 50, "hash": "tableserieshash00000000000000000004"},
      {"name": "app.component", "tags": "label:OrderService.placeOrder", "count": 1, "total": 600, "mean": 600, "max": 600, "hash": "tablecomponentshash000000000000000001"},
      {"name": "app.component", "tags": "label:BillingClient.charge", "count": 1, "total": 300, "mean": 300, "max": 300, "hash": "tablecomponentshash000000000000000002"}
      """);
    seedMinute(tableApp, ENV, tableEventMinute, """
      {"name": "ebean.query", "tags": "label:X", "count": 1, "total": 1200, "mean": 1200, "max": 1200, "hash": "tableserieshash00000000000000000001"},
      {"name": "ebean.query", "tags": "label:Y", "count": 1, "total": 900, "mean": 900, "max": 900, "hash": "tableserieshash00000000000000000002"},
      {"name": "ebean.query", "tags": "", "count": 1, "total": 40, "mean": 40, "max": 40, "hash": "tableserieshash00000000000000000005"},
      {"name": "app.component", "tags": "label:OrderService.placeOrder", "count": 1, "total": 500, "mean": 500, "max": 500, "hash": "tablecomponentshash000000000000000001"},
      {"name": "app.component", "tags": "label:BillingClient.charge", "count": 1, "total": 400, "mean": 400, "max": 400, "hash": "tablecomponentshash000000000000000002"}
      """);
    awaitTimedEntries(tableApp, "ebean.query", 7);
    awaitTimedEntries(tableApp, "app.component", 4);
    new Rollup(database, tablePrevMinute).rollup();
    new Rollup(database, tableEventMinute).rollup();
    final Instant from = tablePrevMinute.minus(1, ChronoUnit.MINUTES);
    final Instant to = tableEventMinute.plus(1, ChronoUnit.MINUTES);

    final var firstPage = queryService.getMetricSeriesTable(
      tableApp, "ebean.query", ENV, from, to, null, "total", true, 0, 2);

    assertThat(firstPage.totalRows()).isEqualTo(5L);
    assertThat(firstPage.rows()).extracting(MetricSeriesTableRow::label)
      .containsExactly("X", "Y");
    assertThat(firstPage.maxTotalMicros()).isEqualTo(2200L);
    assertThat(firstPage.maxCount()).isEqualTo(2L);

    final var countSorted = queryService.getMetricSeriesTable(
      tableApp, "ebean.query", ENV, from, to, null, "count", true, 0, 2);
    assertThat(countSorted.rows()).extracting(MetricSeriesTableRow::label)
      .containsExactly("X", "Y");

    final var fourHourPage = queryService.getMetricSeriesTable(
      tableApp, "ebean.query", 240L, ENV, null, "total", true, 0, 50);
    assertThat(fourHourPage.totalRows()).isEqualTo(5L);
    assertThat(fourHourPage.maxTotalMicros()).isEqualTo(2200L);

    final var lastPage = queryService.getMetricSeriesTable(
      tableApp, "ebean.query", ENV, from, to, null, "total", true, 2, 2);
    assertThat(lastPage.rows()).extracting(MetricSeriesTableRow::label)
      .containsExactly((String) null);

    final var search = queryService.getMetricSeriesTable(
      tableApp, "ebean.query", ENV, from, to, "z", "total", true, 0, 2);
    assertThat(search.totalRows()).isEqualTo(1L);
    assertThat(search.rows()).extracting(MetricSeriesTableRow::label)
      .containsExactly("Z");

    final HttpResponse<String> response = httpClient.request()
      .path("ux/top/table?app=" + tableApp + "&env=" + ENV
        + "&range=1h&family=query&search=z&sort=total&direction=desc&page=0")
      .GET()
      .asString();
    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(response.body())
      .contains("\"totalRows\":1")
      .contains("\"label\":\"Z\"")
      .contains("\"detailUrl\":\"/ux/metric-detail?");

    final HttpResponse<String> componentResponse = httpClient.request()
      .path("ux/top/table?app=" + tableApp + "&env=" + ENV
        + "&range=1h&family=app-component&sort=total&direction=desc&page=0")
      .GET()
      .asString();
    assertThat(componentResponse.statusCode()).isEqualTo(200);
    assertThat(componentResponse.body())
      .contains("\"label\":\"OrderService.placeOrder\"")
      .contains("\"label\":\"BillingClient.charge\"");
  }

  @Test
  @Order(7)
  void httpServerGroupsByRouteStatusAndStatusClass() {
    seedMinute(eventMinute, """
      {"name": "web.server.request", "tags": "method:GET,route:/orders,status:200", "count": 4, "total": 12000, "mean": 3000, "max": 5000, "hash": "httpservermetric000000000000000001"},
      {"name": "web.server.request", "tags": "method:GET,route:/orders,status:503", "count": 2, "total": 12000, "mean": 6000, "max": 9000, "hash": "httpservermetric000000000000000002"},
      {"name": "web.server.request", "tags": "method:POST,route:/orders,status:201", "count": 3, "total": 6000, "mean": 2000, "max": 3000, "hash": "httpservermetric000000000000000003"},
      {"name": "web.server.request", "tags": "method:GET,route:/customers,status:500", "count": 1, "total": 8000, "mean": 8000, "max": 8000, "hash": "httpservermetric000000000000000004"},
      {"name": "web.server.request", "tags": "method:POST,route:/login,status:401", "count": 1, "total": 4000, "mean": 4000, "max": 4000, "hash": "httpservermetric000000000000000005"}
      """);
    awaitTimedEntries(APP, "web.server.request", 5);
    new Rollup(database, eventMinute).rollup();

    final MetricTimeseriesTop routes = queryService.getHttpServerMetricsTimeseries(
      APP, HttpServerMetricGroup.ROUTE, 10L, 10, ENV);
    assertThat(routes.series()).extracting(MetricTimeseriesTopSeries::group)
      .containsExactlyInAnyOrder("GET /orders", "POST /orders", "GET /customers", "POST /login");
    assertThat(bucketCount(routes, "GET /orders", eventMinute)).isEqualTo(6L);

    final var routesByTime = queryService.topHttpServerRouteMetrics(APP, "total", 10L, 10, ENV);
    assertThat(routesByTime).extracting(TopGroup::group)
      .startsWith("GET /orders");
    final var routesByMean = queryService.topHttpServerRouteMetrics(APP, "mean", 10L, 10, ENV);
    assertThat(routesByMean).extracting(TopGroup::group)
      .startsWith("GET /customers");
    assertThat(routesByMean.getFirst().meanMicros()).isEqualTo(8_000L);
    assertThat(queryService.topHttpServerRouteMetrics(APP, "mean", 10, ENV,
      eventMinute.minusSeconds(1), eventMinute.plusSeconds(60)))
      .extracting(TopGroup::group)
      .startsWith("GET /customers");

    final MetricTimeseriesTop statuses = queryService.getHttpServerMetricsTimeseries(
      APP, HttpServerMetricGroup.STATUS, 10L, 10, ENV);
    assertThat(statuses.series()).extracting(MetricTimeseriesTopSeries::group)
      .containsExactlyInAnyOrder("200", "201", "401", "500", "503");
    assertThat(bucketCount(statuses, "503", eventMinute)).isEqualTo(2L);

    final MetricTimeseriesTop statusClasses = queryService.getHttpServerMetricsTimeseries(
      APP, HttpServerMetricGroup.STATUS_CLASS, 10L, 10, ENV);
    assertThat(bucketCount(statusClasses, "2xx", eventMinute)).isEqualTo(7L);
    assertThat(bucketCount(statusClasses, "4xx", eventMinute)).isEqualTo(1L);
    assertThat(bucketCount(statusClasses, "5xx", eventMinute)).isEqualTo(3L);

    final MetricTimeseriesTop errorsByRoute = queryService.getHttpServerMetricsTimeseries(
      APP, HttpServerMetricGroup.ERROR_ROUTE_STATUS, 10L, 10, ENV);
    assertThat(errorsByRoute.series()).extracting(MetricTimeseriesTopSeries::group)
      .containsExactlyInAnyOrder("503 GET /orders", "500 GET /customers", "401 POST /login");
    assertThat(bucketCount(errorsByRoute, "401 POST /login", eventMinute)).isEqualTo(1L);

    final DApp app = database.find(DApp.class).where().eq("name", APP).findOne();
    assertThat(app).isNotNull();
    app.setHttpServerDashboardEnabled(true);
    database.save(app);
    final HttpResponse<String> dashboard = httpClient.request()
      .path("ux/top/data?app=" + APP + "&env=" + ENV + "&range=1h")
      .GET()
      .asString();
    assertThat(dashboard.statusCode()).isEqualTo(200);
    assertThat(dashboard.body())
      .contains("\"httpServerDashboard\":true")
      .contains("\"showHttpRouteTopRankings\":true")
      .contains("\"httpRouteGroups\"")
      .contains("\"GET /orders\"")
      .contains("\"httpErrorRouteGroups\"")
      .contains("\"503 GET /orders\"")
      .contains("\"http2xx\"")
      .contains("\"http4xx\"")
      .contains("\"http5xx\"")
      .contains("\"label\":\"2xx\"")
      .contains("\"label\":\"4xx\"")
      .contains("\"label\":\"5xx\"")
      .contains("\"httpServer5xxRate\":\"0.00\"")
      .contains("\"httpServer5xxPercent\":\"27.27");

    final var partial = httpClient.request()
      .path("ux/top/data?app=" + APP + "&env=" + ENV + "&from=" + eventMinute.minusSeconds(1)
        + "&to=" + eventMinute.plusSeconds(1)).GET().asString();
    assertThat(partial.statusCode()).isEqualTo(200);
    final var charts = Jsonb.builder().build().type(Object.class).map().fromJson(partial.body());
    for (String name : List.of("httpRouteCount", "http2xx", "http4xx", "http5xx", "httpErrorsByRoute")) {
      final var coverage = (List<?>) ((Map<?, ?>) charts.get(name)).get("coveredMinutes");
      assertThat(coverage).as(name).extracting(n -> ((Number) n).longValue()).containsExactly(1L, 0L);
    }

    final HttpResponse<String> page = httpClient.request()
      .path("ux/top?app=" + APP + "&env=" + ENV + "&range=1h")
      .GET()
      .asString();
    assertThat(page.statusCode()).isEqualTo(200);
    assertThat(page.body())
      .contains("HTTP time by route")
      .contains("Top HTTP route by time")
      .contains("Top HTTP route by mean")
      .contains("HTTP 5xx")
      .contains("HTTP 4xx")
      .contains("HTTP 2xx")
      .contains("HTTP 4xx / 5xx by route")
      .contains("data-label-state=\"httpErrorRouteLabels\"")
      .contains("5xx: 0.00 req/s")
      .doesNotContain("responses/s");
    assertThat(page.body().indexOf("data-chart-id=\"http-5xx\""))
      .isLessThan(page.body().indexOf("data-chart-id=\"http-4xx\""));
    assertThat(page.body().indexOf("data-chart-id=\"http-4xx\""))
      .isLessThan(page.body().indexOf("data-chart-id=\"http-2xx\""));
    assertThat(page.body().indexOf("data-chart-id=\"http-2xx\""))
      .isLessThan(page.body().indexOf("data-chart-id=\"http-errors-by-route\""));
    assertThat(page.body().indexOf("data-chart-id=\"http-errors-by-route\""))
      .isLessThan(page.body().indexOf("data-chart-id=\"http-route-total\""));
    assertThat(page.body().indexOf("data-chart-id=\"http-route-statistics\""))
      .isLessThan(page.body().indexOf("data-chart-id=\"http-route-top-by-time\""));
    assertThat(page.body().indexOf("data-chart-id=\"http-route-top-by-time\""))
      .isLessThan(page.body().indexOf("data-chart-id=\"http-route-top-by-mean\""));

    final HttpResponse<String> compactPage = httpClient.request()
      .path("ux/top?app=" + APP + "&env=" + ENV + "&range=1h&layout=compact")
      .GET()
      .asString();
    assertThat(compactPage.statusCode()).isEqualTo(200);
    assertThat(compactPage.body())
      .doesNotContain("Top HTTP route by time")
      .doesNotContain("Top HTTP route by mean");

    final HttpResponse<String> index = httpClient.request().path("ux").GET().asString();
    assertThat(index.statusCode()).isEqualTo(200);
    assertThat(index.body())
      .containsPattern("aria-label=\"HTTP dashboard enabled\">\\s*"
        + "<span class=\"dashboard-toggle-indicator\" aria-hidden=\"true\"></span>\\s*HTTP\\s*</a>");
  }

  @Test
  @Order(8)
  void podGaugeTimeseriesUsesM60Rollups() {
    final String app = APP + "-pod-gauge-" + System.nanoTime();
    final Instant sourceMinute = Instant.now().minus(2, ChronoUnit.DAYS)
      .truncatedTo(ChronoUnit.DAYS)
      .plus(11, ChronoUnit.MINUTES);
    final Instant m10End = sourceMinute.truncatedTo(ChronoUnit.HOURS)
      .plus(20, ChronoUnit.MINUTES);
    final Instant m60End = sourceMinute.truncatedTo(ChronoUnit.HOURS)
      .plus(1, ChronoUnit.HOURS);

    seedGaugeMinute(app, ENV, sourceMinute, "pod-a", """
      {"name": "pod.gauge", "value": 100},
      {"name": "pod.gc", "value": 5}
      """);
    seedGaugeMinute(app, ENV, sourceMinute, "pod-a", """
      {"name": "pod.gauge", "value": 110},
      {"name": "pod.gc", "value": 7}
      """);
    seedGaugeMinute(app, ENV, sourceMinute, "pod-b", """
      {"name": "pod.gauge", "value": 200},
      {"name": "pod.gc", "value": 3}
      """);
    seedGaugeMinute(app, ENV, sourceMinute, "pod-b", """
      {"name": "pod.gauge", "value": 180},
      {"name": "pod.gc", "value": 4}
      """);
    awaitGaugeEntries(app, 8);

    new Rollup(database, sourceMinute).rollup();
    new RollupM10(m10End).run();
    new RollupM60(m60End).run();
    final DApp gaugeApp = database.find(DApp.class).where().eq("name", app).findOne();
    assertThat(gaugeApp).isNotNull();
    database.sqlUpdate("delete from ebean_insight.gauge_entry where app_id = :appId")
      .setParameter("appId", gaugeApp.getId())
      .execute();

    final Instant from = m60End.minus(7, ChronoUnit.DAYS);
    final long bucketSeconds = V1QueryService.gaugeBucketMinutesFor(
      7 * 24 * 60, "ebean_insight.gauge_m60") * 60;
    final Instant bucketTime = Instant.ofEpochSecond(
      (m60End.getEpochSecond() / bucketSeconds) * bucketSeconds);

    final MetricTimeseriesTop gauges = queryService.getGaugeTimeseries(
      app, "pod.gauge", "pod", null, null, ENV, from, m60End);
    assertThat(gauges.series()).extracting(MetricTimeseriesTopSeries::group)
      .containsExactly("pod-a", "pod-b");
    assertThat(bucketTotal(gauges.series().get(0), bucketTime)).isEqualTo(110L);
    assertThat(bucketTotal(gauges.series().get(1), bucketTime)).isEqualTo(200L);

    final MetricTimeseriesTop gc = queryService.getJvmGcGaugeTimeseries(
      app, "pod.gc", false, null, null, ENV, from, m60End);
    assertThat(gc.series()).extracting(MetricTimeseriesTopSeries::group)
      .containsExactly("pod-a · Total", "pod-b · Total");
    assertThat(bucketTotal(gc.series().get(0), bucketTime)).isEqualTo(12L);
    assertThat(bucketTotal(gc.series().get(1), bucketTime)).isEqualTo(7L);
    assertThat(bucketCount(gc, "pod-a · Total", bucketTime)).isEqualTo(2L);
    assertThat(bucketCount(gc, "pod-b · Total", bucketTime)).isEqualTo(2L);

    final Instant longFrom = sourceMinute.truncatedTo(ChronoUnit.DAYS);
    final Instant longBucketTime = longFrom.plus(12, ChronoUnit.HOURS);
    final MetricTimeseriesTop aggregateGc = queryService.getJvmGcGaugeTimeseries(
      app, "pod.gc", true, null, null, ENV, longFrom, longFrom.plus(90, ChronoUnit.DAYS));
    assertThat(aggregateGc.series()).extracting(MetricTimeseriesTopSeries::group)
      .containsExactly("All pods · Total");
    assertThat(bucketTotal(aggregateGc.series().getFirst(), longBucketTime)).isEqualTo(19L);
    assertThat(bucketCount(aggregateGc, "All pods · Total", longBucketTime)).isEqualTo(4L);
  }

  @Test
  @Order(9)
  void jvmHoursHandlePodReplacementAndShortLivedCounters() {
    final String app = APP + "-jvm-hours-" + System.nanoTime();
    final String heap = "jvm.memory.heap.used";
    final String user = "jvm.cgroup.cpu.userMicros";
    final Instant from = Instant.now().minus(3, ChronoUnit.DAYS).truncatedTo(ChronoUnit.DAYS);
    final Instant to = from.plus(90, ChronoUnit.DAYS);
    final Instant bucketTime = from.plus(12, ChronoUnit.HOURS);
    final String samples = """
      {"name":"jvm.memory.heap.used","value":500},
      {"name":"jvm.cgroup.cpu.userMicros","value":%d}
      """;
    seedGaugeMinute(app, ENV, from.plusSeconds(60), "old", samples.formatted(10));
    seedGaugeMinute(app, ENV, from.plusSeconds(120), "old", samples.formatted(30));
    seedGaugeMinute(app, ENV, from.plusSeconds(31 * 60), "new", samples.formatted(100));
    seedGaugeMinute(app, ENV, from.plusSeconds(32 * 60), "new", samples.formatted(140));
    seedGaugeMinute(app, ENV, bucketTime.minusSeconds(60), "new", samples.formatted(1000));
    seedGaugeMinute(app, ENV, bucketTime, "new", samples.formatted(1020));
    awaitGaugeEntries(app, 12);
    for (int minute : new int[]{1, 2, 31, 32}) {
      new Rollup(database, from.plusSeconds(minute * 60L)).rollup();
    }
    new RollupM60(from.plusSeconds(3600)).run();
    new Rollup(database, bucketTime.minusSeconds(60)).rollup();
    new Rollup(database, bucketTime).rollup();
    final MetricTimeseriesTop memory = queryService.getJvmMemoryTimeseries(
      app, heap, true, null, ENV, from, to);
    assertThat(memory.series()).extracting(MetricTimeseriesTopSeries::group).containsExactly("All pods");
    assertThat(bucketTotal(memory.series().getFirst(), bucketTime)).isEqualTo(500L);
    assertThat(bucketCount(memory, "All pods", bucketTime)).isEqualTo(6L);
    final MetricTimeseriesTop cpu = queryService.getJvmCpuTimeseries(
      app, user, true, null, null, from, to);
    assertThat(bucketTotal(cpu.series().getFirst(), bucketTime)).isEqualTo(80L);
    assertThat(bucketCount(cpu, "All pods", bucketTime)).isEqualTo(3L);
    assertThat(bucketCount(cpu, "All pods", bucketTime.plus(12, ChronoUnit.HOURS))).isZero();
    assertThat(queryService.getJvmMemoryTimeseries(app, heap, true, null, ENV, bucketTime, to).series()).isEmpty();
    assertThat(queryService.getJvmCpuTimeseries(app, user, true, null, ENV, bucketTime, to).series()).isEmpty();
  }

  @Test
  void widerChartBucketsIncludeRollupsAtTheirRightEdge() {
    final String app = APP + "-pool-buckets";
    final Instant from = eventMinute.minus(40, ChronoUnit.DAYS).truncatedTo(ChronoUnit.DAYS);
    final Instant to = from.plus(14, ChronoUnit.DAYS).plus(90, ChronoUnit.MINUTES);
    final int[] hours = {0, 1, 2, 3, 14 * 24 + 1};
    for (int hour : hours) {
      final Instant time = from.plus(hour, ChronoUnit.HOURS);
      seedGaugeMinute(app, ENV, time, "pod-a", """
        {"name":"datasource.pool.size","tags":"type:active","value":%d}
        """.formatted(hour == 1 ? 40 : 10));
      seedMinute(app, ENV, time, """
        {"name":"datasource.pool.wait","tags":"type:active,label:pool","count":1,"total":30,"mean":30,"max":30}
        """);
    }
    seedGaugeMinute(app, ENV, from.plus(1, ChronoUnit.HOURS), "pod-b", """
      {"name":"datasource.pool.size","tags":"type:active","value":5}
      """);
    awaitGaugeEntries(app, hours.length + 1);
    awaitTimedEntries(app, "datasource.pool.wait", hours.length);
    for (int hour : hours) {
      new Rollup(database, from.plus(hour, ChronoUnit.HOURS)).rollup();
    }

    final var sizes = queryService.getGaugeTimeseries(app, "datasource.pool.size", "type", null, null, ENV, from, to);
    final var size = sizes.series().getFirst();
    final var wait = queryService.getDatasourcePoolTimingTimeseries(app, null, null, ENV, from, to)
      .series().stream().filter(s -> "Wait · active".equals(s.group())).findFirst().orElseThrow();
    final Instant firstEnd = from.plus(2, ChronoUnit.HOURS);
    final Instant secondEnd = from.plus(4, ChronoUnit.HOURS);
    assertThat(bucketTotal(size, firstEnd)).isEqualTo(55);
    assertThat(bucketTotal(wait, firstEnd)).isEqualTo(60);
    assertThat(bucketTotal(size, secondEnd)).isEqualTo(10);
    assertThat(bucketTotal(wait, secondEnd)).isEqualTo(30);
    assertThat(bucketTotal(size, to)).isEqualTo(10);
    assertThat(bucketTotal(wait, to)).isEqualTo(30);
    assertThat(bucketCount(sizes, "active", firstEnd)).isEqualTo(120);
    assertThat(bucketCount(sizes, "active", to)).isEqualTo(60);

    final var pod = queryService.getGaugeTimeseries(app, "datasource.pool.size", "pod", null, null, ENV, from, to)
      .series().getFirst();
    assertThat(bucketTotal(pod, firstEnd)).isEqualTo(40);
    assertThat(bucketTotal(pod, to)).isEqualTo(10);
    final var grouped = queryService.getTopAppMetricsTimeseries(app, "datasource.pool.wait", null, null,
      "total", 5, null, ENV, from, to);
    final var hashes = queryService.getLabelHashTimeseries(app, "pool", "datasource.pool.wait", 5, ENV, from, to);
    for (var chart : List.of(grouped, hashes)) {
      final var series = chart.series().getFirst();
      assertThat(bucketTotal(series, firstEnd)).isEqualTo(60);
      assertThat(bucketTotal(series, secondEnd)).isEqualTo(30);
      assertThat(series.buckets().getLast().eventTime()).isEqualTo(to);
      assertThat(bucketTotal(series, to)).isEqualTo(30);
    }
  }

  private static long bucketCount(MetricTimeseriesTop data, String group, Instant bucketTime) {
    return data.series().stream()
      .filter(series -> group.equals(series.group()))
      .flatMap(series -> series.buckets().stream())
      .filter(bucket -> bucket.eventTime().equals(bucketTime))
      .mapToLong(MetricTimeBucket::count)
      .findFirst()
      .orElseThrow(() -> new AssertionError("No bucket for " + group + " at " + bucketTime));
  }

  private static long bucketTotal(MetricTimeseriesTopSeries series, Instant bucketTime) {
    return series.buckets().stream()
      .filter(b -> b.eventTime().equals(bucketTime))
      .mapToLong(MetricTimeBucket::total)
      .findFirst()
      .orElseThrow(() -> new AssertionError("No bucket at " + bucketTime + " in series " + series.group()));
  }

  private void seedMinute(Instant minute, String metricsJson) {
    seedMinute(APP, ENV, minute, metricsJson);
  }

  private void seedMinute(String app, String environment, Instant minute, String metricsJson) {
    final String payload = """
      {
        "v": 2,
        "eventTime": %d,
        "appName": "%s",
        "environment": "%s",
        "dbs": [
          {
            "db": "db",
            "metrics": [
              %s
            ]
          }
        ]
      }
      """.formatted(minute.toEpochMilli(), app, environment, metricsJson);
    final HttpResponse<String> res = httpClient.request()
      .path("api/ingest/metrics")
      .header("Content-Type", "application/json")
      .header("Insight-Key", "testHash")
      .body(payload)
      .POST()
      .asString();
    assertThat(res.statusCode()).isEqualTo(204);
  }

  private void seedGaugeMinute(String app, String environment, Instant minute, String pod, String metricsJson) {
    final String payload = """
      {
        "v": 2,
        "eventTime": %d,
        "appName": "%s",
        "environment": "%s",
        "instanceId": "%s",
        "metrics": [
          %s
        ]
      }
      """.formatted(minute.toEpochMilli(), app, environment, pod, metricsJson);
    final HttpResponse<String> res = httpClient.request()
      .path("api/ingest/metrics")
      .header("Content-Type", "application/json")
      .header("Insight-Key", "testHash")
      .body(payload)
      .POST()
      .asString();
    assertThat(res.statusCode()).isEqualTo(204);
  }

  private void awaitGaugeEntries(String app, int expected) {
    for (int i = 0; i < 200; i++) {
      final int count = new QDGaugeEntry(database)
        .app.name.eq(app)
        .findCount();
      if (count >= expected) {
        return;
      }
      try {
        Thread.sleep(25);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        return;
      }
    }
    throw new AssertionError("Timed out waiting for " + expected
      + " gauge_entry rows for app '" + app + "'");
  }

  /**
   * Wait until at least {@code expected} timed entries exist for the app + metric
   * name. Ingest is async (background queue consumer), so polling is deterministic
   * where a fixed sleep races the consumer under load.
   */
  private void awaitTimedEntries(String app, String metricName, int expected) {
    for (int i = 0; i < 200; i++) {
      final int count = new QDTimedEntry(database)
        .metric.app.name.eq(app)
        .metric.name.eq(metricName)
        .findCount();
      if (count >= expected) {
        return;
      }
      try {
        Thread.sleep(25);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        return;
      }
    }
    throw new AssertionError("Timed out waiting for " + expected
      + " timed_entry rows for app '" + app + "' metric '" + metricName + "'");
  }
}
