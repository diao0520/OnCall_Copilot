package io.oncall.alert.knowledge;

import static io.oncall.alert.knowledge.KnowledgeModels.*;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.oncall.alert.ScopeAccess;
import io.oncall.common.BusinessException;
import java.sql.*;
import java.time.Instant;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Repository;

@Repository
public class KnowledgeRepository {
  private final JdbcTemplate jdbc;
  private final ScopeAccess access;
  private final ObjectMapper mapper;

  public KnowledgeRepository(JdbcTemplate jdbc, ScopeAccess access, ObjectMapper mapper) {
    this.jdbc = jdbc;
    this.access = access;
    this.mapper = mapper;
  }

  public Map<String, Object> getAuthorized(String id, Authentication auth) {
    var rows = jdbc.queryForList("SELECT * FROM kb_document WHERE id=? AND deleted_at IS NULL", id);
    if (rows.isEmpty()) throw error(404, "DOCUMENT_NOT_FOUND", "文档不存在或已删除");
    var row = rows.getFirst();
    requireRead(row, auth);
    return row;
  }

  public void requireRead(Map<String, Object> row, Authentication auth) {
    access.require(auth, text(row, "service"), text(row, "environment"));
    if ("OWNER".equals(row.get("visibility"))
        && !access.admin(auth)
        && !auth.getName().equals(row.get("owner_id")))
      throw error(403, "KNOWLEDGE_ACCESS_DENIED", "文档仅所有者可见");
  }

  public void requireAdmin(Authentication auth) {
    if (!access.admin(auth)) throw error(403, "KNOWLEDGE_WRITE_DENIED", "仅管理员可管理或审核知识文档");
  }

  public record Filter(String sql, List<Object> parameters) {}

  public Filter filter(
      Authentication auth, String service, String environment, String docType, String component) {
    var sql = new StringBuilder(" d.deleted_at IS NULL");
    List<Object> args = new ArrayList<>();
    if (!access.admin(auth)) {
      appendScope(sql, args, "d.service", access.services());
      appendScope(sql, args, "d.environment", access.environments());
      sql.append(" AND (d.visibility='SCOPE' OR d.owner_id=?)");
      args.add(auth.getName());
    }
    append(sql, args, "d.service", service);
    append(sql, args, "d.environment", environment);
    append(sql, args, "d.doc_type", docType);
    append(sql, args, "d.component", component);
    return new Filter(sql.toString(), List.copyOf(args));
  }

  private void appendScope(StringBuilder sql, List<Object> args, String field, Set<String> values) {
    if (values.isEmpty()) {
      sql.append(" AND 1=0");
      return;
    }
    sql.append(" AND ")
        .append(field)
        .append(" IN (")
        .append(String.join(",", Collections.nCopies(values.size(), "?")))
        .append(")");
    args.addAll(values);
  }

  private void append(StringBuilder sql, List<Object> args, String field, String value) {
    if (value != null && !value.isBlank()) {
      sql.append(" AND ").append(field).append("=?");
      args.add(value);
    }
  }

  public Page list(
      int page,
      int size,
      String service,
      String environment,
      String docType,
      String component,
      Authentication auth) {
    Filter filter = filter(auth, service, environment, docType, component);
    long total =
        jdbc.queryForObject(
            "SELECT COUNT(*) FROM kb_document d WHERE " + filter.sql(),
            Long.class,
            filter.parameters().toArray());
    var args = new ArrayList<>(filter.parameters());
    args.add(size);
    args.add((long) (page - 1) * size);
    var rows =
        jdbc.query(
            "SELECT d.*,v.status AS latest_status,v.chunk_count FROM kb_document d JOIN kb_document_version v ON v.id=d.latest_version_id WHERE "
                + filter.sql()
                + " ORDER BY d.updated_at DESC,d.id LIMIT ? OFFSET ?",
            (r, n) ->
                new Summary(
                    r.getString("id"),
                    r.getString("title"),
                    r.getString("doc_type"),
                    r.getString("service"),
                    r.getString("environment"),
                    r.getString("component"),
                    tags(r.getString("tags_json")),
                    r.getString("owner_id"),
                    r.getString("visibility"),
                    r.getBoolean("deprecated"),
                    r.getLong("version"),
                    r.getString("active_version_id"),
                    r.getString("latest_version_id"),
                    r.getString("latest_status"),
                    r.getInt("chunk_count"),
                    r.getTimestamp("updated_at").toInstant(),
                    "KEYWORD_V1",
                    "NOT_CONFIGURED"),
            args.toArray());
    return new Page(List.copyOf(rows), total, page, size);
  }

  public DocumentView detail(String id, Authentication auth) {
    var row = getAuthorized(id, auth);
    var versions =
        jdbc.query(
            "SELECT * FROM kb_document_version WHERE document_id=? ORDER BY version_no DESC",
            (r, n) ->
                new VersionView(
                    r.getString("id"),
                    r.getInt("version_no"),
                    r.getString("status"),
                    r.getString("review_status"),
                    r.getInt("chunk_count"),
                    r.getString("content_sha256"),
                    r.getTimestamp("created_at").toInstant(),
                    r.getString("error_code")),
            id);
    return new DocumentView(
        id,
        text(row, "title"),
        text(row, "doc_type"),
        text(row, "service"),
        text(row, "environment"),
        text(row, "component"),
        tags(text(row, "tags_json")),
        text(row, "owner_id"),
        text(row, "visibility"),
        Boolean.TRUE.equals(row.get("deprecated")),
        ((Number) row.get("version")).longValue(),
        text(row, "active_version_id"),
        text(row, "latest_version_id"),
        "KEYWORD_V1",
        "NOT_CONFIGURED",
        text(row, "version_range"),
        time(row, "effective_from"),
        time(row, "effective_to"),
        List.copyOf(versions));
  }

  public List<ChunkView> chunks(String docId, String versionId, Authentication auth) {
    getAuthorized(docId, auth);
    if (jdbc.queryForObject(
            "SELECT COUNT(*) FROM kb_document_version WHERE id=? AND document_id=?",
            Integer.class,
            versionId,
            docId)
        == 0) throw error(404, "VERSION_NOT_FOUND", "文档版本不存在");
    return List.copyOf(
        jdbc.query(
            "SELECT * FROM kb_chunk_meta WHERE document_version_id=? ORDER BY chunk_no",
            (r, n) ->
                new ChunkView(
                    r.getString("id"),
                    versionId,
                    r.getInt("chunk_no"),
                    r.getString("section_title"),
                    r.getInt("start_line"),
                    r.getInt("end_line"),
                    r.getString("text_content"),
                    r.getString("text_sha256")),
            versionId));
  }

  public TaskView task(String id, Authentication auth) {
    var rows = jdbc.queryForList("SELECT * FROM kb_ingestion_task WHERE id=?", id);
    if (rows.isEmpty()) throw error(404, "TASK_NOT_FOUND", "知识任务不存在");
    var row = rows.getFirst();
    getAuthorized(text(row, "document_id"), auth);
    return new TaskView(
        id,
        text(row, "document_id"),
        text(row, "document_version_id"),
        text(row, "status"),
        ((Number) row.get("attempts")).intValue(),
        text(row, "error_code"),
        time(row, "created_at"),
        time(row, "completed_at"));
  }

  public String tagsJson(List<String> values) {
    try {
      String json = mapper.writeValueAsString(values == null ? List.of() : List.copyOf(values));
      if (json.length() > 1500) throw error(400, "KNOWLEDGE_TAGS_TOO_LARGE", "标签序列化结果不能超过1500字符");
      return json;
    } catch (JsonProcessingException e) {
      throw new IllegalArgumentException(e);
    }
  }

  private List<String> tags(String text) {
    try {
      return List.copyOf(mapper.readValue(text, new TypeReference<List<String>>() {}));
    } catch (JsonProcessingException e) {
      throw new IllegalStateException("文档标签存储格式不合法", e);
    }
  }

  public static String text(Map<String, Object> row, String key) {
    return (String) row.get(key);
  }

  public static Instant time(Map<String, Object> row, String key) {
    return row.get(key) == null ? null : ((Timestamp) row.get(key)).toInstant();
  }

  public static BusinessException error(int status, String code, String message) {
    return new BusinessException(status, code, message);
  }
}
