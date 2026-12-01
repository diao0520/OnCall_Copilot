package io.oncall.alert.knowledge.vector;

/** Per-profile vector task state. DELETED with DELETE_PENDING still needs store cleanup. */
public enum VectorIndexStatus {
  PENDING,
  EMBEDDING,
  INDEXING,
  READY,
  FAILED,
  DELETED;

  public boolean matches(Object stored) {
    return name().equals(stored);
  }

  static boolean reusable(Object stored) {
    return PENDING.matches(stored)
        || EMBEDDING.matches(stored)
        || INDEXING.matches(stored)
        || READY.matches(stored);
  }

  public boolean allowsFrom(String stored) {
    return switch (this) {
      case PENDING -> FAILED.matches(stored);
      case EMBEDDING ->
          PENDING.matches(stored) || EMBEDDING.matches(stored) || INDEXING.matches(stored);
      case INDEXING -> EMBEDDING.matches(stored) || INDEXING.matches(stored);
      case READY -> INDEXING.matches(stored);
      case FAILED ->
          PENDING.matches(stored) || EMBEDDING.matches(stored) || INDEXING.matches(stored);
      case DELETED ->
          PENDING.matches(stored)
              || EMBEDDING.matches(stored)
              || INDEXING.matches(stored)
              || READY.matches(stored)
              || FAILED.matches(stored);
    };
  }
}
