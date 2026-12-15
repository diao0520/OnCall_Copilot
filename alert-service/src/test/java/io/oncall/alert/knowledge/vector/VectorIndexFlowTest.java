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
package io.oncall.alert.knowledge.vector;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import io.oncall.alert.knowledge.*;
import io.oncall.alert.knowledge.KnowledgeModels.Upload;
import io.oncall.common.BusinessException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest(
    properties = {
      "spring.datasource.url=jdbc:h2:mem:vector-index;MODE=MySQL;DB_CLOSE_DELAY=-1",
      "oncall.webhook-secret=test-secret-with-at-least-32-characters",
      "oncall.admin-password=test-admin-password",
      "oncall.operator-password=test-operator-password",
      "oncall.worker-enabled=false",
      "oncall.messaging.mode=local",
      "oncall.notification.enabled=false",
      "oncall.knowledge.worker-enabled=false",
      "oncall.vector.enabled=true",
      "oncall.embedding.provider=CUSTOM",
      "oncall.vector.worker-enabled=false",
      "oncall.vector.embedding-endpoint=http://127.0.0.1:19191/v1/embeddings",
      "oncall.vector.embedding-model=test-embed",
      "oncall.vector.model-revision=test-r1",
      "oncall.vector.dimension=3",
      "oncall.vector.batch-size=2",
      "oncall.vector.milvus-endpoint=http://127.0.0.1:19530",
      "oncall.vector.collection=oncall_test_vectors"
    })
class VectorIndexFlowTest {
  @Autowired JdbcTemplate jdbc;
  @Autowired KnowledgeService knowledge;
  @Autowired KnowledgeWorker chunker;
  @Autowired VectorIndexService indexes;
  @Autowired VectorIndexWorker worker;
  @Autowired ManagedPostmortemKnowledge managedKnowledge;
  @Autowired PlatformTransactionManager transactionManager;
  @MockBean EmbeddingClient embedding;
  @MockBean MilvusVectorStore store;
  @SpyBean VectorProperties properties;
  private final Authentication admin =
      UsernamePasswordAuthenticationToken.authenticated(
          "admin", "unused", List.of(new SimpleGrantedAuthority("ROLE_ADMIN")));
  private final Authentication operator =
      UsernamePasswordAuthenticationToken.authenticated(
          "operator", "unused", List.of(new SimpleGrantedAuthority("ROLE_ONCALL")));

  @BeforeEach
  void clean() {
    for (String table :
        List.of(
            "kb_vector_index",
            "kb_vector_profile",
            "kb_ingestion_task",
            "kb_chunk_meta",
            "kb_document_version",
            "kb_document")) jdbc.update("DELETE FROM " + table);
    doAnswer(
            call -> {
              List<String> texts = call.getArgument(0);
              return texts.stream().map(t -> List.of(1f, 0f, 0f)).toList();
            })
        .when(embedding)
        .embed(anyList());
  }

  private KnowledgeModels.Accepted document(String service, String env, String visibility) {
    var upload =
        new Upload(
            "Guide",
            "RUNBOOK",
            service,
            env,
            "mysql",
            List.of("pool"),
            "",
            null,
            null,
            visibility,
            "# First\nHikariPool\n## Second\nTimeout",
            "guide.md",
            null);
    var accepted = knowledge.upload(upload, admin);
    chunker.dispatch();
    return accepted;
  }

  private VectorIndexService.Accepted enqueue(KnowledgeModels.Accepted doc) {
    long version = knowledgeVersion(doc.docId());
    return indexes.enqueue(
        doc.docId(), new VectorIndexService.Request(doc.versionId(), version), admin);
  }

  private long knowledgeVersion(String id) {
    return jdbc.queryForObject("SELECT version FROM kb_document WHERE id=?", Long.class, id);
  }

  private String status(String id) {
    return jdbc.queryForObject("SELECT status FROM kb_vector_index WHERE id=?", String.class, id);
  }

  @Test
  void persistsPendingWithoutVectorReadinessOrNetworkAndKeepsContentChunked() {
    var doc = document("order-service", "dev", "SCOPE");
    var index = enqueue(doc);
    assertThat(index.status()).isEqualTo("PENDING");
    assertThat(status(index.indexId())).isEqualTo("PENDING");
    verifyNoInteractions(embedding, store);
    assertThat(
            jdbc.queryForObject(
                "SELECT status FROM kb_document_version WHERE id=?", String.class, doc.versionId()))
        .isEqualTo("CHUNKED");
  }

  @Test
  void allEmbeddingAndMilvusCallsAreOutsideDatabaseTransactionAndReadyIsAtomic() {
    var doc = document("order-service", "dev", "SCOPE");
    var index = enqueue(doc);
    doAnswer(
            call -> {
              assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
              List<String> texts = call.getArgument(0);
              return texts.stream().map(t -> List.of(1f, 0f, 0f)).toList();
            })
        .when(embedding)
        .embed(anyList());
    doAnswer(
            call -> {
              assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
              assertThat(status(index.indexId())).isEqualTo("INDEXING");
              return null;
            })
        .when(store)
        .upsert(any());
    worker.dispatch();
    assertThat(status(index.indexId())).isEqualTo("READY");
    assertThat(
            jdbc.queryForObject(
                "SELECT chunk_count FROM kb_vector_index WHERE id=?",
                Integer.class,
                index.indexId()))
        .isEqualTo(2);
    assertThat(
            jdbc.queryForObject(
                "SELECT active_version_id FROM kb_document WHERE id=?", String.class, doc.docId()))
        .isNull();
  }

  @Test
  void readyIndexCanBeRequestedAgainWithoutChangingVersionOrSendingNetwork() {
    var doc = document("order-service", "dev", "SCOPE");
    var first = enqueue(doc);
    worker.dispatch();
    clearInvocations(embedding, store);
    long version = knowledgeVersion(doc.docId());
    var repeat = enqueue(doc);
    assertThat(repeat.indexId()).isEqualTo(first.indexId());
    assertThat(repeat.status()).isEqualTo("READY");
    assertThat(knowledgeVersion(doc.docId())).isEqualTo(version);
    verifyNoInteractions(embedding, store);
  }

  @Test
  void failedEmbeddingLeavesNoReadyIndexAndExplicitRetryReusesTaskIdentity() {
    var doc = document("order-service", "dev", "SCOPE");
    var index = enqueue(doc);
    doThrow(new IllegalStateException("do not expose endpoint or text"))
        .when(embedding)
        .embed(anyList());
    worker.dispatch();
    assertThat(status(index.indexId())).isEqualTo("FAILED");
    assertThat(indexes.get(index.indexId(), admin).errorCode()).doesNotContain("endpoint");
    verify(store, never()).upsert(any());
    doAnswer(
            call -> {
              List<String> texts = call.getArgument(0);
              return texts.stream().map(t -> List.of(1f, 0f, 0f)).toList();
            })
        .when(embedding)
        .embed(anyList());
    var retry = enqueue(doc);
    assertThat(retry.indexId()).isEqualTo(index.indexId());
    worker.dispatch();
    assertThat(status(index.indexId())).isEqualTo("READY");
  }

  @Test
  void malformedEmbeddingCannotMarkReadyOrWriteVectors() {
    var doc = document("order-service", "dev", "SCOPE");
    var index = enqueue(doc);
    doReturn(List.of(List.of(1f, 0f))).when(embedding).embed(anyList());
    worker.dispatch();
    assertThat(status(index.indexId())).isEqualTo("FAILED");
    verify(store, never()).upsert(any());
  }

  @Test
  void partialUpsertFailureNeverMarksReadyAndRetryHasStableChunkIds() {
    var doc = document("order-service", "dev", "SCOPE");
    var index = enqueue(doc);
    doThrow(new IllegalStateException("controlled milvus failure")).when(store).upsert(any());
    worker.dispatch();
    assertThat(status(index.indexId())).isEqualTo("FAILED");
    doNothing().when(store).upsert(any());
    enqueue(doc);
    worker.dispatch();
    assertThat(status(index.indexId())).isEqualTo("READY");
  }

  @Test
  void staleExpectedVersionAndUnchunkedVersionAreRejected() {
    var doc = document("order-service", "dev", "SCOPE");
    enqueue(doc);
    assertThatThrownBy(
            () ->
                indexes.enqueue(
                    doc.docId(), new VectorIndexService.Request(doc.versionId(), 0L), admin))
        .isInstanceOf(BusinessException.class)
        .hasMessageContaining("更新");
    jdbc.update("UPDATE kb_document_version SET status='UPLOADED' WHERE id=?", doc.versionId());
    assertThatThrownBy(() -> enqueue(doc)).isInstanceOf(BusinessException.class);
  }

  @Test
  void collectionCannotBeReusedForDifferentModelProfile() {
    var doc = document("order-service", "dev", "SCOPE");
    enqueue(doc);
    doReturn("different-revision").when(properties).modelRevision();
    assertThatThrownBy(() -> enqueue(doc))
        .isInstanceOf(BusinessException.class)
        .hasMessageContaining("集合");
  }

  @Test
  void authorizationAndDeletionAreCheckedAgainForIndexReads() {
    var doc = document("payment-service", "prod", "SCOPE");
    var index = enqueue(doc);
    assertThatThrownBy(() -> indexes.get(index.indexId(), operator))
        .isInstanceOf(BusinessException.class);
    assertThatThrownBy(
            () ->
                indexes.enqueue(
                    doc.docId(),
                    new VectorIndexService.Request(doc.versionId(), knowledgeVersion(doc.docId())),
                    operator))
        .isInstanceOf(BusinessException.class);
    knowledge.delete(doc.docId(), knowledgeVersion(doc.docId()), admin);
    assertThatThrownBy(() -> indexes.get(index.indexId(), admin))
        .isInstanceOf(BusinessException.class);
    worker.dispatch();
    assertThat(status(index.indexId())).isEqualTo("DELETED");
  }

  @Test
  void disabledVectorFeatureDoesNotPersistOrCallRemoteServices() {
    var doc = document("order-service", "dev", "SCOPE");
    doReturn(false).when(properties).enabled();
    assertThatThrownBy(() -> enqueue(doc)).isInstanceOf(BusinessException.class);
    assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM kb_vector_index", Integer.class)).isZero();
    verifyNoInteractions(embedding, store);
  }

  @Test
  void expiredClaimsRecoverAndOldClaimCannotOverwriteReady() {
    var doc = document("order-service", "dev", "SCOPE");
    var index = enqueue(doc);
    jdbc.update(
        "UPDATE kb_vector_index SET status='EMBEDDING',attempts=1,claim_token='old',lease_until=? WHERE id=?",
        Timestamp.from(Instant.EPOCH.plusSeconds(1)),
        index.indexId());
    worker.dispatch();
    assertThat(status(index.indexId())).isEqualTo("READY");
    assertThat(
            jdbc.queryForObject(
                "SELECT attempts FROM kb_vector_index WHERE id=?", Integer.class, index.indexId()))
        .isEqualTo(2);
  }

  @Test
  void exhaustedExpiredLeaseBecomesFailedInsteadOfInfiniteRetries() {
    var doc = document("order-service", "dev", "SCOPE");
    var index = enqueue(doc);
    jdbc.update(
        "UPDATE kb_vector_index SET status='INDEXING',attempts=3,claim_token='old',lease_until=? WHERE id=?",
        Timestamp.from(Instant.EPOCH.plusSeconds(1)),
        index.indexId());
    worker.dispatch();
    assertThat(status(index.indexId())).isEqualTo("FAILED");
    verifyNoInteractions(embedding, store);
  }

  @Test
  void staleWorkerTokenCannotMarkReadyAfterAnotherOwnerTakesOver() {
    var doc = document("order-service", "dev", "SCOPE");
    var index = enqueue(doc);
    doAnswer(
            call -> {
              jdbc.update(
                  "UPDATE kb_vector_index SET claim_token='replacement-owner',lease_until=? WHERE id=?",
                  Timestamp.from(Instant.now().plusSeconds(120)),
                  index.indexId());
              return null;
            })
        .when(store)
        .upsert(any());
    worker.dispatch();
    assertThat(status(index.indexId())).isEqualTo("INDEXING");
    assertThat(
            jdbc.queryForObject(
                "SELECT claim_token FROM kb_vector_index WHERE id=?",
                String.class,
                index.indexId()))
        .isEqualTo("replacement-owner");
  }

  @Test
  void deletionDuringRemoteWriteCannotPublishReadyAndCleanupIsCompensated() {
    var doc = document("order-service", "dev", "SCOPE");
    var index = enqueue(doc);
    doAnswer(
            call -> {
              knowledge.delete(doc.docId(), knowledgeVersion(doc.docId()), admin);
              return null;
            })
        .when(store)
        .upsert(any());
    worker.dispatch();
    assertThat(status(index.indexId())).isEqualTo("DELETED");
    assertThatThrownBy(() -> indexes.get(index.indexId(), admin))
        .isInstanceOf(BusinessException.class);
    worker.dispatch();
    verify(store).deleteVersion(doc.versionId());
  }

  @Test
  void duplicateConcurrentEnqueuesCannotCreateTwoIndexTasks() throws Exception {
    var doc = document("order-service", "dev", "SCOPE");
    long version = knowledgeVersion(doc.docId());
    var start = new java.util.concurrent.CountDownLatch(1);
    java.util.concurrent.Callable<Integer> request =
        () -> {
          start.await();
          try {
            indexes.enqueue(
                doc.docId(), new VectorIndexService.Request(doc.versionId(), version), admin);
            return 202;
          } catch (BusinessException e) {
            return e.status();
          }
        };
    try (var executor = java.util.concurrent.Executors.newFixedThreadPool(2)) {
      var one = executor.submit(request);
      var two = executor.submit(request);
      start.countDown();
      assertThat(List.of(one.get(), two.get())).containsExactlyInAnyOrder(202, 409);
    }
    assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM kb_vector_index", Integer.class))
        .isEqualTo(1);
  }

  @Test
  void lateRemoteWriteAfterInitialDeletionCleanupGetsCompensatedAgain() {
    var doc = document("order-service", "dev", "SCOPE");
    var index = enqueue(doc);
    doAnswer(
            call -> {
              knowledge.delete(doc.docId(), knowledgeVersion(doc.docId()), admin);
              worker.dispatch();
              return null;
            })
        .when(store)
        .upsert(any());
    worker.dispatch();
    assertThat(status(index.indexId())).isEqualTo("DELETED");
    verify(store, times(2)).deleteVersion(doc.versionId());
    assertThat(
            jdbc.queryForObject(
                "SELECT error_code FROM kb_vector_index WHERE id=?", String.class, index.indexId()))
        .isNull();
  }

  @Test
  void lateRemoteWriteAfterPostmortemWithdrawalGetsCompensatedAgain() {
    var doc = document("order-service", "dev", "SCOPE");
    var index = enqueue(doc);
    String postmortemId = UUID.randomUUID().toString();
    jdbc.update(
        "UPDATE kb_document SET managed_postmortem_id=? WHERE id=?", postmortemId, doc.docId());

    var remoteHasVectors = new java.util.concurrent.atomic.AtomicBoolean();
    doAnswer(
            call -> {
              remoteHasVectors.set(false);
              return null;
            })
        .when(store)
        .deleteVersion(doc.versionId());
    doAnswer(
            call -> {
              new TransactionTemplate(transactionManager)
                  .executeWithoutResult(
                      tx -> {
                        managedKnowledge.lock();
                        managedKnowledge.withdraw(postmortemId);
                      });
              worker.dispatch();
              assertThat(status(index.indexId())).isEqualTo("DELETED");
              remoteHasVectors.set(true);
              return null;
            })
        .when(store)
        .upsert(any());

    worker.dispatch();

    assertThat(
            jdbc.queryForObject(
                "SELECT deleted_at FROM kb_document WHERE id=?", Timestamp.class, doc.docId()))
        .isNull();
    assertThat(status(index.indexId())).isEqualTo("DELETED");
    assertThat(remoteHasVectors.get()).isFalse();
    verify(store, times(2)).deleteVersion(doc.versionId());
  }

  @Test
  void newVersionIndexFailureDoesNotDowngradePreviousReadyVersion() {
    var doc = document("order-service", "dev", "SCOPE");
    var first = enqueue(doc);
    worker.dispatch();
    var request =
        new Upload(
            "Guide",
            "RUNBOOK",
            "order-service",
            "dev",
            "mysql",
            List.of("pool"),
            "",
            null,
            null,
            "SCOPE",
            "# New\nchanged text",
            "guide.md",
            knowledgeVersion(doc.docId()));
    var newer = knowledge.newVersion(doc.docId(), request, admin);
    chunker.dispatch();
    var next = enqueue(newer);
    doThrow(new IllegalStateException("controlled new-version failure"))
        .when(embedding)
        .embed(anyList());
    worker.dispatch();
    assertThat(status(next.indexId())).isEqualTo("FAILED");
    assertThat(status(first.indexId())).isEqualTo("READY");
  }

  @Test
  void failedRemoteDeletionRetainsCompensationMarkerForNextDispatch() {
    var doc = document("order-service", "dev", "SCOPE");
    var index = enqueue(doc);
    worker.dispatch();
    knowledge.delete(doc.docId(), knowledgeVersion(doc.docId()), admin);
    doThrow(new IllegalStateException("controlled cleanup outage"))
        .when(store)
        .deleteVersion(doc.versionId());
    worker.dispatch();
    assertThat(status(index.indexId())).isEqualTo("DELETING");
    assertThat(
            jdbc.queryForObject(
                "SELECT error_code FROM kb_vector_index WHERE id=?", String.class, index.indexId()))
        .isEqualTo("DELETE_PENDING");
    doNothing().when(store).deleteVersion(doc.versionId());
    worker.dispatch();
    assertThat(status(index.indexId())).isEqualTo("DELETED");
    assertThat(
            jdbc.queryForObject(
                "SELECT error_code FROM kb_vector_index WHERE id=?", String.class, index.indexId()))
        .isNull();
  }
}
