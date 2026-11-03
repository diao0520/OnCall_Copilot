package io.oncall.alert.knowledge;

import static io.oncall.alert.knowledge.KnowledgeModels.*;

import io.oncall.alert.RequestContext;
import io.oncall.common.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/knowledge")
public class KnowledgeController {
  private final KnowledgeService service;
  private final KnowledgeRepository repository;

  public KnowledgeController(KnowledgeService service, KnowledgeRepository repository) {
    this.service = service;
    this.repository = repository;
  }

  @PostMapping(value = "/documents", consumes = "application/json")
  Object upload(@Valid @RequestBody Upload body, Authentication auth, HttpServletRequest request) {
    return ResponseEntity.accepted().body(ok(service.upload(body, auth), request));
  }

  @GetMapping("/documents")
  Object list(
      @RequestParam(defaultValue = "1") @Min(1) @Max(1000000) int page,
      @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size,
      @RequestParam(required = false) @Size(max = 120) String service,
      @RequestParam(required = false) @Size(max = 20) String environment,
      @RequestParam(required = false) @Size(max = 40) String docType,
      @RequestParam(required = false) @Size(max = 120) String component,
      Authentication auth,
      HttpServletRequest request) {
    return ok(repository.list(page, size, service, environment, docType, component, auth), request);
  }

  @GetMapping("/documents/{id}")
  Object detail(@PathVariable String id, Authentication auth, HttpServletRequest request) {
    return ok(repository.detail(id, auth), request);
  }

  @GetMapping("/documents/{id}/versions/{versionId}/chunks")
  Object chunks(
      @PathVariable String id,
      @PathVariable String versionId,
      Authentication auth,
      HttpServletRequest request) {
    return ok(repository.chunks(id, versionId, auth), request);
  }

  @GetMapping("/tasks/{id}")
  Object task(@PathVariable String id, Authentication auth, HttpServletRequest request) {
    return ok(repository.task(id, auth), request);
  }

  @PostMapping(value = "/documents/{id}/versions", consumes = "application/json")
  Object version(
      @PathVariable String id,
      @Valid @RequestBody Upload body,
      Authentication auth,
      HttpServletRequest request) {
    return ResponseEntity.accepted().body(ok(service.newVersion(id, body, auth), request));
  }

  @PostMapping(value = "/documents/{id}/publish", consumes = "application/json")
  Object publish(
      @PathVariable String id,
      @Valid @RequestBody Publish body,
      Authentication auth,
      HttpServletRequest request) {
    return ok(service.publish(id, body, auth), request);
  }

  @DeleteMapping("/documents/{id}")
  Object delete(
      @PathVariable String id,
      @RequestParam @Min(0) long expectedVersion,
      Authentication auth,
      HttpServletRequest request) {
    service.delete(id, expectedVersion, auth);
    return ResponseEntity.accepted().body(ok(null, request));
  }

  @PostMapping(value = "/documents/{id}/reindex", consumes = "application/json")
  Object reindex(
      @PathVariable String id,
      @Valid @RequestBody Revision body,
      Authentication auth,
      HttpServletRequest request) {
    return ResponseEntity.accepted()
        .body(ok(service.reindex(id, body.expectedVersion(), auth), request));
  }

  private <T> ApiResponse<T> ok(T value, HttpServletRequest request) {
    return ApiResponse.of("OK", "操作成功", value, RequestContext.id(request));
  }
}
