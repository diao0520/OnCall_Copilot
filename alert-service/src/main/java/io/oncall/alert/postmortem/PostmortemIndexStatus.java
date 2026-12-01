package io.oncall.alert.postmortem;

enum PostmortemIndexStatus {
  PENDING,
  CHUNKING,
  INDEXING,
  READY,
  FAILED,
  WAITING_CONFIGURATION,
  REVOKED;

  boolean retryable() {
    return this == FAILED || this == WAITING_CONFIGURATION;
  }

  boolean canAdvanceTo(PostmortemIndexStatus next) {
    return switch (this) {
      case PENDING, CHUNKING -> next == INDEXING || next == FAILED || next == WAITING_CONFIGURATION;
      case INDEXING ->
          next == INDEXING || next == READY || next == FAILED || next == WAITING_CONFIGURATION;
      case READY, FAILED, WAITING_CONFIGURATION, REVOKED -> false;
    };
  }
}
