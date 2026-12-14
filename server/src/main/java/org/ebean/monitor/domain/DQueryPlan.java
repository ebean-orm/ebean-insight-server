package org.ebean.monitor.domain;

import io.ebean.annotation.DbForeignKey;
import io.ebean.annotation.Index;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;

import java.time.Instant;

/**
 * The "Application" metrics relate to.
 */
@Entity
@Table(name = "ebean_insight.query_plan")
@Index(name = "ix_query_plan_shape_history", definition = """
  create index ix_query_plan_shape_history on ebean_insight.query_plan
    (app_id, env_id, hash, when_captured, id) where plan_shape_hash is not null""")
public class DQueryPlan extends BaseDomain {

  @DbForeignKey(noConstraint = true)
  @ManyToOne
  private final DAppMetric metric;

  @DbForeignKey(noConstraint = true)
  @ManyToOne(optional = false)
  private final DEnv env;

  @DbForeignKey(noConstraint = true)
  @ManyToOne(optional = false)
  private final DApp app;

  @Column
  private String hash;

  @Column
  private String name;
  @Column
  private String kind;
  @Column
  private String type;
  @Column
  private String label;

  @Column
  private long queryTimeMicros;

  @Column
  private long captureCount;

  @Column
  private long captureMicros;

  @Column
  private Instant whenCaptured;

  @Column
  private String sql;
  @Column
  private String bind;
  @Column
  private String plan;

  @Column
  private String planShape;
  @Column
  private String planShapeHash;
  @Column
  private Integer planShapeAlgo;

  public DQueryPlan(DApp app, DEnv env, DAppMetric metric) {
    this.app = app;
    this.env = env;
    this.metric = metric;
  }

  public DAppMetric metric() {
    return metric;
  }

  public DEnv env() {
    return env;
  }

  public DApp app() {
    return app;
  }

  public String hash() {
    return hash;
  }

  public DQueryPlan setHash(String hash) {
    this.hash = hash;
    return this;
  }

  public String label() {
    return label;
  }

  public DQueryPlan setLabel(String label) {
    this.label = label;
    return this;
  }

  public String name() {
    return name;
  }

  public DQueryPlan setName(String name) {
    this.name = name;
    return this;
  }

  public String kind() {
    return kind;
  }

  public DQueryPlan setKind(String kind) {
    this.kind = kind;
    return this;
  }

  public String type() {
    return type;
  }

  public DQueryPlan setType(String type) {
    this.type = type;
    return this;
  }

  public long queryTimeMicros() {
    return queryTimeMicros;
  }

  public DQueryPlan setQueryTimeMicros(long queryTimeMicros) {
    this.queryTimeMicros = queryTimeMicros;
    return this;
  }

  public long captureCount() {
    return captureCount;
  }

  public DQueryPlan setCaptureCount(long captureCount) {
    this.captureCount = captureCount;
    return this;
  }

  public long captureMicros() {
    return captureMicros;
  }

  public DQueryPlan setCaptureMicros(long captureMicros) {
    this.captureMicros = captureMicros;
    return this;
  }

  public Instant whenCaptured() {
    return whenCaptured;
  }

  public DQueryPlan setWhenCaptured(Instant whenCaptured) {
    this.whenCaptured = whenCaptured;
    return this;
  }

  public String sql() {
    return sql;
  }

  public DQueryPlan setSql(String sql) {
    this.sql = sql;
    return this;
  }

  public String bind() {
    return bind;
  }

  public DQueryPlan setBind(String bind) {
    this.bind = bind;
    return this;
  }

  public String plan() {
    return plan;
  }

  public DQueryPlan setPlan(String plan) {
    this.plan = plan;
    return this;
  }

  public String planShape() {
    return planShape;
  }

  public DQueryPlan setPlanShape(String planShape) {
    this.planShape = planShape;
    return this;
  }

  public String planShapeHash() {
    return planShapeHash;
  }

  public DQueryPlan setPlanShapeHash(String planShapeHash) {
    this.planShapeHash = planShapeHash;
    return this;
  }

  public Integer planShapeAlgo() {
    return planShapeAlgo;
  }

  public DQueryPlan setPlanShapeAlgo(Integer planShapeAlgo) {
    this.planShapeAlgo = planShapeAlgo;
    return this;
  }
}
