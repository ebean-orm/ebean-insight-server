package org.ebean.monitor.web;

import org.junit.jupiter.api.Test;
import org.ebean.monitor.v1.model.MetricTimeBucket;
import org.ebean.monitor.v1.model.MetricTimeseriesTop;
import org.ebean.monitor.v1.model.MetricTimeseriesTopSeries;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class UIQueryTotalControllerTest {

  @Test
  void metricDetailUrlPreservesAbsoluteRange() {
    final String url = UIQueryTotalController.metricDetailUrl(
      "orders app",
      "prod",
      "custom",
      "Order.findList",
      Instant.parse("2026-08-11T02:00:00Z"),
      Instant.parse("2026-08-11T03:00:00Z"));

    assertThat(url).isEqualTo(
      "/ux/metric-detail?app=orders+app&range=custom&label=Order.findList"
        + "&env=prod&from=2026-08-11T02%3A00%3A00Z&to=2026-08-11T03%3A00%3A00Z");
  }

  @Test
  void metricDetailUrlPreservesTimezone() {
    final String url = UIQueryTotalController.metricDetailUrl(
      "orders app",
      "prod",
      "4h",
      "Order.findList",
      null,
      null,
      "utc");

    assertThat(url).isEqualTo(
      "/ux/metric-detail?app=orders+app&range=4h&label=Order.findList&env=prod&tz=utc");
  }

  @Test
  void queryPlanUrlPreservesAbsoluteRange() {
    final String url = UIQueryTotalController.queryPlanUrl(
      42L,
      "custom",
      Instant.parse("2026-08-11T02:00:00Z"),
      Instant.parse("2026-08-11T03:00:00Z"));

    assertThat(url).isEqualTo(
      "/ux/query-plan?id=42&range=custom"
        + "&from=2026-08-11T02%3A00%3A00Z&to=2026-08-11T03%3A00%3A00Z");
  }

  @Test
  void cpuMillicores_preserveGapsAndIgnoreCounterResets() {
    var buckets = List.of(
      bucket(1, 10_000_000L),
      bucket(1, 70_000_000L),
      bucket(1, 70_000_000L),
      bucket(1, 5_000_000L),
      bucket(0, 0L),
      bucket(1, 20_000_000L),
      bucket(1, 80_000_000L));

    assertThat(UIQueryTotalController.cpuMillicores(buckets, 1L))
      .containsExactly(null, 1_000L, 0L, null, null, null, 1_000L);
  }

  @Test
  void millisPerMinuteUsesWholeSourceIntervalsIncludedInEachBucket() {
    final Instant from = Instant.EPOCH.plusSeconds(119 * 60);
    assertThat(UIQueryTotalController.millisPerMinute(bucket(Instant.EPOCH.plusSeconds(7200), 1, 60_000L),
      120, 60, from)).isEqualTo(1);
    assertThat(UIQueryTotalController.millisPerMinute(bucket(Instant.EPOCH.plusSeconds(14400), 1, 120_000L),
      120, 60, from)).isEqualTo(1);
    assertThat(UIQueryTotalController.millisPerMinute(bucket(Instant.EPOCH.plusSeconds(19800), 1, 60_000L),
      120, 60, from)).isEqualTo(1);
    assertThat(UIQueryTotalController.millisPerMinute(bucket(Instant.EPOCH.plusSeconds(16200), 0, 0L),
      120, 60, from)).isNull();
    assertThat(UIQueryTotalController.millisPerMinute(bucket(Instant.EPOCH.plusSeconds(18000), 0, 0L),
      120, 60, from)).isZero();
  }

  @Test
  void cpuMillicores_convertCpuTimeToCores() {
    var buckets = List.of(
      bucket(1, 10_000_000L),
      bucket(1, 70_000_000L));

    assertThat(UIQueryTotalController.cpuMillicores(buckets, 1L))
      .containsExactly(null, 1_000L);
  }

  @Test
  void cpuMillicoresFromDeltas_convertAggregateCpuTimeToCores() {
    var buckets = List.of(
      bucket(120, 7_200_000_000L),
      bucket(60, 3_600_000_000L),
      bucket(60, 0L),
      bucket(0, 0L));

    assertThat(UIQueryTotalController.cpuMillicoresFromDeltas(buckets))
      .containsExactly(1_000L, 1_000L, 0L, null);
  }

  @Test
  void poolSizeValues_normalizedToPerMinuteRate() {
    var buckets = List.of(
      bucket(120, 1200L),
      bucket(60, 600L),
      bucket(60, 0L),
      bucket(0, 0L));

    assertThat(UIQueryTotalController.poolSizeValues(buckets))
      .containsExactly(10L, 10L, 0L, null);
  }

  @Test
  void poolTimingValues_preserveMicrosecondPrecision() {
    var buckets = List.of(
      bucket(1, 375L),
      bucket(1, 1_250L));

    assertThat(UIQueryTotalController.poolTimingValues(buckets))
      .containsExactly(375L, 1_250L);
  }

  @Test
  void httpStatusColors_useStatusClassTones() {
    assertThat(Palette.httpStatusColor("200")).isEqualTo("#2e7d32");
    assertThat(Palette.httpStatusColor("201")).isEqualTo("#388e3c");
    assertThat(Palette.httpStatusColor("302")).isEqualTo("#1e88e5");
    assertThat(Palette.httpStatusColor("404")).isEqualTo("#ffa000");
    assertThat(Palette.httpStatusColor("500")).isEqualTo("#c62828");
    assertThat(Palette.httpStatusColor("503")).isEqualTo("#f44336");
    assertThat(Palette.httpStatusColor("2xx")).isEqualTo("#2e7d32");
    assertThat(Palette.httpStatusColor("4xx")).isEqualTo("#fdd835");
    assertThat(Palette.httpStatusColor("5xx")).isEqualTo("#c62828");
    assertThat(Palette.httpStatusColor("503 GET /orders")).isEqualTo("#f44336");
    assertThat(Palette.httpStatusColor("Other")).isEqualTo(Palette.OTHER_COLOR);
  }

  @Test
  void httpErrorRouteColors_keepStatusClassHuesAndVaryByRoute() {
    var machineSearch = Palette.httpErrorRouteColor("400 POST /machine/search/criteria", 0);
    var organisationSearch = Palette.httpErrorRouteColor("400 POST /internal/organisations/switch/search", 1);
    var serverError = Palette.httpErrorRouteColor("503 GET /orders", 0);

    assertThat(machineSearch).isEqualTo("#fdd835");
    assertThat(organisationSearch).isEqualTo("#fff176");
    assertThat(serverError).isEqualTo("#c62828");
    assertThat(machineSearch).isNotEqualTo(organisationSearch);
    assertThat(Palette.httpStatusColor("4xx")).isEqualTo(machineSearch);
    assertThat(Palette.httpStatusColor("5xx")).isEqualTo(serverError);
    assertThat(Palette.httpErrorRouteColor("Other", 0)).isEqualTo(Palette.OTHER_COLOR);
  }

  @Test
  void dashboardHasDataWhenOnlySystemChartIsPopulated() {
    var chart = new ChartData(
      List.of("08-19 11:00"),
      List.of(1L),
      List.of(new ChartData.ChartDataset("pool", List.of(1L), "#fff")),
      1L, List.of());

    assertThat(UIQueryTotalController.hasDashboardData(false, chart)).isTrue();
  }

  @Test
  void dashboardHasNoDataWhenAllChartsAreEmpty() {
    var chart = new ChartData(List.of(), List.of(), List.of(), 0L, List.of());

    assertThat(UIQueryTotalController.hasDashboardData(false, chart)).isFalse();
  }

  @Test
  void jvmGcChartPreservesMeasuredZeroAndMissingBuckets() {
    var timeseries = MetricTimeseriesTop.builder()
      .app("shop-app")
      .windowMinutes(2L)
      .bucketMinutes(1L)
      .series(List.of(MetricTimeseriesTopSeries.builder()
        .group("demo-pod · Full")
        .other(false)
        .hashCount(1L)
        .totalMicros(0L)
        .buckets(List.of(
          bucket(Instant.EPOCH, 0L, 0L),
          bucket(Instant.EPOCH.plusSeconds(60), 1L, 0L)))
        .build()))
      .build();

    var chart = UIQueryTotalController.jvmGcChartData(timeseries);

    assertThat(chart.labels()).containsExactly("01-01 00:00", "01-01 00:01");
    assertThat(chart.datasets()).singleElement().satisfies(dataset -> {
      assertThat(dataset.label()).isEqualTo("demo-pod · Full");
      assertThat(dataset.data()).containsExactly(null, 0L);
    });
    assertThat(UIQueryTotalController.hasDashboardData(false, chart)).isTrue();
  }

  private static MetricTimeBucket bucket(long count, long total) {
    return bucket(count, total, total);
  }

  private static MetricTimeBucket bucket(long count, long total, long max) {
    return MetricTimeBucket.builder()
      .eventTime(Instant.EPOCH)
      .count(count)
      .total(total)
      .max(max)
      .build();
  }

  private static MetricTimeBucket bucket(Instant eventTime, long count, long total) {
    return MetricTimeBucket.builder()
      .eventTime(eventTime)
      .count(count)
      .total(total)
      .max(total)
      .build();
  }
}
