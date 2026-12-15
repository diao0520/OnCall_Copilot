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
package io.oncall.alert.tools;

import io.oncall.alert.reliability.ReliabilityAudit;
import io.oncall.alert.security.ScopeAccess;
import io.oncall.alert.tools.ToolModels.*;
import java.util.*;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ToolTargetRegistry {
  private final ToolsRepository repository;
  private final ToolTargetAudit reliabilityAudit;
  private final ScopeAccess access;
  private final ToolGuard guard;

  public ToolTargetRegistry(
      ToolsRepository repository,
      ScopeAccess access,
      ToolGuard guard,
      ToolTargetAudit reliabilityAudit) {
    this.repository = repository;
    this.reliabilityAudit = reliabilityAudit;
    this.access = access;
    this.guard = guard;
  }

  public List<ServiceTarget> list(Authentication auth) {
    admin(auth);
    return repository.listTargets();
  }

  public ServiceTarget find(String service, String environment) {
    return repository.findTarget(service, environment);
  }

  @Transactional
  public ServiceTarget save(TargetRequest request, Authentication auth) {
    admin(auth);
    if (request == null) throw ToolGuard.error(400, "TOOL_TARGET_INVALID");
    var proposed =
        new ServiceTarget(
            "",
            request.service(),
            request.environment(),
            request.displayName(),
            request.enabled(),
            request.provider(),
            optional(request.metricsUrl()),
            optional(request.tracesUrl()),
            optional(request.logsUrl()),
            optional(request.healthUrl()),
            optional(request.externalServiceName()),
            optional(request.logLabel()),
            0);
    guard.validateTarget(proposed);
    repository.lockDiagnosisDispatch();
    var current = find(request.service(), request.environment());
    String id = current == null ? UUID.randomUUID().toString() : current.id();
    if (current == null) {
      if (request.expectedVersion() != null && request.expectedVersion() != 0)
        throw ToolGuard.error(409, "TOOL_TARGET_VERSION_CONFLICT");
      repository.insertTarget(id, proposed, auth.getName());
    } else {
      if (request.expectedVersion() == null || request.expectedVersion() != current.version())
        throw ToolGuard.error(409, "TOOL_TARGET_VERSION_CONFLICT");
      repository.updateTarget(id, proposed, auth.getName());
    }
    reliabilityAudit.recordUsingDatabaseClock(
        auth.getName(),
        "TOOL_TARGET_UPDATED",
        id,
        "Registered read-only tool target configuration version");
    return find(request.service(), request.environment());
  }

  private void admin(Authentication auth) {
    if (!access.admin(auth)) throw ToolGuard.error(403, "TOOL_TARGET_ADMIN_REQUIRED");
  }

  private String optional(String text) {
    return text == null || text.isBlank() ? null : text;
  }
}
