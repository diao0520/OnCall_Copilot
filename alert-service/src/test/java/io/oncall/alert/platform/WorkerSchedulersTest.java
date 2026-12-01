package io.oncall.alert.platform;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

class WorkerSchedulersTest {
  @Test
  void deliveryStillRunsWhenAllBackgroundThreadsAreBusy() throws InterruptedException {
    try (var context = new AnnotationConfigApplicationContext(WorkerSchedulers.class)) {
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
