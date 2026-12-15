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
package io.oncall.alert.knowledge.vector;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.*;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.Flow;

final class VectorHttp {
  private static final int MAX_RESPONSE = 1024 * 1024;
  private final ObjectMapper mapper;
  private final HttpClient client;
  private final VectorProperties properties;

  VectorHttp(ObjectMapper mapper, VectorProperties properties) {
    this.mapper = mapper;
    this.properties = properties;
    this.client =
        HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(3))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();
  }

  JsonNode post(URI uri, Object body, String token, String errorCode) {
    if (!properties.enabled()) throw new VectorUnavailableException("VECTOR_NOT_CONFIGURED");
    CompletableFuture<HttpResponse<byte[]>> pending = null;
    try {
      byte[] requestBytes = mapper.writeValueAsBytes(body);
      if (requestBytes.length > 1024 * 1024)
        throw new VectorUnavailableException("VECTOR_REQUEST_TOO_LARGE");
      var request =
          HttpRequest.newBuilder(uri)
              .timeout(Duration.ofSeconds(properties.timeoutSeconds()))
              .header("Content-Type", "application/json")
              .header("Accept", "application/json");
      if (!token.isBlank()) request.header("Authorization", "Bearer " + token);
      pending =
          client.sendAsync(
              request.POST(HttpRequest.BodyPublishers.ofByteArray(requestBytes)).build(),
              info -> new LimitedBodySubscriber());
      var response = pending.get(properties.timeoutSeconds(), TimeUnit.SECONDS);
      if (response.statusCode() != 200) throw new VectorUnavailableException(errorCode);
      return mapper
          .reader()
          .with(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
          .readTree(response.body());
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      if (pending != null) pending.cancel(true);
      throw new VectorUnavailableException(errorCode);
    } catch (VectorUnavailableException e) {
      throw e;
    } catch (Exception e) {
      if (pending != null) pending.cancel(true);
      throw new VectorUnavailableException(errorCode);
    }
  }

  private static final class LimitedBodySubscriber implements HttpResponse.BodySubscriber<byte[]> {
    private final CompletableFuture<byte[]> result = new CompletableFuture<>();
    private final ByteArrayOutputStream data = new ByteArrayOutputStream();
    private Flow.Subscription subscription;

    @Override
    public CompletionStage<byte[]> getBody() {
      return result;
    }

    @Override
    public void onSubscribe(Flow.Subscription value) {
      subscription = value;
      value.request(1);
    }

    @Override
    public void onNext(List<ByteBuffer> buffers) {
      for (var buffer : buffers) {
        if (buffer.remaining() > MAX_RESPONSE - data.size()) {
          subscription.cancel();
          result.completeExceptionally(new IllegalArgumentException("VECTOR_RESPONSE_TOO_LARGE"));
          return;
        }
        byte[] bytes = new byte[buffer.remaining()];
        buffer.get(bytes);
        data.writeBytes(bytes);
      }
      subscription.request(1);
    }

    @Override
    public void onError(Throwable error) {
      result.completeExceptionally(error);
    }

    @Override
    public void onComplete() {
      result.complete(data.toByteArray());
    }
  }
}
