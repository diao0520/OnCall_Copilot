package io.oncall.alert.knowledge;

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
public class KnowledgeWorker {
  private static final Logger LOG = LoggerFactory.getLogger(KnowledgeWorker.class);
  private final JdbcTemplate jdbc;
  private final MarkdownChunker chunker;
  private final TransactionTemplate transaction;
  private final boolean enabled;

  public KnowledgeWorker(
      JdbcTemplate jdbc,
      MarkdownChunker chunker,
      PlatformTransactionManager manager,
      @Value("${oncall.knowledge.worker-enabled:true}") boolean enabled) {
    this.jdbc = jdbc;
    this.chunker = chunker;
    this.transaction = new TransactionTemplate(manager);
    this.enabled = enabled;
  }

  private record Claim(
      String taskId, String docId, String versionId, String token, String content) {}

  @Scheduled(fixedDelayString = "${oncall.knowledge.worker-delay-ms:500}")
  public void scheduled() {
    if (enabled)
      try {
        dispatch();
      } catch (Exception e) {
        LOG.warn("知识任务调度失败 type={}", e.getClass().getSimpleName());
      }
  }

  public void dispatch() {
    for (int batch = 0; batch < 10; batch++) {
      Claim claim = transaction.execute(tx -> claim());
      if (claim == null) return;
      try {
        if (!stage(claim, "PARSING")) continue;
        if (claim.content().isBlank()) throw new IllegalArgumentException("EMPTY_CONTENT");
        if (!stage(claim, "CHUNKING")) continue;
        var chunks = chunker.split(claim.content());
        if (chunks.isEmpty() || chunks.size() > 200)
          throw new IllegalArgumentException("CHUNK_LIMIT");
        transaction.executeWithoutResult(tx -> complete(claim, chunks));
      } catch (Exception e) {
        fail(claim, e);
      }
    }
  }

  private Claim claim() {
    jdbc.queryForObject("SELECT id FROM kb_lock WHERE id=1 FOR UPDATE", Integer.class);
    Instant now = Instant.now();
    jdbc.update(
        "UPDATE kb_ingestion_task SET status='PENDING',claim_token=NULL,lease_until=NULL WHERE status='PROCESSING' AND lease_until<? AND attempts<3",
        Timestamp.from(now));
    jdbc.update(
        "UPDATE kb_document_version SET status='FAILED',error_code='TASK_RETRIES_EXHAUSTED' WHERE id IN (SELECT document_version_id FROM kb_ingestion_task WHERE status='PROCESSING' AND lease_until<? AND attempts>=3)",
        Timestamp.from(now));
    jdbc.update(
        "UPDATE kb_ingestion_task SET status='FAILED',error_code='TASK_RETRIES_EXHAUSTED',completed_at=?,claim_token=NULL,lease_until=NULL WHERE status='PROCESSING' AND lease_until<? AND attempts>=3",
        Timestamp.from(now),
        Timestamp.from(now));
    var rows =
        jdbc.queryForList(
            "SELECT t.id,t.document_id,t.document_version_id,v.content_text FROM kb_ingestion_task t JOIN kb_document d ON d.id=t.document_id JOIN kb_document_version v ON v.id=t.document_version_id WHERE t.status='PENDING' AND d.deleted_at IS NULL ORDER BY t.created_at,t.id LIMIT 1 FOR UPDATE");
    if (rows.isEmpty()) return null;
    var row = rows.getFirst();
    String token = UUID.randomUUID().toString();
    jdbc.update(
        "UPDATE kb_ingestion_task SET status='PROCESSING',attempts=attempts+1,claim_token=?,lease_until=? WHERE id=?",
        token,
        Timestamp.from(now.plusSeconds(60)),
        row.get("id"));
    return new Claim(
        (String) row.get("id"),
        (String) row.get("document_id"),
        (String) row.get("document_version_id"),
        token,
        (String) row.get("content_text"));
  }

  private boolean stage(Claim claim, String state) {
    return Boolean.TRUE.equals(
        transaction.execute(
            tx -> {
              if (!owns(claim)) return false;
              jdbc.update(
                  "UPDATE kb_document_version SET status=?,error_code=NULL WHERE id=?",
                  state,
                  claim.versionId());
              return true;
            }));
  }

  private boolean owns(Claim claim) {
    jdbc.queryForObject("SELECT id FROM kb_lock WHERE id=1 FOR UPDATE", Integer.class);
    var docs =
        jdbc.queryForList(
            "SELECT id FROM kb_document WHERE id=? AND deleted_at IS NULL FOR UPDATE",
            String.class,
            claim.docId());
    if (docs.isEmpty()) return false;
    return !jdbc.queryForList(
            "SELECT id FROM kb_ingestion_task WHERE id=? AND status='PROCESSING' AND claim_token=? FOR UPDATE",
            String.class,
            claim.taskId(),
            claim.token())
        .isEmpty();
  }

  private void complete(Claim claim, List<MarkdownChunker.Chunk> chunks) {
    if (!owns(claim)) return;
    jdbc.update("DELETE FROM kb_chunk_meta WHERE document_version_id=?", claim.versionId());
    for (var chunk : chunks)
      jdbc.update(
          "INSERT INTO kb_chunk_meta(id,document_version_id,chunk_no,section_title,start_line,end_line,text_content,text_sha256,created_at) VALUES(?,?,?,?,?,?,?,?,?)",
          UUID.randomUUID().toString(),
          claim.versionId(),
          chunk.chunkNo(),
          chunk.sectionTitle(),
          chunk.startLine(),
          chunk.endLine(),
          chunk.textContent(),
          chunk.textSha256(),
          Timestamp.from(Instant.now()));
    jdbc.update(
        "UPDATE kb_document_version SET status='CHUNKED',chunk_count=?,error_code=NULL WHERE id=?",
        chunks.size(),
        claim.versionId());
    jdbc.update(
        "UPDATE kb_ingestion_task SET status='SUCCEEDED',completed_at=?,claim_token=NULL,lease_until=NULL,error_code=NULL WHERE id=? AND claim_token=?",
        Timestamp.from(Instant.now()),
        claim.taskId(),
        claim.token());
  }

  private void fail(Claim claim, Exception error) {
    String code =
        error instanceof IllegalArgumentException
            ? "INVALID_MARKDOWN_OR_CHUNK_LIMIT"
            : "CHUNKING_FAILED";
    LOG.warn("知识切片失败 taskId={} type={}", claim.taskId(), error.getClass().getSimpleName());
    transaction.executeWithoutResult(
        tx -> {
          if (!owns(claim)) return;
          jdbc.update(
              "UPDATE kb_document_version SET status='FAILED',error_code=? WHERE id=?",
              code,
              claim.versionId());
          jdbc.update(
              "UPDATE kb_ingestion_task SET status='FAILED',error_code=?,completed_at=?,claim_token=NULL,lease_until=NULL WHERE id=? AND claim_token=?",
              code,
              Timestamp.from(Instant.now()),
              claim.taskId(),
              claim.token());
        });
  }
}
