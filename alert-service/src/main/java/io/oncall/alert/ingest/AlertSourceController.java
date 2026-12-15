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
package io.oncall.alert.ingest;

import io.oncall.alert.security.ManagementModels;
import static io.oncall.alert.security.ManagementModels.*;

import io.oncall.alert.platform.RequestContext;
import io.oncall.common.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/admin")
public class AlertSourceController {
  private final AlertSourceManagement service;
  private final AlertIngestion ingestion;

  public AlertSourceController(AlertSourceManagement service, AlertIngestion ingestion) {
    this.service = service;
    this.ingestion = ingestion;
  }

  public record Preview(
      @jakarta.validation.constraints.NotBlank @jakarta.validation.constraints.Size(max = 40)
          String source,
      @jakarta.validation.constraints.NotNull @Valid io.oncall.alert.ingest.GenericAlert alert) {}

  @PostMapping("/rules/preview")
  Object preview(@Valid @RequestBody Preview body, Authentication auth, HttpServletRequest req) {
    service.requireAdmin(auth);
    return ok(ingestion.evaluateRules(body.source(), body.alert()), req);
  }

  @GetMapping("/sources")
  Object sources(Authentication auth, HttpServletRequest req) {
    return ok(service.sources(auth), req);
  }

  @PutMapping("/sources/{code}")
  Object source(
      @PathVariable String code,
      @Valid @RequestBody SourceRequest body,
      Authentication auth,
      HttpServletRequest req) {
    return ok(service.saveSource(code, body, auth), req);
  }

  private Object ok(Object data, HttpServletRequest req) {
    return ApiResponse.of("OK", "操作成功", data, RequestContext.id(req));
  }
}
