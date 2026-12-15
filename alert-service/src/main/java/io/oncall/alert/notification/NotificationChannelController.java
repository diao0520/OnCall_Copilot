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
package io.oncall.alert.notification;

import io.oncall.alert.security.ScopeAccess;
import io.oncall.alert.platform.RequestContext;
import io.oncall.common.ApiResponse;
import io.oncall.common.BusinessException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/admin/notification-channels/wecom")
public class NotificationChannelController {
  private final NotificationChannels channels;
  private final ScopeAccess access;

  public NotificationChannelController(NotificationChannels channels, ScopeAccess access) {
    this.channels = channels;
    this.access = access;
  }

  public record Change(
      @NotNull Boolean paused,
      @NotNull @PositiveOrZero Long expectedVersion,
      @NotBlank @Size(max = 1500) String reason) {}

  @GetMapping
  Object get(Authentication auth, HttpServletRequest request) {
    requireAdmin(auth);
    return ApiResponse.of("OK", "已读取通知通道状态", channels.current(), RequestContext.id(request));
  }

  @PutMapping(consumes = "application/json")
  Object change(@Valid @RequestBody Change body, Authentication auth, HttpServletRequest request) {
    requireAdmin(auth);
    return ApiResponse.of(
        "OK",
        "已更新通知通道控制",
        channels.change(body.paused(), body.expectedVersion(), auth.getName(), body.reason()),
        RequestContext.id(request));
  }

  private void requireAdmin(Authentication auth) {
    if (!access.admin(auth)) throw new BusinessException(403, "FORBIDDEN", "仅管理员可查看和修改通知通道状态。");
  }
}
