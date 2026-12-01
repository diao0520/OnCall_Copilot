package io.oncall.alert.diagnosis;

import io.oncall.alert.platform.WorkerSchedulers;
import java.time.Instant;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class DiagnosisEventRetention {
  private final DiagnosisService diagnosis;
  private final int retentionSeconds;

  public DiagnosisEventRetention(
      DiagnosisService diagnosis,
      @Value("${oncall.sse.replay-ttl-seconds:0}") int retentionSeconds) {
    if (retentionSeconds < 0)
      throw new IllegalArgumentException("Replay retention must be non-negative");
    this.diagnosis = diagnosis;
    this.retentionSeconds = retentionSeconds;
  }

  @Scheduled(fixedDelay = 60000, scheduler = WorkerSchedulers.BACKGROUND)
  void prune() {
    if (retentionSeconds > 0)
      diagnosis.expireReplayBefore(Instant.now().minusSeconds(retentionSeconds));
  }
}
