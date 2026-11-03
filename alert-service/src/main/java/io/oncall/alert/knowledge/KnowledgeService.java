package io.oncall.alert.knowledge;

import static io.oncall.alert.knowledge.KnowledgeModels.*;
import static io.oncall.alert.knowledge.KnowledgeRepository.*;

import io.oncall.alert.Digests;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class KnowledgeService {
  private final JdbcTemplate jdbc;
  private final KnowledgeRepository repository;

  public KnowledgeService(JdbcTemplate jdbc, KnowledgeRepository repository) {
    this.jdbc = jdbc;
    this.repository = repository;
  }

  @Transactional
  public Accepted upload(Upload request, Authentication auth) {
    repository.requireAdmin(auth);
    validate(request);
    lock();
    String hash = Digests.sha256(request.content());
    if (!jdbc.queryForList(
            "SELECT v.id FROM kb_document_version v JOIN kb_document d ON d.id=v.document_id WHERE d.deleted_at IS NULL AND d.service=? AND d.environment=? AND v.content_sha256=?",
            String.class,
            request.service(),
            request.environment(),
            hash)
        .isEmpty()) throw error(409, "DUPLICATE_DOCUMENT", "相同服务和环境中已存在相同内容，请使用显式版本更新");
    String docId = UUID.randomUUID().toString(), versionId = UUID.randomUUID().toString();
    Instant now = Instant.now();
    jdbc.update(
        "INSERT INTO kb_document(id,title,doc_type,service,environment,component,tags_json,owner_id,visibility,version_range,effective_from,effective_to,latest_version_id,created_at,updated_at) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
        docId,
        request.title().trim(),
        request.docType(),
        request.service(),
        request.environment(),
        optional(request.component()),
        repository.tagsJson(request.tags()),
        auth.getName(),
        request.visibility(),
        optional(request.versionRange()),
        timestamp(request.effectiveFrom()),
        timestamp(request.effectiveTo()),
        versionId,
        Timestamp.from(now),
        Timestamp.from(now));
    return new Accepted(docId, versionId, insertVersion(docId, versionId, 1, request, hash, now));
  }

  @Transactional
  public Accepted newVersion(String docId, Upload request, Authentication auth) {
    repository.requireAdmin(auth);
    validate(request);
    requireVersion(request.expectedVersion());
    lock();
    var document = locked(docId, auth);
    checkVersion(document, request.expectedVersion());
    if (!request.title().trim().equals(document.get("title"))
        || !request.docType().equals(document.get("doc_type"))
        || !optional(request.component()).equals(document.get("component"))
        || !repository.tagsJson(request.tags()).equals(document.get("tags_json"))
        || !optional(request.versionRange()).equals(document.get("version_range"))
        || !Objects.equals(request.effectiveFrom(), time(document, "effective_from"))
        || !Objects.equals(request.effectiveTo(), time(document, "effective_to"))
        || !request.visibility().equals(document.get("visibility")))
      throw error(409, "DOCUMENT_METADATA_IMMUTABLE", "本阶段版本更新仅更换正文，不能改变主题元数据和权限");

    if (!request.service().equals(document.get("service"))
        || !request.environment().equals(document.get("environment")))
      throw error(409, "DOCUMENT_SCOPE_IMMUTABLE", "版本更新不能改变文档服务或环境");
    if (jdbc.queryForObject(
            "SELECT COUNT(*) FROM kb_ingestion_task WHERE document_id=? AND status IN ('PENDING','PROCESSING')",
            Integer.class,
            docId)
        > 0) throw error(409, "INDEXING_IN_PROGRESS", "文档已有正在处理的版本");
    String hash = Digests.sha256(request.content());
    if (jdbc.queryForObject(
            "SELECT COUNT(*) FROM kb_document_version WHERE document_id=? AND content_sha256=?",
            Integer.class,
            docId,
            hash)
        > 0) throw error(409, "DUPLICATE_VERSION", "同一文档已有相同内容的版本");
    int next =
        jdbc.queryForObject(
            "SELECT COALESCE(MAX(version_no),0)+1 FROM kb_document_version WHERE document_id=?",
            Integer.class,
            docId);
    String versionId = UUID.randomUUID().toString();
    Instant now = Instant.now();
    String taskId = insertVersion(docId, versionId, next, request, hash, now);
    jdbc.update(
        "UPDATE kb_document SET latest_version_id=?,version=version+1,updated_at=? WHERE id=?",
        versionId,
        Timestamp.from(now),
        docId);
    return new Accepted(docId, versionId, taskId);
  }

  @Transactional
  public DocumentView publish(String id, Publish request, Authentication auth) {
    repository.requireAdmin(auth);
    var doc = locked(id, auth);
    checkVersion(doc, request.expectedVersion());
    var versions =
        jdbc.queryForList(
            "SELECT status FROM kb_document_version WHERE id=? AND document_id=? FOR UPDATE",
            String.class,
            request.versionId(),
            id);
    if (versions.isEmpty()) throw error(404, "VERSION_NOT_FOUND", "文档版本不存在");
    if (!versions.getFirst().equals("CHUNKED"))
      throw error(409, "VERSION_NOT_CHUNKED", "仅切片完成的版本可人工发布，当前未接入向量索引");
    if (Boolean.TRUE.equals(doc.get("deprecated")))
      throw error(409, "DOCUMENT_DEPRECATED", "已弃用文档不能发布");
    if (request.versionId().equals(doc.get("active_version_id")))
      throw error(409, "VERSION_ALREADY_PUBLISHED", "该版本已是当前有效版本");
    jdbc.update(
        "UPDATE kb_document_version SET review_status='PUBLISHED',published_at=? WHERE id=?",
        Timestamp.from(Instant.now()),
        request.versionId());
    jdbc.update(
        "UPDATE kb_document SET active_version_id=?,version=version+1,updated_at=? WHERE id=?",
        request.versionId(),
        Timestamp.from(Instant.now()),
        id);
    return repository.detail(id, auth);
  }

  @Transactional
  public void delete(String id, long expectedVersion, Authentication auth) {
    repository.requireAdmin(auth);
    var doc = locked(id, auth);
    checkVersion(doc, expectedVersion);
    Instant now = Instant.now();
    jdbc.update(
        "UPDATE kb_document SET deleted_at=?,active_version_id=NULL,version=version+1,updated_at=? WHERE id=?",
        Timestamp.from(now),
        Timestamp.from(now),
        id);
    jdbc.update(
        "UPDATE kb_ingestion_task SET status='CANCELLED',claim_token=NULL,lease_until=NULL,completed_at=? WHERE document_id=? AND status IN ('PENDING','PROCESSING')",
        Timestamp.from(now),
        id);
  }

  @Transactional
  public Accepted reindex(String id, long expectedVersion, Authentication auth) {
    repository.requireAdmin(auth);
    lock();
    var doc = locked(id, auth);
    checkVersion(doc, expectedVersion);
    String versionId = text(doc, "latest_version_id");
    var version =
        jdbc.queryForMap("SELECT * FROM kb_document_version WHERE id=? FOR UPDATE", versionId);
    if (!"FAILED".equals(version.get("status")))
      throw error(409, "REINDEX_NOT_ALLOWED", "本阶段仅支持失败版本重试；已完成版本请显式上传新版");
    String taskId = UUID.randomUUID().toString();
    jdbc.update(
        "INSERT INTO kb_ingestion_task(id,document_id,document_version_id,status,created_at) VALUES(?,?,?,'PENDING',?)",
        taskId,
        id,
        versionId,
        Timestamp.from(Instant.now()));
    jdbc.update(
        "UPDATE kb_document_version SET status='UPLOADED',error_code=NULL WHERE id=?", versionId);
    jdbc.update(
        "UPDATE kb_document SET version=version+1,updated_at=? WHERE id=?",
        Timestamp.from(Instant.now()),
        id);
    return new Accepted(id, versionId, taskId);
  }

  private String insertVersion(
      String docId, String versionId, int number, Upload request, String hash, Instant now) {
    jdbc.update(
        "INSERT INTO kb_document_version(id,document_id,version_no,content_sha256,filename,content_text,status,review_status,created_at) VALUES(?,?,?,?,?,?,'UPLOADED','DRAFT',?)",
        versionId,
        docId,
        number,
        hash,
        request.filename(),
        request.content(),
        Timestamp.from(now));
    String taskId = UUID.randomUUID().toString();
    jdbc.update(
        "INSERT INTO kb_ingestion_task(id,document_id,document_version_id,status,created_at) VALUES(?,?,?,'PENDING',?)",
        taskId,
        docId,
        versionId,
        Timestamp.from(now));
    return taskId;
  }

  private void lock() {
    jdbc.queryForObject("SELECT id FROM kb_lock WHERE id=1 FOR UPDATE", Integer.class);
  }

  private Map<String, Object> locked(String id, Authentication auth) {
    lock();
    var rows =
        jdbc.queryForList(
            "SELECT * FROM kb_document WHERE id=? AND deleted_at IS NULL FOR UPDATE", id);
    if (rows.isEmpty()) throw error(404, "DOCUMENT_NOT_FOUND", "文档不存在或已删除");
    repository.requireRead(rows.getFirst(), auth);
    return rows.getFirst();
  }

  private void checkVersion(Map<String, Object> doc, long version) {
    if (((Number) doc.get("version")).longValue() != version)
      throw error(409, "DOCUMENT_VERSION_CONFLICT", "文档已更新，请刷新后操作");
  }

  private void requireVersion(Long value) {
    if (value == null || value < 0) throw error(400, "EXPECTED_VERSION_REQUIRED", "请提供预期文档版本");
  }

  private void validate(Upload request) {
    if (request.filename().contains("..")
        || request.filename().contains("/")
        || request.filename().contains("\\")
        || !request.filename().toLowerCase(Locale.ROOT).matches("[^\\p{Cntrl}]+\\.md"))
      throw error(415, "UNSUPPORTED_DOCUMENT", "仅接受无路径的Markdown文件名（.md）");
    if (request.content().getBytes(StandardCharsets.UTF_8).length > 512 * 1024)
      throw error(413, "DOCUMENT_TOO_LARGE", "Markdown正文不能超过512KB");
    if (request.content().indexOf(0) >= 0)
      throw error(400, "INVALID_DOCUMENT_CONTENT", "正文不能包含NUL字符");
    if (request.effectiveFrom() != null
        && request.effectiveTo() != null
        && !request.effectiveTo().isAfter(request.effectiveFrom()))
      throw error(400, "INVALID_EFFECTIVE_RANGE", "生效截止时间必须晚于起始时间");
  }

  private String optional(String value) {
    return value == null ? "" : value.trim();
  }

  private Timestamp timestamp(Instant value) {
    return value == null ? null : Timestamp.from(value);
  }
}
