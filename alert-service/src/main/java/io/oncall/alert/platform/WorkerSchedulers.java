package io.oncall.alert.platform;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

@Configuration(proxyBeanMethods = false)
public class WorkerSchedulers {
  public static final String DELIVERY = "oncallDeliveryScheduler";
  public static final String BACKGROUND = "oncallBackgroundScheduler";

  @Bean(name = {DELIVERY, "taskScheduler"})
  ThreadPoolTaskScheduler delivery(@Value("${oncall.scheduling.delivery-threads:2}") int threads) {
    return create("oncall-delivery-", threads);
  }

  @Bean(name = BACKGROUND)
  ThreadPoolTaskScheduler background(
      @Value("${oncall.scheduling.background-threads:2}") int threads) {
    return create("oncall-background-", threads);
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
