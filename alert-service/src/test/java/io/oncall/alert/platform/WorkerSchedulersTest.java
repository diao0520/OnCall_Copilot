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

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

class WorkerSchedulersTest {
  @org.springframework.context.annotation.Configuration
  @EnableConfigurationProperties(SchedulingProperties.class)
  static class Config {}

  @Test
  void deliveryStillRunsWhenAllBackgroundThreadsAreBusy() throws InterruptedException {
    try (var context =
        new AnnotationConfigApplicationContext(
            WorkerSchedulers.class, io.oncall.alert.platform.WorkerSchedulersTest.Config.class)) {
      var background = context.getBean(WorkerSchedulers.BACKGROUND, ThreadPoolTaskScheduler.class);
      var delivery = context.getBean(WorkerSchedulers.DELIVERY, ThreadPoolTaskScheduler.class);
      var backgroundStarted = new CountDownLatch(2);
      var release = new CountDownLatch(1);
      var deliveryStarted = new CountDownLatch(1);
      var thread = new AtomicReference<String>();
      Runnable backgroundWork =
          () -> {
            backgroundStarted.countDown();
            try {
              release.await();
            } catch (InterruptedException interrupted) {
              Thread.currentThread().interrupt();
            }
          };
      try {
        background.execute(backgroundWork);
        background.execute(backgroundWork);
        assertThat(backgroundStarted.await(5, TimeUnit.SECONDS)).isTrue();
        delivery.execute(
            () -> {
              thread.set(Thread.currentThread().getName());
              deliveryStarted.countDown();
            });
        assertThat(deliveryStarted.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(thread.get()).startsWith("oncall-delivery-");
      } finally {
        release.countDown();
      }
    }
  }
}
