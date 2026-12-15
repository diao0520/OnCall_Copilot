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
package io.oncall.common;

public class BusinessException extends RuntimeException {
  private final int status;
  private final String code;
  private final Object details;

  public BusinessException(int status, String code, String message) {
    this(status, code, message, null);
  }

  public BusinessException(int status, String code, String message, Object details) {
    super(message);
    this.details = details;
    this.status = status;
    this.code = code;
  }

  public Object details() {
    return details;
  }

  public int status() {
    return status;
  }

  public String code() {
    return code;
  }
}
