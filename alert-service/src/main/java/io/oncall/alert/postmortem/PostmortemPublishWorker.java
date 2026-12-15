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
package io.oncall.alert.postmortem;

import io.oncall.alert.knowledge.DocumentStatus;
import io.oncall.alert.knowledge.ManagedPostmortemKnowledge;
import io.oncall.alert.knowledge.vector.VectorIndexService;
import io.oncall.alert.knowledge.vector.VectorIndexStatus;
import io.oncall.alert.knowledge.vector.VectorProperties;
import io.oncall.alert.platform.WorkerSchedulers;
import java.util.*;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class PostmortemPublishWorker {
  private final PostmortemService service;
  private final VectorIndexService vectors;
  private final ManagedPostmortemKnowledge knowledge;
  private final VectorProperties properties;
  private final boolean enabled;

  public PostmortemPublishWorker(
      PostmortemService service,
      VectorIndexService vectors,
      ManagedPostmortemKnowledge knowledge,
      VectorProperties properties,
      PostmortemProperties workerProperties) {
    this.service = service;
    this.vectors = vectors;
    this.knowledge = knowledge;
    this.properties = properties;
    this.enabled = workerProperties.workerEnabled();
  }

  @Scheduled(
      scheduler = WorkerSchedulers.BACKGROUND,
      fixedDelayString = "${oncall.postmortem.worker-delay-ms:1000}")
  public void scheduled() {
    if (enabled)
      try {
        dispatch();
      } catch (RuntimeException e) {
        org.slf4j.LoggerFactory.getLogger(getClass())
            .warn("复盘回灌调度失败 type={}", e.getClass().getSimpleName());
      }
  }

  public void dispatch() {
    var ids = service.repository.pendingBackfill();
    for (String id : ids)
      try {
        service.tx.executeWithoutResult(
            t -> {
              service.lock();
              var rows = service.repository.pendingBackfill(id);
              if (rows.isEmpty()) return;
              var r = rows.getFirst();
              var p = service.repository.root(r.postmortemId());
              var auth = service.access.require(service.access.current(r.reviewerId()), "APPROVE");
              service.incident(p.incidentId(), auth);
              service.participants(p, r);
              if (!properties.enabled()) {
                state(
                    r,
                    r.indexStatus(),
                    PostmortemIndexStatus.WAITING_CONFIGURATION,
                    "VECTOR_NOT_CONFIGURED");
                return;
              }
              PostmortemIndexStatus indexStage = r.indexStatus();
              String version = r.kbVersionId();
              String chunkStatus = knowledge.chunkStatus(version);
              if (DocumentStatus.FAILED.matches(chunkStatus)) {
                state(r, indexStage, PostmortemIndexStatus.FAILED, "POSTMORTEM_CHUNKING_FAILED");
                return;
              }
              if (!DocumentStatus.CHUNKED.matches(chunkStatus)) return;
              String document = r.kbDocumentId();
              String index = r.indexId();
              if (index == null) {
                if (!indexStage.canAdvanceTo(PostmortemIndexStatus.INDEXING)) return;
                var accepted =
                    vectors.enqueueManaged(
                        document,
                        new VectorIndexService.Request(
                            version, knowledge.documentVersion(document)),
                        auth,
                        p.id());
                index = accepted.indexId();
                service.repository.attachVectorIndex(id, index);
                indexStage = PostmortemIndexStatus.INDEXING;
              }
              String status = knowledge.indexStatus(index);
              if (VectorIndexStatus.FAILED.matches(status)) {
                state(r, indexStage, PostmortemIndexStatus.FAILED, "POSTMORTEM_VECTOR_FAILED");
                return;
              }
              if (!VectorIndexStatus.READY.matches(status)
                  || !indexStage.canAdvanceTo(PostmortemIndexStatus.READY)) return;
              // Only advance to this revision if no newer published-and-ready revision already owns
              // the active pointer.
              int current = service.repository.latestReadyRevision(p.id());
              if (!knowledge.publishReadyRevision(document, version, r.revision() >= current))
                return;
              state(r, indexStage, PostmortemIndexStatus.READY, null);
              service.history(
                  p.id(), r.revision(), "INDEX_READY", auth.getName(), "已审核复盘索引就绪并开放检索");
              service.incidents.timeline(
                  p.incidentId(),
                  "POSTMORTEM_PUBLISHED",
                  "复盘 " + p.id() + " 知识版本 " + version + " 已就绪",
                  auth.getName());
            });
      } catch (RuntimeException e) {
        service.tx.executeWithoutResult(
            t -> {
              service.lock();
              service.repository.failBackfill(id);
            });
      }
  }

  private void state(
      PostmortemRepository.RevisionRow row,
      PostmortemIndexStatus from,
      PostmortemIndexStatus status,
      String code) {
    if (!from.canAdvanceTo(status))
      throw new IllegalStateException("Invalid postmortem index transition");
    service.repository.setIndexStatus(row.id(), status, code);
  }
}
