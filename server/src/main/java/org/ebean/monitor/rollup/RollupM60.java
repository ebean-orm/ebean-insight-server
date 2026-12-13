package org.ebean.monitor.rollup;

import io.ebean.DB;
import org.ebean.monitor.domain.DGaugeRollup;
import org.ebean.monitor.domain.DGaugeRollupM60;
import org.ebean.monitor.domain.DTimedAgg;
import org.ebean.monitor.domain.DTimedRollupM60;

import java.time.Instant;

public class RollupM60 extends RollupMBase {

  public RollupM60(Instant endTime) {
    super(endTime, 60);
  }

  @Override
  String label() {
    return "M60";
  }

  protected String baseTableTimed() {
    return "timed_m10";
  }

  @Override
  void saveTimed(DTimedAgg timed) {
    timedCount++;
    new DTimedRollupM60(endTime, timed).save();
  }

  @Override
  String baseTableGauge() {
    return "gauge_m10";
  }

  @Override
  void saveGauge(DGaugeRollup gauge) {
    gaugeCount++;
    new DGaugeRollupM60(endTime, gauge).save();
  }

  @Override
  void rollupJvm() {
    // Include the previous hour's final minute as a counter baseline, not an observation.
    DB.sqlUpdate("""
      with pods as (
        select g.event_time, g.app_id, g.env_id, g.pod_id, m.name,
               case when m.name like 'jvm.memory.%' then sum(g.total) / nullif(sum(g.count), 0)
                    else max(g.max) end as value
        from ebean_insight.gauge_m1 g
        join ebean_insight.app_metric m on m.id = g.metric_id
        where g.event_time between :start and :end
          and g.pod_id is not null
          and m.name in ('jvm.memory.heap.used', 'jvm.memory.process.vmrss',
                         'jvm.cgroup.cpu.userMicros', 'jvm.cgroup.cpu.systemMicros')
        group by g.event_time, g.app_id, g.env_id, g.pod_id, m.name
      ), steps as (
        select *, lag(value) over w as previous, lag(event_time) over w as previous_time
        from pods window w as (partition by app_id, env_id, pod_id, name order by event_time)
      ), readings as (
        select *, case when name like 'jvm.memory.%' then value
                       when event_time - previous_time = interval '1 minute' and value >= previous
                         then value - previous end as reading
        from steps where event_time > :start
      ), minutes as (
        select event_time, app_id, coalesce(env_id, 0) as env_id, name, sum(reading) as value
        from readings where reading is not null
        group by grouping sets ((event_time, app_id, env_id, name), (event_time, app_id, name))
      )
      insert into ebean_insight.gauge_app_m60 (event_time, app_id, env_id, metric_name, total, minutes)
      select :end, app_id, env_id, name, sum(value), count(*) from minutes group by app_id, env_id, name
      on conflict (app_id, env_id, metric_name, event_time) do update
      set total = excluded.total, minutes = excluded.minutes
      """)
      .setParameter("start", startTime)
      .setParameter("end", endTime)
      .execute();
  }
}
