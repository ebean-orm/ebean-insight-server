-- foreign keys and indices
create index ix_query_plan_shape_history on ebean_insight.query_plan
  (app_id, env_id, hash, when_captured, id) where plan_shape_hash is not null;
