-- apply alter tables
alter table ebean_insight.gauge_d1 add column if not exists pod_id integer;
alter table ebean_insight.gauge_m1 add column if not exists pod_id integer;
alter table ebean_insight.gauge_m10 add column if not exists pod_id integer;
alter table ebean_insight.gauge_m60 add column if not exists pod_id integer;
-- foreign keys and indices
create index if not exists ix_gauge_m1_app_id_event_time on ebean_insight.gauge_m1 (app_id,event_time);
