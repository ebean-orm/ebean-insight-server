package org.ebean.monitor.domain;

import io.ebean.annotation.DbPartition;
import io.ebean.annotation.Index;

import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.Instant;

import static io.ebean.annotation.PartitionMode.DAY;

@DbPartition(mode = DAY, property = "eventTime")
@Index(columnNames = {"app_id", "event_time"})
@Entity
@Table(name = "ebean_insight.gauge_m1")
public class DGaugeRollupM1 extends BaseGaugeEntry {

  DGaugeRollupM1(DAppMetric metric, DEnv env, DApp app, DAppPod pod, Instant eventTime) {
    super(metric, env, app, pod, eventTime);
  }

  /**
   * Return a copy of this metric for the rollup group.
   */
  public DGaugeRollupM1 createRollupGroup(DAppMetric groupMetric) {
    DGaugeRollupM1 copy = new DGaugeRollupM1(groupMetric, env, app, pod, eventTime);
    copy.setCount(count);
    copy.setTotal(total);
    copy.setMax(max);
    return copy;
  }

  /**
   * Add the entry values to the rollup group metric.
   */
  public void aggregate(DGaugeRollupM1 entry) {
    final long entryCount = entry.getCount();
    if (entryCount != 0) {
      this.count = count + entryCount;
      final BigDecimal eTotal = entry.getTotal();
      if (eTotal != null) {
        this.total = this.total.add(eTotal);
        final BigDecimal eMax = entry.getMax();
        if (eMax != null && eMax.compareTo(max) > 0) {
          this.max = eMax;
        }
      }
    }
  }
}
