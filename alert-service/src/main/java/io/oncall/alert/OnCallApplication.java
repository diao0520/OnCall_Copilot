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

import io.oncall.alert.platform.OnCallProperties;
import io.oncall.alert.platform.ApplicationNameProperties;
import io.oncall.alert.platform.DataSourcePoolProperties;
import io.oncall.alert.platform.SchedulingProperties;
import io.oncall.alert.platform.ServerPortProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
@EnableConfigurationProperties({
  OnCallProperties.class,
  SchedulingProperties.class,
  DataSourcePoolProperties.class,
  ApplicationNameProperties.class,
  ServerPortProperties.class
})
public class OnCallApplication {
  public static void main(String[] args) {
    SpringApplication.run(OnCallApplication.class, args);
  }
}
