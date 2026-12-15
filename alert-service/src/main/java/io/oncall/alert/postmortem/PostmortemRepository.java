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

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.oncall.common.BusinessException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.springframework.stereotype.Repository;

@Repository
class PostmortemRepository {
  private static final String BACKFILL_FILTER =
      """
      FROM postmortem_revision r JOIN postmortem p ON p.id=r.postmortem_id
      WHERE r.status=:published AND p.status<>:withdrawn AND r.index_status IN (:working)
      """;
  private static final List<String> IN_PROGRESS =
      List.of(
          PostmortemIndexStatus.PENDING.name(),
          PostmortemIndexStatus.CHUNKING.name(),
          PostmortemIndexStatus.INDEXING.name());

  private final NamedParameterJdbcTemplate jdbc;
  private final ObjectMapper mapper;

  PostmortemRepository(NamedParameterJdbcTemplate jdbc, ObjectMapper mapper) {
    this.jdbc = jdbc;
    this.mapper = mapper;
  }

  record RootRow(
      String id,
      String incidentId,
      String authorId,
      PostmortemStatus status,
      long version,
      int currentRevision,
      Instant createdAt,
      Instant updatedAt) {}

  record RevisionRow(
      String id,
      String postmortemId,
      int revision,
      PostmortemStatus status,
      String contentJson,
      String snapshotJson,
      String contentHash,
      String reviewedHash,
      String reviewerId,
      String reviewReason,
      String kbDocumentId,
      String kbVersionId,
      String indexId,
      PostmortemIndexStatus indexStatus,
      String errorCode) {}

  static final RowMapper<RevisionRow> REVISION_ROW =
      (r, n) ->
          new RevisionRow(
              r.getString("id"),
              r.getString("postmortem_id"),
              r.getInt("revision"),
              PostmortemStatus.valueOf(r.getString("status")),
              r.getString("content_json"),
              r.getString("snapshot_json"),
              r.getString("content_hash"),
              r.getString("reviewed_hash"),
              r.getString("reviewer_id"),
              r.getString("review_reason"),
              r.getString("kb_document_id"),
              r.getString("kb_version_id"),
              r.getString("index_id"),
              PostmortemIndexStatus.valueOf(r.getString("index_status")),
              r.getString("error_code"));

  RootRow root(String id) {
    var rows =
        jdbc.query(
            "SELECT * FROM postmortem WHERE id=:id",
            Map.of("id", id),
            (r, n) ->
                new RootRow(
                    r.getString("id"),
                    r.getString("incident_id"),
                    r.getString("author_id"),
                    PostmortemStatus.valueOf(r.getString("status")),
                    r.getLong("version"),
                    r.getInt("current_revision"),
                    time(r, "created_at"),
                    time(r, "updated_at")));
    if (rows.isEmpty()) throw new BusinessException(404, "POSTMORTEM_NOT_FOUND", "复盘不存在");
    return rows.getFirst();
  }

  RevisionRow revision(RootRow postmortem) {
    return jdbc.queryForObject(
        "SELECT * FROM postmortem_revision WHERE postmortem_id=:id AND revision=:revision",
        Map.of("id", postmortem.id(), "revision", postmortem.currentRevision()),
        REVISION_ROW);
  }

  private static Instant time(ResultSet row, String field) throws SQLException {
    var timestamp = row.getTimestamp(field);
    return timestamp == null ? null : timestamp.toInstant();
  }

  void lockWorkflow() {
    jdbc.queryForObject(
        "SELECT id FROM diagnosis_dispatch_lock WHERE id=1 FOR UPDATE", Map.of(), Integer.class);
  }

  void lockIncident(String id) {
    jdbc.queryForObject(
        "SELECT id FROM incident WHERE id=:id FOR UPDATE", Map.of("id", id), String.class);
  }

  String prior(String key, String hash) {
    var rows =
        jdbc.query(
            "SELECT payload_hash,resource_id FROM postmortem_request WHERE request_key=:key",
            Map.of("key", key),
            (r, n) -> new RequestRow(r.getString("payload_hash"), r.getString("resource_id")));
    if (rows.isEmpty()) return null;
    if (!hash.equals(rows.getFirst().hash())) throw PostmortemService.error("IDEMPOTENCY_CONFLICT");
    return rows.getFirst().id();
  }

  private record RequestRow(String hash, String id) {}

  void remember(String key, String hash, String id) {
    jdbc.update(
        "INSERT INTO postmortem_request(request_key,payload_hash,resource_id,created_at) VALUES(:key,:hash,:id,:now)",
        Map.of("key", key, "hash", hash, "id", id, "now", stamp()));
  }

  void history(String id, int revision, String action, String actor, String reason) {
    jdbc.update(
        """
        INSERT INTO postmortem_history(id,postmortem_id,revision,action,actor_id,reason,occurred_at)
        VALUES(:id,:postmortem,:revision,:action,:actor,:reason,:now)
        """,
        Map.of(
            "id",
            UUID.randomUUID().toString(),
            "postmortem",
            id,
            "revision",
            revision,
            "action",
            action,
            "actor",
            actor,
            "reason",
            reason,
            "now",
            stamp()));
  }

  List<PostmortemModels.History> history(String id) {
    return jdbc.query(
        "SELECT * FROM postmortem_history WHERE postmortem_id=:id ORDER BY occurred_at,id LIMIT 300",
        Map.of("id", id),
        (r, n) ->
            new PostmortemModels.History(
                r.getString("action"),
                r.getString("actor_id"),
                r.getString("reason"),
                r.getInt("revision"),
                r.getTimestamp("occurred_at").toInstant()));
  }

  void replaceActionItems(String revisionId, List<PostmortemModels.ActionItem> items) {
    jdbc.update(
        "DELETE FROM postmortem_action_item WHERE revision_id=:revision",
        Map.of("revision", revisionId));
    if (items.isEmpty()) return;
    SqlParameterSource[] rows =
        IntStream.range(0, items.size())
            .mapToObj(
                position -> {
                  var item = items.get(position);
                  return new MapSqlParameterSource()
                      .addValue("revision", revisionId)
                      .addValue("item", item.itemId())
                      .addValue("position", position)
                      .addValue("title", item.title())
                      .addValue("owner", item.ownerId())
                      .addValue("due", item.dueDate())
                      .addValue("status", item.status());
                })
            .toArray(SqlParameterSource[]::new);
    jdbc.batchUpdate(
        """
        INSERT INTO postmortem_action_item(revision_id,item_id,position_no,title,owner_id,due_date,status)
        VALUES(:revision,:item,:position,:title,:owner,:due,:status)
        """,
        rows);
  }

  ObjectNode snapshot(String incidentId) {
    var result = mapper.createObjectNode();
    var args = Map.of("incident", incidentId);
    result.set(
        "incident",
        mapper.valueToTree(jdbc.queryForMap("SELECT * FROM incident WHERE id=:incident", args)));
    result.set(
        "timeline",
        mapper.valueToTree(
            jdbc.queryForList(
                """
        SELECT event_type,summary,actor_id,occurred_at FROM incident_timeline
        WHERE incident_id=:incident AND relation_id IS NULL ORDER BY sequence_id LIMIT 300
        """,
                args)));
    result.set(
        "workOrders",
        mapper.valueToTree(
            jdbc.queryForList(
                """
        SELECT id,title,status,actual_actions,action_result,evidence,performed_at,resolved_at,closed_at,customer_impact
        FROM work_order WHERE incident_id=:incident ORDER BY created_at,id LIMIT 100
        """,
                args)));
    result.set(
        "recoveryChecks",
        mapper.valueToTree(
            jdbc.queryForList(
                """
        SELECT id,work_order_id,rule_id,rule_version,status,result,error_code,window_start,window_end,completed_at
        FROM recovery_check WHERE incident_id=:incident ORDER BY created_at,id LIMIT 100
        """,
                args)));
    return result;
  }

  void insertRoot(String id, String incident, String author) {
    jdbc.update(
        """
        INSERT INTO postmortem(id,incident_id,author_id,status,current_revision,version,created_at,updated_at)
        VALUES(:id,:incident,:author,:status,1,0,:created,:updated)
        """,
        Map.of(
            "id",
            id,
            "incident",
            incident,
            "author",
            author,
            "status",
            PostmortemStatus.DRAFT.name(),
            "created",
            stamp(),
            "updated",
            stamp()));
  }

  void insertRevision(
      String id, String postmortem, int revision, String content, String snapshot, String hash) {
    jdbc.update(
        """
        INSERT INTO postmortem_revision
          (id,postmortem_id,revision,status,content_json,snapshot_json,content_hash,index_status,created_at)
        VALUES(:id,:postmortem,:revision,:status,:content,:snapshot,:hash,:indexStatus,:now)
        """,
        Map.of(
            "id",
            id,
            "postmortem",
            postmortem,
            "revision",
            revision,
            "status",
            PostmortemStatus.DRAFT.name(),
            "content",
            content,
            "snapshot",
            snapshot,
            "hash",
            hash,
            "indexStatus",
            PostmortemIndexStatus.PENDING.name(),
            "now",
            stamp()));
  }

  List<RevisionRow> revisions(String id) {
    return jdbc.query(
        "SELECT * FROM postmortem_revision WHERE postmortem_id=:id ORDER BY revision DESC LIMIT 100",
        Map.of("id", id),
        REVISION_ROW);
  }

  List<String> idsForIncident(String id) {
    return jdbc.queryForList(
        "SELECT id FROM postmortem WHERE incident_id=:id ORDER BY updated_at DESC,id LIMIT 100",
        Map.of("id", id),
        String.class);
  }

  void edit(String id, int revision, String content, String hash) {
    jdbc.update(
        """
        UPDATE postmortem_revision SET content_json=:content,content_hash=:hash,reviewed_hash=NULL,
        reviewer_id=NULL,review_reason=NULL
        WHERE postmortem_id=:id AND revision=:revision
        """,
        Map.of("id", id, "revision", revision, "content", content, "hash", hash));
  }

  void bump(String id, PostmortemStatus status) {
    jdbc.update(
        "UPDATE postmortem SET status=:status,version=version+1,updated_at=:now WHERE id=:id",
        Map.of("status", status.name(), "now", stamp(), "id", id));
  }

  void review(String revision, String reviewer, String reason, String hash) {
    jdbc.update(
        "UPDATE postmortem_revision SET reviewer_id=:reviewer,review_reason=:reason,reviewed_hash=:hash WHERE id=:id",
        new MapSqlParameterSource()
            .addValue("reviewer", reviewer)
            .addValue("reason", reason)
            .addValue("hash", hash)
            .addValue("id", revision));
  }

  void withdraw(String id) {
    jdbc.update(
        """
        UPDATE postmortem_revision SET status=:withdrawn,index_status=:revoked,error_code='POSTMORTEM_WITHDRAWN'
        WHERE postmortem_id=:id
        """,
        Map.of(
            "withdrawn",
            PostmortemStatus.WITHDRAWN.name(),
            "revoked",
            PostmortemIndexStatus.REVOKED.name(),
            "id",
            id));
  }

  void advanceRevision(String id) {
    jdbc.update(
        "UPDATE postmortem SET current_revision=current_revision+1 WHERE id=:id", Map.of("id", id));
  }

  void retryIndex(String id) {
    jdbc.update(
        "UPDATE postmortem_revision SET index_status=:pending,index_id=NULL,error_code=NULL WHERE id=:id",
        Map.of("pending", PostmortemIndexStatus.PENDING.name(), "id", id));
  }

  void setReviewStatus(String id, PostmortemStatus status) {
    jdbc.update(
        "UPDATE postmortem_revision SET status=:status WHERE id=:id",
        Map.of("status", status.name(), "id", id));
  }

  void attachKnowledge(String id, String document, String version) {
    jdbc.update(
        """
        UPDATE postmortem_revision SET kb_document_id=:document,kb_version_id=:version,
          index_status=:chunking,error_code=NULL WHERE id=:id
        """,
        Map.of(
            "document",
            document,
            "version",
            version,
            "chunking",
            PostmortemIndexStatus.CHUNKING.name(),
            "id",
            id));
  }

  List<String> pendingBackfill() {
    return jdbc.queryForList(
        "SELECT r.id " + BACKFILL_FILTER + " ORDER BY r.created_at,r.id LIMIT 10",
        backfillParameters(),
        String.class);
  }

  List<RevisionRow> pendingBackfill(String id) {
    return jdbc.query(
        "SELECT r.* " + BACKFILL_FILTER + " AND r.id=:id",
        backfillParameters().addValue("id", id),
        REVISION_ROW);
  }

  private MapSqlParameterSource backfillParameters() {
    return new MapSqlParameterSource()
        .addValue("published", PostmortemStatus.PUBLISHED.name())
        .addValue("withdrawn", PostmortemStatus.WITHDRAWN.name())
        .addValue("working", IN_PROGRESS);
  }

  void attachVectorIndex(String id, String indexId) {
    jdbc.update(
        "UPDATE postmortem_revision SET index_id=:index,index_status=:status,error_code=NULL WHERE id=:id",
        Map.of("index", indexId, "status", PostmortemIndexStatus.INDEXING.name(), "id", id));
  }

  int latestReadyRevision(String id) {
    return jdbc.queryForObject(
        "SELECT COALESCE(MAX(revision),0) FROM postmortem_revision WHERE postmortem_id=:id AND index_status=:ready",
        Map.of("id", id, "ready", PostmortemIndexStatus.READY.name()),
        Integer.class);
  }

  void failBackfill(String id) {
    jdbc.update(
        """
        UPDATE postmortem_revision SET index_status=:failed,error_code='POSTMORTEM_BACKFILL_FAILED'
        WHERE id=:id AND status=:published AND index_status<>:ready
        """,
        Map.of(
            "id",
            id,
            "failed",
            PostmortemIndexStatus.FAILED.name(),
            "published",
            PostmortemStatus.PUBLISHED.name(),
            "ready",
            PostmortemIndexStatus.READY.name()));
  }

  void setIndexStatus(String id, PostmortemIndexStatus status, String code) {
    jdbc.update(
        "UPDATE postmortem_revision SET index_status=:status,error_code=:code WHERE id=:id",
        new MapSqlParameterSource()
            .addValue("status", status.name())
            .addValue("code", code)
            .addValue("id", id));
  }

  private static Timestamp stamp() {
    return Timestamp.from(Instant.now());
  }
}
