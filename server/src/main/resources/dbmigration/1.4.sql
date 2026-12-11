-- drop dependencies
drop index if exists ix_gauge_d1_app_id;
drop index if exists ix_gauge_m10_app_id;
drop index if exists ix_gauge_m60_app_id;
drop index if exists ix_timed_d1_app_id;
drop index if exists ix_timed_m10_app_id;
drop index if exists ix_timed_m60_app_id;
drop index if exists ix_timed_m1_app_id;
-- foreign keys and indices
create index if not exists ix_gauge_entry_app_id_event_time on ebean_insight.gauge_entry (app_id,event_time);
create index if not exists ix_gauge_d1_app_id_event_time on ebean_insight.gauge_d1 (app_id,event_time);
create index if not exists ix_gauge_m10_app_id_event_time on ebean_insight.gauge_m10 (app_id,event_time);
create index if not exists ix_gauge_m60_app_id_event_time on ebean_insight.gauge_m60 (app_id,event_time);
create index if not exists ix_timed_d1_app_id_event_time on ebean_insight.timed_d1 (app_id,event_time);
create index if not exists ix_timed_m1_app_id_event_time on ebean_insight.timed_m1 (app_id,event_time);
create index if not exists ix_timed_m10_app_id_event_time on ebean_insight.timed_m10 (app_id,event_time);
create index if not exists ix_timed_m60_app_id_event_time on ebean_insight.timed_m60 (app_id,event_time);
