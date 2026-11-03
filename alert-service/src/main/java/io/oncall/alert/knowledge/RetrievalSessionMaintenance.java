package io.oncall.alert.knowledge;

import java.sql.Timestamp;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Component
public class RetrievalSessionMaintenance {
  private static final Logger LOG = LoggerFactory.getLogger(RetrievalSessionMaintenance.class);
  private final JdbcTemplate jdbc;
  private final TransactionTemplate transaction;

  public RetrievalSessionMaintenance(JdbcTemplate jdbc, PlatformTransactionManager manager) {
    this.jdbc = jdbc;
    this.transaction = new TransactionTemplate(manager);
  }

  @Scheduled(
      fixedDelayString = "${oncall.vector.session-cleanup-delay-ms:60000}",
      initialDelay = 60000)
  public void cleanup() {
    try {
      transaction.executeWithoutResult(
          tx -> {
            var ids =
                jdbc.queryForList(
                    "SELECT id FROM kb_retrieval_session WHERE expires_at<? ORDER BY expires_at,id LIMIT 100 FOR UPDATE",
                    String.class,
                    Timestamp.from(Instant.now()));
            for (String id : ids) {
              jdbc.update("DELETE FROM kb_retrieval_hit WHERE session_id=?", id);
              jdbc.update(
                  "DELETE FROM kb_retrieval_session WHERE id=? AND expires_at<?",
                  id,
                  Timestamp.from(Instant.now()));
            }
          });
    } catch (Exception e) {
      LOG.warn("检索会话清理待重试 type={}", e.getClass().getSimpleName());
    }
  }
}
