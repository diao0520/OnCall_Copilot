package io.oncall.alert.knowledge;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class DocumentStatusTest {
  @Test
  void acceptsTheChunkingWorkflowAndLeaseRestartButRejectsTerminalRegression() {
    assertThat(DocumentStatus.PARSING.allowsFrom("UPLOADED")).isTrue();
    assertThat(DocumentStatus.PARSING.allowsFrom("PARSING")).isTrue();
    assertThat(DocumentStatus.PARSING.allowsFrom("CHUNKING")).isTrue();
    assertThat(DocumentStatus.CHUNKING.allowsFrom("PARSING")).isTrue();
    assertThat(DocumentStatus.CHUNKED.allowsFrom("CHUNKING")).isTrue();
    assertThat(DocumentStatus.FAILED.allowsFrom("PARSING")).isTrue();
    assertThat(DocumentStatus.UPLOADED.allowsFrom("FAILED")).isTrue();

    assertThat(DocumentStatus.CHUNKED.allowsFrom("PARSING")).isFalse();
    assertThat(DocumentStatus.PARSING.allowsFrom("CHUNKED")).isFalse();
    assertThat(DocumentStatus.FAILED.allowsFrom(null)).isFalse();
  }
}
