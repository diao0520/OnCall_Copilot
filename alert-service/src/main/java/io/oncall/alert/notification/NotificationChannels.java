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

import io.oncall.alert.notification.internal.NoticeDeliveryRepository;
import io.oncall.common.BusinessException;
import java.time.Instant;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class NotificationChannels {
  private final NoticeDeliveryRepository notices;
  private final NotificationProperties properties;
  private final NotificationChannelAudit audit;

  public NotificationChannels(
      NoticeDeliveryRepository notices,
      NotificationProperties properties,
      NotificationChannelAudit audit) {
    this.notices = notices;
    this.properties = properties;
    this.audit = audit;
  }

  public record Status(
      String channel,
      boolean runtimeEnabled,
      boolean paused,
      long version,
      String updatedBy,
      Instant updatedAt) {}

  Status current() {
    var settings = notices.channelSettings();
    return new Status(
        settings.channel(),
        properties.enabled(),
        settings.paused(),
        settings.version(),
        settings.updatedBy(),
        settings.updatedAt());
  }

  @Transactional
  public Status change(boolean paused, long expectedVersion, String actor, String reason) {
    if (!notices.changeChannel(paused, actor, expectedVersion))
      throw new BusinessException(
          409, "NOTIFICATION_CHANNEL_VERSION_CONFLICT", "通道控制版本已经改变，请刷新后重试。");
    audit.recordUsingDatabaseClock(
        actor,
        paused ? "NOTIFICATION_CHANNEL_PAUSE" : "NOTIFICATION_CHANNEL_RESUME",
        "WECOM",
        reason.strip());
    return current();
  }
}
