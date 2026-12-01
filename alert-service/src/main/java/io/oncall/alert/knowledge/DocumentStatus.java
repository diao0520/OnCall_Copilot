package io.oncall.alert.knowledge;

/** Content preparation state stored in kb_document_version.status. */
public enum DocumentStatus {
  UPLOADED,
  PARSING,
  CHUNKING,
  CHUNKED,
  FAILED;

  public boolean matches(Object stored) {
    return name().equals(stored);
  }

  boolean allowsFrom(String stored) {
    return switch (this) {
      case UPLOADED -> FAILED.matches(stored);
        // Expired task leases can restart parsing after either processing stage.
      case PARSING ->
          UPLOADED.matches(stored) || PARSING.matches(stored) || CHUNKING.matches(stored);
      case CHUNKING -> PARSING.matches(stored);
      case CHUNKED -> CHUNKING.matches(stored);
      case FAILED ->
          UPLOADED.matches(stored) || PARSING.matches(stored) || CHUNKING.matches(stored);
    };
  }
}
