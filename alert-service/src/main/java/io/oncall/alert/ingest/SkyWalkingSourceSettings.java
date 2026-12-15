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
package io.oncall.alert.ingest;

import java.util.Map;
import java.util.Set;

/** Source-owned scope and catalog mappings; none may be supplied by an alarm payload. */
public record SkyWalkingSourceSettings(
    String environment,
    String cluster,
    String namespace,
    Map<String, String> serviceAliases,
    Map<String, String> entityServices,
    Map<String, String> severityByRule) {
  private static final Set<String> SEVERITIES =
      Set.of("UNKNOWN", "SEV1", "SEV2", "SEV3", "SEV4", "P0", "P1", "P2");

  public SkyWalkingSourceSettings(String environment, String cluster, String namespace) {
    this(environment, cluster, namespace, Map.of(), Map.of(), Map.of());
  }

  public SkyWalkingSourceSettings {
    if (environment == null || !Set.of("dev", "test", "staging", "prod").contains(environment))
      throw new IllegalArgumentException("SkyWalking来源环境不合法");
    if (cluster == null || cluster.isBlank() || cluster.length() > 100)
      throw new IllegalArgumentException("SkyWalking来源集群不合法");
    namespace = namespace == null ? "" : namespace;
    if (namespace.length() > 100) throw new IllegalArgumentException("SkyWalking来源命名空间不合法");
    serviceAliases = copy(serviceAliases);
    entityServices = copy(entityServices);
    severityByRule = copy(severityByRule);
    for (var entry : serviceAliases.entrySet())
      if (entry.getKey().isBlank()
          || entry.getKey().length() > 500
          || !validService(entry.getValue()))
        throw new IllegalArgumentException("SkyWalking服务别名映射不合法");
    for (var entry : entityServices.entrySet())
      if (!entry.getKey().matches("[a-f0-9]{64}") || !validService(entry.getValue()))
        throw new IllegalArgumentException("SkyWalking实体服务映射不合法");
    for (var entry : severityByRule.entrySet())
      if (entry.getKey().isBlank()
          || entry.getKey().length() > 160
          || !SEVERITIES.contains(entry.getValue()))
        throw new IllegalArgumentException("SkyWalking严重性映射不合法");
  }

  private static Map<String, String> copy(Map<String, String> values) {
    if (values == null) return Map.of();
    if (values.size() > 100) throw new IllegalArgumentException("SkyWalking来源映射不能超过100条");
    return Map.copyOf(values);
  }

  static boolean validService(String value) {
    return value != null && value.matches("[a-z0-9._-]{1,120}");
  }
}
