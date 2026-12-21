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
package io.oncall.alert;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static io.oncall.alert.ArchitectureBaseline.ROOT;
import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.importer.ClassFileImporter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class ArchitectureTest {
  private static final Set<String> SINGLE_PERSISTENCE_MODULES =
      Set.of(
          "analytics",
          "diagnosis",
          "incident",
          "knowledge",
          "policy",
          "security",
          "tools",
          "ingest",
          "messaging",
          "notification",
          "postmortem",
          "recovery",
          "reliability",
          "tickets");

  @Test
  void validatesModuleDependenciesWithoutExpandingLegacyViolations() {
    var classes =
        new ClassFileImporter()
            .importUrl(OnCallApplication.class.getProtectionDomain().getCodeSource().getLocation());
    assertThat(classes).isNotEmpty();
    noClasses()
        .should()
        .dependOnClassesThat()
        .resideInAnyPackage(
            "..nacos..",
            "..seata..",
            "..gateway..",
            "..redisson..",
            "org.springframework.data.redis..")
        .check(classes);

    var jdbcViolations = new HashSet<String>();
    var graph = new HashMap<String, Set<String>>();
    var persistence = new HashMap<String, Set<String>>();
    for (var origin : classes) {
      String from = ArchitectureBaseline.moduleOf(origin.getName());
      if (SINGLE_PERSISTENCE_MODULES.contains(from)
          && origin.getFields().stream()
              .anyMatch(
                  field ->
                      field
                              .getRawType()
                              .getName()
                              .equals("org.springframework.jdbc.core.JdbcTemplate")
                          || field
                              .getRawType()
                              .getName()
                              .equals(
                                  "org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate"))) {
        persistence.computeIfAbsent(from, ignored -> new HashSet<>()).add(origin.getName());
      }
      for (var dependency : origin.getDirectDependenciesFromSelf()) {
        var target = dependency.getTargetClass();
        String packageName = target.getPackageName();
        if (origin.getSimpleName().endsWith("Controller")
            && packageName.startsWith("org.springframework.jdbc.core")) {
          jdbcViolations.add("controller-jdbc " + origin.getName() + " -> " + target.getName());
        }
        if (!target.getName().startsWith(ROOT + ".")) continue;
        String to = ArchitectureBaseline.moduleOf(target.getName());
        if (from.equals(to)) continue;
        graph.computeIfAbsent(from, ignored -> new HashSet<>()).add(to);
        assertThat("." + packageName + ".")
            .as(
                "Module %s accesses internal class %s from %s",
                from, target.getName(), origin.getName())
            .doesNotContain(".internal.");
      }
    }
    SINGLE_PERSISTENCE_MODULES.forEach(
        module ->
            assertThat(persistence.getOrDefault(module, Set.of()))
                .as("Module %s JDBC template holders", module)
                .hasSize(1));
    var violations = new ArrayList<>(jdbcViolations);
    graph.forEach(
        (from, targets) ->
            targets.stream()
                .filter(to -> reaches(graph, to, from))
                .map(to -> "cycle-edge " + from + " -> " + to)
                .forEach(violations::add));
    ArchitectureBaseline.assertMatches("java-dependency-baseline.txt", violations);
  }

  private boolean reaches(Map<String, Set<String>> graph, String start, String end) {
    var pending = new ArrayDeque<String>();
    var visited = new HashSet<String>();
    pending.add(start);
    while (!pending.isEmpty()) {
      String current = pending.removeFirst();
      if (current.equals(end)) return true;
      if (visited.add(current)) pending.addAll(graph.getOrDefault(current, Set.of()));
    }
    return false;
  }
}
