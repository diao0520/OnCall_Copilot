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
package io.oncall.alert.tools.connectors;

import com.fasterxml.jackson.databind.*;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.*;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.Flow;

/** One bounded, nonredirecting request. Errors never retain URI, payload, or provider messages. */
final class SafeToolHttp {
  static final int MAX_BYTES = 256 * 1024;
  private final ObjectMapper mapper;
  private final Duration timeout;
  private final HttpClient client =
      HttpClient.newBuilder()
          .connectTimeout(Duration.ofSeconds(2))
          .followRedirects(HttpClient.Redirect.NEVER)
          .build();

  SafeToolHttp(ObjectMapper mapper, int timeoutMs) {
    if (timeoutMs < 5000 || timeoutMs > 10000)
      throw new IllegalArgumentException("Tool timeout must be 5–10 seconds");
    this.mapper = mapper;
    this.timeout = Duration.ofMillis(timeoutMs);
  }

  JsonNode get(URI uri) {
    return request(uri, null);
  }

  JsonNode post(URI uri, Object body) {
    return request(uri, body);
  }

  private JsonNode request(URI uri, Object body) {
    CompletableFuture<HttpResponse<byte[]>> pending = null;
    try {
      var builder =
          HttpRequest.newBuilder(uri).timeout(timeout).header("Accept", "application/json");
      if (body == null) builder.GET();
      else {
        byte[] bytes = mapper.writeValueAsBytes(body);
        if (bytes.length > 16384) throw failure("TOOL_CONFIG_INVALID");
        builder
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofByteArray(bytes));
      }
      pending = client.sendAsync(builder.build(), ignored -> new LimitedBody());
      var response = pending.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
      if (response.statusCode() >= 300 && response.statusCode() < 400)
        throw failure("TOOL_REDIRECT_REJECTED");
      if (response.statusCode() < 200 || response.statusCode() >= 300)
        throw failure("TOOL_HTTP_FAILED");
      try {
        return mapper
            .reader()
            .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .readTree(response.body());
      } catch (Exception ignored) {
        throw failure("TOOL_INVALID_RESPONSE");
      }
    } catch (ToolFailure e) {
      throw e;
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw failure("TOOL_INTERRUPTED");
    } catch (TimeoutException e) {
      throw failure("TOOL_TIMEOUT");
    } catch (ExecutionException e) {
      Throwable cause = e.getCause();
      if (cause instanceof ToolFailure failure) throw failure;
      if (cause instanceof HttpTimeoutException) throw failure("TOOL_TIMEOUT");
      throw failure("TOOL_UNAVAILABLE");
    } catch (Exception e) {
      throw failure("TOOL_UNAVAILABLE");
    } finally {
      if (pending != null && !pending.isDone()) pending.cancel(true);
    }
  }

  static ToolFailure failure(String code) {
    return new ToolFailure(code);
  }

  static final class ToolFailure extends RuntimeException {
    private final String code;

    ToolFailure(String code) {
      super("只读工具请求失败", null, false, false);
      this.code = code;
    }

    String code() {
      return code;
    }
  }

  private static final class LimitedBody implements HttpResponse.BodySubscriber<byte[]> {
    private final CompletableFuture<byte[]> result = new CompletableFuture<>();
    private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    private Flow.Subscription subscription;

    public CompletionStage<byte[]> getBody() {
      return result;
    }

    public void onSubscribe(Flow.Subscription value) {
      subscription = value;
      value.request(1);
    }

    public void onNext(List<ByteBuffer> buffers) {
      for (var buffer : buffers) {
        if (buffer.remaining() > MAX_BYTES - bytes.size()) {
          subscription.cancel();
          result.completeExceptionally(failure("TOOL_RESPONSE_TOO_LARGE"));
          return;
        }
        byte[] next = new byte[buffer.remaining()];
        buffer.get(next);
        bytes.writeBytes(next);
      }
      subscription.request(1);
    }

    public void onError(Throwable error) {
      result.completeExceptionally(error);
    }

    public void onComplete() {
      result.complete(bytes.toByteArray());
    }
  }
}
