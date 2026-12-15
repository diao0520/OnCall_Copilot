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

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.security.core.Authentication;

/** 诊断审批节点通过工单领域提交申请及验证决策。 */
public interface DiagnosisApprovalGateway {
  void validateRequest(Authentication auth, String assigneeId);

  void request(
      String sessionId,
      String token,
      String incidentId,
      long incidentVersion,
      String assigneeId,
      JsonNode report,
      DiagnosisStatus outcome,
      String code,
      Authentication auth);

  void expireWaiting();

  DiagnosisModels.Session cancelDiagnosis(String id, Authentication auth);
}
