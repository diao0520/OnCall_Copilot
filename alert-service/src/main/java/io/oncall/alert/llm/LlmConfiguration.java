package io.oncall.alert.llm;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.*;

@Configuration
@EnableConfigurationProperties(LlmProperties.class)
public class LlmConfiguration {
  @Bean
  ChatClient chatClient(LlmProperties properties, ObjectMapper mapper) {
    return new ChatClient(properties, mapper);
  }
}
