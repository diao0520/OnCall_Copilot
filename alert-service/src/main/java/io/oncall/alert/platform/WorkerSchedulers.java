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

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

@Configuration(proxyBeanMethods = false)
public class WorkerSchedulers {
  public static final String DELIVERY = "oncallDeliveryScheduler";
  public static final String BACKGROUND = "oncallBackgroundScheduler";

  @Bean(name = {DELIVERY, "taskScheduler"})
  ThreadPoolTaskScheduler delivery(SchedulingProperties properties) {
    return create("oncall-delivery-", properties.deliveryThreads());
  }

  @Bean(name = BACKGROUND)
  ThreadPoolTaskScheduler background(SchedulingProperties properties) {
    return create("oncall-background-", properties.backgroundThreads());
  }

  private ThreadPoolTaskScheduler create(String prefix, int threads) {
    var scheduler = new ThreadPoolTaskScheduler();
    scheduler.setPoolSize(threads);
    scheduler.setThreadNamePrefix(prefix);
    scheduler.setRemoveOnCancelPolicy(true);
    scheduler.setTaskDecorator(WorkerConnectionScope::wrap);
    return scheduler;
  }
}
