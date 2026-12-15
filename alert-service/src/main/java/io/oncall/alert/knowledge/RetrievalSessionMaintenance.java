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
