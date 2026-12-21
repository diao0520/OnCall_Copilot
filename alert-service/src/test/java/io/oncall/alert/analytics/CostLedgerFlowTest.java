/*
 * Copyright 2026 mumu
 *
 * Licensed under the MIT + NO CLAUDE License (MITNC-1.0).
 * SPDX-License-Identifier: LicenseRef-MITNC-1.0
 *
 * You may obtain a copy of the License at
 *
 *     https://github.com/the-shop/mitnc/blob/main/LICENSE
 *
 * Section 2 (NO CLAUDE EXCLUSION AND RESERVATION OF RIGHTS) applies:
 * no license, permission, or right of any kind is granted to any Excluded Party.
 */
package io.oncall.alert.analytics;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import io.oncall.alert.analytics.api.CostLedger;
import java.math.BigDecimal;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(
    properties = {
      "spring.datasource.url=jdbc:h2:mem:cost-ledger;MODE=MySQL;DB_CLOSE_DELAY=-1",
      "oncall.webhook-secret=test-secret-with-at-least-32-characters",
      "oncall.admin-password=test-admin-password",
      "oncall.operator-password=test-operator-password",
      "oncall.worker-enabled=false",
      "oncall.diagnosis.worker-enabled=false",
      "oncall.messaging.mode=local",
      "oncall.notification.enabled=false",
      "oncall.analytics.cost.model=priced-model",
      "oncall.analytics.cost.provider=EXTERNAL",
      "oncall.analytics.cost.currency=USD",
      "oncall.analytics.cost.input-per-million=2.50",
      "oncall.analytics.cost.output-per-million=5.00"
    })
@AutoConfigureMockMvc
class CostLedgerFlowTest {
  @Autowired JdbcTemplate jdbc;
  @Autowired CostLedger costs;
  @Autowired MockMvc mvc;
  @Autowired ObjectMapper mapper;
  @Autowired MeterRegistry metrics;

  @Test
  void storesProviderReceiptSeparatelyAndGroupsWithCoverageCounts() throws Exception {
    String session = seed();
    String second = seed();
    var countedInput = metrics.counter("oncall.llm.tokens", "kind", "input");
    double previousTokens = countedInput.count();
    costs.record(
        session, "priced-model", "EXTERNAL", 100_000L, 200_000L, new BigDecimal("2.75"), "EUR");
    costs.record(session, "priced-model", "EXTERNAL", null, null, null, null);
    costs.record(second, "different-model", "LOCAL", 1L, 2L, null, null);
    assertThat(countedInput.count() - previousTokens).isEqualTo(100_001);
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM llm_usage WHERE session_id=?", Integer.class, session))
        .isEqualTo(2);

    var denied =
        mvc.perform(
                get("/api/v1/analytics/cost").with(httpBasic("operator", "test-operator-password")))
            .andReturn()
            .getResponse();
    assertThat(denied.getStatus()).isEqualTo(403);
    var response =
        mvc.perform(
                get("/api/v1/analytics/cost")
                    .param("sessionId", session)
                    .with(httpBasic("admin", "test-admin-password")))
            .andReturn()
            .getResponse();
    assertThat(response.getStatus()).isEqualTo(200);
    var rows = mapper.readTree(response.getContentAsString()).path("data");
    assertThat(rows).hasSize(2);
    for (var row : rows) {
      assertThat(row.path("sessionId").asText()).isEqualTo(session);
      if (row.path("actualReports").asInt() == 1) {
        assertThat(row.path("costActual").decimalValue()).isEqualByComparingTo("2.75");
        assertThat(row.path("actualCurrency").asText()).isEqualTo("EUR");
        assertThat(row.path("costEstimate").decimalValue()).isEqualByComparingTo("1.25");
        assertThat(row.path("estimateCurrency").asText()).isEqualTo("USD");
        assertThat(row.path("inputTokens").asLong()).isEqualTo(100_000);
      } else {
        assertThat(row.path("costActual").isNull()).isTrue();
        assertThat(row.path("costEstimate").isNull()).isTrue();
        assertThat(row.path("inputTokenReports").asInt()).isZero();
      }
    }
    var grouped =
        mvc.perform(
                get("/api/v1/analytics/cost")
                    .param("groupBy", "session")
                    .with(httpBasic("admin", "test-admin-password")))
            .andReturn()
            .getResponse();
    assertThat(grouped.getStatus()).isEqualTo(200);
    assertThat(mapper.readTree(grouped.getContentAsString()).path("data")).hasSize(3);
  }

  private String seed() {
    String incident = UUID.randomUUID().toString();
    String session = UUID.randomUUID().toString();
    jdbc.update(
        """
        INSERT INTO incident(id,group_key,title,severity,status,service,environment,cluster_name,
          namespace_name,first_occurred_at,last_observed_at)
        VALUES(?,?,'Ledger evidence','SEV2','OPEN','service','dev','test','test',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)
        """,
        incident,
        incident);
    jdbc.update(
        """
        INSERT INTO diagnosis_session(id,incident_id,requested_by,status,stage,snapshot_json,evidence_json,
          model,provider,prompt_version,attempt,created_at)
        VALUES(?,?,'admin','COMPLETED','COMPLETED','{}','[]','fixture','LOCAL','test',1,CURRENT_TIMESTAMP)
        """,
        session,
        incident);
    return session;
  }
}
