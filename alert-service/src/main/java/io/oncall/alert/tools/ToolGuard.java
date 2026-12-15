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

import io.oncall.alert.security.ScopeAccess;
import io.oncall.alert.platform.ApplicationNameProperties;
import io.oncall.alert.platform.ServerPortProperties;
import io.oncall.alert.tools.ToolModels.*;
import io.oncall.common.BusinessException;
import java.net.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;

@Component
public class ToolGuard {
  public static final Set<String> TOOLS =
      Set.of(
          "query_metrics",
          "query_traces",
          "search_logs",
          "health_check",
          "search_knowledge",
          "get_deployment");
  private final ScopeAccess access;
  private final Set<String> hosts;
  private final String selfService, selfEnvironment;
  private final int selfPort;

  public ToolGuard(
      ScopeAccess access,
      ToolsProperties properties,
      ApplicationNameProperties application,
      ServerPortProperties server) {
    this.access = access;
    this.hosts = new HashSet<>();
    for (String host : properties.allowedHosts().split(","))
      if (!host.isBlank()) this.hosts.add(host.trim().toLowerCase(Locale.ROOT));
    selfService = application.name();
    selfEnvironment = properties.selfEnvironment();
    selfPort = server.port();
  }

  public void validate(ServiceTarget target, ToolRequest request, Authentication auth) {
    access.require(auth, request.service(), request.environment());
    if (!TOOLS.contains(request.tool())
        || request.limit() < 1
        || request.limit() > 100
        || request.sampleIntervalSeconds() < 5
        || request.sampleIntervalSeconds() > 1800
        || request.from() == null
        || request.to() == null
        || !request.from().isBefore(request.to())
        || Duration.between(request.from(), request.to()).compareTo(Duration.ofMinutes(30)) > 0
        || request.to().isAfter(Instant.now().plusSeconds(1)))
      throw error(400, "TOOL_REQUEST_DENIED");
    if ("query_metrics".equals(request.tool()) && !MetricCatalog.supported(request.selector()))
      throw error(400, "TOOL_SELECTOR_DENIED");
    if (request.keyword() != null
        && (request.keyword().length() > 100
            || request.keyword().chars().anyMatch(Character::isISOControl)))
      throw error(400, "TOOL_KEYWORD_DENIED");
    if (target == null || !target.enabled()) throw error(409, "TOOL_TARGET_UNAVAILABLE");
    if (!target.service().equals(request.service())
        || !target.environment().equals(request.environment()))
      throw error(403, "TOOL_SCOPE_DENIED");
    validateTarget(target);
  }

  public void validateTarget(ServiceTarget target) {
    if (target == null
        || target.service() == null
        || !target.service().matches("[a-z0-9._-]{1,120}")
        || target.environment() == null
        || !Set.of("dev", "test", "staging", "prod").contains(target.environment())
        || target.displayName() == null
        || target.displayName().isBlank()
        || target.displayName().length() > 200) throw error(400, "TOOL_TARGET_INVALID");
    if ("SELF".equals(target.provider())) {
      if (!target.service().equals(selfService)
          || !target.environment().equals(selfEnvironment)
          || !empty(target.metricsUrl())
          || !empty(target.tracesUrl())
          || !empty(target.logsUrl())) throw error(400, "TOOL_SELF_SCOPE_INVALID");
      if (!empty(target.healthUrl())) validateUrl(target.healthUrl(), "health", true);
    } else if ("HTTP".equals(target.provider())) {
      if (!empty(target.metricsUrl())) validateUrl(target.metricsUrl(), "base", false);
      if (!empty(target.tracesUrl())) validateUrl(target.tracesUrl(), "base", false);
      if (!empty(target.logsUrl())) validateUrl(target.logsUrl(), "base", false);
      if (!empty(target.healthUrl())) validateUrl(target.healthUrl(), "health", false);
    } else throw error(400, "TOOL_PROVIDER_INVALID");
    if (!empty(target.externalServiceName())
        && !target.externalServiceName().matches("[A-Za-z0-9._:-]{1,120}"))
      throw error(400, "TOOL_TARGET_INVALID");
    if (!empty(target.logLabel()) && !target.logLabel().matches("[A-Za-z_][A-Za-z0-9_]{0,63}"))
      throw error(400, "TOOL_TARGET_INVALID");
  }

  private void validateUrl(String text, String kind, boolean self) {
    try {
      if (text.length() > 500) throw new IllegalArgumentException();
      URI uri = URI.create(text);
      String host = uri.getHost();
      if (host == null
          || uri.getUserInfo() != null
          || uri.getRawQuery() != null
          || uri.getRawFragment() != null
          || !("https".equals(uri.getScheme()) || "http".equals(uri.getScheme())))
        throw new IllegalArgumentException();
      if (kind.equals("health")
          && !Set.of("/actuator/health", "/health", "/healthz").contains(uri.getRawPath()))
        throw new IllegalArgumentException();
      if (kind.equals("base") && !(uri.getRawPath().isEmpty() || uri.getRawPath().equals("/")))
        throw new IllegalArgumentException();
      if (self) {
        if (!Set.of("localhost", "127.0.0.1", "[::1]", "::1")
                .contains(host.toLowerCase(Locale.ROOT))
            || (uri.getPort() < 0 ? uri.getScheme().equals("https") ? 443 : 80 : uri.getPort())
                != selfPort) throw new IllegalArgumentException();
      } else if (!hosts.contains(host.toLowerCase(Locale.ROOT))
          || !(host.matches("[0-9]{1,3}(\\.[0-9]{1,3}){3}") || host.contains(":")))
        throw new IllegalArgumentException();
      InetAddress[] resolved =
          CompletableFuture.supplyAsync(
                  () -> {
                    try {
                      return InetAddress.getAllByName(host);
                    } catch (Exception e) {
                      throw new CompletionException(e);
                    }
                  })
              .get(1, TimeUnit.SECONDS);
      if (resolved.length == 0) throw new IllegalArgumentException();
      for (var address : resolved) {
        if (address.isAnyLocalAddress()
            || address.isLinkLocalAddress()
            || address.isMulticastAddress()
            || (self && !address.isLoopbackAddress())) throw new IllegalArgumentException();
      }
    } catch (Exception e) {
      throw error(400, "TOOL_ENDPOINT_DENIED");
    }
  }

  public static boolean empty(String value) {
    return value == null || value.isBlank();
  }

  public static BusinessException error(int status, String code) {
    return new BusinessException(status, code, "只读工具请求未通过权限或安全约束");
  }
}
