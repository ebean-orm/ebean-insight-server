package org.ebean.monitor.domain;

import io.ebean.annotation.DbPartition;
import io.ebean.annotation.Index;

import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.time.Instant;

import static io.ebean.annotation.PartitionMode.DAY;

/**
 * Timed metric 10 minute rollup aggregation.
 */
@DbPartition(mode = DAY, property = "eventTime")
@Index(columnNames = {"app_id", "event_time"})
@Index(columnNames = "env_id")
@Index(columnNames = "metric_id")
@Entity
@Table(name = "ebean_insight.timed_m60")
public class DTimedRollupM60 extends BaseTimedEntry {

  public DTimedRollupM60(Instant eventTime, DTimedAgg timed) {
    super(timed.getMetric(), timed.getEnv(), timed.getApp(), eventTime, timed.getDb());
    this.max = timed.getMax();
    this.count = timed.getCount();
    this.total = timed.getTotal();
    this.mean = safeMean(count, total);
  }
}
