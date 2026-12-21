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

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties("oncall.datasource")
public record DataSourcePoolProperties(
    @DefaultValue("false") boolean workerEnabled, @Valid WebPool web, @Valid WorkerPool worker) {
  public DataSourcePoolProperties {
    if (web == null) web = new WebPool(14, 5);
    if (worker == null) worker = new WorkerPool(6, 1);
  }

  public record WebPool(
      @DefaultValue("14") @Min(2) @Max(100) int maximumPoolSize,
      @DefaultValue("5") @Min(0) @Max(100) int minimumIdle) {
    public WebPool {
      if (maximumPoolSize < 2)
        throw new IllegalArgumentException("Flyway needs at least two web connections");
      if (minimumIdle < 0 || minimumIdle > maximumPoolSize)
        throw new IllegalArgumentException("数据库连接池最小空闲连接数不能超过最大连接数");
    }
  }

  public record WorkerPool(
      @DefaultValue("6") @Min(1) @Max(100) int maximumPoolSize,
      @DefaultValue("1") @Min(0) @Max(100) int minimumIdle) {
    public WorkerPool {
      if (maximumPoolSize < 1) throw new IllegalArgumentException("数据库连接池最大连接数必须为正数");
      if (minimumIdle < 0 || minimumIdle > maximumPoolSize)
        throw new IllegalArgumentException("数据库连接池最小空闲连接数不能超过最大连接数");
    }
  }
}
