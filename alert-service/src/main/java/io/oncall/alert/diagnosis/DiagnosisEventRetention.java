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

import io.oncall.alert.platform.WorkerSchedulers;
import java.time.Instant;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class DiagnosisEventRetention {
  private final DiagnosisService diagnosis;
  private final int retentionSeconds;

  public DiagnosisEventRetention(DiagnosisService diagnosis, SseProperties properties) {
    this.diagnosis = diagnosis;
    this.retentionSeconds = properties.replayTtlSeconds();
  }

  @Scheduled(fixedDelay = 60000, scheduler = WorkerSchedulers.BACKGROUND)
  void prune() {
    if (retentionSeconds > 0)
      diagnosis.expireReplayBefore(Instant.now().minusSeconds(retentionSeconds));
  }
}
