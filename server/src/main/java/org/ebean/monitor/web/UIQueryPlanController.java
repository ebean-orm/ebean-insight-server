package org.ebean.monitor.web;

import io.avaje.htmx.api.Html;
import io.avaje.http.api.Controller;
import io.avaje.http.api.Get;
import io.avaje.http.api.Path;
import io.avaje.http.api.QueryParam;
import io.avaje.jsonb.Jsonb;
import org.ebean.monitor.v1.model.QueryPlan;
import org.ebean.monitor.v1.model.QueryPlanSummary;
import org.ebean.monitor.v1.web.V1QueryService;
import org.ebean.monitor.web.view.Breadcrumb;
import org.ebean.monitor.web.view.QueryPlanView;
import org.ebean.monitor.web.view.QueryPlanView.SiblingRow;
import org.jspecify.annotations.Nullable;

import java.time.ZoneOffset;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;

import static org.ebean.monitor.web.UIMetricDetailController.formatMs;

/**
 * Single captured query-plan drill-down page, reached by clicking a row in
 * the "recently captured query plans" table on {@link UIMetricDetailController}.
 * <p>
 * Shows the plan's SQL/bind values and renders the captured EXPLAIN text via
 * the PEV2 visualizer (in an isolated iframe so its required Bootstrap CSS
 * doesn't leak into the rest of the Pico.css-based dashboard), plus a list of
 * sibling captures for the same (env, hash) so an older/regressed capture is
 * one click away.
 */
@Html
@Controller
@Path("/ux")
public class UIQueryPlanController {

  private static final int SIBLINGS_LIMIT = 20;

  private static final DateTimeFormatter CAPTURED_FORMAT =
    DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.US).withZone(ZoneOffset.UTC);

  private final V1QueryService service;
  private final Jsonb jsonb;

  public UIQueryPlanController(V1QueryService service, Jsonb jsonb) {
    this.service = service;
    this.jsonb = jsonb;
  }

  @Get("query-plan")
  QueryPlanView queryPlan(@QueryParam("id") long id,
                          @QueryParam("env") @Nullable String env,
                          @QueryParam("range") String range,
                          @QueryParam("from") String fromParam,
                          @QueryParam("to") String toParam,
                          @QueryParam("tz") @Nullable String timezone) {
    final QueryPlan plan = service.getPlan(id);
    final var context = service.getPlanContext(id);
    final String appName = context.appName();
    final String returnEnv = env == null ? plan.envName() : env;
    final Instant from = UIQueryTotalController.parseInstant(fromParam, "from");
    final Instant to = UIQueryTotalController.parseInstant(toParam, "to");
    if ((from == null) != (to == null)) {
      throw new io.avaje.jex.http.BadRequestException("Both from and to timestamps are required");
    }

    final String rangeKey = UIQueryTotalController.rangeKey(range, from, to);
    final Breadcrumb breadcrumb = new Breadcrumb(List.of(
      new Breadcrumb.Item(UIQueryTotalController.metricDetailUrl(
        appName, returnEnv, rangeKey, plan.label(), from, to, timezone), plan.label()),
      new Breadcrumb.Item("Query plan")));

    final List<QueryPlanSummary> siblingSummaries = service.listPlans(
      appName, plan.envName(), null, plan.hash(), null, null, null, null, SIBLINGS_LIMIT);
    final List<SiblingRow> siblings = siblingSummaries.stream()
      .map(s -> new SiblingRow(s.id(), UIQueryTotalController.queryPlanUrl(s.id(), returnEnv, rangeKey, from, to, timezone),
        CAPTURED_FORMAT.format(s.whenCaptured()), formatMs(s.queryTimeMicros()), s.id() == id,
        s.id() == id ? context.shapeChanged() : Boolean.TRUE.equals(s.shapeChanged())))
      .toList();

    return new QueryPlanView(breadcrumb, plan.id(), appName, plan.envName(), plan.label(), plan.hash(),
      CAPTURED_FORMAT.format(plan.whenCaptured()), formatMs(plan.queryTimeMicros()),
      formatNum(plan.captureCount()), context.shapeChanged(), plan.sql(), plan.bind(),
      plan.bind() != null && !plan.bind().isBlank(), toPlanDataJson(plan), siblings);
  }

  private String toPlanDataJson(QueryPlan plan) {
    // Neutralise "</script>" (and any other embedded tag) since the plan/sql
    // text is captured verbatim from the target database - this JSON is
    // inlined into a <script type="application/json"> block.
    return jsonb.type(PlanData.class).toJson(new PlanData(plan.plan(), plan.sql()))
      .replace("<", "\\u003c");
  }

  private static String formatNum(long value) {
    return String.format(Locale.US, "%,d", value);
  }
}
