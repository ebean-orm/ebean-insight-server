package org.ebean.monitor.cleanup;

import io.avaje.config.Config;
import io.ebean.DB;
import org.ebean.monitor.domain.query.QDCaptureRequest;
import org.ebean.monitor.domain.query.QDUserUsage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

public class CleanupPartitions {

  private static final Logger log = LoggerFactory.getLogger(CleanupPartitions.class);

  private final String schemaName = Config.get("ebean.dbSchema");

  private long count;

  public long run() {

    final int base = Config.getInt("partitions.base", 10);
    final int m1 = Config.getInt("partitions.m1", 30);
    final int m10 = Config.getInt("partitions.m10", 100);
    final int m60 = Config.getInt("partitions.m60", 500);
    final int d1 = Config.getInt("partitions.d1", 1000);

    cleanup("timed_entry", base);
    cleanup("gauge_entry", base);
    cleanup("timed_m1", m1);
    cleanup("gauge_m1", m1);
    cleanup("timed_m10", m10);
    cleanup("gauge_m10", m10);
    cleanup("timed_m60", m60);
    cleanup("gauge_m60", m60);
    cleanup("timed_d1", d1);
    cleanup("gauge_d1", d1);
    cleanup("gauge_app_m60", d1);
    return count;
  }

  /**
   * Delete old in-flight capture-request rows. These track query-plan captures
   * only until the plan is collected (the pending view looks back ~15 minutes),
   * so anything older than the retention window is dead weight.
   */
  public long cleanupCaptureRequests() {
    final int retentionDays = Config.getInt("captureRequest.retentionDays", 30);
    final Instant before = Instant.now().minus(Duration.ofDays(retentionDays));
    final int deleted = new QDCaptureRequest()
      .requestedAt.before(before)
      .delete();
    if (deleted > 0) {
      log.info("deleted {} capture_request rows older than {} days", deleted, retentionDays);
    }
    return deleted;
  }

  /**
   * Delete minute-level usage data beyond its configured retention window.
   */
  public int cleanupUserUsage() {
    final int retentionDays = Config.getInt("insight.userUsage.retentionDays", 90);
    final Instant before = Instant.now().minus(Duration.ofDays(retentionDays));
    final int deleted = new QDUserUsage()
      .minuteAt.before(before)
      .delete();
    if (deleted > 0) {
      log.info("deleted {} user_usage rows older than {} days", deleted, retentionDays);
    }
    return deleted;
  }

  private void cleanup(String prefix, int days) {

    final String sql = sql(schemaName, prefix);
    final List<String> names = DB.sqlQuery(sql)
      .setLabel("listPartitionNames")
      .mapToScalar(String.class)
      .findList();

    String suffix = LocalDate.now().minusDays(days).toString().replace('-', '_');
    String min = prefix + "_" + suffix;

    log.trace("min partition {}", min);

    for (String name : names) {
      if (name.compareTo(min) < 0) {
        dropTable(name);
      } else {
        log.trace("keeping partition {}", name);
      }
    }
  }

  private void dropTable(String name) {
    log.info("drop partition {}", name);
    DB.sqlUpdate("drop table " + name).executeNow();
    count++;
  }

  private String sql(String schemaName, String tableName) {
    return "select inhrelid::regclass AS child " +
      "from pg_catalog.pg_inherits " +
      "where inhparent = '" + schemaName + "." + tableName + "'::regclass " +
      "order by child";
  }
}
