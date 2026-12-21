/*
 * Copyright 2026 mumu
 *
 * Licensed under the MIT + NO CLAUDE License (MITNC-1.0).
 * SPDX-License-Identifier: LicenseRef-MITNC-1.0
 *
 * You may obtain a copy of the License at
 *
 *     https://github.com/the-shop/mitnc/blob/main/LICENSE
 *
 * Section 2 (NO CLAUDE EXCLUSION AND RESERVATION OF RIGHTS) applies:
 * no license, permission, or right of any kind is granted to any Excluded Party.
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
