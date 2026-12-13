-- apply changes
create table ebean_insight.gauge_app_m60 (
  event_time                    timestamptz not null,
  app_id                        integer not null,
  env_id                        integer not null,
  minutes                       integer not null,
  total                         decimal(28,6) not null,
  metric_name                   varchar not null,
  constraint uq_gauge_app_m60_app_id_env_id_metric_name_event_time unique (app_id,env_id,metric_name,event_time)
) partition by range (event_time);

create table ebean_insight.gauge_app_m60_default partition of ebean_insight.gauge_app_m60 default;

select partition('day', 'gauge_app_m60', 4);
