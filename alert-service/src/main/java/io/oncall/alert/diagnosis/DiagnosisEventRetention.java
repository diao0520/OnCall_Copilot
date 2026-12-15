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
