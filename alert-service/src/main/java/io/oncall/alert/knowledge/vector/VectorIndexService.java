package io.oncall.alert.knowledge.vector;

import io.oncall.alert.Digests;
import io.oncall.alert.knowledge.KnowledgeRepository;
import io.oncall.common.BusinessException;
import jakarta.validation.constraints.*;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class VectorIndexService {
  private final JdbcTemplate jdbc;
  private final KnowledgeRepository knowledge;
  private final VectorProperties properties;

  public VectorIndexService(
      JdbcTemplate jdbc, KnowledgeRepository knowledge, VectorProperties properties) {
    this.jdbc = jdbc;
    this.knowledge = knowledge;
    this.properties = properties;
  }

  public record Request(
      @NotBlank @Pattern(regexp = "[a-fA-F0-9-]{36}") String versionId,
      @NotNull @PositiveOrZero Long expectedVersion) {}

  public record Accepted(
      String indexId, String docId, String versionId, String status, String profileId) {}

  public record TaskView(
      String indexId,
      String docId,
      String versionId,
      String status,
      String profileId,
      String embeddingModel,
      String modelRevision,
      int dimension,
      String collection,
      int chunkCount,
      int attempts,
      String errorCode,
      Instant createdAt,
      Instant completedAt) {}

  public String profileId() {
    return Digests.key(
        properties.embeddingModel(),
        properties.modelRevision(),
        Integer.toString(properties.dimension()),
        properties.collection());
  }

  @Transactional
  public Accepted enqueue(String documentId, Request request, Authentication auth) {
    knowledge.requireAdmin(auth);
    if (!properties.enabled())
      throw error(503, "VECTOR_NOT_CONFIGURED", "向量模型和Milvus尚未启用，关键词检索仍可使用");
    lock();
    var document =
        jdbc.queryForList(
            "SELECT * FROM kb_document WHERE id=? AND deleted_at IS NULL FOR UPDATE", documentId);
    if (document.isEmpty()) throw error(404, "DOCUMENT_NOT_FOUND", "文档不存在或已删除");
    knowledge.requireRead(document.getFirst(), auth);
    if (request.expectedVersion() == null || request.expectedVersion() < 0)
      throw error(400, "EXPECTED_VERSION_REQUIRED", "请提供预期文档版本");
    if (((Number) document.getFirst().get("version")).longValue() != request.expectedVersion())
      throw error(409, "DOCUMENT_VERSION_CONFLICT", "文档已更新，请刷新后操作");
    if (Boolean.TRUE.equals(document.getFirst().get("deprecated")))
      throw error(409, "DOCUMENT_DEPRECATED", "已弃用文档不能创建索引");
    var versions =
        jdbc.queryForList(
            "SELECT * FROM kb_document_version WHERE id=? AND document_id=? FOR UPDATE",
            request.versionId(),
            documentId);
    if (versions.isEmpty()) throw error(404, "VERSION_NOT_FOUND", "文档版本不存在");
    if (!"CHUNKED".equals(versions.getFirst().get("status"))
        || ((Number) versions.getFirst().get("chunk_count")).intValue() == 0)
      throw error(409, "VERSION_NOT_CHUNKED", "仅切片完成且非空的版本可以创建向量索引");
    registerProfile();
    var rows =
        jdbc.queryForList(
            "SELECT id,status FROM kb_vector_index WHERE document_version_id=? AND profile_id=? FOR UPDATE",
            request.versionId(),
            profileId());
    if (!rows.isEmpty()) {
      var row = rows.getFirst();
      String id = (String) row.get("id"), status = (String) row.get("status");
      if ("READY".equals(status) || Set.of("PENDING", "EMBEDDING", "INDEXING").contains(status))
        return new Accepted(id, documentId, request.versionId(), status, profileId());
      if (!"FAILED".equals(status)) throw error(409, "VECTOR_INDEX_RETRY_REJECTED", "该索引状态不能重试");
      jdbc.update(
          "UPDATE kb_vector_index SET status='PENDING',attempts=0,error_code=NULL,completed_at=NULL,claim_token=NULL,lease_until=NULL WHERE id=?",
          id);
      bump(documentId);
      return new Accepted(id, documentId, request.versionId(), "PENDING", profileId());
    }
    String id = UUID.randomUUID().toString();
    jdbc.update(
        "INSERT INTO kb_vector_index(id,document_id,document_version_id,profile_id,embedding_model,model_revision,dimension,collection_name,status,created_at) VALUES(?,?,?,?,?,?,?,?,'PENDING',?)",
        id,
        documentId,
        request.versionId(),
        profileId(),
        properties.embeddingModel(),
        properties.modelRevision(),
        properties.dimension(),
        properties.collection(),
        Timestamp.from(Instant.now()));
    bump(documentId);
    return new Accepted(id, documentId, request.versionId(), "PENDING", profileId());
  }

  public TaskView get(String id, Authentication auth) {
    var rows = jdbc.queryForList("SELECT * FROM kb_vector_index WHERE id=?", id);
    if (rows.isEmpty()) throw error(404, "VECTOR_INDEX_NOT_FOUND", "向量索引任务不存在");
    var row = rows.getFirst();
    knowledge.getAuthorized((String) row.get("document_id"), auth);
    return new TaskView(
        id,
        (String) row.get("document_id"),
        (String) row.get("document_version_id"),
        (String) row.get("status"),
        (String) row.get("profile_id"),
        (String) row.get("embedding_model"),
        (String) row.get("model_revision"),
        ((Number) row.get("dimension")).intValue(),
        (String) row.get("collection_name"),
        ((Number) row.get("chunk_count")).intValue(),
        ((Number) row.get("attempts")).intValue(),
        (String) row.get("error_code"),
        time(row, "created_at"),
        time(row, "completed_at"));
  }

  private void registerProfile() {
    var rows =
        jdbc.queryForList(
            "SELECT * FROM kb_vector_profile WHERE collection_name=? FOR UPDATE",
            properties.collection());
    if (!rows.isEmpty()) {
      if (!profileId().equals(rows.getFirst().get("id")))
        throw error(409, "VECTOR_COLLECTION_PROFILE_CONFLICT", "该集合已经绑定其他模型修订或维度，请配置新的集合");
      return;
    }
    jdbc.update(
        "INSERT INTO kb_vector_profile(id,collection_name,embedding_model,model_revision,dimension,created_at) VALUES(?,?,?,?,?,?)",
        profileId(),
        properties.collection(),
        properties.embeddingModel(),
        properties.modelRevision(),
        properties.dimension(),
        Timestamp.from(Instant.now()));
  }

  private void bump(String id) {
    jdbc.update(
        "UPDATE kb_document SET version=version+1,updated_at=? WHERE id=?",
        Timestamp.from(Instant.now()),
        id);
  }

  private void lock() {
    jdbc.queryForObject("SELECT id FROM kb_lock WHERE id=1 FOR UPDATE", Integer.class);
  }

  private Instant time(Map<String, Object> row, String field) {
    return row.get(field) == null ? null : ((Timestamp) row.get(field)).toInstant();
  }

  private BusinessException error(int status, String code, String message) {
    return new BusinessException(status, code, message);
  }
}
