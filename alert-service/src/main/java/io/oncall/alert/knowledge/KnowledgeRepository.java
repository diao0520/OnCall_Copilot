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

import io.oncall.alert.security.ScopeAccess;
import static io.oncall.alert.knowledge.KnowledgeModels.*;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.oncall.alert.platform.Digests;
import io.oncall.alert.knowledge.KnowledgeSearch.Hit;
import io.oncall.alert.knowledge.KnowledgeSearch.Query;
import io.oncall.alert.knowledge.vector.VectorIndexService;
import io.oncall.alert.knowledge.vector.VectorIndexStatus;
import io.oncall.alert.knowledge.vector.VectorProperties;
import io.oncall.alert.platform.SqlDialect;
import io.oncall.common.BusinessException;
import java.sql.*;
import java.time.Instant;
import java.util.*;
import java.util.stream.IntStream;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class KnowledgeRepository {
  private final NamedParameterJdbcTemplate jdbc;
  private final ScopeAccess access;
  private final ObjectMapper mapper;

  public KnowledgeRepository(
      NamedParameterJdbcTemplate jdbc, ScopeAccess access, ObjectMapper mapper) {
    this.jdbc = jdbc;
    this.access = access;
    this.mapper = mapper;
  }

  public record DocumentRow(
      String id,
      String title,
      String docType,
      String service,
      String environment,
      String component,
      String tagsJson,
      String ownerId,
      String visibility,
      boolean deprecated,
      long version,
      String activeVersionId,
      String latestVersionId,
      String versionRange,
      Instant effectiveFrom,
      Instant effectiveTo,
      String managedPostmortemId) {}

  private static final RowMapper<DocumentRow> DOCUMENT_ROW =
      (r, n) ->
          new DocumentRow(
              r.getString("id"),
              r.getString("title"),
              r.getString("doc_type"),
              r.getString("service"),
              r.getString("environment"),
              r.getString("component"),
              r.getString("tags_json"),
              r.getString("owner_id"),
              r.getString("visibility"),
              r.getBoolean("deprecated"),
              r.getLong("version"),
              r.getString("active_version_id"),
              r.getString("latest_version_id"),
              r.getString("version_range"),
              time(r, "effective_from"),
              time(r, "effective_to"),
              r.getString("managed_postmortem_id"));

  public DocumentRow getAuthorized(String id, Authentication auth) {
    return readDocument(id, auth, false);
  }

  public DocumentRow lockAuthorized(String id, Authentication auth) {
    return readDocument(id, auth, true);
  }

  private DocumentRow readDocument(String id, Authentication auth, boolean lock) {
    var rows =
        jdbc.getJdbcOperations()
            .query(
                "SELECT * FROM kb_document WHERE id=? AND deleted_at IS NULL"
                    + (lock ? " FOR UPDATE" : ""),
                DOCUMENT_ROW,
                id);
    if (rows.isEmpty()) throw error(404, "DOCUMENT_NOT_FOUND", "文档不存在或已删除");
    var row = rows.getFirst();
    access.require(auth, row.service(), row.environment());
    if (row.managedPostmortemId() != null
        && (!access.services(auth).contains(row.service())
            || !access.environments(auth).contains(row.environment())))
      throw error(403, "KNOWLEDGE_ACCESS_DENIED", "无权访问该复盘所属服务或环境");
    if ("OWNER".equals(row.visibility())
        && !access.admin(auth)
        && !auth.getName().equals(row.ownerId()))
      throw error(403, "KNOWLEDGE_ACCESS_DENIED", "文档仅对拥有者可见");
    return row;
  }

  boolean publishReview(String documentId, String versionId, Instant publishedAt) {
    return jdbc.getJdbcOperations()
            .update(
                "UPDATE kb_document_version SET review_status=?,published_at=? WHERE id=? AND document_id=? AND review_status IN (?,?)",
                KnowledgeReviewStatus.PUBLISHED.name(),
                Timestamp.from(publishedAt),
                versionId,
                documentId,
                KnowledgeReviewStatus.DRAFT.name(),
                KnowledgeReviewStatus.PUBLISHED.name())
        == 1;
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
      appendScope(sql, args, "d.service", access.services(auth));
      appendScope(sql, args, "d.environment", access.environments(auth));
      sql.append(" AND (d.visibility='SCOPE' OR d.owner_id=?)");
      args.add(auth.getName());
    }
    sql.append(" AND (d.managed_postmortem_id IS NULL OR (1=1");
    appendScope(sql, args, "d.service", access.services(auth));
    appendScope(sql, args, "d.environment", access.environments(auth));
    sql.append("))");
    append(sql, args, "d.service", service);
    append(sql, args, "d.environment", environment);
    append(sql, args, "d.doc_type", docType);
    append(sql, args, "d.component", component);
    return new Filter(sql.toString(), List.copyOf(args));
  }

  /** Managed postmortems require approval and a completed vector index. */
  private String managedRetrievalSql() {
    return " AND (d.managed_postmortem_id IS NULL OR EXISTS (SELECT 1 FROM postmortem pm JOIN postmortem_revision pr ON pr.postmortem_id=pm.id JOIN kb_vector_index pi ON pi.id=pr.index_id WHERE pm.id=d.managed_postmortem_id AND pm.status<>'WITHDRAWN' AND pr.status='PUBLISHED' AND pr.kb_document_id=d.id AND pr.kb_version_id=d.active_version_id AND pr.content_hash=pr.reviewed_hash AND pr.index_status='READY' AND pi.document_id=pr.kb_document_id AND pi.document_version_id=pr.kb_version_id AND pi.status=?))";
  }

  public boolean isRetrievable(DocumentRow document) {
    if (document.managedPostmortemId() == null) return true;
    return jdbc.getJdbcOperations()
            .queryForObject(
                "SELECT COUNT(*) FROM kb_document d WHERE d.id=?" + managedRetrievalSql(),
                Integer.class,
                document.id(),
                VectorIndexStatus.READY.name())
        == 1;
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
        jdbc.getJdbcOperations()
            .queryForObject(
                "SELECT COUNT(*) FROM kb_document d WHERE " + filter.sql(),
                Long.class,
                filter.parameters().toArray());
    var args = new ArrayList<>(filter.parameters());
    args.add(size);
    args.add((long) (page - 1) * size);
    var rows =
        jdbc.getJdbcOperations()
            .query(
                "SELECT d.*,v.status AS latest_status,v.chunk_count FROM kb_document d JOIN kb_document_version v ON v.id=d.latest_version_id WHERE "
                    + filter.sql()
                    + " ORDER BY d.updated_at DESC,d.id"
                    + SqlDialect.PAGE_LIMIT_OFFSET,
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
        jdbc.getJdbcOperations()
            .query(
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
        row.title(),
        row.docType(),
        row.service(),
        row.environment(),
        row.component(),
        tags(row.tagsJson()),
        row.ownerId(),
        row.visibility(),
        row.deprecated(),
        row.version(),
        row.activeVersionId(),
        row.latestVersionId(),
        "KEYWORD_V1",
        "NOT_CONFIGURED",
        row.versionRange(),
        row.effectiveFrom(),
        row.effectiveTo(),
        List.copyOf(versions));
  }

  public List<ChunkView> chunks(String docId, String versionId, Authentication auth) {
    getAuthorized(docId, auth);
    if (jdbc.getJdbcOperations()
            .queryForObject(
                "SELECT COUNT(*) FROM kb_document_version WHERE id=? AND document_id=?",
                Integer.class,
                versionId,
                docId)
        == 0) throw error(404, "VERSION_NOT_FOUND", "文档版本不存在");
    return List.copyOf(
        jdbc.getJdbcOperations()
            .query(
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
    var rows =
        jdbc.getJdbcOperations()
            .query(
                "SELECT * FROM kb_ingestion_task WHERE id=?",
                (r, n) ->
                    new TaskView(
                        id,
                        r.getString("document_id"),
                        r.getString("document_version_id"),
                        r.getString("status"),
                        r.getInt("attempts"),
                        r.getString("error_code"),
                        time(r, "created_at"),
                        time(r, "completed_at")),
                id);
    if (rows.isEmpty()) throw error(404, "TASK_NOT_FOUND", "知识任务不存在");
    var task = rows.getFirst();
    getAuthorized(task.docId(), auth);
    return task;
  }

  private String retrievalSql() {
    return "SELECT d.id AS doc_id,d.title,v.id AS version_id,v.version_no,c.* FROM kb_document d JOIN kb_document_version v ON v.id=d.active_version_id JOIN kb_chunk_meta c ON c.document_version_id=v.id WHERE ";
  }

  private String validSql() {
    return " AND d.deprecated=FALSE AND v.status=? AND v.review_status=? AND (d.effective_from IS NULL OR d.effective_from<=?) AND (d.effective_to IS NULL OR d.effective_to>?)";
  }

  private ArrayList<Object> arguments(KnowledgeRepository.Filter filter) {
    var args = new ArrayList<>(filter.parameters());
    args.add(VectorIndexStatus.READY.name());
    args.add(DocumentStatus.CHUNKED.name());
    args.add(KnowledgeReviewStatus.PUBLISHED.name());
    Timestamp now = Timestamp.from(Instant.now());
    args.add(now);
    args.add(now);
    return args;
  }

  private Hit row(java.sql.ResultSet r) throws java.sql.SQLException {
    return new Hit(
        r.getString("doc_id"),
        r.getString("version_id"),
        r.getString("id"),
        r.getString("title"),
        r.getString("section_title"),
        r.getInt("start_line"),
        r.getInt("end_line"),
        r.getString("text_content"),
        r.getInt("version_no"),
        0,
        null,
        null);
  }

  List<Hit> candidates(Query query, Authentication auth, Integer maxCandidates) {
    var filter =
        filter(auth, query.service(), query.environment(), query.docType(), query.component());
    var params = arguments(filter);
    if (maxCandidates != null) params.add(maxCandidates);
    return jdbc.getJdbcOperations()
        .query(
            retrievalSql()
                + filter.sql()
                + managedRetrievalSql()
                + validSql()
                + " ORDER BY d.id,c.chunk_no"
                + (maxCandidates == null ? "" : " LIMIT ?"),
            (row, index) -> row(row),
            params.toArray());
  }

  List<Hit> keywordCandidates(Query query, Authentication auth, List<String> terms) {
    var filter =
        filter(auth, query.service(), query.environment(), query.docType(), query.component());
    var args = arguments(filter);
    var sql =
        new StringBuilder(
            retrievalSql() + filter.sql() + managedRetrievalSql() + validSql() + " AND (");
    for (int i = 0; i < terms.size(); i++) {
      if (i > 0) sql.append(" OR ");
      sql.append("LOWER(c.text_content) LIKE ? ESCAPE '!' OR LOWER(d.title) LIKE ? ESCAPE '!'");
      String value =
          "%" + terms.get(i).replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
      args.add(value);
      args.add(value);
    }
    sql.append(") ORDER BY d.id,c.chunk_no LIMIT 200");
    return jdbc.getJdbcOperations().query(sql.toString(), (row, index) -> row(row), args.toArray());
  }

  Set<String> readyVersions(VectorProperties vector, Set<String> versions) {
    if (versions.isEmpty()) return Set.of();
    var args = new ArrayList<Object>();
    args.add(VectorIndexStatus.READY.name());
    args.add(vector.collection());
    args.add(vector.embeddingModel());
    args.add(vector.modelRevision());
    args.add(vector.dimension());
    args.addAll(versions);
    return Set.copyOf(
        jdbc.getJdbcOperations()
            .queryForList(
                "SELECT i.document_version_id FROM kb_vector_index i JOIN kb_vector_profile p ON p.id=i.profile_id WHERE i.status=? AND p.collection_name=? AND p.embedding_model=? AND p.model_revision=? AND p.dimension=? AND i.document_version_id IN ("
                    + String.join(",", Collections.nCopies(versions.size(), "?"))
                    + ")",
                String.class,
                args.toArray()));
  }

  @Transactional
  public String saveRetrieval(
      String query,
      String requested,
      String actual,
      String status,
      boolean degraded,
      String reason,
      List<Hit> hits,
      String user) {
    String id = UUID.randomUUID().toString();
    Timestamp now = Timestamp.from(Instant.now());
    jdbc.update(
        """
        INSERT INTO kb_retrieval_session(id,user_id,query_sha256,requested_strategy,actual_strategy,
            embedding_status,degraded,degraded_reason,created_at,expires_at)
        VALUES(:id,:user,:queryHash,:requested,:actual,:status,:degraded,:reason,:createdAt,:expiresAt)
        """,
        new MapSqlParameterSource("id", id)
            .addValue("user", user)
            .addValue("queryHash", Digests.sha256(query))
            .addValue("requested", requested)
            .addValue("actual", actual)
            .addValue("status", status)
            .addValue("degraded", degraded)
            .addValue("reason", reason, Types.VARCHAR)
            .addValue("createdAt", now)
            .addValue("expiresAt", Timestamp.from(Instant.now().plusSeconds(86400))));
    if (!hits.isEmpty()) {
      SqlParameterSource[] rows =
          IntStream.range(0, hits.size())
              .mapToObj(
                  position -> {
                    Hit hit = hits.get(position);
                    return new MapSqlParameterSource("sessionId", id)
                        .addValue("rank", position + 1)
                        .addValue("documentId", hit.docId())
                        .addValue("versionId", hit.versionId())
                        .addValue("chunkId", hit.chunkId())
                        .addValue("score", hit.score())
                        .addValue("keywordRank", hit.keywordRank(), Types.INTEGER)
                        .addValue("denseRank", hit.denseRank(), Types.INTEGER);
                  })
              .toArray(SqlParameterSource[]::new);
      jdbc.batchUpdate(
          """
          INSERT INTO kb_retrieval_hit(session_id,rank_position,document_id,document_version_id,
              chunk_id,score,keyword_rank,dense_position)
          VALUES(:sessionId,:rank,:documentId,:versionId,:chunkId,:score,:keywordRank,:denseRank)
          """,
          rows);
    }
    return id;
  }

  record RetrievalSession(
      String requestedStrategy,
      String actualStrategy,
      String embeddingStatus,
      boolean degraded,
      String degradedReason) {}

  RetrievalSession retrievalSession(String id, String user) {
    var rows =
        jdbc.getJdbcOperations()
            .query(
                """
        SELECT requested_strategy,actual_strategy,embedding_status,degraded,degraded_reason
        FROM kb_retrieval_session WHERE id=? AND user_id=? AND expires_at>?
        """,
                (row, index) ->
                    new RetrievalSession(
                        row.getString("requested_strategy"),
                        row.getString("actual_strategy"),
                        row.getString("embedding_status"),
                        row.getBoolean("degraded"),
                        row.getString("degraded_reason")),
                id,
                user,
                Timestamp.from(Instant.now()));
    if (rows.isEmpty())
      throw new BusinessException(404, "RETRIEVAL_SESSION_NOT_FOUND", "检索会话不存在、已到期或无权读取");
    return rows.getFirst();
  }

  List<Hit> retrievalHits(String id) {
    return jdbc.getJdbcOperations()
        .query(
            """
        SELECT d.id AS doc_id,d.title,v.id AS version_id,v.version_no,c.*,
               h.score AS hit_score,h.keyword_rank,h.dense_position
        FROM kb_retrieval_hit h JOIN kb_document d ON d.id=h.document_id
        JOIN kb_document_version v ON v.id=h.document_version_id
        JOIN kb_chunk_meta c ON c.id=h.chunk_id AND c.document_version_id=v.id
        WHERE h.session_id=? ORDER BY h.rank_position
        """,
            (row, index) ->
                new Hit(
                    row.getString("doc_id"),
                    row.getString("version_id"),
                    row.getString("id"),
                    row.getString("title"),
                    row.getString("section_title"),
                    row.getInt("start_line"),
                    row.getInt("end_line"),
                    row.getString("text_content"),
                    row.getInt("version_no"),
                    row.getDouble("hit_score"),
                    row.getObject("keyword_rank", Integer.class),
                    row.getObject("dense_position", Integer.class)),
            id);
  }

  void insertDocument(String docId, String versionId, Upload request, String owner, Instant now) {
    jdbc.update(
        """
        INSERT INTO kb_document(id,title,doc_type,service,environment,component,tags_json,owner_id,
            visibility,version_range,effective_from,effective_to,latest_version_id,created_at,updated_at)
        VALUES(:id,:title,:type,:service,:environment,:component,:tags,:owner,
            :visibility,:versionRange,:effectiveFrom,:effectiveTo,:versionId,:createdAt,:updatedAt)
        """,
        new MapSqlParameterSource("id", docId)
            .addValue("title", request.title().trim())
            .addValue("type", request.docType())
            .addValue("service", request.service())
            .addValue("environment", request.environment())
            .addValue("component", optional(request.component()))
            .addValue("tags", tagsJson(request.tags()))
            .addValue("owner", owner)
            .addValue("visibility", request.visibility())
            .addValue("versionRange", optional(request.versionRange()))
            .addValue("effectiveFrom", timestamp(request.effectiveFrom()))
            .addValue("effectiveTo", timestamp(request.effectiveTo()))
            .addValue("versionId", versionId)
            .addValue("createdAt", Timestamp.from(now))
            .addValue("updatedAt", Timestamp.from(now)));
  }

  boolean hasDuplicateDocument(Upload request, String hash) {
    return !jdbc.getJdbcOperations()
        .queryForList(
            "SELECT v.id FROM kb_document_version v JOIN kb_document d ON d.id=v.document_id WHERE d.deleted_at IS NULL AND d.service=? AND d.environment=? AND v.content_sha256=?",
            String.class,
            request.service(),
            request.environment(),
            hash)
        .isEmpty();
  }

  boolean hasPendingIngestion(String docId) {
    return jdbc.getJdbcOperations()
            .queryForObject(
                "SELECT COUNT(*) FROM kb_ingestion_task WHERE document_id=? AND status IN (?,?)",
                Integer.class,
                docId,
                IngestionTaskStatus.PENDING.name(),
                IngestionTaskStatus.PROCESSING.name())
        > 0;
  }

  boolean hasDuplicateVersion(String docId, String hash) {
    return jdbc.getJdbcOperations()
            .queryForObject(
                "SELECT COUNT(*) FROM kb_document_version WHERE document_id=? AND content_sha256=?",
                Integer.class,
                docId,
                hash)
        > 0;
  }

  int nextVersion(String docId) {
    return jdbc.getJdbcOperations()
        .queryForObject(
            "SELECT COALESCE(MAX(version_no),0)+1 FROM kb_document_version WHERE document_id=?",
            Integer.class,
            docId);
  }

  List<String> lockVersionStatus(String id, String versionId) {
    return jdbc.getJdbcOperations()
        .queryForList(
            "SELECT status FROM kb_document_version WHERE id=? AND document_id=? FOR UPDATE",
            String.class,
            versionId,
            id);
  }

  String lockVersionStatus(String versionId) {
    return jdbc.getJdbcOperations()
        .queryForObject(
            "SELECT status FROM kb_document_version WHERE id=? FOR UPDATE",
            String.class,
            versionId);
  }

  public void bumpDocument(String id, Instant now) {
    jdbc.getJdbcOperations()
        .update(
            "UPDATE kb_document SET version=version+1,updated_at=? WHERE id=?", timestamp(now), id);
  }

  public void lock() {
    jdbc.getJdbcOperations()
        .queryForObject("SELECT id FROM kb_lock WHERE id=1 FOR UPDATE", Integer.class);
  }

  private static String optional(String value) {
    return value == null ? "" : value.trim();
  }

  private static Timestamp timestamp(Instant value) {
    return value == null ? null : Timestamp.from(value);
  }

  void recordLatestVersion(String docId, String versionId, Instant now) {
    jdbc.getJdbcOperations()
        .update(
            "UPDATE kb_document SET latest_version_id=?,version=version+1,updated_at=? WHERE id=?",
            versionId,
            Timestamp.from(now),
            docId);
  }

  void activateVersion(String id, String versionId, Instant now) {
    jdbc.getJdbcOperations()
        .update(
            "UPDATE kb_document SET active_version_id=?,version=version+1,updated_at=? WHERE id=?",
            versionId,
            Timestamp.from(now),
            id);
  }

  void markDeletedAndCancelIngestion(String id, Instant now) {
    jdbc.getJdbcOperations()
        .update(
            "UPDATE kb_document SET deleted_at=?,active_version_id=NULL,version=version+1,updated_at=? WHERE id=?",
            Timestamp.from(now),
            Timestamp.from(now),
            id);
    jdbc.getJdbcOperations()
        .update(
            "UPDATE kb_ingestion_task SET status=?,claim_token=NULL,lease_until=NULL,completed_at=? WHERE document_id=? AND status IN (?,?)",
            IngestionTaskStatus.CANCELLED.name(),
            Timestamp.from(now),
            id,
            IngestionTaskStatus.PENDING.name(),
            IngestionTaskStatus.PROCESSING.name());
  }

  String stageContentVersion(
      String docId,
      String versionId,
      int revision,
      String filename,
      String content,
      String hash,
      Instant now) {
    jdbc.update(
        """
        INSERT INTO kb_document_version(id,document_id,version_no,content_sha256,filename,
            content_text,status,review_status,created_at)
        VALUES(:id,:documentId,:revision,:hash,:filename,:content,:status,:reviewStatus,:createdAt)
        """,
        new MapSqlParameterSource("id", versionId)
            .addValue("documentId", docId)
            .addValue("revision", revision)
            .addValue("hash", hash)
            .addValue("filename", filename)
            .addValue("content", content)
            .addValue("status", DocumentStatus.UPLOADED.name())
            .addValue("reviewStatus", KnowledgeReviewStatus.DRAFT.name())
            .addValue("createdAt", timestamp(now)));
    return enqueueIngestion(docId, versionId, now);
  }

  String enqueueIngestion(String docId, String versionId, Instant now) {
    String taskId = UUID.randomUUID().toString();
    jdbc.update(
        """
        INSERT INTO kb_ingestion_task(id,document_id,document_version_id,status,created_at)
        VALUES(:id,:documentId,:versionId,:status,:createdAt)
        """,
        new MapSqlParameterSource("id", taskId)
            .addValue("documentId", docId)
            .addValue("versionId", versionId)
            .addValue("status", IngestionTaskStatus.PENDING.name())
            .addValue("createdAt", timestamp(now)));
    return taskId;
  }

  void resetChunkStatus(String versionId) {
    jdbc.getJdbcOperations()
        .update(
            "UPDATE kb_document_version SET status=?,error_code=NULL WHERE id=? AND status=?",
            DocumentStatus.UPLOADED.name(),
            versionId,
            DocumentStatus.FAILED.name());
  }

  record IngestionClaim(
      String taskId, String docId, String versionId, String token, String content) {}

  IngestionClaim claimIngestion() {
    lock();
    Instant now = Instant.now();
    jdbc.getJdbcOperations()
        .update(
            "UPDATE kb_ingestion_task SET status=?,claim_token=NULL,lease_until=NULL WHERE status=? AND lease_until<? AND attempts<3",
            IngestionTaskStatus.PENDING.name(),
            IngestionTaskStatus.PROCESSING.name(),
            Timestamp.from(now));
    jdbc.getJdbcOperations()
        .update(
            "UPDATE kb_document_version SET status=?,error_code='TASK_RETRIES_EXHAUSTED' WHERE id IN (SELECT document_version_id FROM kb_ingestion_task WHERE status=? AND lease_until<? AND attempts>=3)",
            DocumentStatus.FAILED.name(),
            IngestionTaskStatus.PROCESSING.name(),
            Timestamp.from(now));
    jdbc.getJdbcOperations()
        .update(
            "UPDATE kb_ingestion_task SET status=?,error_code='TASK_RETRIES_EXHAUSTED',completed_at=?,claim_token=NULL,lease_until=NULL WHERE status=? AND lease_until<? AND attempts>=3",
            IngestionTaskStatus.FAILED.name(),
            Timestamp.from(now),
            IngestionTaskStatus.PROCESSING.name(),
            Timestamp.from(now));
    String token = UUID.randomUUID().toString();
    var rows =
        jdbc.getJdbcOperations()
            .query(
                "SELECT t.id,t.document_id,t.document_version_id,v.content_text FROM kb_ingestion_task t JOIN kb_document d ON d.id=t.document_id JOIN kb_document_version v ON v.id=t.document_version_id WHERE t.status=? AND d.deleted_at IS NULL ORDER BY t.created_at,t.id LIMIT 1 FOR UPDATE",
                (row, index) ->
                    new IngestionClaim(
                        row.getString("id"),
                        row.getString("document_id"),
                        row.getString("document_version_id"),
                        token,
                        row.getString("content_text")),
                IngestionTaskStatus.PENDING.name());
    if (rows.isEmpty()) return null;
    var claim = rows.getFirst();
    jdbc.getJdbcOperations()
        .update(
            "UPDATE kb_ingestion_task SET status=?,attempts=attempts+1,claim_token=?,lease_until=? WHERE id=?",
            IngestionTaskStatus.PROCESSING.name(),
            token,
            Timestamp.from(now.plusSeconds(60)),
            claim.taskId());
    return claim;
  }

  boolean advanceIngestion(IngestionClaim claim, DocumentStatus state) {
    if (!state.allowsFrom(ownedStatus(claim))) return false;
    jdbc.getJdbcOperations()
        .update(
            "UPDATE kb_document_version SET status=?,error_code=NULL WHERE id=?",
            state.name(),
            claim.versionId());
    return true;
  }

  private String ownedStatus(IngestionClaim claim) {
    lock();
    var docs =
        jdbc.getJdbcOperations()
            .queryForList(
                "SELECT id FROM kb_document WHERE id=? AND deleted_at IS NULL FOR UPDATE",
                String.class,
                claim.docId());
    if (docs.isEmpty()) return null;
    return jdbc
        .getJdbcOperations()
        .queryForList(
            "SELECT v.status FROM kb_ingestion_task t JOIN kb_document_version v ON v.id=t.document_version_id WHERE t.id=? AND t.status=? AND t.claim_token=? FOR UPDATE",
            String.class,
            claim.taskId(),
            IngestionTaskStatus.PROCESSING.name(),
            claim.token())
        .stream()
        .findFirst()
        .orElse(null);
  }

  void completeIngestion(IngestionClaim claim, List<MarkdownChunker.Chunk> chunks) {
    if (!DocumentStatus.CHUNKED.allowsFrom(ownedStatus(claim))) return;
    jdbc.getJdbcOperations()
        .update("DELETE FROM kb_chunk_meta WHERE document_version_id=?", claim.versionId());
    if (!chunks.isEmpty()) {
      Timestamp createdAt = Timestamp.from(Instant.now());
      SqlParameterSource[] rows =
          chunks.stream()
              .map(
                  chunk ->
                      new MapSqlParameterSource("id", UUID.randomUUID().toString())
                          .addValue("versionId", claim.versionId())
                          .addValue("chunkNo", chunk.chunkNo())
                          .addValue("title", chunk.sectionTitle(), Types.VARCHAR)
                          .addValue("startLine", chunk.startLine())
                          .addValue("endLine", chunk.endLine())
                          .addValue("content", chunk.textContent())
                          .addValue("hash", chunk.textSha256())
                          .addValue("createdAt", createdAt))
              .toArray(SqlParameterSource[]::new);
      jdbc.batchUpdate(
          """
          INSERT INTO kb_chunk_meta(id,document_version_id,chunk_no,section_title,start_line,end_line,
              text_content,text_sha256,created_at)
          VALUES(:id,:versionId,:chunkNo,:title,:startLine,:endLine,:content,:hash,:createdAt)
          """,
          rows);
    }
    jdbc.getJdbcOperations()
        .update(
            "UPDATE kb_document_version SET status=?,chunk_count=?,error_code=NULL WHERE id=?",
            DocumentStatus.CHUNKED.name(),
            chunks.size(),
            claim.versionId());
    jdbc.getJdbcOperations()
        .update(
            "UPDATE kb_ingestion_task SET status=?,completed_at=?,claim_token=NULL,lease_until=NULL,error_code=NULL WHERE id=? AND claim_token=?",
            IngestionTaskStatus.SUCCEEDED.name(),
            Timestamp.from(Instant.now()),
            claim.taskId(),
            claim.token());
  }

  void failIngestion(IngestionClaim claim, String code) {
    if (!DocumentStatus.FAILED.allowsFrom(ownedStatus(claim))) return;
    jdbc.getJdbcOperations()
        .update(
            "UPDATE kb_document_version SET status=?,error_code=? WHERE id=?",
            DocumentStatus.FAILED.name(),
            code,
            claim.versionId());
    jdbc.getJdbcOperations()
        .update(
            "UPDATE kb_ingestion_task SET status=?,error_code=?,completed_at=?,claim_token=NULL,lease_until=NULL WHERE id=? AND claim_token=?",
            IngestionTaskStatus.FAILED.name(),
            code,
            Timestamp.from(Instant.now()),
            claim.taskId(),
            claim.token());
  }

  ManagedPostmortemKnowledge.Revision stageManagedRevision(
      String postmortemId,
      int revision,
      String title,
      String service,
      String environment,
      String author,
      String markdown) {
    String documentId =
        jdbc
            .getJdbcOperations()
            .queryForList(
                "SELECT id FROM kb_document WHERE managed_postmortem_id=? ORDER BY created_at LIMIT 1",
                String.class,
                postmortemId)
            .stream()
            .findFirst()
            .orElse(null);
    String versionId = UUID.randomUUID().toString();
    Timestamp now = Timestamp.from(Instant.now());
    if (documentId == null) {
      documentId = UUID.randomUUID().toString();
      jdbc.update(
          """
          INSERT INTO kb_document(id,title,doc_type,service,environment,component,tags_json,owner_id,
              visibility,version_range,latest_version_id,created_at,updated_at,managed_postmortem_id)
          VALUES(:id,:title,'POSTMORTEM',:service,:environment,'','[]',:owner,
              'SCOPE','',:versionId,:createdAt,:updatedAt,:postmortemId)
          """,
          new MapSqlParameterSource("id", documentId)
              .addValue("title", title)
              .addValue("service", service)
              .addValue("environment", environment)
              .addValue("owner", author)
              .addValue("versionId", versionId)
              .addValue("createdAt", now)
              .addValue("updatedAt", now)
              .addValue("postmortemId", postmortemId));
    } else {
      jdbc.getJdbcOperations()
          .update(
              "UPDATE kb_document SET latest_version_id=?,deprecated=FALSE,deleted_at=NULL,version=version+1,updated_at=? WHERE id=?",
              versionId,
              now,
              documentId);
    }
    stageContentVersion(
        documentId,
        versionId,
        revision,
        "postmortem-" + revision + ".md",
        markdown,
        Digests.sha256(markdown),
        now.toInstant());
    return new ManagedPostmortemKnowledge.Revision(documentId, versionId);
  }

  void withdrawManagedDocument(String postmortemId) {
    jdbc.getJdbcOperations()
        .update(
            "UPDATE kb_document SET deprecated=TRUE,active_version_id=NULL,version=version+1,updated_at=? WHERE managed_postmortem_id=?",
            Timestamp.from(Instant.now()),
            postmortemId);
    Instant now = Instant.now();
    var sources = VectorIndexStatus.deletionSourceValues();
    jdbc.getJdbcOperations()
        .update(
            "UPDATE kb_vector_index SET status=?,error_code='DELETE_PENDING',claim_token=?,lease_until=NULL,completed_at=? WHERE status IN (?,?,?,?,?) AND document_id IN(SELECT id FROM kb_document WHERE managed_postmortem_id=?)",
            VectorIndexStatus.DELETING.name(),
            UUID.randomUUID().toString(),
            Timestamp.from(now),
            sources.get(0),
            sources.get(1),
            sources.get(2),
            sources.get(3),
            sources.get(4),
            postmortemId);
  }

  String chunkStatus(String versionId) {
    return jdbc.getJdbcOperations()
        .queryForObject(
            "SELECT status FROM kb_document_version WHERE id=?", String.class, versionId);
  }

  long documentVersion(String documentId) {
    return jdbc.getJdbcOperations()
        .queryForObject("SELECT version FROM kb_document WHERE id=?", Long.class, documentId);
  }

  String indexStatus(String indexId) {
    return jdbc.getJdbcOperations()
        .queryForObject("SELECT status FROM kb_vector_index WHERE id=?", String.class, indexId);
  }

  boolean managedDocumentAvailable(String documentId) {
    return jdbc.getJdbcOperations()
        .queryForObject(
            "SELECT deprecated,deleted_at FROM kb_document WHERE id=?",
            (row, index) -> !row.getBoolean("deprecated") && row.getTimestamp("deleted_at") == null,
            documentId);
  }

  void deleteExpiredRetrievalSessions() {
    var ids =
        jdbc.getJdbcOperations()
            .queryForList(
                "SELECT id FROM kb_retrieval_session WHERE expires_at<? ORDER BY expires_at,id LIMIT 100 FOR UPDATE",
                String.class,
                Timestamp.from(Instant.now()));
    for (String id : ids) {
      jdbc.getJdbcOperations().update("DELETE FROM kb_retrieval_hit WHERE session_id=?", id);
      jdbc.getJdbcOperations()
          .update(
              "DELETE FROM kb_retrieval_session WHERE id=? AND expires_at<?",
              id,
              Timestamp.from(Instant.now()));
    }
  }

  public boolean reviewedPostmortemVersion(String postmortem, String document, String version) {
    return jdbc.getJdbcOperations()
            .queryForObject(
                "SELECT COUNT(*) FROM postmortem_revision r JOIN postmortem p ON p.id=r.postmortem_id WHERE r.postmortem_id=? AND r.kb_document_id=? AND r.kb_version_id=? AND r.status='PUBLISHED' AND p.status<>'WITHDRAWN' AND r.content_hash=r.reviewed_hash",
                Integer.class,
                postmortem,
                document,
                version)
        == 1;
  }

  public record VectorSource(String status, int chunks) {}

  public record IndexIdentity(String id, String status) {}

  public List<VectorSource> vectorSource(String document, String version) {
    return jdbc.getJdbcOperations()
        .query(
            "SELECT status,chunk_count FROM kb_document_version WHERE id=? AND document_id=? FOR UPDATE",
            (row, index) -> new VectorSource(row.getString("status"), row.getInt("chunk_count")),
            version,
            document);
  }

  public List<IndexIdentity> existingIndex(String version, String profile) {
    return jdbc.getJdbcOperations()
        .query(
            "SELECT id,status FROM kb_vector_index WHERE document_version_id=? AND profile_id=? FOR UPDATE",
            (row, index) -> new IndexIdentity(row.getString("id"), row.getString("status")),
            version,
            profile);
  }

  public void retryVectorIndex(String id) {
    jdbc.getJdbcOperations()
        .update(
            "UPDATE kb_vector_index SET status=?,attempts=0,error_code=NULL,completed_at=NULL,claim_token=NULL,lease_until=NULL WHERE id=? AND status=?",
            VectorIndexStatus.PENDING.name(),
            id,
            VectorIndexStatus.FAILED.name());
  }

  public void insertVectorIndex(
      String id, String document, String version, String profile, VectorProperties properties) {
    jdbc.update(
        """
        INSERT INTO kb_vector_index(id,document_id,document_version_id,profile_id,embedding_model,
            model_revision,dimension,collection_name,status,created_at)
        VALUES(:id,:documentId,:versionId,:profileId,:model,:modelRevision,:dimension,:collection,:status,:createdAt)
        """,
        new MapSqlParameterSource("id", id)
            .addValue("documentId", document)
            .addValue("versionId", version)
            .addValue("profileId", profile)
            .addValue("model", properties.embeddingModel())
            .addValue("modelRevision", properties.modelRevision())
            .addValue("dimension", properties.dimension())
            .addValue("collection", properties.collection())
            .addValue("status", VectorIndexStatus.PENDING.name())
            .addValue("createdAt", Timestamp.from(Instant.now())));
  }

  public List<VectorIndexService.TaskView> vectorTasks(String id) {
    return jdbc.getJdbcOperations()
        .query(
            "SELECT * FROM kb_vector_index WHERE id=?",
            (row, index) ->
                new VectorIndexService.TaskView(
                    id,
                    row.getString("document_id"),
                    row.getString("document_version_id"),
                    row.getString("status"),
                    row.getString("profile_id"),
                    row.getString("embedding_model"),
                    row.getString("model_revision"),
                    row.getInt("dimension"),
                    row.getString("collection_name"),
                    row.getInt("chunk_count"),
                    row.getInt("attempts"),
                    row.getString("error_code"),
                    time(row, "created_at"),
                    time(row, "completed_at")),
            id);
  }

  public List<String> vectorProfileIds(String collection) {
    return jdbc.getJdbcOperations()
        .queryForList(
            "SELECT id FROM kb_vector_profile WHERE collection_name=? FOR UPDATE",
            String.class,
            collection);
  }

  public void insertVectorProfile(String profile, VectorProperties properties) {
    jdbc.update(
        """
        INSERT INTO kb_vector_profile(id,collection_name,embedding_model,model_revision,dimension,created_at)
        VALUES(:id,:collection,:model,:revision,:dimension,:createdAt)
        """,
        new MapSqlParameterSource("id", profile)
            .addValue("collection", properties.collection())
            .addValue("model", properties.embeddingModel())
            .addValue("revision", properties.modelRevision())
            .addValue("dimension", properties.dimension())
            .addValue("createdAt", Timestamp.from(Instant.now())));
  }

  public record SourceChunk(String id, String text, String hash) {}

  public record VectorClaim(
      String id,
      String docId,
      String versionId,
      String token,
      List<SourceChunk> chunks,
      String snapshot) {}

  private record VectorCandidate(String id, String docId, String versionId) {}

  public record DeletedVectorIndex(String id, String versionId, String cleanupToken) {}

  public VectorClaim claimVectorIndex(String profile, int leaseSeconds) {
    lock();
    Instant now = Instant.now();
    markDeletedVectorIndexes(now);
    jdbc.getJdbcOperations()
        .update(
            "UPDATE kb_vector_index SET status=?,error_code='INDEX_LEASE_EXHAUSTED',claim_token=NULL,lease_until=NULL,completed_at=? WHERE profile_id=? AND status IN (?,?) AND lease_until<? AND attempts>=3",
            VectorIndexStatus.FAILED.name(),
            Timestamp.from(now),
            profile,
            VectorIndexStatus.EMBEDDING.name(),
            VectorIndexStatus.INDEXING.name(),
            Timestamp.from(now));
    var rows =
        jdbc.getJdbcOperations()
            .query(
                "SELECT i.id,i.document_id,i.document_version_id FROM kb_vector_index i JOIN kb_document d ON d.id=i.document_id JOIN kb_document_version v ON v.id=i.document_version_id WHERE i.profile_id=? AND d.deleted_at IS NULL AND d.deprecated=FALSE AND v.status=? AND (i.status=? OR (i.status IN (?,?) AND i.lease_until<? AND i.attempts<3)) ORDER BY i.created_at,i.id LIMIT 1",
                (row, index) ->
                    new VectorCandidate(
                        row.getString("id"),
                        row.getString("document_id"),
                        row.getString("document_version_id")),
                profile,
                DocumentStatus.CHUNKED.name(),
                VectorIndexStatus.PENDING.name(),
                VectorIndexStatus.EMBEDDING.name(),
                VectorIndexStatus.INDEXING.name(),
                Timestamp.from(now));
    if (rows.isEmpty()) return null;
    var row = rows.getFirst();
    String id = row.id(), doc = row.docId(), version = row.versionId();
    jdbc.getJdbcOperations()
        .queryForObject("SELECT id FROM kb_document WHERE id=? FOR UPDATE", String.class, doc);
    String current =
        jdbc.getJdbcOperations()
            .queryForObject(
                "SELECT status FROM kb_vector_index WHERE id=? FOR UPDATE", String.class, id);
    if (!VectorIndexStatus.EMBEDDING.allowsFrom(current)) return null;
    List<SourceChunk> chunks = chunks(version);
    int expected =
        jdbc.getJdbcOperations()
            .queryForObject(
                "SELECT chunk_count FROM kb_document_version WHERE id=?", Integer.class, version);
    if (chunks.isEmpty() || chunks.size() > 200 || chunks.size() != expected) {
      jdbc.getJdbcOperations()
          .update(
              "UPDATE kb_vector_index SET status=?,error_code='CHUNK_SNAPSHOT_INVALID',completed_at=? WHERE id=?",
              VectorIndexStatus.FAILED.name(),
              Timestamp.from(now),
              id);
      return null;
    }
    String token = UUID.randomUUID().toString();
    jdbc.getJdbcOperations()
        .update(
            "UPDATE kb_vector_index SET status=?,attempts=attempts+1,claim_token=?,lease_until=?,error_code=NULL,completed_at=NULL WHERE id=?",
            VectorIndexStatus.EMBEDDING.name(),
            token,
            Timestamp.from(now.plusSeconds(leaseSeconds)),
            id);
    return new VectorClaim(id, doc, version, token, List.copyOf(chunks), vectorSnapshot(chunks));
  }

  private List<SourceChunk> chunks(String version) {
    return jdbc.getJdbcOperations()
        .query(
            "SELECT id,text_content,text_sha256 FROM kb_chunk_meta WHERE document_version_id=? ORDER BY chunk_no",
            (r, n) ->
                new SourceChunk(
                    r.getString("id"), r.getString("text_content"), r.getString("text_sha256")),
            version);
  }

  private String vectorSnapshot(List<SourceChunk> chunks) {
    return Digests.key(
        chunks.stream().map(chunk -> Digests.key(chunk.id(), chunk.hash())).toArray(String[]::new));
  }

  public boolean completeVectorIndex(VectorClaim claim) {
    if (!VectorIndexStatus.READY.allowsFrom(ownedVectorStatus(claim))) return false;
    if (!claim.snapshot().equals(vectorSnapshot(chunks(claim.versionId()))))
      throw new IllegalStateException("CHUNK_SNAPSHOT_CHANGED");
    jdbc.getJdbcOperations()
        .update(
            "UPDATE kb_vector_index SET status=?,chunk_count=?,completed_at=?,claim_token=NULL,lease_until=NULL,error_code=NULL WHERE id=? AND claim_token=?",
            VectorIndexStatus.READY.name(),
            claim.chunks().size(),
            Timestamp.from(Instant.now()),
            claim.id(),
            claim.token());
    return true;
  }

  public boolean advanceVectorIndex(VectorClaim claim, VectorIndexStatus status, int leaseSeconds) {
    if (!status.allowsFrom(ownedVectorStatus(claim))) return false;
    jdbc.getJdbcOperations()
        .update(
            "UPDATE kb_vector_index SET status=?,lease_until=? WHERE id=? AND claim_token=?",
            status.name(),
            Timestamp.from(Instant.now().plusSeconds(leaseSeconds)),
            claim.id(),
            claim.token());
    return true;
  }

  private String ownedVectorStatus(VectorClaim claim) {
    lock();
    var ids =
        jdbc.getJdbcOperations()
            .queryForList(
                "SELECT id FROM kb_document WHERE id=? AND deleted_at IS NULL AND deprecated=FALSE FOR UPDATE",
                String.class,
                claim.docId());
    if (ids.isEmpty()) return null;
    return jdbc
        .getJdbcOperations()
        .queryForList(
            "SELECT status FROM kb_vector_index WHERE id=? AND claim_token=? AND status IN (?,?) AND lease_until>? FOR UPDATE",
            String.class,
            claim.id(),
            claim.token(),
            VectorIndexStatus.EMBEDDING.name(),
            VectorIndexStatus.INDEXING.name(),
            Timestamp.from(Instant.now()))
        .stream()
        .findFirst()
        .orElse(null);
  }

  public void failVectorIndex(VectorClaim claim) {
    if (!VectorIndexStatus.FAILED.allowsFrom(ownedVectorStatus(claim))) return;
    jdbc.getJdbcOperations()
        .update(
            "UPDATE kb_vector_index SET status=?,completed_at=?,error_code='VECTOR_INDEX_FAILED',claim_token=NULL,lease_until=NULL WHERE id=? AND claim_token=?",
            VectorIndexStatus.FAILED.name(),
            Timestamp.from(Instant.now()),
            claim.id(),
            claim.token());
  }

  public DeletedVectorIndex compensateDeletedVectorIndex(VectorClaim claim, String profile) {
    lock();
    var docs =
        jdbc.getJdbcOperations()
            .query(
                "SELECT deleted_at FROM kb_document WHERE id=? FOR UPDATE",
                (row, index) -> row.getTimestamp("deleted_at") != null,
                claim.docId());
    if (docs.isEmpty()) return null;
    // 复盘撤回不设置 deleted_at，索引的删除状态仍表明迟到写入需要再次清理。
    // 更换令牌，防止上一轮清理的完成回写吞掉本轮补偿。
    String token = UUID.randomUUID().toString();
    int updated =
        jdbc.getJdbcOperations()
            .update(
                """
            UPDATE kb_vector_index
            SET status=?,claim_token=?,lease_until=NULL,error_code='DELETE_PENDING',completed_at=?
            WHERE id=? AND profile_id=? AND document_id=? AND document_version_id=?
              AND (? OR status IN (?,?))
            """,
                VectorIndexStatus.DELETING.name(),
                token,
                Timestamp.from(Instant.now()),
                claim.id(),
                profile,
                claim.docId(),
                claim.versionId(),
                docs.getFirst(),
                VectorIndexStatus.DELETING.name(),
                VectorIndexStatus.DELETED.name());
    return updated == 1 ? new DeletedVectorIndex(claim.id(), claim.versionId(), token) : null;
  }

  public void completeVectorDeletion(DeletedVectorIndex index, String profile) {
    jdbc.getJdbcOperations()
        .update(
            "UPDATE kb_vector_index SET status=?,error_code=NULL,claim_token=NULL,completed_at=? WHERE id=? AND status=? AND profile_id=? AND claim_token=?",
            VectorIndexStatus.DELETED.name(),
            Timestamp.from(Instant.now()),
            index.id(),
            VectorIndexStatus.DELETING.name(),
            profile,
            index.cleanupToken());
  }

  public void stageDeletedVectorIndexes() {
    lock();
    markDeletedVectorIndexes(Instant.now());
  }

  private void markDeletedVectorIndexes(Instant now) {
    var sources = VectorIndexStatus.deletionSourceValues();
    jdbc.getJdbcOperations()
        .update(
            "UPDATE kb_vector_index SET status=?,claim_token=?,lease_until=NULL,error_code='DELETE_PENDING',completed_at=? WHERE status IN (?,?,?,?,?) AND document_id IN (SELECT id FROM kb_document WHERE deleted_at IS NOT NULL)",
            VectorIndexStatus.DELETING.name(),
            UUID.randomUUID().toString(),
            Timestamp.from(now),
            sources.get(0),
            sources.get(1),
            sources.get(2),
            sources.get(3),
            sources.get(4));
    // 旧版本用 DELETED + DELETE_PENDING 表示未完成清理，保留升级前已入队的任务。
    jdbc.getJdbcOperations()
        .update(
            "UPDATE kb_vector_index SET status=?,claim_token=? WHERE status=? AND error_code='DELETE_PENDING'",
            VectorIndexStatus.DELETING.name(),
            UUID.randomUUID().toString(),
            VectorIndexStatus.DELETED.name());
  }

  public List<DeletedVectorIndex> vectorDeletionBatch(String profile) {
    return jdbc.getJdbcOperations()
        .query(
            "SELECT id,document_version_id,claim_token FROM kb_vector_index WHERE status=? AND profile_id=? ORDER BY created_at LIMIT 10",
            (row, index) ->
                new DeletedVectorIndex(
                    row.getString("id"),
                    row.getString("document_version_id"),
                    row.getString("claim_token")),
            VectorIndexStatus.DELETING.name(),
            profile);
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

  private static Instant time(ResultSet row, String key) throws SQLException {
    var timestamp = row.getTimestamp(key);
    return timestamp == null ? null : timestamp.toInstant();
  }

  public static BusinessException error(int status, String code, String message) {
    return new BusinessException(status, code, message);
  }
}
