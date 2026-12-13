package org.ebean.monitor.domain;

import io.ebean.annotation.DbPartition;
import io.ebean.annotation.Index;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import java.math.BigDecimal;
import java.time.Instant;

import static io.ebean.annotation.PartitionMode.DAY;

/** Minute-level service observations compacted to one row per hour, app, environment and metric. */
@Entity
@Table(name = "ebean_insight.gauge_app_m60")
@DbPartition(mode = DAY, property = "eventTime")
@Index(unique = true, columnNames = {"app_id", "env_id", "metric_name", "event_time"})
public class DGaugeAppM60 {
  @Column(nullable = false)
  Instant eventTime;
  int appId;
  int envId;
  @Column(nullable = false)
  String metricName;
  @Column(nullable = false, precision = 28, scale = 6)
  BigDecimal total;
  int minutes;
}
