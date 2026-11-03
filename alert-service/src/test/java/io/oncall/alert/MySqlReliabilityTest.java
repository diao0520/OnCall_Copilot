package io.oncall.alert;

import static org.assertj.core.api.Assertions.*;

import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest(
    properties = {
      "oncall.worker-enabled=false",
      "oncall.messaging.mode=local",
      "oncall.notification.enabled=false"
    })
@ActiveProfiles("mysql")
@EnabledIfEnvironmentVariable(named = "ONCALL_MYSQL_RELIABILITY_TEST", matches = "true")
class MySqlReliabilityTest {
  @Autowired JdbcTemplate jdbc;
  @Autowired AlertIngestion ingestion;
  @Autowired IncidentAggregator aggregator;
  @Autowired PlatformTransactionManager manager;

  @Test
  void allProjectTablesUseInnoDbAndExpectedForeignKeysExist() {
    assertThat(jdbc.queryForObject("SELECT @@session.time_zone", String.class)).isEqualTo("+00:00");
    var engines =
        jdbc.queryForList(
            "SELECT ENGINE FROM information_schema.tables WHERE table_schema=DATABASE()",
            String.class);
    assertThat(engines).hasSize(34).allMatch(engine -> engine.equalsIgnoreCase("InnoDB"));
    assertThat(jdbc.queryForObject("SELECT @@session.default_storage_engine", String.class))
        .isEqualToIgnoringCase("InnoDB");
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM information_schema.REFERENTIAL_CONSTRAINTS WHERE CONSTRAINT_SCHEMA=DATABASE()",
                Integer.class))
        .isEqualTo(24);
  }

  @Test
  void rollbackRemovesIngestionAggregationTimelineAndConsumerSideEffects() {
    String token = UUID.randomUUID().toString(), service = "rollback-" + token;
    String messageId = UUID.randomUUID().toString();
    var alert =
        new GenericAlert(
            token,
            "FIRING",
            "SEV2",
            "MySQL rollback verification",
            "ROLLBACK_CHECK",
            service,
            "dev",
            "mysql-validation",
            "validation",
            "pod-1",
            Instant.now(),
            Instant.now());
    var eventId = new AtomicReference<String>();
    assertThatThrownBy(
            () ->
                new TransactionTemplate(manager)
                    .executeWithoutResult(
                        tx -> {
                          ingestion.accept("generic-demo", token, alert, token);
                          String id =
                              jdbc.queryForObject(
                                  "SELECT id FROM alert_event WHERE source_event_id=?",
                                  String.class,
                                  token);
                          eventId.set(id);
                          aggregator.consume(id);
                          jdbc.update(
                              "INSERT INTO processed_event(event_id,processed_at) VALUES(?,CURRENT_TIMESTAMP)",
                              messageId);
                          jdbc.update(
                              "UPDATE outbox_event SET status='PUBLISHED' WHERE alert_event_id=?",
                              id);
                          assertThat(
                                  jdbc.queryForObject(
                                      "SELECT COUNT(*) FROM incident WHERE service=?",
                                      Integer.class,
                                      service))
                              .isEqualTo(1);
                          throw new IntentionalRollback();
                        }))
        .isInstanceOf(IntentionalRollback.class);
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM alert_event WHERE source_event_id=?", Integer.class, token))
        .isZero();
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM alert_delivery WHERE request_id=?", Integer.class, token))
        .isZero();
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM webhook_nonce WHERE nonce=?", Integer.class, token))
        .isZero();
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM outbox_event WHERE alert_event_id=?",
                Integer.class,
                eventId.get()))
        .isZero();
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM processed_event WHERE event_id=?", Integer.class, messageId))
        .isZero();
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM incident WHERE service=?", Integer.class, service))
        .isZero();
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM incident_alert_rel WHERE event_id=?",
                Integer.class,
                eventId.get()))
        .isZero();
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM active_incident_group WHERE group_key=?",
                Integer.class,
                alert.groupKey()))
        .isZero();
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM alert_signal WHERE signal_key=?",
                Integer.class,
                alert.signalKey("generic-demo")))
        .isZero();
  }

  @Test
  void databaseRejectsOrphanDelivery() {
    String id = UUID.randomUUID().toString();
    assertThatThrownBy(
            () ->
                jdbc.update(
                    "INSERT INTO alert_delivery(id,source_code,event_id,request_id,duplicate_delivery,received_at) VALUES(?,'generic-demo',?,?,FALSE,CURRENT_TIMESTAMP)",
                    id,
                    UUID.randomUUID().toString(),
                    id))
        .isInstanceOf(DataIntegrityViolationException.class);
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM alert_delivery WHERE id=?", Integer.class, id))
        .isZero();
  }

  private static final class IntentionalRollback extends RuntimeException {}

  @Test
  void everyProjectTableAndColumnHasADescription() {
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM information_schema.tables WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME<>'flyway_schema_history'",
                Integer.class))
        .isEqualTo(33);
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM information_schema.tables WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME<>'flyway_schema_history' AND TRIM(TABLE_COMMENT)=''",
                Integer.class))
        .isZero();
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM information_schema.columns WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME<>'flyway_schema_history'",
                Integer.class))
        .isEqualTo(279);
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM information_schema.columns WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME<>'flyway_schema_history' AND TRIM(COLUMN_COMMENT)=''",
                Integer.class))
        .isZero();
    assertThat(
            jdbc.queryForObject(
                "SELECT EXTRA FROM information_schema.columns WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='incident_timeline' AND COLUMN_NAME='sequence_id'",
                String.class))
        .contains("auto_increment");
  }
}
