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

import static io.oncall.alert.knowledge.KnowledgeModels.*;

import io.oncall.alert.platform.RequestContext;
import io.oncall.common.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.ConstraintViolationException;
import jakarta.validation.Valid;
import jakarta.validation.Validator;
import jakarta.validation.constraints.*;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/v1/knowledge")
public class KnowledgeController {
  private final KnowledgeService service;
  private final KnowledgeRepository repository;
  private final DocumentTextExtractor extractor;
  private final Validator validator;

  public KnowledgeController(
      KnowledgeService service,
      KnowledgeRepository repository,
      DocumentTextExtractor extractor,
      Validator validator) {
    this.service = service;
    this.repository = repository;
    this.extractor = extractor;
    this.validator = validator;
  }

  @PostMapping(value = "/documents", consumes = "application/json")
  Object upload(@Valid @RequestBody Upload body, Authentication auth, HttpServletRequest request) {
    DocumentTextExtractor.requireTextUpload(body.filename());
    return ResponseEntity.accepted().body(ok(service.upload(body, auth), request));
  }

  @PostMapping(value = "/documents", consumes = "multipart/form-data")
  Object uploadFile(
      @RequestPart("metadata") Upload metadata,
      @RequestPart("file") MultipartFile file,
      Authentication auth,
      HttpServletRequest request) {
    return ResponseEntity.accepted()
        .body(ok(service.upload(parse(file, metadata, auth), auth), request));
  }

  @PostMapping(value = "/documents/{id}/versions", consumes = "multipart/form-data")
  Object versionFile(
      @PathVariable String id,
      @RequestPart("metadata") Upload metadata,
      @RequestPart("file") MultipartFile file,
      Authentication auth,
      HttpServletRequest request) {
    return ResponseEntity.accepted()
        .body(ok(service.newVersion(id, parse(file, metadata, auth), auth), request));
  }

  private Upload parse(MultipartFile file, Upload metadata, Authentication auth) {
    repository.requireAdmin(auth);
    Upload parsed = extractor.extract(file, metadata);
    var violations = validator.validate(parsed);
    if (!violations.isEmpty()) throw new ConstraintViolationException(violations);
    return parsed;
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
    DocumentTextExtractor.requireTextUpload(body.filename());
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
