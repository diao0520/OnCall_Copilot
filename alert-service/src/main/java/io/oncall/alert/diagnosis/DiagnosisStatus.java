package io.oncall.alert.diagnosis;

import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;

public enum DiagnosisStatus {
  QUEUED(false),
  RETRIEVING(false),
  GENERATING(false),
  COMPLETED(true),
  FAILED(true),
  PARTIAL(true),
  CANCELLED(true);

  private final boolean terminal;

  DiagnosisStatus(boolean terminal) {
    this.terminal = terminal;
  }

  static Set<String> activeValues() {
    return valuesOf(false);
  }

  static Set<String> terminalValues() {
    return valuesOf(true);
  }

  private static Set<String> valuesOf(boolean terminal) {
    return Arrays.stream(values())
        .filter(value -> value.terminal == terminal)
        .map(Enum::name)
        .collect(Collectors.toUnmodifiableSet());
  }
}
