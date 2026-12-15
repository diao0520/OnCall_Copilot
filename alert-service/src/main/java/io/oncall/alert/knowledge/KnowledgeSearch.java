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

import io.oncall.alert.platform.RequestContext;
import io.oncall.alert.knowledge.vector.*;
import io.oncall.common.ApiResponse;
import io.oncall.common.BusinessException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/knowledge")
public class KnowledgeSearch {
  private static final int CANDIDATE_LIMIT = 1000;
  private static final int DEFAULT_RRF_K = 60;
  private final int defaultTopK;
  private final int rrfK;
  private final io.micrometer.core.instrument.MeterRegistry meters;
  private final KnowledgeRepository repository;
  private final VectorProperties vector;
  private final EmbeddingClient embeddings;
  private final MilvusVectorStore store;

  public KnowledgeSearch(
      KnowledgeRepository repository,
      VectorProperties vector,
      EmbeddingClient embeddings,
      MilvusVectorStore store,
      io.micrometer.core.instrument.MeterRegistry meters,
      RagProperties rag) {
    this.defaultTopK = rag.topK();
    this.rrfK = rag.rrfK();
    this.meters = meters;
    this.repository = repository;
    this.vector = vector;
    this.embeddings = embeddings;
    this.store = store;
  }

  public record Query(
      @NotBlank @Size(max = 500) String query,
      @NotBlank @Pattern(regexp = "[a-z0-9._-]{1,120}") String service,
      @NotBlank @Pattern(regexp = "dev|test|staging|prod") String environment,
      @Size(max = 40) String docType,
      @Size(max = 120) String component,
      @Min(1) @Max(20) Integer limit,
      @Pattern(regexp = "KEYWORD|SPARSE|BM25|DENSE|HYBRID") String strategy,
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
            vector.enabled()
                ? List.of("KEYWORD", "SPARSE", "BM25", "DENSE", "HYBRID")
                : List.of("KEYWORD", "SPARSE", "BM25"),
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
    var timer = io.micrometer.core.instrument.Timer.start(meters);
    try {
      return executeSearch(query, auth, request, requested);
    } finally {
      var strategy =
          switch (requested) {
            case "KEYWORD", "SPARSE", "BM25", "DENSE", "HYBRID" -> requested;
            default -> "UNKNOWN";
          };
      timer.stop(meters.timer("oncall.rag.retrieval.latency", "strategy", strategy));
    }
  }

  private ApiResponse<Result> executeSearch(
      Query query, Authentication auth, HttpServletRequest request, String requested) {
    boolean fallback = !Boolean.FALSE.equals(query.allowFallback());
    int limit = query.limit() == null ? defaultTopK : query.limit();
    boolean sparseRequested = requested.equals("SPARSE") || requested.equals("BM25");
    List<Hit> lexical =
        sparseRequested || requested.equals("HYBRID") ? sparse(query, auth) : keyword(query, auth);
    List<Hit> results;
    String actual = sparseRequested || requested.equals("HYBRID") ? "BM25_V1" : "KEYWORD_V1",
        embeddingStatus = vector.enabled() ? "NOT_INDEXED" : "NOT_CONFIGURED";
    boolean degraded = false;
    String reason = null;
    if (requested.equals("KEYWORD") || sparseRequested) results = lexical;
    else if (!vector.enabled()) {
      if (!fallback) throw unavailable("VECTOR_NOT_CONFIGURED");
      results = lexical;
      degraded = true;
      reason = "VECTOR_NOT_CONFIGURED";
    } else {
      try {
        var candidates = repository.candidates(query, auth, CANDIDATE_LIMIT + 1);
        if (candidates.size() > CANDIDATE_LIMIT) throw unavailable("VECTOR_SCOPE_TOO_LARGE");
        var ready =
            repository.readyVersions(
                vector, candidates.stream().map(Hit::versionId).collect(Collectors.toSet()));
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
        results = requested.equals("DENSE") ? List.copyOf(dense) : fuse(lexical, dense, rrfK);
        actual = requested.equals("DENSE") ? "DENSE_V1" : "HYBRID_RRF_V1";
        embeddingStatus = "READY";
        if (eligible.size() != candidates.size()) {
          degraded = true;
          reason = "PARTIAL_VECTOR_INDEX";
        }
      } catch (BusinessException e) {
        if (e.status() != 503) throw e;
        if (!fallback) throw unavailable("VECTOR_RETRIEVAL_UNAVAILABLE");
        results = lexical;
        degraded = true;
        embeddingStatus = "UNAVAILABLE";
        reason = e.code();
      }
    }
    List<Hit> finalItems = results.stream().filter(hit -> current(hit, auth)).limit(limit).toList();
    String session =
        repository.saveRetrieval(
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

  private List<Hit> sparse(Query query, Authentication auth) {
    List<Hit> candidates = repository.candidates(query, auth, null);
    Map<String, Hit> source = candidates.stream().collect(Collectors.toMap(Hit::chunkId, h -> h));
    var index =
        new Bm25Index(
            candidates.stream()
                .map(
                    hit ->
                        new Bm25Index.Document(
                            hit.chunkId(),
                            hit.title() + "\n" + hit.sectionTitle() + "\n" + hit.textContent()))
                .toList());
    List<Hit> ranked = new ArrayList<>();
    for (var match : index.search(query.query(), candidates.size())) {
      ranked.add(copy(source.get(match.id()), match.score(), ranked.size() + 1, null));
    }
    return List.copyOf(ranked);
  }

  private List<Hit> keyword(Query query, Authentication auth) {
    List<String> terms =
        Arrays.stream(query.query().toLowerCase(Locale.ROOT).strip().split("\s+"))
            .distinct()
            .limit(12)
            .toList();
    var hits =
        repository.keywordCandidates(query, auth, terms).stream()
            .map(
                hit -> {
                  String text = (hit.title() + "\n" + hit.textContent()).toLowerCase(Locale.ROOT);
                  return copy(hit, terms.stream().filter(text::contains).count(), null, null);
                })
            .toList();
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

  public static List<Hit> fuse(List<Hit> keyword, List<Hit> dense) {
    return fuse(keyword, dense, DEFAULT_RRF_K);
  }

  private static List<Hit> fuse(List<Hit> keyword, List<Hit> dense, int rrfK) {
    Map<String, Hit> merged = new HashMap<>();
    Map<String, Double> scores = new HashMap<>();
    for (int i = 0; i < keyword.size(); i++) {
      var h = keyword.get(i);
      merged.put(h.chunkId(), copy(h, 0, i + 1, null));
      scores.merge(h.chunkId(), 1.0 / (rrfK + i + 1), Double::sum);
    }
    for (int i = 0; i < dense.size(); i++) {
      var h = dense.get(i);
      var previous = merged.get(h.chunkId());
      merged.put(h.chunkId(), copy(h, 0, previous == null ? null : previous.keywordRank(), i + 1));
      scores.merge(h.chunkId(), 1.0 / (rrfK + i + 1), Double::sum);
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
      Instant from = doc.effectiveFrom(), to = doc.effectiveTo();
      return repository.isRetrievable(doc)
          && hit.versionId().equals(doc.activeVersionId())
          && !doc.deprecated()
          && (from == null || !from.isAfter(now))
          && (to == null || to.isAfter(now));
    } catch (BusinessException e) {
      if (e.status() == 403 || e.status() == 404) return false;
      throw e;
    }
  }

  @GetMapping("/retrieval-sessions/{id}")
  public ApiResponse<Result> session(
      @PathVariable String id, Authentication auth, HttpServletRequest request) {
    var session = repository.retrievalSession(id, auth.getName());
    var hits = repository.retrievalHits(id);
    return ok(
        new Result(
            session.actualStrategy(),
            session.embeddingStatus(),
            hits.stream().filter(h -> current(h, auth)).toList(),
            session.requestedStrategy(),
            session.degraded(),
            session.degradedReason(),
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
