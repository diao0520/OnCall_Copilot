package io.oncall.alert.policy;

import static io.oncall.alert.management.ManagementModels.*;

import io.oncall.alert.RequestContext;
import io.oncall.alert.management.AlertRules;
import io.oncall.common.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/admin")
public class AlertRuleController {
  private final AlertRules service;

  public AlertRuleController(AlertRules service) {
    this.service = service;
  }

  @GetMapping("/rules")
  Object rules(Authentication auth, HttpServletRequest req) {
    return ok(service.rules(auth), req);
  }

  @PutMapping("/rules/{id}")
  Object rule(
      @PathVariable String id,
      @Valid @RequestBody RuleRequest body,
      Authentication auth,
      HttpServletRequest req) {
    return ok(service.saveRule(id, body, auth), req);
  }

  private Object ok(Object data, HttpServletRequest req) {
    return ApiResponse.of("OK", "操作成功", data, RequestContext.id(req));
  }
}
