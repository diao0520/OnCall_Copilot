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

import io.oncall.alert.tools.ToolModels.*;
import java.time.Instant;
import java.util.*;
import java.util.regex.Pattern;

final class ToolOutputSanitizer {
  private static final Pattern CREDENTIAL =
      Pattern.compile(
          "(?i)(authorization\\s*[:=]\\s*bearer\\s+|bearer\\s+|(?:password|passwd|secret|token|api[_-]?key|cookie)\\s*[:=]\\s*)([^\\s,;}]+)");
  private static final Pattern URL = Pattern.compile("https?://[^\\s]+", Pattern.CASE_INSENSITIVE);

  private ToolOutputSanitizer() {}

  static String text(String input, int limit) {
    if (input == null) return "";
    String value = URL.matcher(input).replaceAll("[endpoint]");
    value = CREDENTIAL.matcher(value).replaceAll("$1[REDACTED]");
    value = value.replaceAll("[\\p{Cntrl}&&[^\\n\\t]]", "");
    if (value.length() <= limit) return value;
    int end = Character.isHighSurrogate(value.charAt(limit - 1)) ? limit - 1 : limit;
    return value.substring(0, end);
  }

  static List<Observation> observations(List<Observation> input, int limit) {
    if (input == null || input.size() > 100) throw ToolGuard.error(503, "TOOL_OUTPUT_INVALID");
    List<Observation> result = new ArrayList<>();
    for (var item : input) {
      if (result.size() >= limit) break;
      if (item == null
          || item.name() == null
          || item.observedAt() == null
          || item.observedAt().isAfter(Instant.now().plusSeconds(2))
          || item.observedAt().isBefore(Instant.EPOCH))
        throw ToolGuard.error(503, "TOOL_OUTPUT_INVALID");
      String name = text(item.name(), 80);
      String value =
          name.toLowerCase(Locale.ROOT)
                  .matches(".*(password|passwd|secret|token|cookie|authorization|api.?key).*")
              ? "[REDACTED]"
              : text(item.value(), 700);
      if (name.toLowerCase(Locale.ROOT).contains("log"))
        value =
            value
                .replaceAll("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}", "[email]")
                .replaceAll("(?<![0-9])1[3-9][0-9]{9}(?![0-9])", "[phone]");
      String trace =
          item.traceId() != null && item.traceId().matches("[A-Za-z0-9._:-]{1,160}")
              ? item.traceId()
              : null;
      result.add(new Observation(name, value, text(item.unit(), 40), item.observedAt(), trace));
    }
    return List.copyOf(result);
  }
}
