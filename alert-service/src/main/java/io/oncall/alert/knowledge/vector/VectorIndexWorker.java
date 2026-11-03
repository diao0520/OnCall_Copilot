package io.oncall.alert.knowledge.vector;

import io.oncall.alert.Digests;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;
import org.slf4j.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Component
public class VectorIndexWorker {
  private static final Logger LOG = LoggerFactory.getLogger(VectorIndexWorker.class);
  private static final int LEASE_SECONDS = 90;
  private final JdbcTemplate jdbc;
  private final VectorProperties properties;
  private final VectorIndexService service;
  private final EmbeddingClient embedding;
  private final MilvusVectorStore store;
  private final TransactionTemplate transaction;
  private final boolean workerEnabled;

  private record SourceChunk(String id, String text, String hash) {}

  private record Claim(
      String id,
      String docId,
      String versionId,
      String token,
      List<SourceChunk> chunks,
      String snapshot) {}

  public VectorIndexWorker(
      JdbcTemplate jdbc,
      VectorProperties properties,
      VectorIndexService service,
      EmbeddingClient embedding,
      MilvusVectorStore store,
      PlatformTransactionManager manager,
      @Value("${oncall.vector.worker-enabled:true}") boolean workerEnabled) {
    this.jdbc = jdbc;
    this.properties = properties;
    this.service = service;
    this.embedding = embedding;
    this.store = store;
    this.transaction = new TransactionTemplate(manager);
    this.workerEnabled = workerEnabled;
  }

  @Scheduled(fixedDelayString = "${oncall.vector.worker-delay-ms:1000}")
  public void scheduled() {
    if (workerEnabled && properties.enabled())
      try {
        dispatch();
      } catch (Exception e) {
        LOG.warn("向量索引调度失败 type={}", e.getClass().getSimpleName());
      }
  }

  public void dispatch() {
    if (!properties.enabled()) return;
    cleanupDeleted();
    for (int attempt = 0; attempt < 5; attempt++) {
      Claim claim = transaction.execute(tx -> claim());
      if (claim == null) return;
      try {
        build(claim);
      } catch (Exception e) {
        fail(claim, e);
      }
    }
  }

  private Claim claim() {
    lock();
    Instant now = Instant.now();
    jdbc.update(
        "UPDATE kb_vector_index SET status='DELETED',claim_token=NULL,lease_until=NULL,error_code='DELETE_PENDING',completed_at=? WHERE status<>'DELETED' AND document_id IN (SELECT id FROM kb_document WHERE deleted_at IS NOT NULL)",
        Timestamp.from(now));
    jdbc.update(
        "UPDATE kb_vector_index SET status='FAILED',error_code='INDEX_LEASE_EXHAUSTED',claim_token=NULL,lease_until=NULL,completed_at=? WHERE profile_id=? AND status IN ('EMBEDDING','INDEXING') AND lease_until<? AND attempts>=3",
        Timestamp.from(now),
        service.profileId(),
        Timestamp.from(now));
    var rows =
        jdbc.queryForList(
            "SELECT i.id,i.document_id,i.document_version_id FROM kb_vector_index i JOIN kb_document d ON d.id=i.document_id JOIN kb_document_version v ON v.id=i.document_version_id WHERE i.profile_id=? AND d.deleted_at IS NULL AND d.deprecated=FALSE AND v.status='CHUNKED' AND (i.status='PENDING' OR (i.status IN ('EMBEDDING','INDEXING') AND i.lease_until<? AND i.attempts<3)) ORDER BY i.created_at,i.id LIMIT 1",
            service.profileId(),
            Timestamp.from(now));
    if (rows.isEmpty()) return null;
    var row = rows.getFirst();
    String id = (String) row.get("id"),
        doc = (String) row.get("document_id"),
        version = (String) row.get("document_version_id");
    jdbc.queryForObject("SELECT id FROM kb_document WHERE id=? FOR UPDATE", String.class, doc);
    jdbc.queryForObject("SELECT id FROM kb_vector_index WHERE id=? FOR UPDATE", String.class, id);
    List<SourceChunk> chunks = chunks(version);
    int expected =
        jdbc.queryForObject(
            "SELECT chunk_count FROM kb_document_version WHERE id=?", Integer.class, version);
    if (chunks.isEmpty() || chunks.size() > 200 || chunks.size() != expected) {
      jdbc.update(
          "UPDATE kb_vector_index SET status='FAILED',error_code='CHUNK_SNAPSHOT_INVALID',completed_at=? WHERE id=?",
          Timestamp.from(now),
          id);
      return null;
    }
    String token = UUID.randomUUID().toString();
    jdbc.update(
        "UPDATE kb_vector_index SET status='EMBEDDING',attempts=attempts+1,claim_token=?,lease_until=?,error_code=NULL,completed_at=NULL WHERE id=?",
        token,
        Timestamp.from(now.plusSeconds(LEASE_SECONDS)),
        id);
    return new Claim(id, doc, version, token, List.copyOf(chunks), snapshot(chunks));
  }

  private void build(Claim claim) {
    var entries = new ArrayList<MilvusVectorStore.Entry>();
    int batchSize = properties.batchSize();
    for (int start = 0; start < claim.chunks().size(); start += batchSize) {
      var batch = claim.chunks().subList(start, Math.min(start + batchSize, claim.chunks().size()));
      var vectors = embedding.embed(batch.stream().map(SourceChunk::text).toList());
      validate(vectors, batch.size());
      if (!stage(claim, "EMBEDDING")) {
        compensateIfDeleted(claim);
        return;
      }
      for (int i = 0; i < batch.size(); i++)
        entries.add(
            new MilvusVectorStore.Entry(
                batch.get(i).id(), claim.versionId(), List.copyOf(vectors.get(i))));
    }
    if (!stage(claim, "INDEXING")) {
      compensateIfDeleted(claim);
      return;
    }
    store.ensureCollection();
    for (int start = 0; start < entries.size(); start += batchSize) {
      store.upsert(
          List.copyOf(entries.subList(start, Math.min(start + batchSize, entries.size()))));
      if (!stage(claim, "INDEXING")) {
        compensateIfDeleted(claim);
        return;
      }
    }
    boolean committed =
        Boolean.TRUE.equals(
            transaction.execute(
                tx -> {
                  if (!owns(claim)) return false;
                  if (!claim.snapshot().equals(snapshot(chunks(claim.versionId()))))
                    throw new IllegalStateException("CHUNK_SNAPSHOT_CHANGED");
                  jdbc.update(
                      "UPDATE kb_vector_index SET status='READY',chunk_count=?,completed_at=?,claim_token=NULL,lease_until=NULL,error_code=NULL WHERE id=? AND claim_token=?",
                      claim.chunks().size(),
                      Timestamp.from(Instant.now()),
                      claim.id(),
                      claim.token());
                  return true;
                }));
    if (!committed) compensateIfDeleted(claim);
  }

  private void validate(List<List<Float>> vectors, int count) {
    if (vectors == null || vectors.size() != count)
      throw new IllegalArgumentException("INVALID_EMBEDDING_BATCH");
    for (var vector : vectors) {
      if (vector == null || vector.size() != properties.dimension())
        throw new IllegalArgumentException("INVALID_EMBEDDING_DIMENSION");
      double norm = 0;
      for (Float value : vector) {
        if (value == null || !Float.isFinite(value))
          throw new IllegalArgumentException("INVALID_EMBEDDING_VALUE");
        norm += (double) value * value;
      }
      if (norm == 0 || !Double.isFinite(norm))
        throw new IllegalArgumentException("INVALID_EMBEDDING_NORM");
    }
  }

  private boolean stage(Claim claim, String status) {
    return Boolean.TRUE.equals(
        transaction.execute(
            tx -> {
              if (!owns(claim)) return false;
              jdbc.update(
                  "UPDATE kb_vector_index SET status=?,lease_until=? WHERE id=? AND claim_token=?",
                  status,
                  Timestamp.from(Instant.now().plusSeconds(LEASE_SECONDS)),
                  claim.id(),
                  claim.token());
              return true;
            }));
  }

  private boolean owns(Claim claim) {
    lock();
    var docs =
        jdbc.queryForList(
            "SELECT id FROM kb_document WHERE id=? AND deleted_at IS NULL AND deprecated=FALSE FOR UPDATE",
            String.class,
            claim.docId());
    if (docs.isEmpty()) return false;
    return !jdbc.queryForList(
            "SELECT id FROM kb_vector_index WHERE id=? AND claim_token=? AND status IN ('EMBEDDING','INDEXING') AND lease_until>? FOR UPDATE",
            String.class,
            claim.id(),
            claim.token(),
            Timestamp.from(Instant.now()))
        .isEmpty();
  }

  private void fail(Claim claim, Exception exception) {
    LOG.warn("向量索引失败 indexId={} type={}", claim.id(), exception.getClass().getSimpleName());
    transaction.executeWithoutResult(
        tx -> {
          if (!owns(claim)) return;
          jdbc.update(
              "UPDATE kb_vector_index SET status='FAILED',completed_at=?,error_code='VECTOR_INDEX_FAILED',claim_token=NULL,lease_until=NULL WHERE id=? AND claim_token=?",
              Timestamp.from(Instant.now()),
              claim.id(),
              claim.token());
        });
    compensateIfDeleted(claim);
  }

  private List<SourceChunk> chunks(String version) {
    return jdbc.query(
        "SELECT id,text_content,text_sha256 FROM kb_chunk_meta WHERE document_version_id=? ORDER BY chunk_no",
        (r, n) ->
            new SourceChunk(
                r.getString("id"), r.getString("text_content"), r.getString("text_sha256")),
        version);
  }

  private String snapshot(List<SourceChunk> chunks) {
    return Digests.key(
        chunks.stream().map(chunk -> Digests.key(chunk.id(), chunk.hash())).toArray(String[]::new));
  }

  private void compensateIfDeleted(Claim claim) {
    boolean deleted =
        Boolean.TRUE.equals(
            transaction.execute(
                tx -> {
                  lock();
                  var docs =
                      jdbc.queryForList(
                          "SELECT deleted_at FROM kb_document WHERE id=? FOR UPDATE",
                          claim.docId());
                  if (docs.isEmpty() || docs.getFirst().get("deleted_at") == null) return false;
                  jdbc.update(
                      "UPDATE kb_vector_index SET status='DELETED',claim_token=NULL,lease_until=NULL,error_code='DELETE_PENDING',completed_at=? WHERE id=? AND profile_id=?",
                      Timestamp.from(Instant.now()),
                      claim.id(),
                      service.profileId());
                  return true;
                }));
    if (!deleted) return;
    try {
      store.deleteVersion(claim.versionId());
      jdbc.update(
          "UPDATE kb_vector_index SET error_code=NULL WHERE id=? AND status='DELETED' AND profile_id=?",
          claim.id(),
          service.profileId());
    } catch (Exception e) {
      LOG.warn("在途向量写入删除补偿待重试 indexId={} type={}", claim.id(), e.getClass().getSimpleName());
    }
  }

  private void cleanupDeleted() {
    transaction.executeWithoutResult(
        tx -> {
          lock();
          jdbc.update(
              "UPDATE kb_vector_index SET status='DELETED',claim_token=NULL,lease_until=NULL,error_code='DELETE_PENDING',completed_at=? WHERE status<>'DELETED' AND document_id IN (SELECT id FROM kb_document WHERE deleted_at IS NOT NULL)",
              Timestamp.from(Instant.now()));
        });
    var ids =
        jdbc.queryForList(
            "SELECT id,document_version_id FROM kb_vector_index WHERE status='DELETED' AND error_code='DELETE_PENDING' AND profile_id=? ORDER BY created_at LIMIT 10",
            service.profileId());
    for (var row : ids) {
      try {
        store.deleteVersion((String) row.get("document_version_id"));
        jdbc.update(
            "UPDATE kb_vector_index SET error_code=NULL WHERE id=? AND status='DELETED' AND profile_id=?",
            row.get("id"),
            service.profileId());
      } catch (Exception e) {
        LOG.warn("向量删除补偿待重试 indexId={} type={}", row.get("id"), e.getClass().getSimpleName());
      }
    }
  }

  private void lock() {
    jdbc.queryForObject("SELECT id FROM kb_lock WHERE id=1 FOR UPDATE", Integer.class);
  }
}
