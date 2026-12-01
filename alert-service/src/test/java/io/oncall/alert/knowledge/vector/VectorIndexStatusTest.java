package io.oncall.alert.knowledge.vector;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class VectorIndexStatusTest {
  @Test
  void indexingAndLeaseRecoveryPreserveReadyAndDeletedTerminalStates() {
    assertThat(VectorIndexStatus.EMBEDDING.allowsFrom("PENDING")).isTrue();
    assertThat(VectorIndexStatus.EMBEDDING.allowsFrom("INDEXING")).isTrue();
    assertThat(VectorIndexStatus.INDEXING.allowsFrom("EMBEDDING")).isTrue();
    assertThat(VectorIndexStatus.READY.allowsFrom("INDEXING")).isTrue();
    assertThat(VectorIndexStatus.PENDING.allowsFrom("FAILED")).isTrue();
    assertThat(VectorIndexStatus.DELETED.allowsFrom("READY")).isTrue();

    assertThat(VectorIndexStatus.READY.allowsFrom("EMBEDDING")).isFalse();
    assertThat(VectorIndexStatus.FAILED.allowsFrom("READY")).isFalse();
    assertThat(VectorIndexStatus.PENDING.allowsFrom("DELETED")).isFalse();
    assertThat(VectorIndexStatus.INDEXING.allowsFrom(null)).isFalse();
    assertThat(VectorIndexStatus.reusable("READY")).isTrue();
    assertThat(VectorIndexStatus.reusable("FAILED")).isFalse();
  }
}
