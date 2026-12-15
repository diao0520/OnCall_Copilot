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
        // 租约过期后可从解析或切片阶段重新开始，已完成版本保持不变。
      case PARSING ->
          UPLOADED.matches(stored) || PARSING.matches(stored) || CHUNKING.matches(stored);
      case CHUNKING -> PARSING.matches(stored);
      case CHUNKED -> CHUNKING.matches(stored);
      case FAILED ->
          UPLOADED.matches(stored) || PARSING.matches(stored) || CHUNKING.matches(stored);
    };
  }
}
