/*
 * Copyright 2026 mumu
 *
 * Licensed under the MIT + NO CLAUDE License (MITNC-1.0).
 * SPDX-License-Identifier: LicenseRef-MITNC-1.0
 *
 * You may obtain a copy of the License at
 *
 *     https://github.com/the-shop/mitnc/blob/main/LICENSE
 *
 * Section 2 (NO CLAUDE EXCLUSION AND RESERVATION OF RIGHTS) applies:
 * no license, permission, or right of any kind is granted to any Excluded Party.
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
