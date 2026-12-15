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

import static org.assertj.core.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.http.HttpTimeoutException;
import org.junit.jupiter.api.Test;

class WeComSenderTest {
  private final ObjectMapper mapper = new ObjectMapper();

  private NotificationProperties properties() {
    return new NotificationProperties(
        true,
        "https://qyapi.weixin.qq.com/cgi-bin/webhook/send?key=test-key-0123456789abcdef",
        2,
        30,
        5,
        3);
  }

  @Test
  void officialEndpointOnlyAndDisabledNeedsNoCredential() {
    assertThatCode(() -> new NotificationProperties(false, null, 2, 30, 5, 3))
        .doesNotThrowAnyException();
    for (String uri :
        new String[] {
          "http://qyapi.weixin.qq.com/cgi-bin/webhook/send?key=test-key-0123456789abcdef",
          "https://127.0.0.1/cgi-bin/webhook/send?key=test-key-0123456789abcdef",
          "https://qyapi.weixin.qq.com.evil.example/cgi-bin/webhook/send?key=test-key-0123456789abcdef",
          "https://qyapi.weixin.qq.com/cgi-bin/webhook/send?key=test-key-0123456789abcdef&redirect=x"
        })
      assertThatThrownBy(() -> new NotificationProperties(true, uri, 2, 30, 5, 3))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessageNotContaining(uri);
  }

  @Test
  void verifiesApplicationErrcodeNotOnlyHttpStatus() {
    var success =
        new WeComSender(
            mapper,
            properties(),
            (uri, body, timeout) -> {
              assertThat(body).contains("msgtype");
              assertThat(uri.getHost()).isEqualTo("qyapi.weixin.qq.com");
              return new WeComSender.Response(200, "{\"errcode\":0}");
            });
    assertThat(success.send("test").outcome()).isEqualTo(NotificationSender.Outcome.SENT);
    var rejected =
        new WeComSender(
            mapper,
            properties(),
            (u, b, t) -> new WeComSender.Response(200, "{\"errcode\":45009}"));
    assertThat(rejected.send("test").outcome())
        .isEqualTo(NotificationSender.Outcome.RETRYABLE_FAILURE);
  }

  @Test
  void timeoutAndMalformedSuccessCannotBecomeSentOrExposeKey() {
    var timeout =
        new WeComSender(
            mapper,
            properties(),
            (u, b, t) -> {
              throw new HttpTimeoutException("https://qyapi.weixin.qq.com?key=do-not-expose");
            });
    assertThat(timeout.send("test"))
        .isEqualTo(
            new NotificationSender.Result(
                NotificationSender.Outcome.DELIVERY_UNCERTAIN, "DELIVERY_UNCERTAIN"));
    var invalid =
        new WeComSender(
            mapper, properties(), (u, b, t) -> new WeComSender.Response(200, "not-json"));
    assertThat(invalid.send("test").outcome())
        .isEqualTo(NotificationSender.Outcome.DELIVERY_UNCERTAIN);
  }

  @Test
  void realJdkHttpTransportCanBeVerifiedAgainstLocalStub() throws Exception {
    var server =
        com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
    var received = new java.util.concurrent.atomic.AtomicReference<String>();
    server.createContext(
        "/stub",
        exchange -> {
          received.set(
              new String(
                  exchange.getRequestBody().readAllBytes(),
                  java.nio.charset.StandardCharsets.UTF_8));
          byte[] response = "{\"errcode\":0}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
          exchange.sendResponseHeaders(200, response.length);
          exchange.getResponseBody().write(response);
          exchange.close();
        });
    server.start();
    try {
      var local =
          java.net.URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/stub");
      var transport = WeComSender.jdkTransport(properties());
      var sender =
          new WeComSender(
              mapper,
              properties(),
              (official, body, timeout) -> transport.post(local, body, timeout));
      assertThat(sender.send("受控HTTP测试").outcome()).isEqualTo(NotificationSender.Outcome.SENT);
      assertThat(mapper.readTree(received.get()).path("text").path("content").asText())
          .isEqualTo("受控HTTP测试");
    } finally {
      server.stop(0);
    }
  }

  @Test
  void non200IsExplicitFailureAndDisabledNeverInvokesTransport() {
    var rejected =
        new WeComSender(mapper, properties(), (u, b, t) -> new WeComSender.Response(503, "error"));
    assertThat(rejected.send("test").code()).isEqualTo("HTTP_503");
    var disabled =
        new WeComSender(
            mapper,
            new NotificationProperties(false, null, 2, 30, 5, 3),
            (u, b, t) -> {
              throw new AssertionError("must not send");
            });
    assertThat(disabled.send("test").code()).isEqualTo("CHANNEL_DISABLED");
  }
}
