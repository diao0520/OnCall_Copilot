/*
 * Copyright 2026 mumu
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.oncall.alert.analytics.internal;

import io.oncall.alert.security.ScopeAccess;
import io.micrometer.core.instrument.MeterRegistry;
import io.oncall.alert.analytics.api.CostLedger;
import io.oncall.alert.incident.IncidentStatus;
import io.oncall.alert.platform.SqlDialect;
import io.oncall.common.BusinessException;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Repository;

@Repository
@EnableConfigurationProperties(CostPricing.class)
public class AnalyticsRepository implements CostLedger {
  private static final int TRACE_SIZE = 50;
  private static final Set<String> ENVIRONMENTS = Set.of("dev", "test", "staging", "prod");
  private final ScopeAccess scope;
  private final NamedParameterJdbcTemplate jdbc;
  private final CostPricing pricing;
  private final MeterRegistry metrics;

  public AnalyticsRepository(
      NamedParameterJdbcTemplate jdbc,
      CostPricing pricing,
      MeterRegistry metrics,
      ScopeAccess scope) {
    this.scope = scope;
    this.jdbc = jdbc;
    this.pricing = pricing;
    this.metrics = metrics;
  }

  @Override
  public void record(
      String sessionId,
      String model,
      String provider,
      Long inputTokens,
      Long outputTokens,
      BigDecimal actualAmount,
      String actualCurrency) {
    BigDecimal estimate = pricing.estimate(model, provider, inputTokens, outputTokens);
    try {
      jdbc.update(
          """
          INSERT INTO llm_usage(id,session_id,model,provider,input_tokens,output_tokens,
              cost_estimate,estimate_currency,cost_actual,actual_currency,recorded_at)
          VALUES(:id,:session,:model,:provider,:input,:output,:estimate,:estimateCurrency,
              :actual,:actualCurrency,:at)
          """,
          new MapSqlParameterSource("id", UUID.randomUUID().toString())
              .addValue("session", sessionId)
              .addValue("model", model)
              .addValue("provider", provider)
              .addValue("input", inputTokens)
              .addValue("output", outputTokens)
              .addValue("estimate", estimate)
              .addValue("estimateCurrency", estimate == null ? null : pricing.currency())
              .addValue("actual", actualAmount)
              .addValue("actualCurrency", actualCurrency)
              .addValue("at", Timestamp.from(Instant.now())));
    } catch (DataAccessException unavailable) {
      metrics.counter("oncall.llm.ledger.write.failures").increment();
      org.slf4j.LoggerFactory.getLogger(AnalyticsRepository.class)
          .warn("模型用量台账写入失败 sessionId={}", sessionId);
    }
    if (inputTokens != null)
      metrics.counter("oncall.llm.tokens", "kind", "input").increment(inputTokens);
    if (outputTokens != null)
      metrics.counter("oncall.llm.tokens", "kind", "output").increment(outputTokens);
    if (estimate != null)
      metrics
          .counter("oncall.llm.cost", "kind", "estimate", "currency", pricing.currency())
          .increment(estimate.doubleValue());
    if (actualAmount != null)
      metrics
          .counter("oncall.llm.cost", "kind", "actual", "currency", actualCurrency)
          .increment(actualAmount.doubleValue());
  }

  public record Total(
      String sessionId,
      String model,
      String provider,
      long calls,
      long inputTokenReports,
      long outputTokenReports,
      BigDecimal inputTokens,
      BigDecimal outputTokens,
      long estimateReports,
      BigDecimal costEstimate,
      String estimateCurrency,
      long actualReports,
      BigDecimal costActual,
      String actualCurrency) {}

  public List<Total> totals(Instant since, String sessionId, boolean groupBySession, int limit) {
    String session = groupBySession || sessionId != null ? "session_id" : "NULL";
    String group = groupBySession || sessionId != null ? "session_id," : "";
    return jdbc.query(
        "SELECT "
            + session
            + " AS grouped_session,model,provider,COUNT(*) AS calls,"
            + "COUNT(input_tokens) AS input_reports,COUNT(output_tokens) AS output_reports,"
            + "SUM(input_tokens) AS input_sum,SUM(output_tokens) AS output_sum,"
            + "COUNT(cost_estimate) AS estimates,SUM(cost_estimate) AS estimate_sum,estimate_currency,"
            + "COUNT(cost_actual) AS actuals,SUM(cost_actual) AS actual_sum,actual_currency"
            + " FROM llm_usage WHERE recorded_at>=:since"
            + (sessionId == null ? "" : " AND session_id=:sessionId")
            + " GROUP BY "
            + group
            + "provider,model,estimate_currency,actual_currency"
            + " ORDER BY MAX(recorded_at) DESC,grouped_session,provider,model,estimate_currency,actual_currency"
            + " LIMIT :limit",
        new MapSqlParameterSource("since", Timestamp.from(since))
            .addValue("sessionId", sessionId)
            .addValue("limit", limit),
        (row, index) ->
            new Total(
                row.getString("grouped_session"),
                row.getString("model"),
                row.getString("provider"),
                row.getLong("calls"),
                row.getLong("input_reports"),
                row.getLong("output_reports"),
                row.getBigDecimal("input_sum"),
                row.getBigDecimal("output_sum"),
                row.getLong("estimates"),
                row.getBigDecimal("estimate_sum"),
                row.getString("estimate_currency"),
                row.getLong("actuals"),
                row.getBigDecimal("actual_sum"),
                row.getString("actual_currency")));
  }

  public record ServiceStats(
      String service,
      String environment,
      long incidents,
      long active,
      long closed,
      long activeSev1,
      long activeSev2,
      long unacknowledged,
      Instant oldestUnacknowledgedAt,
      long acknowledgementSamples,
      Double mttaSeconds,
      long recoverySamples,
      Double mttrSeconds) {}

  public record Operations(Instant from, Instant to, List<ServiceStats> groups) {}

  public record Trace(String kind, String id, String parentId, String status, Instant occurredAt) {}

  public record TracePage(List<Trace> items, int page, boolean more) {}

  public Operations operations(
      Instant from, Instant to, String service, String environment, Authentication auth) {
    Instant end = to == null ? Instant.now() : to;
    Instant start = from == null ? end.minus(Duration.ofDays(7)) : from;
    if (!start.isBefore(end)
        || Duration.between(start, end).compareTo(Duration.ofDays(90)) > 0
        || (service != null && !service.matches("[a-z0-9._-]{1,120}"))
        || (environment != null && !ENVIRONMENTS.contains(environment))) {
      throw new BusinessException(400, "INVALID_OPERATIONS_FILTER", "请检查服务、环境和统计时间范围");
    }
    var sql =
        new StringBuilder(
            """
        SELECT service, environment, COUNT(*) AS total,
          SUM(CASE WHEN status IN (:inactiveStates) THEN 0 ELSE 1 END) AS active_count,
          SUM(CASE WHEN status=:closed THEN 1 ELSE 0 END) AS closed_count,
          COUNT(CASE WHEN status NOT IN (:inactiveStates) AND severity='SEV1' THEN 1 END) AS active_sev1,
          COUNT(CASE WHEN status NOT IN (:inactiveStates) AND severity='SEV2' THEN 1 END) AS active_sev2,
          COUNT(CASE WHEN status NOT IN (:inactiveStates) AND (acknowledged_at IS NULL OR status=:open) THEN 1 END) AS unacknowledged,
          MIN(CASE WHEN status NOT IN (:inactiveStates) AND (acknowledged_at IS NULL OR status=:open) THEN first_occurred_at END) AS oldest_unacknowledged,
          COUNT(CASE WHEN acknowledged_at>=first_occurred_at AND acknowledged_at<:end THEN 1 END) AS ack_count,
          AVG(CASE WHEN acknowledged_at>=first_occurred_at AND acknowledged_at<:end
            THEN %s END)/1000000.0 AS mtta,
          COUNT(CASE WHEN resolved_at>=first_occurred_at AND resolved_at<:end THEN 1 END) AS recovery_count,
          AVG(CASE WHEN resolved_at>=first_occurred_at AND resolved_at<:end
            THEN %s END)/1000000.0 AS mttr
        FROM incident WHERE first_occurred_at>=:start AND first_occurred_at<:end
        """
                .formatted(
                    SqlDialect.elapsedMicros("first_occurred_at", "acknowledged_at"),
                    SqlDialect.elapsedMicros("first_occurred_at", "resolved_at")));
    var params =
        new MapSqlParameterSource("start", Timestamp.from(start))
            .addValue("end", Timestamp.from(end))
            .addValue("open", IncidentStatus.OPEN.name())
            .addValue("closed", IncidentStatus.CLOSED.name())
            .addValue(
                "inactiveStates",
                List.of(IncidentStatus.RESOLVED.name(), IncidentStatus.CLOSED.name()));
    if (!scope.admin(auth)) {
      Set<String> services = scope.services(auth);
      Set<String> environments = scope.environments(auth);
      if (services.isEmpty() || environments.isEmpty()) {
        return new Operations(start, end, List.of());
      }
      sql.append(" AND service IN (:services) AND environment IN (:environments)");
      params.addValue("services", services).addValue("environments", environments);
    }
    if (service != null) {
      sql.append(" AND service=:service");
      params.addValue("service", service);
    }
    if (environment != null) {
      sql.append(" AND environment=:environment");
      params.addValue("environment", environment);
    }
    sql.append(" GROUP BY service,environment ORDER BY service,environment");
    var groups =
        jdbc.query(
            sql.toString(),
            params,
            (r, n) -> {
              Timestamp oldest = r.getTimestamp("oldest_unacknowledged");
              return new ServiceStats(
                  r.getString("service"),
                  r.getString("environment"),
                  r.getLong("total"),
                  r.getLong("active_count"),
                  r.getLong("closed_count"),
                  r.getLong("active_sev1"),
                  r.getLong("active_sev2"),
                  r.getLong("unacknowledged"),
                  oldest == null ? null : oldest.toInstant(),
                  r.getLong("ack_count"),
                  r.getObject("mtta", Double.class),
                  r.getLong("recovery_count"),
                  r.getObject("mttr", Double.class));
            });
    return new Operations(start, end, groups);
  }

  public TracePage trace(String id, int page) {
    if (page < 1 || page > 10000) throw new BusinessException(400, "INVALID_TRACE_PAGE", "追踪页码无效");
    var rows =
        jdbc.query(
            """
        SELECT kind,entry_id,parent_id,entry_status,event_at FROM (
          SELECT 'DELIVERY' kind,d.id entry_id,d.event_id parent_id,d.source_code entry_status,d.received_at event_at
            FROM alert_delivery d JOIN incident_alert_rel r ON r.event_id=d.event_id WHERE r.incident_id=:incidentId
          UNION ALL
          SELECT 'REQUEST',d.request_id,d.id,d.source_code,d.received_at
            FROM alert_delivery d JOIN incident_alert_rel r ON r.event_id=d.event_id WHERE r.incident_id=:incidentId
          UNION ALL
          SELECT 'ALERT',a.id,r.incident_id,a.status,a.occurred_at
            FROM alert_event a JOIN incident_alert_rel r ON r.event_id=a.id WHERE r.incident_id=:incidentId
          UNION ALL
          SELECT 'ALERT_OUTBOX',o.event_id,o.alert_event_id,o.status,o.created_at
            FROM outbox_event o JOIN incident_alert_rel r ON r.event_id=o.alert_event_id WHERE r.incident_id=:incidentId
          UNION ALL
          SELECT 'DIAGNOSIS',id,incident_id,status,created_at FROM diagnosis_session WHERE incident_id=:incidentId
          UNION ALL
          SELECT 'APPROVAL',id,incident_id,status,created_at FROM approval_request WHERE incident_id=:incidentId
          UNION ALL
          SELECT 'WORK_ORDER',id,approval_id,status,created_at FROM work_order WHERE incident_id=:incidentId
          UNION ALL
          SELECT 'RECOVERY_CHECK',id,work_order_id,result,created_at FROM recovery_check WHERE incident_id=:incidentId
          UNION ALL
          SELECT 'RECOVERY_OVERRIDE',id,work_order_id,status,created_at FROM recovery_override WHERE incident_id=:incidentId
          UNION ALL
          SELECT 'POSTMORTEM',id,incident_id,status,created_at FROM postmortem WHERE incident_id=:incidentId
          UNION ALL
          SELECT 'POSTMORTEM_REVISION',r.id,r.postmortem_id,r.status,r.created_at
            FROM postmortem_revision r JOIN postmortem p ON p.id=r.postmortem_id WHERE p.incident_id=:incidentId
          UNION ALL
          SELECT 'KNOWLEDGE_BACKFILL',r.kb_version_id,r.id,r.index_status,r.created_at
            FROM postmortem_revision r JOIN postmortem p ON p.id=r.postmortem_id
            WHERE p.incident_id=:incidentId AND r.kb_version_id IS NOT NULL
          UNION ALL
          SELECT 'NOTIFICATION',id,incident_id,status,created_at FROM notification_task WHERE incident_id=:incidentId
        ) AS entries ORDER BY event_at DESC,kind,entry_id
        """
                + SqlDialect.NAMED_PAGE_LIMIT_OFFSET,
            new MapSqlParameterSource("incidentId", id)
                .addValue("size", TRACE_SIZE + 1)
                .addValue("offset", (page - 1) * TRACE_SIZE),
            (r, n) ->
                new Trace(
                    r.getString("kind"),
                    r.getString("entry_id"),
                    r.getString("parent_id"),
                    r.getString("entry_status"),
                    r.getTimestamp("event_at").toInstant()));
    return new TracePage(rows.stream().limit(TRACE_SIZE).toList(), page, rows.size() > TRACE_SIZE);
  }
}
