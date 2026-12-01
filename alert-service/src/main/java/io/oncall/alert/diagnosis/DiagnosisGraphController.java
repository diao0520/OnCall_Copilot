package io.oncall.alert.diagnosis;

import io.oncall.alert.RequestContext;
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
