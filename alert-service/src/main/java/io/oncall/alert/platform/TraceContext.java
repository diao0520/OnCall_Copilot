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
package io.oncall.alert.platform;

import java.util.regex.Pattern;
import org.slf4j.MDC;

/** Carries the application's request correlation ID across asynchronous boundaries. */
public final class TraceContext implements AutoCloseable {
  private static final String KEY = "requestId";
  private static final Pattern SAFE_ID = Pattern.compile("[A-Za-z0-9._-]{1,100}");
  private final String previous;

  private TraceContext(String traceId) {
    previous = MDC.get(KEY);
    set(validId(traceId));
  }

  public static String validId(String value) {
    return value != null && SAFE_ID.matcher(value).matches() ? value : null;
  }

  public static String currentId() {
    return validId(MDC.get(KEY));
  }

  public static TraceContext open(String traceId) {
    return new TraceContext(traceId);
  }

  @Override
  public void close() {
    set(previous);
  }

  private static void set(String value) {
    if (value == null) MDC.remove(KEY);
    else MDC.put(KEY, value);
  }
}
