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
package io.oncall.alert.tools.connectors;

import java.util.regex.Pattern;

/** Best-effort output minimization. No raw body is retained by the connector. */
final class ToolRedactor {
  private static final Pattern PAIRS =
      Pattern.compile(
          "(?i)(\\\"?(?:password|passwd|pwd|token|access_token|api[_-]?key|secret|authorization|cookie|set-cookie|key)\\\"?\\s*[:=]\\s*)(?:Bearer\\s+)?(?:\\\"[^\\\"]*\\\"|'[^']*'|[^\\s,;&}]+)");
  private static final Pattern BEARER = Pattern.compile("(?i)\\bBearer\\s+[A-Za-z0-9._~+/-]+=*");
  private static final Pattern EMAIL =
      Pattern.compile("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}");

  private ToolRedactor() {}

  static String text(String input, int max) {
    if (input == null) return "";
    String value =
        EMAIL
            .matcher(
                BEARER
                    .matcher(PAIRS.matcher(input).replaceAll("$1[REDACTED]"))
                    .replaceAll("Bearer [REDACTED]"))
            .replaceAll("[REDACTED_EMAIL]");
    value = value.replaceAll("[\\p{Cntrl}&&[^\\n\\t]]", "");
    if (value.length() <= max) return value;
    int end = Character.isHighSurrogate(value.charAt(max - 1)) ? max - 1 : max;
    return value.substring(0, end);
  }
}
