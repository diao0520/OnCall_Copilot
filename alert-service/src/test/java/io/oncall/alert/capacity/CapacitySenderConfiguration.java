package io.oncall.alert.capacity;

import io.oncall.alert.notification.NotificationSender;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.context.annotation.Profile;

@Configuration(proxyBeanMethods = false)
@Profile("capacity")
public class CapacitySenderConfiguration {
  @Bean
  @Primary
  NotificationSender capacityNotificationSender() {
    return message ->
        new NotificationSender.Result(NotificationSender.Outcome.SENT, "CAPACITY_TEST_SINK");
  }
}
