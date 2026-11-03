package io.oncall.alert.diagnosis;

import static io.oncall.alert.diagnosis.DiagnosisModels.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.oncall.alert.RequestContext;
import io.oncall.common.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import org.springframework.http.*;
import org.springframework.security.core.Authentication;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
@Validated
public class DiagnosisController {
  private final DiagnosisService service;
  private final ObjectMapper mapper;

  public DiagnosisController(DiagnosisService service, ObjectMapper mapper) {
    this.service = service;
    this.mapper = mapper;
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
    return ok(service.cancel(id, auth), request);
  }

  @PostMapping("/diagnoses/{id}/feedback")
  public Object feedback(
      @PathVariable String id,
      @Valid @RequestBody Feedback body,
      Authentication auth,
      HttpServletRequest request) {
    return ok(service.feedback(id, body, auth), request);
  }

  // Replay bounded persisted events; the client reconnects with a cursor, never restarts work.
  @GetMapping(value = "/diagnoses/{id}/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
  public ResponseEntity<String> events(
      @PathVariable String id,
      @RequestParam(defaultValue = "0") @Min(0) long after,
      @RequestHeader(value = "Last-Event-ID", required = false) String lastId,
      Authentication auth)
      throws Exception {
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
    var events = service.events(id, cursor, auth);
    StringBuilder data = new StringBuilder("retry: 1500\n\n");
    for (var event : events)
      data.append("id: ")
          .append(event.sequence())
          .append("\nevent: progress\ndata: ")
          .append(mapper.writeValueAsString(event))
          .append("\n\n");
    if (events.isEmpty()) data.append(": heartbeat\n\n");
    return ResponseEntity.ok()
        .header("Cache-Control", "no-store")
        .header("X-Accel-Buffering", "no")
        .contentType(new MediaType("text", "event-stream", java.nio.charset.StandardCharsets.UTF_8))
        .body(data.toString());
  }

  private <T> ApiResponse<T> ok(T data, HttpServletRequest request) {
    return ApiResponse.of("OK", "诊断任务状态已读取", data, RequestContext.id(request));
  }
}
