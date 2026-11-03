package io.oncall.common;

import java.time.Instant;

public record ApiResponse<T>(
    String code, String message, T data, String requestId, Instant timestamp) {
  public static <T> ApiResponse<T> of(String code, String message, T data, String requestId) {
    return new ApiResponse<>(code, message, data, requestId, Instant.now());
  }
}
