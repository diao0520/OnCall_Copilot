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
