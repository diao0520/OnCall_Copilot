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
package io.oncall.alert.policy;

import io.oncall.alert.platform.RequestContext;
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
