package org.ebean.monitor.web;

import io.avaje.htmx.api.Html;
import io.avaje.http.api.Controller;
import io.avaje.http.api.Get;
import io.avaje.http.api.Path;
import io.avaje.http.api.Produces;
import io.avaje.http.api.QueryParam;
import io.avaje.jsonb.Json;
import io.avaje.jsonb.Jsonb;
import io.avaje.jex.http.BadRequestException;
import org.ebean.monitor.v1.model.App;
import org.ebean.monitor.v1.model.Env;
import org.ebean.monitor.v1.model.MetricTimeBucket;
import org.ebean.monitor.v1.model.MetricTimeseriesTop;
import org.ebean.monitor.v1.model.MetricTimeseriesTopSeries;
import org.ebean.monitor.v1.model.TopGroup;
import org.ebean.monitor.v1.web.V1QueryService;
import org.ebean.monitor.v1.web.V1QueryService.HttpServerMetricGroup;
import org.ebean.monitor.v1.web.V1QueryService.MetricSeriesTablePage;
import org.ebean.monitor.v1.web.V1QueryService.MetricSeriesTableRow;
import org.ebean.monitor.web.RangeOptions.RangeOption;
import org.ebean.monitor.web.view.Breadcrumb;
import org.ebean.monitor.web.view.Option;
import org.ebean.monitor.web.view.QueryTotalView;
import org.ebean.monitor.web.view.QueryTotalView.LegendRow;
import org.jspecify.annotations.Nullable;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.ZoneOffset;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.time.format.DateTimeFormatter;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * Dashboard page rendering the "Total Query execution time" stacked-bar
 * chart — a client-side Chart.js chart fed by
 * {@code /v1/apps/{app}/metrics/top/timeseries} data.
 * <p>
 * Filters (app/env/range) are plain dropdowns that resubmit via a full page
 * GET with query params; series-table requests update the table body from JSON.
 * Each non-"Other" query label (legend row or stacked-bar segment) links
 * through to {@link UIMetricDetailController} for a per-label drill-down;
 * optional timer dashboards intentionally do not provide detail links.
 */
@Html
@Controller
@Path("/ux")
public class UIQueryTotalController {

  /** Metric family backing the Datadog `ebean.query.total` reference chart. */
  private static final String METRIC_NAME = "ebean.query";
  private static final String WEB_API_METRIC_NAME = "web.api";
  private static final String DML_METRIC_NAME = "ebean.dml";
  private static final String APP_COMPONENT_METRIC_NAME = "app.component";

  /** Top-N stacked series before the remainder is folded into "Other". */
  private static final int SERIES_LIMIT = 15;
  private static final int SERIES_TABLE_PAGE_SIZE = 50;
  private static final String JVM_MEMORY_RSS = "jvm.memory.process.vmrss";
  private static final String JVM_MEMORY_HEAP = "jvm.memory.heap.used";
  private static final String JVM_CPU_USER_MICROS = "jvm.cgroup.cpu.userMicros";
  private static final String JVM_CPU_SYSTEM_MICROS = "jvm.cgroup.cpu.systemMicros";
  private static final String JVM_GC_TIME = "jvm.gc.time";
  private static final String JVM_GC_COUNT = "jvm.gc.count";
  private static final long JVM_POD_DETAIL_MAX_MINUTES = 7L * 24 * 60;

  private static final DateTimeFormatter BUCKET_LABEL_FORMAT =
    DateTimeFormatter.ofPattern("MM-dd HH:mm", Locale.US).withZone(ZoneOffset.UTC);

  private final V1QueryService service;
  private final Jsonb chartJsonb;
  private final DashboardQueryExecutor dashboardQueryExecutor;

  private record QueryTotalRequest(String app, String env, RangeOption range,
                                   @Nullable Instant from, @Nullable Instant to,
                                   long windowMinutes, boolean compactLayout, String timezone) {
  }

  @Json
  record QueryTotalData(boolean hasData, boolean queryDashboard,
                        ChartData queryTotal, ChartData mean, ChartData max,
                        ChartData count, ChartData topByTime, ChartData topByMean,
                        boolean showTopRankings,
                        List<LegendData> legend, boolean datasourcePoolDashboard,
                        ChartData datasourcePool, ChartData datasourcePoolTiming,
                        boolean webApiDashboard, List<String> webApiGroups,
                        ChartData webApi, ChartData webApiMean, ChartData webApiMax,
                        ChartData webApiCount, boolean httpServerDashboard,
                        List<String> httpRouteGroups, ChartData httpRoute, ChartData httpRouteMean,
                        ChartData httpRouteMax, ChartData httpRouteCount,
                        List<String> httpErrorRouteGroups, ChartData http2xx, ChartData http4xx,
                        ChartData http5xx, ChartData httpErrorsByRoute,
                        String httpRouteRate, String httpRouteLoad,
                        String http2xxRate, String http4xxRate, String httpServer5xxRate,
                        String httpServer5xxPercent,
                        boolean jvmDashboard, ChartData jvmMemory,
                        ChartData jvmCpu, ChartData jvmGcTime, ChartData jvmGcCount,
                        String queryRate, String webApiRate,
                        String queryLoad, String webApiLoad, boolean dmlDashboard,
                        List<String> dmlGroups, ChartData dml, ChartData dmlMean,
                        ChartData dmlMax, ChartData dmlCount, String dmlRate, String dmlLoad,
                        boolean appComponentDashboard, List<String> appComponentGroups,
                        ChartData appComponent, ChartData appComponentMean,
                        ChartData appComponentMax, ChartData appComponentCount,
                        String appComponentRate, String appComponentLoad,
                        boolean showHttpRouteTopRankings,
                        ChartData httpRouteTopByTime, ChartData httpRouteTopByMean) {
  }

  @Json
  record LegendData(String color, String group, String totalMs, String executions, String avgMs,
                    String rate, String hashCount, boolean other, @Nullable String detailUrl) {
  }

  @Json
  record SeriesTableRow(@Nullable String label, long hashCount, long count,
                        long totalMicros, long meanMicros, long maxMicros,
                        @Nullable String detailUrl) {
  }

  @Json
  record SeriesTableData(List<SeriesTableRow> rows, long totalRows, int page, int pageSize,
                         long maxTotalMicros, long maxCount, long maxMeanMicros, long maxMaxMicros,
                         double elapsedSeconds) {
  }

  public UIQueryTotalController(V1QueryService service, DashboardQueryExecutor dashboardQueryExecutor) {
    this.service = service;
    this.chartJsonb = Jsonb.builder().serializeNulls(true).build();
    this.dashboardQueryExecutor = dashboardQueryExecutor;
  }

  @Get("top")
  QueryTotalView queryTotal(@QueryParam("app") @Nullable String appParam,
                            @QueryParam("env") @Nullable String envParam,
                            @QueryParam("range") @Nullable String rangeParam,
                            @QueryParam("from") @Nullable String fromParam,
                            @QueryParam("to") @Nullable String toParam,
                            @QueryParam("layout") @Nullable String layoutParam,
                            @QueryParam("tz") @Nullable String timezoneParam) {

    final List<App> apps = service.listApps(null, null);
    final List<Env> envs = service.listEnvs();
    final String selectedApp = (appParam != null && !appParam.isBlank())
      ? appParam
      : apps.isEmpty() ? "" : apps.get(0).name();
    final String selectedEnv = envParam == null ? "" : envParam;
    final QueryTotalRequest request = queryTotalRequest(
      selectedApp, selectedEnv, rangeParam, fromParam, toParam, layoutParam, timezoneParam);
    final RangeOption range = request.range();
    final long windowMinutes = request.windowMinutes();
    final Breadcrumb breadcrumb = new Breadcrumb(List.of(new Breadcrumb.Item("Top")));

    if (selectedApp.isBlank()) {
      return emptyView(breadcrumb, apps, envs, selectedEnv, range, request.compactLayout());
    }

    final QueryTotalData data = dashboardData(
      selectedApp, selectedEnv, range, request.from(), request.to(), windowMinutes,
      request.compactLayout(), request.timezone());

    return buildView(breadcrumb, apps, envs, selectedApp, selectedEnv, range, data, request.compactLayout());
  }

  @Get("top/data")
  @Produces("application/json")
  String queryTotalData(@QueryParam("app") @Nullable String appParam,
                        @QueryParam("env") @Nullable String envParam,
                        @QueryParam("range") @Nullable String rangeParam,
                        @QueryParam("from") @Nullable String fromParam,
                        @QueryParam("to") @Nullable String toParam,
                        @QueryParam("layout") @Nullable String layoutParam,
                        @QueryParam("tz") @Nullable String timezoneParam) {
    final QueryTotalRequest request = queryTotalRequest(
      appParam == null ? "" : appParam,
      envParam == null ? "" : envParam,
      rangeParam, fromParam, toParam, layoutParam, timezoneParam);
    final QueryTotalData data = request.app().isBlank()
      ? emptyData()
      : dashboardData(request.app(), request.env(), request.range(),
        request.from(), request.to(), request.windowMinutes(), request.compactLayout(), request.timezone());
    return chartJsonb.type(QueryTotalData.class).toJson(data).replace("<", "\\u003c");
  }

  @Get("top/table")
  @Produces("application/json")
  String queryTotalTable(@QueryParam("app") @Nullable String appParam,
                         @QueryParam("env") @Nullable String envParam,
                         @QueryParam("range") @Nullable String rangeParam,
                         @QueryParam("from") @Nullable String fromParam,
                         @QueryParam("to") @Nullable String toParam,
                         @QueryParam("tz") @Nullable String timezoneParam,
                         @QueryParam("family") @Nullable String familyParam,
                         @QueryParam("search") @Nullable String searchParam,
                         @QueryParam("sort") @Nullable String sortParam,
                         @QueryParam("direction") @Nullable String directionParam,
                         @QueryParam("page") @Nullable Integer pageParam) {
    final SeriesTableData data = seriesTableData(appParam, envParam, rangeParam, fromParam,
      toParam, timezoneParam, familyParam, searchParam, sortParam, directionParam, pageParam);
    return chartJsonb.type(SeriesTableData.class).toJson(data).replace("<", "\\u003c");
  }

  private SeriesTableData seriesTableData(@Nullable String appParam,
                                          @Nullable String envParam,
                                          @Nullable String rangeParam,
                                          @Nullable String fromParam,
                                          @Nullable String toParam,
                                          @Nullable String timezoneParam,
                                          @Nullable String familyParam,
                                          @Nullable String searchParam,
                                          @Nullable String sortParam,
                                          @Nullable String directionParam,
                                          @Nullable Integer pageParam) {
    final String selectedApp = appParam != null && !appParam.isBlank()
      ? appParam
      : service.listApps(null, null).stream().findFirst().map(App::name).orElse("");
    final String selectedEnv = envParam == null ? "" : envParam;
    final QueryTotalRequest request = queryTotalRequest(
      selectedApp, selectedEnv, rangeParam, fromParam, toParam, null, timezoneParam);
    final String family = familyParam == null ? "query" : familyParam;
    final String metricName = switch (family) {
      case "query" -> METRIC_NAME;
      case "web-api" -> WEB_API_METRIC_NAME;
      case "app-component" -> APP_COMPONENT_METRIC_NAME;
      case "dml" -> DML_METRIC_NAME;
      default -> throw new BadRequestException("Unknown series table family '" + family + "'");
    };
    final String sort = sortParam == null || sortParam.isBlank()
      ? "total" : sortParam.trim().toLowerCase(Locale.ROOT);
    final String defaultDirection = "label".equals(sort) ? "asc" : "desc";
    final String direction = directionParam == null || directionParam.isBlank()
      ? defaultDirection : directionParam.trim().toLowerCase(Locale.ROOT);
    final boolean descending = switch (direction) {
      case "asc" -> false;
      case "desc" -> true;
      default -> throw new BadRequestException("Direction must be 'asc' or 'desc'");
    };
    final int page = pageParam == null ? 0 : pageParam;
    final String env = selectedEnv.isBlank() ? null : selectedEnv;
    final MetricSeriesTablePage result = request.from() == null
      ? service.getMetricSeriesTable(selectedApp, metricName, request.windowMinutes(), env,
        searchParam, sort, descending, page, SERIES_TABLE_PAGE_SIZE)
      : service.getMetricSeriesTable(selectedApp, metricName, env, request.from(), request.to(),
        searchParam, sort, descending, page, SERIES_TABLE_PAGE_SIZE);
    final long elapsedSeconds = windowCoverageSeconds(request.from(), request.to(), request.windowMinutes(),
      V1QueryService.seriesTableSourceMinutes(request.windowMinutes()));
    final List<SeriesTableRow> rows = result.rows().stream()
      .map(row -> toSeriesTableRow(row, family, request))
      .toList();
    final SeriesTableData data = new SeriesTableData(rows, result.totalRows(), result.page(),
      result.pageSize(), result.maxTotalMicros(), result.maxCount(), result.maxMeanMicros(),
      result.maxMaxMicros(), elapsedSeconds);
    return data;
  }

  private static SeriesTableRow toSeriesTableRow(MetricSeriesTableRow row, String family,
                                                  QueryTotalRequest request) {
    final String detailUrl = "query".equals(family) && row.label() != null && !row.label().isBlank()
      ? metricDetailUrl(request.app(), request.env(), request.range().key(), row.label(),
        request.from(), request.to(), request.timezone())
      : null;
    return new SeriesTableRow(row.label(), row.hashCount(), row.count(), row.totalMicros(),
      row.meanMicros(), row.maxMicros(), detailUrl);
  }

  private QueryTotalRequest queryTotalRequest(String app, String env, @Nullable String rangeParam,
                                               @Nullable String fromParam, @Nullable String toParam,
                                               @Nullable String layoutParam, @Nullable String timezoneParam) {
    final Instant from = parseInstant(fromParam, "from");
    final Instant to = parseInstant(toParam, "to");
    if ((from == null) != (to == null)) {
      throw new BadRequestException("Both from and to timestamps are required");
    }
    final RangeOption range = from == null ? RangeOptions.resolve(rangeParam) : RangeOptions.custom();
    final long windowMinutes = from == null ? range.minutes() : windowMinutes(from, to);
    return new QueryTotalRequest(
      app, env, range, from, to, windowMinutes, "compact".equals(layoutParam),
      timezoneParam == null ? "" : timezoneParam);
  }

  private MetricTimeseriesTop topTimeseries(String app, String selectedEnv,
                                            @Nullable Instant from, @Nullable Instant to,
                                            long windowMinutes) {
    final String env = selectedEnv.isBlank() ? null : selectedEnv;
    if (from != null) {
      return service.getTopAppMetricsTimeseries(
        app, METRIC_NAME, null, null, "total", SERIES_LIMIT, null, env, from, to);
    }
    return service.getTopAppMetricsTimeseries(
      app, METRIC_NAME, null, null, "total", windowMinutes, null, SERIES_LIMIT, null, env);
  }

  private List<TopGroup> topMetrics(String app, String orderBy, String selectedEnv,
                                    @Nullable Instant from, @Nullable Instant to,
                                    long windowMinutes) {
    final String env = selectedEnv.isBlank() ? null : selectedEnv;
    if (from != null) {
      return service.topAppMetrics(
        app, "label", METRIC_NAME, null, null, null, orderBy,
        SERIES_LIMIT, null, env, from, to);
    }
    return service.topAppMetrics(
      app, "label", METRIC_NAME, null, null, null, orderBy,
      windowMinutes, null, SERIES_LIMIT, null, env);
  }

  private List<TopGroup> topHttpRouteMetrics(String app, String orderBy, String selectedEnv,
                                             @Nullable Instant from, @Nullable Instant to,
                                             long windowMinutes) {
    final String env = selectedEnv.isBlank() ? null : selectedEnv;
    if (from != null) {
      return service.topHttpServerRouteMetrics(app, orderBy, SERIES_LIMIT, env, from, to);
    }
    return service.topHttpServerRouteMetrics(app, orderBy, windowMinutes, SERIES_LIMIT, env);
  }

  private static long windowMinutes(Instant from, Instant to) {
    if (!from.isBefore(to)) {
      throw new BadRequestException("The from timestamp must be before the to timestamp");
    }
    final long seconds = Duration.between(from, to).toSeconds();
    return Math.max(1L, (seconds + 59L) / 60L);
  }

  @Nullable
  static Instant parseInstant(@Nullable String value, String parameter) {
    if (value == null || value.isBlank()) {
      return null;
    }
    try {
      return Instant.parse(value);
    } catch (DateTimeParseException e) {
      throw new BadRequestException("Invalid " + parameter + " timestamp");
    }
  }

  private QueryTotalData dashboardData(String selectedApp, String selectedEnv, RangeOption range,
                                       @Nullable Instant from, @Nullable Instant to, long windowMinutes,
                                       boolean compactLayout, String timezone) {
    final boolean queryDashboard = service.isQueryDashboardEnabled(selectedApp);
    final boolean datasourcePoolDashboard = service.isDatasourcePoolDashboardEnabled(selectedApp);
    final boolean webApiDashboard = service.isWebApiDashboardEnabled(selectedApp);
    final boolean httpServerDashboard = service.isHttpServerDashboardEnabled(selectedApp);
    final boolean dmlDashboard = service.isDmlDashboardEnabled(selectedApp);
    final boolean appComponentDashboard = service.isAppComponentDashboardEnabled(selectedApp);
    final boolean jvmDashboard = service.isJvmDashboardEnabled(selectedApp);
    final boolean aggregateJvmPods = windowMinutes > JVM_POD_DETAIL_MAX_MINUTES;
    final MetricTimeseriesTop emptyTimeseries = emptyTimeseriesTop();

    final CompletableFuture<MetricTimeseriesTop> queryDataFuture = submitIf(queryDashboard,
      () -> topTimeseries(selectedApp, selectedEnv, from, to, windowMinutes), emptyTimeseries);
    final CompletableFuture<MetricTimeseriesTop> datasourcePoolFuture = submitIf(datasourcePoolDashboard,
      () -> service.getGaugeTimeseries(selectedApp, "datasource.pool.size", "type",
        from == null ? windowMinutes : null, null,
        selectedEnv.isBlank() ? null : selectedEnv, from, to), emptyTimeseries);
    final CompletableFuture<MetricTimeseriesTop> datasourcePoolTimingFuture = submitIf(datasourcePoolDashboard,
      () -> service.getDatasourcePoolTimingTimeseries(selectedApp,
        from == null ? windowMinutes : null, null,
        selectedEnv.isBlank() ? null : selectedEnv, from, to), emptyTimeseries);
    final CompletableFuture<MetricTimeseriesTop> webApiFuture = submitIf(webApiDashboard,
      () -> timerTimeseries(selectedApp, WEB_API_METRIC_NAME, selectedEnv, from, to, windowMinutes),
      emptyTimeseries);
    final CompletableFuture<MetricTimeseriesTop> httpRouteFuture = submitIf(httpServerDashboard,
      () -> httpServerTimeseries(selectedApp, HttpServerMetricGroup.ROUTE,
        selectedEnv, from, to, windowMinutes), emptyTimeseries);
    final CompletableFuture<MetricTimeseriesTop> httpStatusClassFuture = submitIf(httpServerDashboard,
      () -> httpServerTimeseries(selectedApp, HttpServerMetricGroup.STATUS_CLASS,
        selectedEnv, from, to, windowMinutes), emptyTimeseries);
    final CompletableFuture<MetricTimeseriesTop> httpErrorRouteFuture = submitIf(httpServerDashboard,
      () -> httpServerTimeseries(selectedApp, HttpServerMetricGroup.ERROR_ROUTE_STATUS,
        selectedEnv, from, to, windowMinutes), emptyTimeseries);
    final CompletableFuture<MetricTimeseriesTop> dmlFuture = submitIf(dmlDashboard,
      () -> timerTimeseries(selectedApp, DML_METRIC_NAME, selectedEnv, from, to, windowMinutes),
      emptyTimeseries);
    final CompletableFuture<MetricTimeseriesTop> appComponentFuture = submitIf(appComponentDashboard,
      () -> timerTimeseries(selectedApp, APP_COMPONENT_METRIC_NAME, selectedEnv, from, to, windowMinutes),
      emptyTimeseries);
    final CompletableFuture<MetricTimeseriesTop> jvmRssFuture = submitIf(jvmDashboard,
      () -> jvmMemoryTimeseries(selectedApp, selectedEnv, JVM_MEMORY_RSS, aggregateJvmPods, from, to, windowMinutes),
      emptyTimeseries);
    final CompletableFuture<MetricTimeseriesTop> jvmHeapFuture = submitIf(jvmDashboard,
      () -> jvmMemoryTimeseries(selectedApp, selectedEnv, JVM_MEMORY_HEAP, aggregateJvmPods, from, to, windowMinutes),
      emptyTimeseries);
    final CompletableFuture<MetricTimeseriesTop> jvmCpuUserFuture = submitIf(jvmDashboard,
      () -> jvmCpuTimeseries(selectedApp, selectedEnv, JVM_CPU_USER_MICROS, aggregateJvmPods, from, to, windowMinutes),
      emptyTimeseries);
    final CompletableFuture<MetricTimeseriesTop> jvmCpuSystemFuture = submitIf(jvmDashboard,
      () -> jvmCpuTimeseries(selectedApp, selectedEnv, JVM_CPU_SYSTEM_MICROS, aggregateJvmPods, from, to, windowMinutes),
      emptyTimeseries);
    final CompletableFuture<MetricTimeseriesTop> jvmGcTimeFuture = submitIf(jvmDashboard,
      () -> jvmGcGaugeTimeseries(selectedApp, selectedEnv, JVM_GC_TIME, aggregateJvmPods, from, to, windowMinutes),
      emptyTimeseries);
    final CompletableFuture<MetricTimeseriesTop> jvmGcCountFuture = submitIf(jvmDashboard,
      () -> jvmGcGaugeTimeseries(selectedApp, selectedEnv, JVM_GC_COUNT, aggregateJvmPods, from, to, windowMinutes),
      emptyTimeseries);

    final CompletableFuture<List<TopGroup>> topByTimeFuture = submitIf(queryDataFuture,
      queryData -> !compactLayout && queryData.series().size() > 1,
      () -> topMetrics(selectedApp, "total", selectedEnv, from, to, windowMinutes), List.of());
    final CompletableFuture<List<TopGroup>> topByMeanFuture = submitIf(queryDataFuture,
      queryData -> !compactLayout && queryData.series().size() > 1,
      () -> topMetrics(selectedApp, "mean", selectedEnv, from, to, windowMinutes), List.of());
    final CompletableFuture<List<TopGroup>> httpRouteTopByTimeFuture = submitIf(httpRouteFuture,
      httpRouteData -> httpServerDashboard && !compactLayout && httpRouteData.series().size() > 1,
      () -> topHttpRouteMetrics(selectedApp, "total", selectedEnv, from, to, windowMinutes), List.of());
    final CompletableFuture<List<TopGroup>> httpRouteTopByMeanFuture = submitIf(httpRouteFuture,
      httpRouteData -> httpServerDashboard && !compactLayout && httpRouteData.series().size() > 1,
      () -> topHttpRouteMetrics(selectedApp, "mean", selectedEnv, from, to, windowMinutes), List.of());

    CompletableFuture.allOf(queryDataFuture, datasourcePoolFuture, datasourcePoolTimingFuture,
      webApiFuture, httpRouteFuture, httpStatusClassFuture, httpErrorRouteFuture, dmlFuture,
      appComponentFuture, jvmRssFuture, jvmHeapFuture, jvmCpuUserFuture, jvmCpuSystemFuture,
      jvmGcTimeFuture, jvmGcCountFuture).join();

    final MetricTimeseriesTop data = queryDataFuture.join();
    final MetricTimeseriesTop datasourcePoolData = datasourcePoolFuture.join();
    final MetricTimeseriesTop datasourcePoolTimingData = datasourcePoolTimingFuture.join();
    final MetricTimeseriesTop webApiData = webApiFuture.join();
    final MetricTimeseriesTop httpRouteData = httpRouteFuture.join();
    final MetricTimeseriesTop httpStatusClassData = httpStatusClassFuture.join();
    final MetricTimeseriesTop httpErrorRouteData = httpErrorRouteFuture.join();
    final MetricTimeseriesTop dmlData = dmlFuture.join();
    final MetricTimeseriesTop appComponentData = appComponentFuture.join();
    final MetricTimeseriesTop jvmRssData = jvmRssFuture.join();
    final MetricTimeseriesTop jvmHeapData = jvmHeapFuture.join();
    final MetricTimeseriesTop jvmCpuUserData = jvmCpuUserFuture.join();
    final MetricTimeseriesTop jvmCpuSystemData = jvmCpuSystemFuture.join();
    final MetricTimeseriesTop jvmGcTimeData = jvmGcTimeFuture.join();
    final MetricTimeseriesTop jvmGcCountData = jvmGcCountFuture.join();

    final List<MetricTimeseriesTopSeries> series = data.series();
    final boolean queryData = queryDashboard && !series.isEmpty();
    final boolean showTopRankings = queryData && !compactLayout && series.size() > 1;
    final boolean showHttpRouteTopRankings =
      httpServerDashboard && !compactLayout && httpRouteData.series().size() > 1;
    final List<MetricTimeBucket> firstBuckets = queryData
      ? series.get(0).buckets()
      : List.of();
    final int bucketCount = firstBuckets.size();
    final List<String> labels = new ArrayList<>(bucketCount);
    for (MetricTimeBucket bucket : firstBuckets) {
      labels.add(BUCKET_LABEL_FORMAT.format(bucket.eventTime()));
    }

    final List<ChartData.ChartDataset> datasets = new ArrayList<>(series.size());
    final List<LegendData> legend = new ArrayList<>(series.size());
    long totalExecutions = 0L;
    long totalMicros = 0L;
    final long sourceMinutes = V1QueryService.topTimeseriesSourceMinutes(windowMinutes);
    final long coveredSeconds = windowCoverageSeconds(from, to, windowMinutes, sourceMinutes);

    int colorIndex = 0;
    final Instant queryStart = chartWindowStart(data, firstBuckets, from);
    for (MetricTimeseriesTopSeries s : series) {
      final String color = s.other() ? Palette.OTHER_COLOR : Palette.colorFor(colorIndex++);

      final List<Long> valuesMs = new ArrayList<>(bucketCount);
      long execCount = 0L;
      final List<MetricTimeBucket> buckets = s.buckets();
      for (int i = 0; i < bucketCount; i++) {
        final MetricTimeBucket bucket = buckets.get(i);
        valuesMs.add(millisPerMinute(bucket, data.bucketMinutes(), sourceMinutes, queryStart));
        execCount += bucket.count();
      }
      datasets.add(new ChartData.ChartDataset(s.group(), valuesMs, color));

      final long totalMs = s.totalMicros() / 1000L;
      final long avgMs = execCount == 0L ? 0L : totalMs / execCount;
      totalExecutions += execCount;
      totalMicros += s.totalMicros();
      final String detailUrl = s.other() ? null
        : metricDetailUrl(selectedApp, selectedEnv, range.key(), s.group(), from, to, timezone);
      legend.add(new LegendData(color, s.group(), formatNum(totalMs), formatNum(execCount),
        formatNum(avgMs), perSecond(execCount, coveredSeconds), formatNum(s.hashCount()),
        s.other(), detailUrl));
    }

    final List<Long> timestamps = firstBuckets.stream().map(bucket -> bucket.eventTime().toEpochMilli()).toList();
    final ChartData chartData = queryData
      ? new ChartData(labels, timestamps, datasets, data.bucketMinutes(), List.of())
      : emptyDataChart();
    final ChartData meanMaxMean = queryData ? derivedChartData(data, false) : emptyDataChart();
    final ChartData meanMaxMax = queryData ? derivedChartData(data, true) : emptyDataChart();
    final ChartData meanMaxCount = queryData ? countChartData(data) : emptyDataChart();
    final ChartData topByTime = showTopRankings
      ? rankingChartData(topByTimeFuture.join(), false)
      : emptyDataChart();
    final ChartData topByMean = showTopRankings
      ? rankingChartData(topByMeanFuture.join(), true)
      : emptyDataChart();
    final ChartData datasourcePool = datasourcePoolDashboard
      ? gaugeChartData(datasourcePoolData)
      : emptyDataChart();
    final ChartData datasourcePoolTiming = datasourcePoolDashboard
      ? timingChartData(datasourcePoolTimingData, poolColors(datasourcePool))
      : emptyDataChart();
    final ChartData webApi = webApiDashboard ? timerChartData(webApiData, "total", false, from) : emptyDataChart();
    final ChartData webApiMean = webApiDashboard
      ? timerChartData(webApiData, "mean") : emptyDataChart();
    final ChartData webApiMax = webApiDashboard
      ? timerChartData(webApiData, "max") : emptyDataChart();
    final ChartData webApiCount = webApiDashboard
      ? timerChartData(webApiData, "count") : emptyDataChart();
    final List<String> webApiGroups = webApiData.series().stream()
      .map(MetricTimeseriesTopSeries::group).toList();
    final long webApiExecutions = webApiData.series().stream()
      .mapToLong(s -> s.buckets().stream().mapToLong(MetricTimeBucket::count).sum()).sum();
    final long webApiMicros = webApiData.series().stream()
      .mapToLong(MetricTimeseriesTopSeries::totalMicros).sum();
    final String queryRate = perSecond(totalExecutions, coveredSeconds);
    final String webApiRate = perSecond(webApiExecutions, coveredSeconds);
    final String queryLoad = perSecond(totalMicros / 1_000_000d, coveredSeconds);
    final String webApiLoad = perSecond(webApiMicros / 1_000_000d, coveredSeconds);
    final ChartData httpRoute = httpServerDashboard
      ? timerChartData(httpRouteData, "total", false, from) : emptyDataChart();
    final ChartData httpRouteMean = httpServerDashboard
      ? timerChartData(httpRouteData, "mean") : emptyDataChart();
    final ChartData httpRouteMax = httpServerDashboard
      ? timerChartData(httpRouteData, "max") : emptyDataChart();
    final ChartData httpRouteCount = httpServerDashboard
      ? timerChartData(httpRouteData, "countRate", false, from) : emptyDataChart();
    final ChartData statusClasses = timerChartData(httpStatusClassData, "countRate", true, from);
    final ChartData http2xx = httpStatusClassChartData(statusClasses, "2xx");
    final ChartData http4xx = httpStatusClassChartData(statusClasses, "4xx");
    final ChartData http5xx = httpStatusClassChartData(statusClasses, "5xx");
    final ChartData httpErrorsByRoute = httpServerDashboard
      ? httpErrorRouteChartData(httpErrorRouteData, from) : emptyDataChart();
    final List<String> httpRouteGroups = httpRouteData.series().stream()
      .map(MetricTimeseriesTopSeries::group).toList();
    final ChartData httpRouteTopByTime = showHttpRouteTopRankings
      ? rankingChartData(httpRouteTopByTimeFuture.join(), false)
      : emptyDataChart();
    final ChartData httpRouteTopByMean = showHttpRouteTopRankings
      ? rankingChartData(httpRouteTopByMeanFuture.join(), true)
      : emptyDataChart();
    final List<String> httpErrorRouteGroups = httpErrorRouteData.series().stream()
      .map(MetricTimeseriesTopSeries::group).toList();
    final long httpRouteExecutions = metricCount(httpRouteData);
    final long httpStatusExecutions = metricCount(httpStatusClassData);
    final long http2xxExecutions = metricCount(httpStatusClassData, "2xx");
    final long http4xxExecutions = metricCount(httpStatusClassData, "4xx");
    final long httpServer5xxExecutions = metricCount(httpStatusClassData, "5xx");
    final long httpRouteMicros = httpRouteData.series().stream()
      .mapToLong(MetricTimeseriesTopSeries::totalMicros).sum();
    final String httpRouteRate = perSecond(httpRouteExecutions, coveredSeconds);
    final String httpRouteLoad = perSecond(httpRouteMicros / 1_000_000d, coveredSeconds);
    final String http2xxRate = perSecond(http2xxExecutions, coveredSeconds);
    final String http4xxRate = perSecond(http4xxExecutions, coveredSeconds);
    final String httpServer5xxRate = perSecond(httpServer5xxExecutions, coveredSeconds);
    final String httpServer5xxPercent = formatRate(httpStatusExecutions == 0L
      ? 0d : 100d * httpServer5xxExecutions / httpStatusExecutions);
    final ChartData dml = dmlDashboard ? timerChartData(dmlData, "total", false, from) : emptyDataChart();
    final ChartData dmlMean = dmlDashboard ? timerChartData(dmlData, "mean") : emptyDataChart();
    final ChartData dmlMax = dmlDashboard ? timerChartData(dmlData, "max") : emptyDataChart();
    final ChartData dmlCount = dmlDashboard ? timerChartData(dmlData, "count") : emptyDataChart();
    final List<String> dmlGroups = dmlData.series().stream()
      .map(MetricTimeseriesTopSeries::group).toList();
    final long dmlExecutions = dmlData.series().stream()
      .mapToLong(s -> s.buckets().stream().mapToLong(MetricTimeBucket::count).sum()).sum();
    final long dmlMicros = dmlData.series().stream()
      .mapToLong(MetricTimeseriesTopSeries::totalMicros).sum();
    final String dmlRate = perSecond(dmlExecutions, coveredSeconds);
    final String dmlLoad = perSecond(dmlMicros / 1_000_000d, coveredSeconds);
    final ChartData appComponent = appComponentDashboard
      ? timerChartData(appComponentData, "total", false, from) : emptyDataChart();
    final ChartData appComponentMean = appComponentDashboard
      ? timerChartData(appComponentData, "mean") : emptyDataChart();
    final ChartData appComponentMax = appComponentDashboard
      ? timerChartData(appComponentData, "max") : emptyDataChart();
    final ChartData appComponentCount = appComponentDashboard
      ? timerChartData(appComponentData, "count") : emptyDataChart();
    final List<String> appComponentGroups = appComponentData.series().stream()
      .map(MetricTimeseriesTopSeries::group).toList();
    final long appComponentExecutions = appComponentData.series().stream()
      .mapToLong(s -> s.buckets().stream().mapToLong(MetricTimeBucket::count).sum()).sum();
    final long appComponentMicros = appComponentData.series().stream()
      .mapToLong(MetricTimeseriesTopSeries::totalMicros).sum();
    final String appComponentRate = perSecond(appComponentExecutions, coveredSeconds);
    final String appComponentLoad = perSecond(appComponentMicros / 1_000_000d, coveredSeconds);
    final ChartData jvmMemory = jvmDashboard
      ? jvmMemoryChartData(jvmRssData, jvmHeapData)
      : emptyDataChart();
    final ChartData jvmCpu = jvmDashboard
      ? jvmCpuChartData(jvmCpuUserData, jvmCpuSystemData, aggregateJvmPods)
      : emptyDataChart();
    final ChartData jvmGcTime = jvmDashboard
      ? jvmGcChartData(jvmGcTimeData)
      : emptyDataChart();
    final ChartData jvmGcCount = jvmDashboard
      ? jvmGcChartData(jvmGcCountData)
      : emptyDataChart();

    final boolean hasData = hasDashboardData(queryData, datasourcePool, datasourcePoolTiming,
      webApi, webApiMean, webApiMax, webApiCount, jvmMemory, jvmCpu, jvmGcTime, jvmGcCount,
      httpRoute, httpRouteMean, httpRouteMax, httpRouteCount,
      http2xx, http4xx, http5xx, httpErrorsByRoute,
      dml, dmlMean, dmlMax, dmlCount, appComponent, appComponentMean,
      appComponentMax, appComponentCount);
    return new QueryTotalData(hasData, queryDashboard, chartData, meanMaxMean, meanMaxMax,
      meanMaxCount, topByTime, topByMean,
      showTopRankings, legend, datasourcePoolDashboard, datasourcePool, datasourcePoolTiming,
      webApiDashboard, webApiGroups, webApi, webApiMean, webApiMax, webApiCount,
      httpServerDashboard, httpRouteGroups, httpRoute, httpRouteMean, httpRouteMax, httpRouteCount,
      httpErrorRouteGroups, http2xx, http4xx, http5xx, httpErrorsByRoute,
      httpRouteRate, httpRouteLoad, http2xxRate, http4xxRate,
      httpServer5xxRate, httpServer5xxPercent,
      jvmDashboard, jvmMemory, jvmCpu, jvmGcTime, jvmGcCount, queryRate, webApiRate,
      queryLoad, webApiLoad, dmlDashboard, dmlGroups, dml, dmlMean, dmlMax, dmlCount, dmlRate, dmlLoad,
      appComponentDashboard, appComponentGroups, appComponent, appComponentMean,
      appComponentMax, appComponentCount, appComponentRate, appComponentLoad,
      showHttpRouteTopRankings, httpRouteTopByTime, httpRouteTopByMean);
  }

  private <T> CompletableFuture<T> submitIf(boolean enabled, Supplier<T> query, T emptyResult) {
    return enabled
      ? dashboardQueryExecutor.submit(query)
      : CompletableFuture.completedFuture(emptyResult);
  }

  private <S, T> CompletableFuture<T> submitIf(CompletableFuture<S> dependency,
                                                Predicate<S> enabled, Supplier<T> query,
                                                T emptyResult) {
    return dependency.thenCompose(value -> submitIf(enabled.test(value), query, emptyResult));
  }

  private static MetricTimeseriesTop emptyTimeseriesTop() {
    return MetricTimeseriesTop.builder().series(List.of()).build();
  }

  static boolean hasDashboardData(boolean queryData, ChartData... charts) {
    if (queryData) {
      return true;
    }
    for (ChartData chart : charts) {
      if (!chart.labels().isEmpty() && (!chart.datasets().isEmpty() || !chart.timestamps().isEmpty())) {
        return true;
      }
    }
    return false;
  }

  private QueryTotalView buildView(Breadcrumb breadcrumb, List<App> apps, List<Env> envs,
                                   String selectedApp, String selectedEnv, RangeOption range,
                                   QueryTotalData data, boolean compactLayout) {
    return new QueryTotalView(breadcrumb, data.hasData(), data.queryDashboard(), compactLayout,
      selectedApp, appOptions(apps, selectedApp),
      selectedEnv, envOptions(envs, selectedEnv), range.key(), RangeOptions.options(range.key()),
      data.queryTotal().bucketMinutes(), toChartJson(data.queryTotal()), toChartJson(data.mean()),
      toChartJson(data.max()), toChartJson(data.count()), toChartJson(data.topByTime()),
      toChartJson(data.topByMean()), data.showTopRankings(),
      data.legend().stream().map(UIQueryTotalController::legendRow).toList(),
      data.datasourcePoolDashboard(), toChartJson(data.datasourcePool()),
      toChartJson(data.datasourcePoolTiming()), data.webApiDashboard(), data.webApiGroups(),
      toChartJson(data.webApi()), toChartJson(data.webApiMean()), toChartJson(data.webApiMax()),
      toChartJson(data.webApiCount()), data.httpServerDashboard(), data.httpRouteGroups(),
      toChartJson(data.httpRoute()), toChartJson(data.httpRouteMean()), toChartJson(data.httpRouteMax()),
      toChartJson(data.httpRouteCount()), data.httpErrorRouteGroups(),
      toChartJson(data.http2xx()), toChartJson(data.http4xx()), toChartJson(data.http5xx()),
      toChartJson(data.httpErrorsByRoute()), data.httpRouteRate(), data.httpRouteLoad(),
      data.http2xxRate(), data.http4xxRate(), data.httpServer5xxRate(),
      data.httpServer5xxPercent(), data.jvmDashboard(), toChartJson(data.jvmMemory()),
      toChartJson(data.jvmCpu()), toChartJson(data.jvmGcTime()), toChartJson(data.jvmGcCount()),
      data.queryRate(), data.webApiRate(), data.queryLoad(), data.webApiLoad(),
      data.dmlDashboard(), data.dmlGroups(), toChartJson(data.dml()), toChartJson(data.dmlMean()),
      toChartJson(data.dmlMax()), toChartJson(data.dmlCount()), data.dmlRate(), data.dmlLoad(),
      data.appComponentDashboard(), data.appComponentGroups(), toChartJson(data.appComponent()),
      toChartJson(data.appComponentMean()), toChartJson(data.appComponentMax()),
      toChartJson(data.appComponentCount()), data.appComponentRate(), data.appComponentLoad(),
      data.showHttpRouteTopRankings(), toChartJson(data.httpRouteTopByTime()),
      toChartJson(data.httpRouteTopByMean()));
  }

  private QueryTotalView emptyView(Breadcrumb breadcrumb, List<App> apps, List<Env> envs,
                                    String selectedEnv, RangeOption range, boolean compactLayout) {
    return new QueryTotalView(breadcrumb, false, false, compactLayout, "", appOptions(apps, ""),
      selectedEnv, envOptions(envs, selectedEnv), range.key(), RangeOptions.options(range.key()),
      0L, emptyChartJson(), emptyChartJson(), emptyChartJson(), emptyChartJson(), emptyChartJson(),
      emptyChartJson(), false,
      List.of(), false, emptyChartJson(), emptyChartJson(),
      false, List.of(), emptyChartJson(), emptyChartJson(), emptyChartJson(), emptyChartJson(), false,
      List.of(), emptyChartJson(), emptyChartJson(), emptyChartJson(), emptyChartJson(),
      List.of(), emptyChartJson(), emptyChartJson(), emptyChartJson(), emptyChartJson(),
      "-", "-", "-", "-", "-", "-",
      false,
      emptyChartJson(), emptyChartJson(), emptyChartJson(), emptyChartJson(),
      "-", "-", "-", "-", false, List.of(), emptyChartJson(), emptyChartJson(), emptyChartJson(),
      emptyChartJson(), "-", "-", false, List.of(), emptyChartJson(), emptyChartJson(),
      emptyChartJson(), emptyChartJson(), "-", "-", false, emptyChartJson(), emptyChartJson());
  }

  private MetricTimeseriesTop timerTimeseries(String app, String metricName, String env,
                                              @Nullable Instant from, @Nullable Instant to,
                                              long windowMinutes) {
    final String selectedEnv = env.isBlank() ? null : env;
    if (from != null) {
      return service.getTopAppMetricsTimeseries(app, metricName, null, null, "total",
        SERIES_LIMIT, null, selectedEnv, from, to);
    }
    return service.getTopAppMetricsTimeseries(app, metricName, null, null, "total",
      windowMinutes, null, SERIES_LIMIT, null, selectedEnv);
  }

  private MetricTimeseriesTop httpServerTimeseries(String app, HttpServerMetricGroup group, String env,
                                                   @Nullable Instant from, @Nullable Instant to,
                                                   long windowMinutes) {
    final String selectedEnv = env.isBlank() ? null : env;
    if (from != null) {
      return service.getHttpServerMetricsTimeseries(app, group, SERIES_LIMIT, selectedEnv, from, to);
    }
    return service.getHttpServerMetricsTimeseries(app, group, windowMinutes, SERIES_LIMIT, selectedEnv);
  }

  private static long metricCount(MetricTimeseriesTop data) {
    return data.series().stream()
      .mapToLong(series -> series.buckets().stream().mapToLong(MetricTimeBucket::count).sum())
      .sum();
  }

  private static long metricCount(MetricTimeseriesTop data, String group) {
    return data.series().stream()
      .filter(series -> group.equals(series.group()))
      .mapToLong(series -> series.buckets().stream().mapToLong(MetricTimeBucket::count).sum())
      .sum();
  }

  private ChartData gaugeChartData(MetricTimeseriesTop data) {
    if (data.series().isEmpty()) {
      return emptyDataChart();
    }

    final List<MetricTimeBucket> buckets = data.series().get(0).buckets();
    final List<String> labels = buckets.stream()
      .map(bucket -> BUCKET_LABEL_FORMAT.format(bucket.eventTime()))
      .toList();
    final List<Long> timestamps = buckets.stream()
      .map(bucket -> bucket.eventTime().toEpochMilli())
      .toList();
    final List<ChartData.ChartDataset> datasets = new ArrayList<>();
    int colorIndex = 0;
    for (MetricTimeseriesTopSeries series : data.series().stream()
      .sorted(Comparator.comparingLong(MetricTimeseriesTopSeries::totalMicros))
      .toList()) {
      datasets.add(new ChartData.ChartDataset(series.group(),
        poolSizeValues(series.buckets()),
        poolSizeColor(colorIndex++)));
    }
    return new ChartData(labels, timestamps, datasets, data.bucketMinutes(), List.of());
  }

  static List<Long> poolSizeValues(List<MetricTimeBucket> buckets) {
    return buckets.stream()
      .map(bucket -> bucket.count() == 0 ? null : bucket.total() / bucket.count())
      .toList();
  }

  private String poolSizeColor(int index) {
    return switch (index % 4) {
      case 0 -> "#2e7d32";
      case 1 -> "#66bb6a";
      case 2 -> "#1b5e20";
      default -> "#a5d6a7";
    };
  }

  private ChartData timingChartData(MetricTimeseriesTop data, Map<String, String> poolColors) {
    if (data.series().isEmpty()) {
      return emptyDataChart();
    }
    final List<MetricTimeBucket> buckets = data.series().get(0).buckets();
    final List<String> labels = buckets.stream()
      .map(bucket -> BUCKET_LABEL_FORMAT.format(bucket.eventTime()))
      .toList();
    final List<Long> timestamps = buckets.stream()
      .map(bucket -> bucket.eventTime().toEpochMilli())
      .toList();
    final List<ChartData.ChartDataset> datasets = data.series().stream()
      .sorted(Comparator.comparingInt(series -> series.group().startsWith("Acquire") ? 0 : 1))
      .map(series -> new ChartData.ChartDataset(series.group(),
        poolTimingValues(series.buckets()),
        timingColor(series.group(), poolColors)))
      .toList();
    return new ChartData(labels, timestamps, datasets, data.bucketMinutes(), List.of());
  }

  static List<Long> poolTimingValues(List<MetricTimeBucket> buckets) {
    return buckets.stream().map(MetricTimeBucket::total).toList();
  }

  private Map<String, String> poolColors(ChartData data) {
    final Map<String, String> colors = new HashMap<>();
    for (ChartData.ChartDataset dataset : data.datasets()) {
      colors.put(dataset.label(), dataset.backgroundColor());
    }
    return colors;
  }

  private String timingColor(String label, Map<String, String> poolColors) {
    final boolean wait = label.startsWith("Wait");
    final boolean readonly = label.endsWith("readonly");
    if (wait) {
      return readonly ? "#f6c344" : "#d64545";
    }
    final int separator = label.indexOf(" · ");
    if (separator >= 0) {
      final String poolType = label.substring(separator + 3);
      final String poolColor = poolColors.get(poolType);
      if (poolColor != null) {
        return poolColor;
      }
    }
    return readonly ? "#f6b26b" : "#b45f06";
  }

  private ChartData timerChartData(MetricTimeseriesTop data, String mode) {
    return timerChartData(data, mode, false, null);
  }

  private static Instant chartWindowStart(MetricTimeseriesTop data, List<MetricTimeBucket> buckets,
                                          @Nullable Instant from) {
    if (from != null) {
      return from;
    }
    return buckets.isEmpty() ? Instant.MIN : buckets.getLast().eventTime().minus(Duration.ofMinutes(data.windowMinutes()));
  }

  static @Nullable Long millisPerMinute(MetricTimeBucket bucket, long bucketMinutes, long sourceMinutes, Instant windowStart) {
    final long minutes = bucketCoverageMinutes(bucket.eventTime(), bucketMinutes, sourceMinutes, windowStart);
    return minutes == 0 ? null : bucket.total() / (minutes * 1000);
  }

  private static long bucketCoverageMinutes(Instant end, long bucketMinutes, long sourceMinutes, Instant windowStart) {
    final long displayStep = bucketMinutes * 60;
    final long displayStart = Math.floorDiv(end.minusNanos(1).getEpochSecond(), displayStep) * displayStep;
    final long start = Math.max(displayStart, windowStart.getEpochSecond());
    return coveredSeconds(start, end.getEpochSecond(), sourceMinutes) / 60;
  }

  private static long windowCoverageSeconds(@Nullable Instant from, @Nullable Instant to, long windowMinutes,
                                            long sourceMinutes) {
    // Preset windows are whole multiples of their source interval.
    return from == null ? windowMinutes * 60 : coveredSeconds(from.getEpochSecond(), to.getEpochSecond(), sourceMinutes);
  }

  private static long coveredSeconds(long start, long end, long sourceMinutes) {
    // Count source interval ends in (start, end], just as the rollup query does.
    final long step = sourceMinutes * 60;
    return (Math.floorDiv(end, step) - Math.floorDiv(start, step)) * step;
  }

  private ChartData timerChartData(MetricTimeseriesTop data, String mode, boolean httpStatusColors,
                                   @Nullable Instant from) {
    if (data.series().isEmpty()) {
      return emptyDataChart();
    }
    final List<MetricTimeBucket> firstBuckets = data.series().get(0).buckets();
    final Instant windowStart = chartWindowStart(data, firstBuckets, from);
    final long sourceMinutes = V1QueryService.topTimeseriesSourceMinutes(data.windowMinutes());
    final List<String> labels = firstBuckets.stream()
      .map(bucket -> BUCKET_LABEL_FORMAT.format(bucket.eventTime()))
      .toList();
    final List<Long> timestamps = firstBuckets.stream()
      .map(bucket -> bucket.eventTime().toEpochMilli())
      .toList();
    final List<ChartData.ChartDataset> datasets = new ArrayList<>();
    int colorIndex = 0;
    for (MetricTimeseriesTopSeries series : data.series()) {
      final List<Long> values = series.buckets().stream().map(bucket -> {
        return switch (mode) {
          case "mean" -> bucket.count() == 0L ? null : (bucket.total() / bucket.count()) / 1000L;
          case "max" -> bucket.count() == 0L ? null : bucket.max() / 1000L;
          case "count", "countRate" -> bucket.count();
          default -> millisPerMinute(bucket, data.bucketMinutes(), sourceMinutes, windowStart);
        };
      }).toList();
      final String color = httpStatusColors
        ? Palette.httpStatusColor(series.group())
        : Palette.colorFor(colorIndex++);
      datasets.add(new ChartData.ChartDataset(series.group(), values, color));
    }
    final List<Long> coveredMinutes = "countRate".equals(mode) ? firstBuckets.stream()
      .map(bucket -> bucketCoverageMinutes(bucket.eventTime(), data.bucketMinutes(), sourceMinutes, windowStart))
      .toList() : List.of();
    return new ChartData(labels, timestamps, datasets, data.bucketMinutes(), coveredMinutes);
  }

  private ChartData httpErrorRouteChartData(MetricTimeseriesTop data, @Nullable Instant from) {
    final ChartData countData = timerChartData(data, "countRate", false, from);
    final List<ChartData.ChartDataset> datasets = new ArrayList<>();
    int fourXxIndex = 0;
    int fiveXxIndex = 0;
    for (ChartData.ChartDataset dataset : countData.datasets()) {
      final String group = dataset.label();
      final int colorIndex;
      if (group.startsWith("4")) {
        colorIndex = fourXxIndex++;
      } else if (group.startsWith("5")) {
        colorIndex = fiveXxIndex++;
      } else {
        colorIndex = 0;
      }
      datasets.add(new ChartData.ChartDataset(
        group, dataset.data(), Palette.httpErrorRouteColor(group, colorIndex)));
    }
    return new ChartData(countData.labels(), countData.timestamps(), datasets, countData.bucketMinutes(), countData.coveredMinutes());
  }

  private ChartData httpStatusClassChartData(ChartData allClasses, String statusClass) {
    return new ChartData(allClasses.labels(), allClasses.timestamps(),
      allClasses.datasets().stream().filter(dataset -> statusClass.equals(dataset.label())).toList(),
      allClasses.bucketMinutes(), allClasses.coveredMinutes());
  }

  private ChartData jvmMemoryChartData(MetricTimeseriesTop rss, MetricTimeseriesTop heap) {
    return jvmMetricChartData(List.of(new JvmMetric("RSS", rss), new JvmMetric("Heap", heap)));
  }

  private MetricTimeseriesTop jvmGcGaugeTimeseries(String app, String env, String name, boolean aggregatePods,
                                                   @Nullable Instant from, @Nullable Instant to,
                                                   long windowMinutes) {
    return service.getJvmGcGaugeTimeseries(app, name, aggregatePods,
      from == null ? windowMinutes : null, null,
      env.isBlank() ? null : env, from, to);
  }

  private MetricTimeseriesTop jvmMemoryTimeseries(String app, String env, String name, boolean aggregatePods,
                                                  @Nullable Instant from, @Nullable Instant to,
                                                  long windowMinutes) {
    return service.getJvmMemoryTimeseries(app, name, aggregatePods,
      from == null ? windowMinutes : null,
      env.isBlank() ? null : env, from, to);
  }

  private MetricTimeseriesTop jvmCpuTimeseries(String app, String env, String name, boolean aggregatePods,
                                               @Nullable Instant from, @Nullable Instant to,
                                               long windowMinutes) {
    return service.getJvmCpuTimeseries(app, name, aggregatePods,
      from == null ? windowMinutes : null,
      env.isBlank() ? null : env, from, to);
  }

  private record JvmMetric(String label, MetricTimeseriesTop data) {
  }

  private ChartData jvmMetricChartData(List<JvmMetric> metrics) {
    final MetricTimeseriesTop first = metrics.stream()
      .map(JvmMetric::data)
      .filter(data -> !data.series().isEmpty())
      .findFirst()
      .orElse(null);
    if (first == null) {
      return emptyDataChart();
    }
    final List<MetricTimeBucket> firstBuckets = first.series().get(0).buckets();
    final List<String> labels = firstBuckets.stream()
      .map(bucket -> BUCKET_LABEL_FORMAT.format(bucket.eventTime()))
      .toList();
    final List<Long> timestamps = firstBuckets.stream()
      .map(bucket -> bucket.eventTime().toEpochMilli())
      .toList();
    final List<ChartData.ChartDataset> datasets = new ArrayList<>();
    final Map<String, String> colorsByPod = new HashMap<>();
    for (JvmMetric metric : metrics) {
      for (MetricTimeseriesTopSeries series : metric.data().series()) {
        final List<Long> values = series.buckets().stream()
          .map(bucket -> bucket.count() == 0L ? null : bucket.total())
          .toList();
        final String color = colorsByPod.computeIfAbsent(
          series.group(), _ -> Palette.colorFor(colorsByPod.size()));
        datasets.add(new ChartData.ChartDataset(
          series.group() + " · " + metric.label(), values, color));
      }
    }
    return new ChartData(labels, timestamps, datasets, first.bucketMinutes(), List.of());
  }

  private ChartData jvmCpuChartData(MetricTimeseriesTop user, MetricTimeseriesTop system,
                                    boolean aggregatePods) {
    final MetricTimeseriesTop first = !user.series().isEmpty() ? user : system;
    if (first.series().isEmpty()) {
      return emptyDataChart();
    }
    final List<MetricTimeBucket> firstBuckets = first.series().get(0).buckets();
    final List<String> labels = firstBuckets.stream()
      .map(bucket -> BUCKET_LABEL_FORMAT.format(bucket.eventTime()))
      .toList();
    final List<Long> timestamps = firstBuckets.stream()
      .map(bucket -> bucket.eventTime().toEpochMilli())
      .toList();
    final Map<String, MetricTimeseriesTopSeries> userByPod = seriesByPod(user);
    final Map<String, MetricTimeseriesTopSeries> systemByPod = seriesByPod(system);
    final var pods = new LinkedHashSet<String>();
    pods.addAll(userByPod.keySet());
    pods.addAll(systemByPod.keySet());
    final List<ChartData.ChartDataset> datasets = new ArrayList<>(pods.size() * 2);
    for (String pod : pods) {
      final MetricTimeseriesTopSeries systemSeries = systemByPod.get(pod);
      if (systemSeries != null) {
        datasets.add(new ChartData.ChartDataset(
          pod + " · System",
          aggregatePods
            ? cpuMillicoresFromDeltas(systemSeries.buckets())
            : cpuMillicores(systemSeries.buckets(), system.bucketMinutes()),
          Palette.colorFor(1)));
      }
    }
    for (String pod : pods) {
      final MetricTimeseriesTopSeries userSeries = userByPod.get(pod);
      if (userSeries != null) {
        datasets.add(new ChartData.ChartDataset(
          pod + " · User",
          aggregatePods
            ? cpuMillicoresFromDeltas(userSeries.buckets())
            : cpuMillicores(userSeries.buckets(), user.bucketMinutes()),
          Palette.colorFor(0)));
      }
    }
    return new ChartData(labels, timestamps, datasets, first.bucketMinutes(), List.of());
  }

  static ChartData jvmGcChartData(MetricTimeseriesTop data) {
    if (data.series().isEmpty()) {
      return emptyDataChart();
    }
    final List<MetricTimeBucket> firstBuckets = data.series().get(0).buckets();
    final List<String> labels = firstBuckets.stream()
      .map(bucket -> BUCKET_LABEL_FORMAT.format(bucket.eventTime()))
      .toList();
    final List<Long> timestamps = firstBuckets.stream()
      .map(bucket -> bucket.eventTime().toEpochMilli())
      .toList();
    final List<ChartData.ChartDataset> datasets = data.series().stream()
      .map(series -> new ChartData.ChartDataset(
        series.group(),
        series.buckets().stream()
          .map(bucket -> bucket.count() == 0L ? null : bucket.total())
          .toList(),
        Palette.colorFor(0)))
      .toList();
    return new ChartData(labels, timestamps, datasets, data.bucketMinutes(), List.of());
  }

  private static Map<String, MetricTimeseriesTopSeries> seriesByPod(MetricTimeseriesTop data) {
    final Map<String, MetricTimeseriesTopSeries> byPod = new LinkedHashMap<>();
    for (MetricTimeseriesTopSeries series : data.series()) {
      byPod.put(series.group(), series);
    }
    return byPod;
  }

  static List<Long> cpuMillicores(List<MetricTimeBucket> buckets, long bucketMinutes) {
    final List<Long> values = new ArrayList<>(buckets.size());
    Long previous = null;
    for (MetricTimeBucket bucket : buckets) {
      if (bucket.count() == 0L) {
        values.add(null);
        previous = null;
        continue;
      }
      final long current = bucket.total();
      if (previous == null) {
        values.add(null);
      } else {
        final long delta = current - previous;
        values.add(delta >= 0L
          ? Math.round(delta / (bucketMinutes * 60d * 1_000d))
          : null);
      }
      previous = current;
    }
    return values;
  }

  static List<Long> cpuMillicoresFromDeltas(List<MetricTimeBucket> buckets) {
    return buckets.stream()
      .map(bucket -> bucket.count() == 0L
        ? null
        : Math.round(bucket.total() / (bucket.count() * 60_000d)))
      .toList();
  }

  private ChartData derivedChartData(MetricTimeseriesTop data, boolean max) {
    final List<MetricTimeseriesTopSeries> series = data.series();
    final List<String> labels = series.isEmpty() ? List.of() : series.get(0).buckets().stream()
      .map(bucket -> BUCKET_LABEL_FORMAT.format(bucket.eventTime()))
      .toList();
    final List<Long> timestamps = series.isEmpty() ? List.of() : series.get(0).buckets().stream()
      .map(bucket -> bucket.eventTime().toEpochMilli())
      .toList();
    final List<ChartData.ChartDataset> datasets = new ArrayList<>(series.size());
    int colorIndex = 0;
    for (MetricTimeseriesTopSeries s : series) {
      final String color = s.other() ? Palette.OTHER_COLOR : Palette.colorFor(colorIndex++);
      final List<Long> values = s.buckets().stream()
        .map(bucket -> {
          if (max) {
            return bucket.count() == 0L ? null : Long.valueOf(bucket.max() / 1000L);
          }
          return bucket.count() == 0L ? null : Long.valueOf((bucket.total() / 1000L) / bucket.count());
        })
        .toList();
      datasets.add(new ChartData.ChartDataset(s.group(), values, color));
    }
    return new ChartData(labels, timestamps, datasets, data.bucketMinutes(), List.of());
  }

  private ChartData countChartData(MetricTimeseriesTop data) {
    final List<MetricTimeseriesTopSeries> series = data.series();
    final List<String> labels = series.isEmpty() ? List.of() : series.get(0).buckets().stream()
      .map(bucket -> BUCKET_LABEL_FORMAT.format(bucket.eventTime()))
      .toList();
    final List<Long> timestamps = series.isEmpty() ? List.of() : series.get(0).buckets().stream()
      .map(bucket -> bucket.eventTime().toEpochMilli())
      .toList();
    final List<ChartData.ChartDataset> datasets = new ArrayList<>(series.size());
    int colorIndex = 0;
    for (MetricTimeseriesTopSeries s : series) {
      final String color = s.other() ? Palette.OTHER_COLOR : Palette.colorFor(colorIndex++);
      final List<Long> values = s.buckets().stream().map(MetricTimeBucket::count).toList();
      datasets.add(new ChartData.ChartDataset(s.group(), values, color));
    }
    return new ChartData(labels, timestamps, datasets, data.bucketMinutes(), List.of());
  }

  private ChartData rankingChartData(List<TopGroup> groups, boolean mean) {
    final List<String> labels = groups.stream().map(TopGroup::group).toList();
    final List<Long> values = groups.stream()
      .map(g -> (mean ? g.meanMicros() : g.totalMicros()) / 1000L)
      .toList();
    final ChartData chartData = new ChartData(labels, List.of(),
      List.of(new ChartData.ChartDataset("Top", values, "#b7d5f7")), 0L, List.of());
    return chartData;
  }

  private static String emptyChartJson() {
    return "{\"labels\":[],\"datasets\":[]}";
  }

  private static ChartData emptyDataChart() {
    return new ChartData(List.of(), List.of(), List.of(), 0L, List.of());
  }

  private static QueryTotalData emptyData() {
    final ChartData empty = emptyDataChart();
    return new QueryTotalData(false, false, empty, empty, empty, empty, empty, empty, false, List.of(),
      false, empty, empty, false, List.of(), empty, empty, empty, empty,
      false, List.of(), empty, empty, empty, empty, List.of(), empty, empty, empty, empty,
      "-", "-", "-", "-", "-", "-",
      false, empty, empty, empty, empty, "-", "-", "-", "-", false, List.of(), empty, empty, empty, empty, "-", "-",
      false, List.of(), empty, empty, empty, empty, "-", "-", false, empty, empty);
  }

  private String toChartJson(ChartData data) {
    return chartJsonb.type(ChartData.class).toJson(data).replace("<", "\\u003c");
  }

  private static LegendRow legendRow(LegendData data) {
    return new LegendRow(data.color(), data.group(), data.totalMs(), data.executions(),
      data.avgMs(), data.rate(), data.hashCount(), data.other(), data.detailUrl());
  }

  /** Link from a query-total label (legend row / stacked-bar segment) to its {@link UIMetricDetailController} drill-down. */
  static String metricDetailUrl(String app, String env, String range, String label) {
    return metricDetailUrl(app, env, range, label, null, null);
  }

  static String metricDetailUrl(String app, String env, String range, String label,
                                @Nullable Instant from, @Nullable Instant to) {
    return metricDetailUrl(app, env, range, label, from, to, null);
  }

  static String metricDetailUrl(String app, String env, String range, String label,
                                @Nullable Instant from, @Nullable Instant to,
                                @Nullable String timezone) {
    final StringBuilder sb = new StringBuilder("/ux/metric-detail?app=")
      .append(urlEncode(app))
      .append("&range=").append(urlEncode(range))
      .append("&label=").append(urlEncode(label));
    if (env != null && !env.isBlank()) {
      sb.append("&env=").append(urlEncode(env));
    }
    appendAbsoluteRange(sb, from, to);
    appendTimezone(sb, timezone);
    return sb.toString();
  }

  static String queryHashUrl(String app, String env, String range, String label, String hash) {
    return queryHashUrl(app, env, range, label, hash, null, null);
  }

  static String queryHashUrl(String app, String env, String range, String label, String hash,
                             @Nullable Instant from, @Nullable Instant to) {
    final StringBuilder sb = new StringBuilder("/ux/query-hash?app=")
      .append(urlEncode(app))
      .append("&range=").append(urlEncode(range))
      .append("&label=").append(urlEncode(label))
      .append("&hash=").append(urlEncode(hash));
    if (env != null && !env.isBlank()) {
      sb.append("&env=").append(urlEncode(env));
    }
    appendAbsoluteRange(sb, from, to);
    return sb.toString();
  }

  static String topUrl(String app, String env, String range,
                       @Nullable Instant from, @Nullable Instant to) {
    return topUrl(app, env, range, from, to, null);
  }

  static String topUrl(String app, String env, String range,
                       @Nullable Instant from, @Nullable Instant to,
                       @Nullable String timezone) {
    final StringBuilder sb = new StringBuilder("/ux/top?app=")
      .append(urlEncode(app))
      .append("&env=").append(urlEncode(env))
      .append("&range=").append(urlEncode(range));
    appendAbsoluteRange(sb, from, to);
    appendTimezone(sb, timezone);
    return sb.toString();
  }

  static String queryPlanUrl(long id, String range, @Nullable Instant from, @Nullable Instant to) {
    final StringBuilder sb = new StringBuilder("/ux/query-plan?id=")
      .append(id)
      .append("&range=").append(urlEncode(range));
    appendAbsoluteRange(sb, from, to);
    return sb.toString();
  }

  static String rangeKey(@Nullable String range, @Nullable Instant from, @Nullable Instant to) {
    return from == null && to == null ? RangeOptions.resolve(range).key() : RangeOptions.custom().key();
  }

  private static void appendAbsoluteRange(StringBuilder sb, @Nullable Instant from, @Nullable Instant to) {
    if (from != null && to != null) {
      sb.append("&from=").append(urlEncode(from.toString()))
        .append("&to=").append(urlEncode(to.toString()));
    }
  }

  private static void appendTimezone(StringBuilder sb, @Nullable String timezone) {
    if (timezone != null && !timezone.isBlank()) {
      sb.append("&tz=").append(urlEncode(timezone));
    }
  }

  private static String urlEncode(String value) {
    return URLEncoder.encode(value, StandardCharsets.UTF_8);
  }

  private static List<Option> appOptions(List<App> apps, String selected) {
    return apps.stream()
      .map(a -> new Option(a.name(), a.name(), a.name().equals(selected)))
      .toList();
  }

  private static List<Option> envOptions(List<Env> envs, String selected) {
    final List<Option> options = new ArrayList<>();
    options.add(new Option("", "All", selected.isBlank()));
    for (Env env : envs) {
      options.add(new Option(env.name(), env.name(), env.name().equals(selected)));
    }
    return options;
  }

  private static String formatNum(long value) {
    return String.format(Locale.US, "%,d", value);
  }

  private static String formatRate(double value) {
    return String.format(Locale.US, "%,.2f", value);
  }

  private static String perSecond(double total, long coveredSeconds) {
    return coveredSeconds == 0 ? "-" : formatRate(total / coveredSeconds);
  }

}
