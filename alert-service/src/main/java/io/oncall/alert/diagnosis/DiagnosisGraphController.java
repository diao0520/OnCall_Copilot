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

import io.oncall.alert.platform.RequestContext;
import io.oncall.common.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/diagnoses")
public class DiagnosisGraphController {
  private final DiagnosisService diagnoses;
  private final DiagnosisGraphService graph;

  public DiagnosisGraphController(DiagnosisService diagnoses, DiagnosisGraphService graph) {
    this.diagnoses = diagnoses;
    this.graph = graph;
  }

  @GetMapping("/{id}/steps")
  public Object steps(@PathVariable String id, Authentication auth, HttpServletRequest request) {
    diagnoses.get(id, auth);
    return ApiResponse.of("OK", "诊断编排记录已读取", graph.view(id), RequestContext.id(request));
  }
}
