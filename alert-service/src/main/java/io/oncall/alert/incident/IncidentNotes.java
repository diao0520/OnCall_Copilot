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
package io.oncall.alert.incident;

import io.oncall.alert.platform.Digests;
import io.oncall.common.BusinessException;
import jakarta.validation.constraints.*;
import java.time.Instant;
import java.util.*;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class IncidentNotes {
  public record Request(
      @NotBlank @Size(max = 8000) String body,
      @Size(max = 36) String correctionOf,
      @Size(max = 1500) String reason) {}

  public record Note(
      String noteId,
      String incidentId,
      String body,
      String actorId,
      Instant createdAt,
      String correctionOf,
      String reason) {}

  public record Page(List<Note> items, long total, int page, int size) {}

  private final IncidentRepository incidents;

  public IncidentNotes(IncidentRepository incidents) {
    this.incidents = incidents;
  }

  public Page list(String id, int page, int size, Authentication auth) {
    incidents.get(id, auth);
    if (page < 1 || size < 1 || size > 100)
      throw new BusinessException(400, "INVALID_PAGE", "分页参数无效");
    return incidents.notes(id, page, size);
  }

  @Transactional
  public Note create(String id, Request request, String supplied, Authentication auth) {
    incidents.get(id, auth);
    incidents.getForUpdate(id, auth);
    if (supplied == null || !supplied.matches("[A-Za-z0-9._:-]{1,100}"))
      throw new BusinessException(400, "IDEMPOTENCY_KEY_REQUIRED", "请提供幂等键");
    String key = Digests.key("INCIDENT_NOTE", id, auth.getName(), supplied);
    String hash =
        Digests.key(
            request.body(),
            Objects.toString(request.correctionOf(), ""),
            Objects.toString(request.reason(), ""));
    var old = incidents.noteByRequest(key);
    if (old != null) {
      if (!old.hash().equals(hash))
        throw new BusinessException(409, "IDEMPOTENCY_CONFLICT", "幂等键已用于其他内容");
      return old.note();
    }
    if (request.correctionOf() != null) {
      if (request.reason() == null || request.reason().isBlank())
        throw new BusinessException(400, "CORRECTION_REASON_REQUIRED", "更正必须填写原因");
      if (!incidents.noteExists(request.correctionOf(), id))
        throw new BusinessException(404, "NOTE_NOT_FOUND", "原备注不存在");
    }
    String noteId = UUID.randomUUID().toString();
    Instant now = Instant.now();
    incidents.insertNote(
        noteId,
        id,
        request.body().trim(),
        auth.getName(),
        now,
        request.correctionOf(),
        request.reason(),
        key,
        hash);
    incidents.timeline(id, "INCIDENT_NOTE_ADDED", "新增独立备注 " + noteId, auth.getName());
    return incidents.note(noteId);
  }
}
