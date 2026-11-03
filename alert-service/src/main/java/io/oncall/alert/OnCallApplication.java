package io.oncall.alert;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
@EnableConfigurationProperties(OnCallProperties.class)
public class OnCallApplication {
  public static void main(String[] args) {
    SpringApplication.run(OnCallApplication.class, args);
  }
}
