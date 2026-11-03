package io.oncall.alert.tools;

import io.oncall.alert.RequestContext;
import io.oncall.alert.tools.ToolModels.*;
import io.oncall.common.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
public class ToolController {
  private final ToolTargetRegistry targets;
  private final ToolEvidenceService evidence;

  public ToolController(ToolTargetRegistry targets, ToolEvidenceService evidence) {
    this.targets = targets;
    this.evidence = evidence;
  }

  @GetMapping("/tool-targets")
  public Object targets(Authentication auth, HttpServletRequest req) {
    return ok(targets.list(auth), req);
  }

  @PostMapping("/tool-targets")
  public Object save(@RequestBody TargetRequest body, Authentication auth, HttpServletRequest req) {
    return ok(targets.save(body, auth), req);
  }

  @GetMapping("/diagnoses/{id}/tool-calls")
  public Object calls(@PathVariable String id, Authentication auth, HttpServletRequest req) {
    return ok(evidence.calls(id, auth), req);
  }

  @GetMapping("/diagnoses/{id}/evidence")
  public Object evidence(@PathVariable String id, Authentication auth, HttpServletRequest req) {
    return ok(evidence.list(id, auth), req);
  }

  private <T> ApiResponse<T> ok(T value, HttpServletRequest request) {
    return ApiResponse.of("OK", "只读工具记录已读取", value, RequestContext.id(request));
  }
}
