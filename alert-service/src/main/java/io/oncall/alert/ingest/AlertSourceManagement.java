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

import io.oncall.alert.security.ManagementAudit;
import io.oncall.alert.security.ManagementModels;
import io.oncall.alert.security.ScopeAccess;
import static io.oncall.alert.security.ManagementModels.*;

import io.oncall.common.BusinessException;
import java.time.Instant;
import java.util.List;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AlertSourceManagement {
  private final AlertSourceWrites sourceWrites;
  private final ScopeAccess access;
  private final ManagementAudit audit;
  private final com.fasterxml.jackson.databind.ObjectMapper mapper;

  public AlertSourceManagement(
      AlertSourceWrites sourceWrites,
      ScopeAccess access,
      ManagementAudit audit,
      com.fasterxml.jackson.databind.ObjectMapper mapper) {
    this.sourceWrites = sourceWrites;
    this.access = access;
    this.audit = audit;
    this.mapper = mapper;
  }

  public void requireAdmin(Authentication auth) {
    if (!access.admin(auth)) throw error(403, "ADMIN_REQUIRED", "仅管理员可修改业务管理配置");
  }

  public List<SourceView> sources(Authentication auth) {
    requireAdmin(auth);
    return sourceWrites.sources();
  }

  @Transactional
  public SourceView saveSource(String code, SourceRequest body, Authentication auth) {
    sourceWrites.lockManagement();
    requireAdmin(auth);
    if (!code.matches("[a-z0-9._-]{1,40}")) throw error(400, "INVALID_IDENTIFIER", "来源标识不合法");
    var old = sourceWrites.lockSource(code);
    checkVersion(old, body.expectedVersion());
    if (old != null && !body.sourceType().equals(old.sourceType()) && sourceWrites.hasEvents(code))
      throw error(409, "SOURCE_PROTOCOL_IMMUTABLE", "已有告警的来源不能更改协议，请新建来源");
    long version = body.expectedVersion() + 1;
    sourceWrites.save(
        code,
        body.displayName().trim(),
        body.enabled(),
        body.sourceType(),
        body.environment(),
        body.cluster().trim(),
        body.namespace(),
        version,
        old == null);
    var view =
        new SourceView(
            code,
            body.displayName().trim(),
            body.enabled(),
            body.sourceType(),
            body.environment(),
            body.cluster().trim(),
            body.namespace(),
            version);
    audit("SOURCE", code, version, auth, view);
    return view;
  }

  private void checkVersion(SourceView old, long expected) {
    if ((old == null && expected != -1) || (old != null && old.version() != expected))
      throw error(409, "MANAGEMENT_VERSION_CONFLICT", "配置已变化，请刷新后重试");
  }

  private void audit(String kind, String id, long version, Authentication auth, Object snapshot) {
    try {
      audit.record(
          kind, id, version, auth.getName(), mapper.writeValueAsString(snapshot), Instant.now());
    } catch (com.fasterxml.jackson.core.JsonProcessingException invalid) {
      throw new IllegalStateException(invalid);
    }
  }

  private BusinessException error(int status, String code, String message) {
    return new BusinessException(status, code, message);
  }
}
