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
package io.oncall.alert.notification;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.Map;
import org.springframework.stereotype.Component;

@Component
public class WeComSender implements NotificationSender {
  interface Transport {
    Response post(URI uri, String body, Duration timeout) throws Exception;
  }

  record Response(int status, String body) {}

  private final ObjectMapper mapper;
  private final NotificationProperties properties;
  private final Transport transport;

  @org.springframework.beans.factory.annotation.Autowired
  public WeComSender(ObjectMapper mapper, NotificationProperties properties) {
    this(mapper, properties, jdkTransport(properties));
  }

  WeComSender(ObjectMapper mapper, NotificationProperties properties, Transport transport) {
    this.mapper = mapper;
    this.properties = properties;
    this.transport = transport;
  }

  static Transport jdkTransport(NotificationProperties properties) {
    var client =
        HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(properties.connectTimeoutSeconds()))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();
    return (uri, body, timeout) -> {
      var request =
          HttpRequest.newBuilder(uri)
              .timeout(timeout)
              .header("Content-Type", "application/json")
              .POST(HttpRequest.BodyPublishers.ofString(body))
              .build();
      var response = client.send(request, HttpResponse.BodyHandlers.ofString());
      return new Response(response.statusCode(), response.body());
    };
  }

  @Override
  public Result send(String message) {
    if (!properties.enabled()) return new Result(Outcome.RETRYABLE_FAILURE, "CHANNEL_DISABLED");
    try {
      String body =
          mapper.writeValueAsString(Map.of("msgtype", "text", "text", Map.of("content", message)));
      Response response =
          transport.post(
              properties.endpoint(), body, Duration.ofSeconds(properties.requestTimeoutSeconds()));
      if (response.status() != 200)
        return new Result(Outcome.RETRYABLE_FAILURE, "HTTP_" + response.status());
      if (response.body() == null || response.body().length() > 65536)
        return new Result(Outcome.DELIVERY_UNCERTAIN, "INVALID_RESPONSE");
      var json = mapper.readTree(response.body());
      if (json == null || !json.has("errcode") || !json.get("errcode").isIntegralNumber())
        return new Result(Outcome.DELIVERY_UNCERTAIN, "INVALID_RESPONSE");
      return json.path("errcode").asLong() == 0
          ? new Result(Outcome.SENT, "OK")
          : new Result(Outcome.RETRYABLE_FAILURE, "WECOM_REJECTED");
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return new Result(Outcome.DELIVERY_UNCERTAIN, "INTERRUPTED");
    } catch (java.net.ConnectException e) {
      return new Result(Outcome.RETRYABLE_FAILURE, "CONNECT_FAILED");
    } catch (Exception e) {
      return new Result(Outcome.DELIVERY_UNCERTAIN, "DELIVERY_UNCERTAIN");
    }
  }
}
