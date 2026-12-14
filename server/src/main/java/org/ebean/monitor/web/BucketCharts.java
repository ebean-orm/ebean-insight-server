package org.ebean.monitor.web;

import org.ebean.monitor.v1.model.MetricTimeBucket;
import org.ebean.monitor.v1.model.MetricTimeseriesTop;

import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;

/**
 * Shared helper turning a dense {@link MetricTimeBucket} list into the pair of
 * "total execution time" / "mean execution time" {@link ChartData} payloads
 * used by the hash and label trend charts on {@code /ux/metric-detail}.
 */
final class BucketCharts {

  static final DateTimeFormatter BUCKET_LABEL_FORMAT =
    DateTimeFormatter.ofPattern("MM-dd HH:mm", Locale.US).withZone(ZoneOffset.UTC);

  private BucketCharts() {
  }

  record TotalMean(ChartData total, ChartData mean) {
  }

  static TotalMean build(List<MetricTimeBucket> buckets, long bucketMinutes) {
    final List<String> labels = new ArrayList<>(buckets.size());
    final List<Double> totalMs = new ArrayList<>(buckets.size());
    final List<Double> meanMs = new ArrayList<>(buckets.size());
    for (MetricTimeBucket bucket : buckets) {
      labels.add(BUCKET_LABEL_FORMAT.format(bucket.eventTime()));
      totalMs.add(bucket.total() / 1000.0);
      meanMs.add(meanMillis(bucket));
    }
    final ChartData total = new ChartData(labels,
      timestamps(buckets),
      List.of(new ChartData.ChartDataset("Total (ms)", totalMs, "#4e79a7")), bucketMinutes, List.of());
    final ChartData mean = new ChartData(labels,
      timestamps(buckets),
      List.of(new ChartData.ChartDataset("Mean (ms)", meanMs, "#f28e2b")), bucketMinutes, List.of());
    return new TotalMean(total, mean);
  }

  record HashCharts(ChartData total, ChartData mean, ChartData max, ChartData count) {
  }

  static HashCharts buildHashCharts(MetricTimeseriesTop timeseries, Map<String, String> colors) {
    final List<MetricTimeBucket> buckets = timeseries.series().isEmpty()
      ? List.of()
      : timeseries.series().get(0).buckets();
    final List<String> labels = buckets.stream()
      .map(bucket -> BUCKET_LABEL_FORMAT.format(bucket.eventTime()))
      .toList();
    final List<Long> timestamps = timestamps(buckets);
    return new HashCharts(
      new ChartData(labels, timestamps, buildDatasets(timeseries, colors,
        bucket -> bucket.total() / 1000.0), timeseries.bucketMinutes(), List.of()),
      new ChartData(labels, timestamps, buildDatasets(timeseries, colors,
        BucketCharts::meanMillis),
        timeseries.bucketMinutes(), List.of()),
      new ChartData(labels, timestamps, buildDatasets(timeseries, colors,
        BucketCharts::maxMillis),
        timeseries.bucketMinutes(), List.of()),
      new ChartData(labels, timestamps, buildDatasets(timeseries, colors, MetricTimeBucket::count),
        timeseries.bucketMinutes(), List.of()));
  }

  private static List<ChartData.ChartDataset> buildDatasets(
    MetricTimeseriesTop timeseries, Map<String, String> colors,
    Function<MetricTimeBucket, Number> valueFunction) {
    return timeseries.series().stream()
      .map(series -> new ChartData.ChartDataset(
        series.group(),
        series.buckets().stream().map(valueFunction).toList(),
        colors.getOrDefault(series.group(), Palette.OTHER_COLOR)))
      .toList();
  }

  static Double meanMillis(MetricTimeBucket bucket) {
    return bucket.count() == 0L ? null : bucket.total() / 1000.0 / bucket.count();
  }

  static Double maxMillis(MetricTimeBucket bucket) {
    return bucket.count() == 0L ? null : bucket.max() / 1000.0;
  }

  private static List<Long> timestamps(List<MetricTimeBucket> buckets) {
    return buckets.stream().map(bucket -> bucket.eventTime().toEpochMilli()).toList();
  }

}
