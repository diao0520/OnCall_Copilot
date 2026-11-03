package io.oncall.alert.adapter;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("oncall.skywalking")
public record SkyWalkingProperties(
    @DefaultValue("dev") String environment,
    @DefaultValue("local") String cluster,
    @DefaultValue("skywalking") String namespace) {
  public SkyWalkingSourceSettings settings() {
    return new SkyWalkingSourceSettings(environment, cluster, namespace);
  }
}
