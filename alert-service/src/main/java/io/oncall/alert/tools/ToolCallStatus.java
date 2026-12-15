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
package io.oncall.alert.tools;

public enum ToolCallStatus {
  RUNNING,
  SUCCESS,
  PARTIAL,
  TIMEOUT,
  FAILED,
  DENIED,
  NOT_CONFIGURED,
  CANCELLED;

  public boolean canTransitionTo(ToolCallStatus target) {
    return this == RUNNING && target != null && target != RUNNING;
  }

  void requireTransitionTo(ToolCallStatus target) {
    if (!canTransitionTo(target))
      throw new IllegalArgumentException("Illegal tool call transition");
  }

  static ToolCallStatus parse(String value) {
    if (value == null) return null;
    try {
      return valueOf(value);
    } catch (IllegalArgumentException unknown) {
      return null;
    }
  }
}
