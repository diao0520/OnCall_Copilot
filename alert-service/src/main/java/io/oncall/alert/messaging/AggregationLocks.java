package io.oncall.alert.messaging;

import io.oncall.alert.platform.CapacityStages;
import io.oncall.alert.platform.SqlDialect;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;

/** The coordinator is called after a consumer transaction starts. */
class AggregationLocks {
  private final JdbcTemplate jdbc;
  private final int lockWaitSeconds;

  AggregationLocks(JdbcTemplate jdbc, int lockWaitSeconds) {
    this.jdbc = jdbc;
    this.lockWaitSeconds = lockWaitSeconds;
  }

  boolean enter() {
    boolean mysql =
        Boolean.TRUE.equals(
            jdbc.execute(
                (ConnectionCallback<Boolean>)
                    connection -> {
                      if (!SqlDialect.isMySql(connection)) return false;
                      SqlDialect.setMysqlLockWait(connection, lockWaitSeconds);
                      return true;
                    }));
    long started = System.nanoTime();
    jdbc.queryForObject(
        "SELECT id FROM dispatcher_lock WHERE id=1" + SqlDialect.rowLock(mysql), Integer.class);
    CapacityStages.elapsed("lock", started);
    return mysql;
  }

  void group(String group, String environment, String cluster, boolean legacySignal) {
    long started = System.nanoTime();
    jdbc.queryForObject(
        "SELECT id FROM notification_policy_gate WHERE id=1" + SqlDialect.rowLock(!legacySignal),
        Integer.class);
    CapacityStages.elapsed("policy_lock", started);
    started = System.nanoTime();
    if (!legacySignal) lockPolicyScope(environment, cluster);
    CapacityStages.elapsed("policy_scope", started);
    started = System.nanoTime();
    lockKey("GROUP", group);
    CapacityStages.elapsed("group_lock", started);
  }

  private void lockPolicyScope(String environment, String cluster) {
    boolean coupled =
        Boolean.TRUE.equals(
            jdbc.queryForObject(
                """
        SELECT EXISTS(
          SELECT 1 FROM dependency_rule WHERE environment=? AND cluster_name=? AND enabled=TRUE
          UNION ALL
          SELECT 1 FROM incident i JOIN incident_auto_relation a ON a.primary_incident_id=i.id
            WHERE i.environment=? AND i.cluster_name=?
        )
        """,
                Boolean.class,
                environment,
                cluster,
                environment,
                cluster));
    if (coupled)
      jdbc.update(
          "INSERT INTO aggregation_policy_scope(environment,cluster_name) VALUES(?,?)"
              + SqlDialect.MYSQL_DUPLICATE_KEY_UPDATE
              + "environment=aggregation_policy_scope.environment",
          environment,
          cluster);
  }

  void quarantine(String hash) {
    lockKey("QUARANTINE", hash);
  }

  private void lockKey(String type, String key) {
    jdbc.update(
        "INSERT INTO aggregation_lock(lock_type,lock_key) VALUES(?,?)"
            + SqlDialect.MYSQL_DUPLICATE_KEY_UPDATE
            + "lock_key=aggregation_lock.lock_key",
        type,
        key);
  }
}
