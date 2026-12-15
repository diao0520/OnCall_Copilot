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
package io.oncall.alert.diagnosis;

import static io.oncall.alert.diagnosis.DiagnosisModels.*;

import io.oncall.alert.platform.RequestContext;
import io.oncall.common.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import org.springframework.http.*;
import org.springframework.security.core.Authentication;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
@RequestMapping("/api/v1")
@Validated
public class DiagnosisController {
  private final DiagnosisService service;
  private final DiagnosisEventStream stream;
  private final DiagnosisApprovalGateway approvals;

  public DiagnosisController(
      DiagnosisService service, DiagnosisEventStream stream, DiagnosisApprovalGateway approvals) {
    this.service = service;
    this.stream = stream;
    this.approvals = approvals;
  }

  @GetMapping("/incidents/{id}/diagnosis-preview")
  public Object preview(@PathVariable String id, Authentication auth, HttpServletRequest request) {
    return ok(service.preview(id, auth), request);
  }

  @PostMapping("/incidents/{id}/diagnoses")
  public ResponseEntity<?> start(
      @PathVariable String id,
      @Valid @RequestBody Start body,
      @RequestHeader(value = "Idempotency-Key", required = false) String key,
      Authentication auth,
      HttpServletRequest request) {
    if (body.approvalAssigneeId() != null)
      approvals.validateRequest(auth, body.approvalAssigneeId());
    return ResponseEntity.accepted().body(ok(service.start(id, body, key, auth), request));
  }

  @GetMapping("/incidents/{id}/diagnoses")
  public Object history(@PathVariable String id, Authentication auth, HttpServletRequest request) {
    return ok(service.list(id, auth), request);
  }

  @GetMapping("/diagnoses/{id}")
  public Object get(@PathVariable String id, Authentication auth, HttpServletRequest request) {
    return ok(service.get(id, auth), request);
  }

  @PostMapping("/diagnoses/{id}/cancel")
  public Object cancel(@PathVariable String id, Authentication auth, HttpServletRequest request) {
    return ok(approvals.cancelDiagnosis(id, auth), request);
  }

  @PostMapping("/diagnoses/{id}/feedback")
  public Object feedback(
      @PathVariable String id,
      @Valid @RequestBody Feedback body,
      Authentication auth,
      HttpServletRequest request) {
    return ok(service.feedback(id, body, auth), request);
  }

  // Resume from a persisted cursor without restarting diagnosis.
  @GetMapping(value = "/diagnoses/{id}/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
  public ResponseEntity<SseEmitter> events(
      @PathVariable String id,
      @RequestParam(defaultValue = "0") @Min(0) long after,
      @RequestHeader(value = "Last-Event-ID", required = false) String lastId,
      @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
      Authentication auth) {
    long cursor = after;
    if (lastId != null) {
      try {
        long lastCursor = Long.parseLong(lastId);
        if (lastCursor < 0) throw new IllegalArgumentException("SSE游标不合法");
        cursor = Math.max(cursor, lastCursor);
      } catch (NumberFormatException e) {
        throw new IllegalArgumentException("SSE游标不合法");
      }
      if (cursor < 0) throw new IllegalArgumentException("SSE游标不合法");
    }
    String bearer =
        authorization != null && authorization.startsWith("Bearer ")
            ? authorization.substring(7)
            : null;
    return ResponseEntity.ok()
        .header("Cache-Control", "no-store")
        .header("X-Accel-Buffering", "no")
        .contentType(new MediaType("text", "event-stream", java.nio.charset.StandardCharsets.UTF_8))
        .body(stream.open(id, cursor, bearer, auth));
  }

  private <T> ApiResponse<T> ok(T data, HttpServletRequest request) {
    return ApiResponse.of("OK", "诊断任务状态已读取", data, RequestContext.id(request));
  }
}
