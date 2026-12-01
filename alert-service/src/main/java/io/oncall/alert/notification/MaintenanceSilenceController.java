package io.oncall.alert.notification;

import io.oncall.alert.RequestContext;
import io.oncall.common.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
public class MaintenanceSilenceController {
  private final MaintenanceSilences silences;

  public MaintenanceSilenceController(MaintenanceSilences silences) {
    this.silences = silences;
  }

  @GetMapping("/admin/maintenance-silences")
  ApiResponse<List<MaintenanceSilences.Silence>> list(
      Authentication auth, HttpServletRequest request) {
    return ok(silences.list(auth), request);
  }

  @PostMapping("/admin/maintenance-silences")
  ApiResponse<MaintenanceSilences.Silence> create(
      @Valid @RequestBody MaintenanceSilences.Create body,
      Authentication auth,
      HttpServletRequest request) {
    return ok(silences.create(body, auth), request);
  }

  @PostMapping("/admin/maintenance-silences/{id}/cancel")
  ApiResponse<MaintenanceSilences.Silence> cancel(
      @PathVariable String id,
      @Valid @RequestBody MaintenanceSilences.Cancel body,
      Authentication auth,
      HttpServletRequest request) {
    return ok(silences.cancel(id, body, auth), request);
  }

  private <T> ApiResponse<T> ok(T data, HttpServletRequest request) {
    return ApiResponse.of("OK", "成功", data, RequestContext.id(request));
  }
}
