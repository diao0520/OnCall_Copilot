package io.oncall.alert.adapter;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.*;

@Configuration
@EnableConfigurationProperties(SkyWalkingProperties.class)
public class SourceConfiguration {
  @Bean
  SkyWalkingAdapter skyWalkingAdapter(ObjectMapper mapper) {
    return new SkyWalkingAdapter(mapper);
  }
}
