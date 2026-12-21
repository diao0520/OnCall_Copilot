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
package io.oncall.alert.security;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.List;

public final class ManagementModels {
  private ManagementModels() {}

  public record UserRequest(
      @NotNull @Min(-1) Long expectedVersion,
      @NotBlank @Size(max = 200) String displayName,
      @NotBlank @Pattern(regexp = "ADMIN|ONCALL|VIEWER") String role,
      boolean enabled,
      @NotNull @Size(max = 100)
          List<@NotBlank @Pattern(regexp = "[a-z0-9._-]{1,120}") String> services,
      @NotNull @Size(max = 4)
          List<@NotNull @Pattern(regexp = "dev|test|staging|prod") String> environments,
      @Size(max = 256) String password,
      @Size(max = 9) List<@NotBlank @Size(max = 40) String> permissions) {
    public UserRequest(
        Long expectedVersion,
        String displayName,
        String role,
        boolean enabled,
        List<String> services,
        List<String> environments,
        String password) {
      this(expectedVersion, displayName, role, enabled, services, environments, password, null);
    }
  }

  public record UserView(
      String username,
      String displayName,
      String role,
      boolean enabled,
      List<String> services,
      List<String> environments,
      long version,
      List<String> permissions,
      List<String> permissionOverrides,
      java.time.Instant lockedUntil,
      int failedLoginCount) {}

  public record SourceRequest(
      @NotNull @Min(-1) Long expectedVersion,
      @NotBlank @Size(max = 200) String displayName,
      boolean enabled,
      @NotBlank @Pattern(regexp = "GENERIC|SKYWALKING") String sourceType,
      @NotBlank @Pattern(regexp = "dev|test|staging|prod") String environment,
      @NotBlank @Size(max = 100) String cluster,
      @NotNull @Size(max = 100) String namespace) {}

  public record SourceView(
      String code,
      String displayName,
      boolean enabled,
      String sourceType,
      String environment,
      String cluster,
      String namespace,
      long version) {}

  public record Condition(
      @NotBlank
          @Pattern(
              regexp =
                  "source|service|environment|alertName|severity|cluster|namespace|instance|status|value|labels\\.[A-Za-z0-9._-]{1,100}")
          String field,
      @NotBlank @Pattern(regexp = "EQ|IN|EXISTS|GT|GTE|LT|LTE") String operator,
      @NotNull @Size(max = 500) String value) {}

  public record RuleRequest(
      @NotNull @Min(-1) Long expectedVersion,
      @NotBlank @Size(max = 200) String name,
      boolean enabled,
      @Min(0) @Max(1000000) int priority,
      boolean stopOnMatch,
      @NotNull @Size(min = 1, max = 20) List<@NotNull @Valid Condition> conditions,
      @NotBlank @Pattern(regexp = "SEV1|SEV2|SEV3|SEV4|UNKNOWN") String severity) {}

  public record RuleView(
      String id,
      String name,
      boolean enabled,
      int priority,
      boolean stopOnMatch,
      List<Condition> conditions,
      String severity,
      long version) {}
}
