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
package io.oncall.alert.knowledge.vector;

import java.util.List;

/** Per-profile vector task state. DELETING remains until store cleanup succeeds. */
public enum VectorIndexStatus {
  PENDING,
  EMBEDDING,
  INDEXING,
  READY,
  FAILED,
  DELETING,
  DELETED;

  public static List<String> deletionSourceValues() {
    return List.of(PENDING.name(), EMBEDDING.name(), INDEXING.name(), READY.name(), FAILED.name());
  }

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
      case DELETING -> stored != null && deletionSourceValues().contains(stored);
      case DELETED -> DELETING.matches(stored);
    };
  }
}
