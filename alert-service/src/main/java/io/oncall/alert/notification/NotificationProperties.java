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
package io.oncall.alert.notification;

import java.net.URI;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("oncall.notification")
public record NotificationProperties(
    @DefaultValue("false") boolean enabled,
    String wecomWebhook,
    @DefaultValue("3") int minIntervalSeconds,
    @DefaultValue("30") int leaseSeconds,
    @DefaultValue("5") int requestTimeoutSeconds,
    @DefaultValue("3") int connectTimeoutSeconds) {
  public NotificationProperties {
    if (minIntervalSeconds < 2
        || minIntervalSeconds > 60
        || leaseSeconds < 15
        || leaseSeconds > 300
        || requestTimeoutSeconds < 1
        || requestTimeoutSeconds > 10
        || connectTimeoutSeconds < 1
        || connectTimeoutSeconds > 5
        || leaseSeconds <= requestTimeoutSeconds)
      throw new IllegalArgumentException("通知时间配置超出允许范围");
    if (enabled) validatedEndpoint(wecomWebhook);
  }

  @Override
  public String toString() {
    return "NotificationProperties[enabled=" + enabled + ", wecomWebhook=[REDACTED]]";
  }

  public URI endpoint() {
    return validatedEndpoint(wecomWebhook);
  }

  private static URI validatedEndpoint(String value) {
    try {
      URI uri = URI.create(value == null ? "" : value);
      if (!"https".equalsIgnoreCase(uri.getScheme())
          || !"qyapi.weixin.qq.com".equalsIgnoreCase(uri.getHost())
          || uri.getUserInfo() != null
          || uri.getFragment() != null
          || (uri.getPort() != -1 && uri.getPort() != 443)
          || !"/cgi-bin/webhook/send".equals(uri.getPath())
          || uri.getRawQuery() == null
          || !uri.getRawQuery().matches("key=[A-Za-z0-9_-]{16,128}"))
        throw new IllegalArgumentException();
      return uri;
    } catch (IllegalArgumentException e) {
      throw new IllegalArgumentException("企业微信通知地址必须为官方HTTPS机器人地址，且包含合法key");
    }
  }
}
