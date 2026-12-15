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
package io.oncall.alert;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class ArchitectureBaseline {
  private static final Path RESOURCES = Path.of("src/test/resources/architecture");
  static final String ROOT = "io.oncall.alert";
  private static final Set<String> MODULES =
      Set.of(
          "platform",
          "security",
          "ingest",
          "policy",
          "incident",
          "diagnosis",
          "tools",
          "knowledge",
          "tickets",
          "recovery",
          "postmortem",
          "notification",
          "messaging",
          "reliability",
          "analytics",
          "llm");
  private static final Map<String, String> OWNERS = mapping("java-module-overrides.txt");

  private ArchitectureBaseline() {}

  static String moduleOf(String className) {
    String name = className.substring(ROOT.length() + 1).split("\\$", 2)[0];
    String override = OWNERS.get(name);
    if (override != null) return override;
    int separator = name.indexOf('.');
    String rootPackage = separator == -1 ? "" : name.substring(0, separator);
    String module = OWNERS.getOrDefault(rootPackage, rootPackage);
    assertThat(MODULES).as("Module assignment for %s", className).contains(module);
    return module;
  }

  static Map<String, String> mapping(String file) {
    Map<String, String> entries = new HashMap<>();
    for (String line : lines(file)) {
      String[] pair = line.split("=", 2);
      assertThat(pair).as(line).hasSize(2);
      assertThat(MODULES).as(line).contains(pair[1]);
      assertThat(entries.putIfAbsent(pair[0], pair[1]))
          .as("Duplicate assignment: %s", line)
          .isNull();
    }
    return Map.copyOf(entries);
  }

  static void assertMatches(String file, List<String> entries) {
    var added = new ArrayList<>(entries.stream().sorted().toList());
    var removed = new ArrayList<String>();
    for (String expected : lines(file)) {
      if (!added.remove(expected)) removed.add(expected);
    }
    assertThat(added.isEmpty() && removed.isEmpty())
        .withFailMessage(
            "%s differs. Fix new violations and remove resolved entries.%nAdded: %s%nResolved: %s",
            file, added, removed)
        .isTrue();
  }

  private static List<String> lines(String file) {
    try {
      return Files.readAllLines(RESOURCES.resolve(file)).stream()
          .map(String::strip)
          .filter(line -> !line.isEmpty() && !line.startsWith("#"))
          .toList();
    } catch (IOException failure) {
      throw new AssertionError("Missing architecture file: " + file, failure);
    }
  }
}
