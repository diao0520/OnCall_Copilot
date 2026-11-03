package io.oncall.alert.knowledge;

import io.oncall.alert.Digests;
import io.oncall.alert.RequestContext;
import io.oncall.alert.knowledge.vector.*;
import io.oncall.common.ApiResponse;
import io.oncall.common.BusinessException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/knowledge")
public class KnowledgeSearch {
  private static final int CANDIDATE_LIMIT = 1000;
  private final JdbcTemplate jdbc;
  private final KnowledgeRepository repository;
  private final VectorProperties vector;
  private final EmbeddingClient embeddings;
  private final MilvusVectorStore store;
  private final TransactionTemplate transaction;

  public KnowledgeSearch(
      JdbcTemplate jdbc,
      KnowledgeRepository repository,
      VectorProperties vector,
      EmbeddingClient embeddings,
      MilvusVectorStore store,
      PlatformTransactionManager manager) {
    this.jdbc = jdbc;
    this.repository = repository;
    this.vector = vector;
    this.embeddings = embeddings;
    this.store = store;
    this.transaction = new TransactionTemplate(manager);
  }

  public record Query(
      @NotBlank @Size(max = 500) String query,
      @NotBlank @Pattern(regexp = "[a-z0-9._-]{1,120}") String service,
      @NotBlank @Pattern(regexp = "dev|test|staging|prod") String environment,
      @Size(max = 40) String docType,
      @Size(max = 120) String component,
      @Min(1) @Max(20) Integer limit,
      @Pattern(regexp = "KEYWORD|DENSE|HYBRID") String strategy,
      Boolean allowFallback) {}

  public record Hit(
      String docId,
      String versionId,
      String chunkId,
      String title,
      String sectionTitle,
      int startLine,
      int endLine,
      String textContent,
      int versionNo,
      double score,
      Integer keywordRank,
      Integer denseRank) {}

  public record Result(
      String strategy,
      String embeddingStatus,
      List<Hit> items,
      String requestedStrategy,
      boolean degraded,
      String degradedReason,
      String retrievalSessionId) {}

  public record Capabilities(
      boolean vectorEnabled,
      String defaultStrategy,
      List<String> availableStrategies,
      String embeddingModel,
      Integer dimension,
      String modelRevision,
      String collection) {}

  @GetMapping("/retrieval-capabilities")
  public ApiResponse<Capabilities> capabilities(HttpServletRequest request) {
    return ok(
        new Capabilities(
            vector.enabled(),
            "KEYWORD",
            vector.enabled() ? List.of("KEYWORD", "DENSE", "HYBRID") : List.of("KEYWORD"),
            vector.enabled() ? vector.embeddingModel() : null,
            vector.enabled() ? vector.dimension() : null,
            vector.enabled() ? vector.modelRevision() : null,
            vector.enabled() ? vector.collection() : null),
        request);
  }

  @PostMapping(value = "/search", consumes = "application/json")
  public ApiResponse<Result> search(
      @Valid @RequestBody Query query, Authentication auth, HttpServletRequest request) {
    String requested = query.strategy() == null ? "KEYWORD" : query.strategy();
    boolean fallback = !Boolean.FALSE.equals(query.allowFallback());
    int limit = query.limit() == null ? 5 : query.limit();
    List<Hit> keyword = keyword(query, auth);
    List<Hit> results;
    String actual = "KEYWORD_V1",
        embeddingStatus = vector.enabled() ? "NOT_INDEXED" : "NOT_CONFIGURED";
    boolean degraded = false;
    String reason = null;
    if (requested.equals("KEYWORD")) results = keyword;
    else if (!vector.enabled()) {
      if (!fallback) throw unavailable("VECTOR_NOT_CONFIGURED");
      results = keyword;
      degraded = true;
      reason = "VECTOR_NOT_CONFIGURED";
    } else {
      try {
        var candidates = candidates(query, auth);
        if (candidates.size() > CANDIDATE_LIMIT) throw unavailable("VECTOR_SCOPE_TOO_LARGE");
        var ready =
            readyVersions(candidates.stream().map(Hit::versionId).collect(Collectors.toSet()));
        var eligible = candidates.stream().filter(h -> ready.contains(h.versionId())).toList();
        if (eligible.isEmpty()) throw unavailable("VECTOR_NOT_INDEXED");
        Set<String> allowed =
            eligible.stream().map(Hit::chunkId).collect(Collectors.toUnmodifiableSet());
        var embedding = embeddings.embed(List.of(query.query()));
        List<MilvusVectorStore.ScoredId> scored =
            store.search(embedding.getFirst(), allowed, Math.min(40, allowed.size()));
        Map<String, Hit> source = eligible.stream().collect(Collectors.toMap(Hit::chunkId, h -> h));
        List<Hit> dense = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (var item : scored) {
          Hit hit = source.get(item.chunkId());
          if (hit == null || !seen.add(item.chunkId())) continue;
          dense.add(copy(hit, item.score(), null, dense.size() + 1));
        }
        results = requested.equals("DENSE") ? List.copyOf(dense) : fuse(keyword, dense);
        actual = requested.equals("DENSE") ? "DENSE_V1" : "HYBRID_RRF_V1";
        embeddingStatus = "READY";
        if (eligible.size() != candidates.size()) {
          degraded = true;
          reason = "PARTIAL_VECTOR_INDEX";
        }
      } catch (BusinessException e) {
        if (e.status() != 503) throw e;
        if (!fallback) throw unavailable("VECTOR_RETRIEVAL_UNAVAILABLE");
        results = keyword;
        degraded = true;
        embeddingStatus = "UNAVAILABLE";
        reason = e.code();
      }
    }
    List<Hit> finalItems = results.stream().filter(hit -> current(hit, auth)).limit(limit).toList();
    String session =
        save(
            query.query(),
            requested,
            actual,
            embeddingStatus,
            degraded,
            reason,
            finalItems,
            auth.getName());
    return ok(
        new Result(
            actual, embeddingStatus, List.copyOf(finalItems), requested, degraded, reason, session),
        request);
  }

  private String baseSql() {
    return "SELECT d.id AS doc_id,d.title,v.id AS version_id,v.version_no,c.* FROM kb_document d JOIN kb_document_version v ON v.id=d.active_version_id JOIN kb_chunk_meta c ON c.document_version_id=v.id WHERE ";
  }

  private String validSql() {
    return " AND d.deprecated=FALSE AND v.status='CHUNKED' AND v.review_status='PUBLISHED' AND (d.effective_from IS NULL OR d.effective_from<=?) AND (d.effective_to IS NULL OR d.effective_to>?)";
  }

  private ArrayList<Object> arguments(KnowledgeRepository.Filter filter) {
    var args = new ArrayList<>(filter.parameters());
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

  private List<Hit> candidates(Query query, Authentication auth) {
    var filter =
        repository.filter(
            auth, query.service(), query.environment(), query.docType(), query.component());
    return jdbc.query(
        baseSql() + filter.sql() + validSql() + " ORDER BY d.id,c.chunk_no LIMIT 1001",
        (r, n) -> row(r),
        arguments(filter).toArray());
  }

  private List<Hit> keyword(Query query, Authentication auth) {
    var filter =
        repository.filter(
            auth, query.service(), query.environment(), query.docType(), query.component());
    var args = arguments(filter);
    List<String> terms =
        Arrays.stream(query.query().toLowerCase(Locale.ROOT).strip().split("\s+"))
            .distinct()
            .limit(12)
            .toList();
    var sql = new StringBuilder(baseSql() + filter.sql() + validSql() + " AND (");
    for (int i = 0; i < terms.size(); i++) {
      if (i > 0) sql.append(" OR ");
      sql.append("LOWER(c.text_content) LIKE ? ESCAPE '!' OR LOWER(d.title) LIKE ? ESCAPE '!'");
      String value =
          "%" + terms.get(i).replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
      args.add(value);
      args.add(value);
    }
    sql.append(") ORDER BY d.id,c.chunk_no LIMIT 200");
    var hits =
        jdbc.query(
            sql.toString(),
            (r, n) -> {
              Hit h = row(r);
              String text = (h.title() + "\n" + h.textContent()).toLowerCase(Locale.ROOT);
              return copy(h, terms.stream().filter(text::contains).count(), null, null);
            },
            args.toArray());
    var ordered =
        hits.stream()
            .sorted(
                Comparator.comparingDouble(Hit::score)
                    .reversed()
                    .thenComparing(Hit::docId)
                    .thenComparingInt(Hit::startLine))
            .toList();
    List<Hit> ranked = new ArrayList<>();
    for (Hit hit : ordered) ranked.add(copy(hit, hit.score(), ranked.size() + 1, null));
    return List.copyOf(ranked);
  }

  private Set<String> readyVersions(Set<String> versions) {
    if (versions.isEmpty()) return Set.of();
    var args = new ArrayList<Object>();
    args.add(vector.collection());
    args.add(vector.embeddingModel());
    args.add(vector.modelRevision());
    args.add(vector.dimension());
    args.addAll(versions);
    return Set.copyOf(
        jdbc.queryForList(
            "SELECT i.document_version_id FROM kb_vector_index i JOIN kb_vector_profile p ON p.id=i.profile_id WHERE i.status='READY' AND p.collection_name=? AND p.embedding_model=? AND p.model_revision=? AND p.dimension=? AND i.document_version_id IN ("
                + String.join(",", Collections.nCopies(versions.size(), "?"))
                + ")",
            String.class,
            args.toArray()));
  }

  public static List<Hit> fuse(List<Hit> keyword, List<Hit> dense) {
    Map<String, Hit> merged = new HashMap<>();
    Map<String, Double> scores = new HashMap<>();
    for (int i = 0; i < keyword.size(); i++) {
      var h = keyword.get(i);
      merged.put(h.chunkId(), copy(h, 0, i + 1, null));
      scores.merge(h.chunkId(), 1.0 / (60 + i + 1), Double::sum);
    }
    for (int i = 0; i < dense.size(); i++) {
      var h = dense.get(i);
      var previous = merged.get(h.chunkId());
      merged.put(h.chunkId(), copy(h, 0, previous == null ? null : previous.keywordRank(), i + 1));
      scores.merge(h.chunkId(), 1.0 / (60 + i + 1), Double::sum);
    }
    return merged.values().stream()
        .map(h -> copy(h, scores.get(h.chunkId()), h.keywordRank(), h.denseRank()))
        .sorted(Comparator.comparingDouble(Hit::score).reversed().thenComparing(Hit::chunkId))
        .toList();
  }

  private static Hit copy(Hit h, double score, Integer keyword, Integer dense) {
    return new Hit(
        h.docId(),
        h.versionId(),
        h.chunkId(),
        h.title(),
        h.sectionTitle(),
        h.startLine(),
        h.endLine(),
        h.textContent(),
        h.versionNo(),
        score,
        keyword,
        dense);
  }

  private boolean current(Hit hit, Authentication auth) {
    try {
      var doc = repository.getAuthorized(hit.docId(), auth);
      Instant now = Instant.now();
      Instant from = KnowledgeRepository.time(doc, "effective_from"),
          to = KnowledgeRepository.time(doc, "effective_to");
      return hit.versionId().equals(doc.get("active_version_id"))
          && !Boolean.TRUE.equals(doc.get("deprecated"))
          && (from == null || !from.isAfter(now))
          && (to == null || to.isAfter(now));
    } catch (BusinessException e) {
      if (e.status() == 403 || e.status() == 404) return false;
      throw e;
    }
  }

  private String save(
      String query,
      String requested,
      String actual,
      String status,
      boolean degraded,
      String reason,
      List<Hit> hits,
      String user) {
    String id = UUID.randomUUID().toString();
    transaction.executeWithoutResult(
        tx -> {
          Timestamp now = Timestamp.from(Instant.now());
          jdbc.update(
              "INSERT INTO kb_retrieval_session(id,user_id,query_sha256,requested_strategy,actual_strategy,embedding_status,degraded,degraded_reason,created_at,expires_at) VALUES(?,?,?,?,?,?,?,?,?,?)",
              id,
              user,
              Digests.sha256(query),
              requested,
              actual,
              status,
              degraded,
              reason,
              now,
              Timestamp.from(Instant.now().plusSeconds(86400)));
          int rank = 0;
          for (Hit h : hits)
            jdbc.update(
                "INSERT INTO kb_retrieval_hit(session_id,rank_position,document_id,document_version_id,chunk_id,score,keyword_rank,dense_position) VALUES(?,?,?,?,?,?,?,?)",
                id,
                ++rank,
                h.docId(),
                h.versionId(),
                h.chunkId(),
                h.score(),
                h.keywordRank(),
                h.denseRank());
        });
    return id;
  }

  @GetMapping("/retrieval-sessions/{id}")
  public ApiResponse<Result> session(
      @PathVariable String id, Authentication auth, HttpServletRequest request) {
    var sessions =
        jdbc.queryForList(
            "SELECT * FROM kb_retrieval_session WHERE id=? AND user_id=? AND expires_at>?",
            id,
            auth.getName(),
            Timestamp.from(Instant.now()));
    if (sessions.isEmpty())
      throw new BusinessException(404, "RETRIEVAL_SESSION_NOT_FOUND", "检索会话不存在、已到期或无权读取");
    var session = sessions.getFirst();
    var hits =
        jdbc.query(
            "SELECT d.id AS doc_id,d.title,v.id AS version_id,v.version_no,c.*,h.score AS hit_score,h.keyword_rank,h.dense_position FROM kb_retrieval_hit h JOIN kb_document d ON d.id=h.document_id JOIN kb_document_version v ON v.id=h.document_version_id JOIN kb_chunk_meta c ON c.id=h.chunk_id AND c.document_version_id=v.id WHERE h.session_id=? ORDER BY h.rank_position",
            (r, n) ->
                copy(
                    row(r),
                    r.getDouble("hit_score"),
                    (Integer) r.getObject("keyword_rank"),
                    (Integer) r.getObject("dense_position")),
            id);
    return ok(
        new Result(
            (String) session.get("actual_strategy"),
            (String) session.get("embedding_status"),
            hits.stream().filter(h -> current(h, auth)).toList(),
            (String) session.get("requested_strategy"),
            Boolean.TRUE.equals(session.get("degraded")),
            (String) session.get("degraded_reason"),
            id),
        request);
  }

  private BusinessException unavailable(String code) {
    return new BusinessException(503, code, "向量检索暂不可用；可显式允许降级到关键词检索");
  }

  private <T> ApiResponse<T> ok(T data, HttpServletRequest request) {
    return ApiResponse.of("OK", "检索完成；排序分值不是概率", data, RequestContext.id(request));
  }
}
