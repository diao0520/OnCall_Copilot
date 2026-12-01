package io.oncall.alert.knowledge;

import io.oncall.alert.platform.WorkerSchedulers;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Component
public class RetrievalSessionMaintenance {
  private static final Logger LOG = LoggerFactory.getLogger(RetrievalSessionMaintenance.class);
  private final KnowledgeRepository repository;
  private final TransactionTemplate transaction;

  public RetrievalSessionMaintenance(
      KnowledgeRepository repository, PlatformTransactionManager manager) {
    this.repository = repository;
    this.transaction = new TransactionTemplate(manager);
  }

  @Scheduled(
      scheduler = WorkerSchedulers.BACKGROUND,
      fixedDelayString = "${oncall.vector.session-cleanup-delay-ms:60000}",
      initialDelay = 60000)
  public void cleanup() {
    try {
      transaction.executeWithoutResult(tx -> repository.deleteExpiredRetrievalSessions());
    } catch (Exception e) {
      LOG.warn("检索会话清理待重试 type={}", e.getClass().getSimpleName());
    }
  }
}
