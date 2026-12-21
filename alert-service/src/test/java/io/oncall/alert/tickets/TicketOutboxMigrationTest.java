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
package io.oncall.alert.tickets;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

class TicketOutboxMigrationTest {
  @Test
  void upgradeKeepsExistingEventIdsAndAcceptsOldWriters() {
    var source =
        new DriverManagerDataSource(
            "jdbc:h2:mem:ticket-outbox-upgrade;MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
    var jdbc = new JdbcTemplate(source);
    jdbc.execute(
        """
        CREATE TABLE ticket_outbox (
          id VARCHAR(36) PRIMARY KEY, incident_id VARCHAR(36) NOT NULL,
          work_order_id VARCHAR(36) NOT NULL, event_type VARCHAR(40) NOT NULL,
          status VARCHAR(24) NOT NULL, created_at TIMESTAMP(6) NOT NULL
        )
        """);
    insertOldRow(jdbc, "existing");
    new ResourceDatabasePopulator(
            new ClassPathResource("db/migration/common/V52__ticket_outbox_delivery.sql"))
        .execute(source);
    insertOldRow(jdbc, "old-writer");

    var outbox =
        new TicketOutbox(
            new TicketPersistence(
                new org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate(jdbc)),
            new DataSourceTransactionManager(source));
    assertThat(outbox.candidates()).containsExactlyInAnyOrder("existing", "old-writer");
    var claim = outbox.claim("existing", 30);
    assertThat(claim.event().eventId()).isEqualTo("existing");
    assertThat(claim.event().eventType()).isEqualTo("TICKET_CREATED");
    assertThat(claim.previousFailures()).isZero();
    assertThat(outbox.claim("existing", 30)).isNull();
  }

  private void insertOldRow(JdbcTemplate jdbc, String id) {
    jdbc.update(
        """
        INSERT INTO ticket_outbox(id,incident_id,work_order_id,event_type,status,created_at)
        VALUES(?,'incident','work','TICKET_CREATED','NEW',CURRENT_TIMESTAMP)
        """,
        id);
  }
}
