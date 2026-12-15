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
package io.oncall.alert.llm;

import com.fasterxml.jackson.databind.*;
import io.oncall.common.BusinessException;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.net.http.*;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.Flow;

/** OpenAI-compatible text-only completion; no tool execution or cross-provider fallback. */
public class ChatClient {
  private static final int MAX_BYTES = 1024 * 1024;
  private final LlmProperties properties;
  private final ObjectMapper mapper;
  private final HttpClient http;

  public ChatClient(LlmProperties properties, ObjectMapper mapper) {
    this.properties = properties;
    this.mapper = mapper;
    this.http =
        HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(3))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();
  }

  public record Message(String role, String content) {}

  public record Usage(Long inputTokens, Long outputTokens, CostReceipt costReceipt) {
    public Usage(Long inputTokens, Long outputTokens) {
      this(inputTokens, outputTokens, null);
    }
  }

  public record CostReceipt(BigDecimal amount, String currency) {}

  public record Completion(String content, String model, String provider, Usage usage) {}

  public Completion complete(List<Message> messages) {
    return request(messages, null);
  }

  public Completion completeStructured(List<Message> messages, JsonNode schema) {
    if (schema == null || !schema.isObject()) throw inputError();
    return request(messages, schema);
  }

  private Completion request(List<Message> messages, JsonNode schema) {
    if (!properties.enabled()) throw failure("LLM_NOT_CONFIGURED");
    validateMessages(messages);
    CompletableFuture<HttpResponse<byte[]>> pending = null;
    try {
      var body = new LinkedHashMap<String, Object>();
      body.put("model", properties.model());
      body.put("messages", List.copyOf(messages));
      body.put(
          "max_tokens",
          schema == null
              ? properties.maxOutputTokens()
              : Math.max(1536, properties.maxOutputTokens()));
      body.put("temperature", 0);
      body.put("stream", false);
      if (schema != null) {
        body.put(
            "response_format",
            Map.of(
                "type",
                "json_schema",
                "json_schema",
                Map.of("name", "diagnosis_report", "strict", true, "schema", schema)));
      }
      byte[] payload = mapper.writeValueAsBytes(body);
      if (payload.length > MAX_BYTES) throw inputError();
      var builder =
          HttpRequest.newBuilder(properties.endpoint())
              .timeout(Duration.ofSeconds(properties.timeoutSeconds()))
              .header("Content-Type", "application/json")
              .header("Accept", "application/json");
      if (!properties.apiKey().isBlank())
        builder.header("Authorization", "Bearer " + properties.apiKey());
      pending =
          http.sendAsync(
              builder.POST(HttpRequest.BodyPublishers.ofByteArray(payload)).build(),
              ignored -> new LimitedSubscriber());
      var response = pending.get(properties.timeoutSeconds(), TimeUnit.SECONDS);
      if (response.statusCode() != 200) throw failure("LLM_UNAVAILABLE");
      JsonNode root =
          mapper
              .reader()
              .with(
                  DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                  DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
              .readTree(response.body());
      if (root == null || !root.path("choices").isArray() || root.path("choices").size() != 1)
        throw failure("INVALID_LLM_RESPONSE");
      var choice = root.path("choices").get(0);
      var message = choice.path("message");
      if (message.hasNonNull("tool_calls")
          || message.hasNonNull("function_call")
          || "tool_calls".equals(choice.path("finish_reason").asText())
          || "function_call".equals(choice.path("finish_reason").asText()))
        throw failure("LLM_TOOL_RESPONSE_REJECTED");
      if (schema != null && !"stop".equals(choice.path("finish_reason").asText()))
        throw failure("LLM_INCOMPLETE_OUTPUT");
      var content = message.get("content");
      if (content == null || !content.isTextual() || content.textValue().isBlank())
        throw failure("INVALID_LLM_RESPONSE");
      Usage usage = parseUsage(root.get("usage"));
      String model =
          root.has("model")
                  && root.get("model").isTextual()
                  && !root.get("model").asText().isBlank()
              ? root.get("model").asText()
              : properties.model();
      if (model.length() > 200) throw failure("INVALID_LLM_RESPONSE");
      return new Completion(content.textValue(), model, properties.provider().name(), usage);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      if (pending != null) pending.cancel(true);
      throw failure("LLM_INTERRUPTED");
    } catch (BusinessException e) {
      throw e;
    } catch (Exception e) {
      if (pending != null) pending.cancel(true);
      throw failure("LLM_UNAVAILABLE");
    }
  }

  private Usage parseUsage(JsonNode usage) {
    if (usage == null || usage.isNull()) return null;
    if (!usage.isObject()) throw failure("INVALID_LLM_RESPONSE");
    return new Usage(
        token(usage.get("prompt_tokens")), token(usage.get("completion_tokens")), receipt(usage));
  }

  private CostReceipt receipt(JsonNode usage) {
    JsonNode cost = usage.get("cost");
    JsonNode currency = usage.get("currency");
    if (cost == null
        || !cost.isNumber()
        || currency == null
        || !currency.isTextual()
        || !currency.textValue().matches("[A-Z]{3}")) return null;
    BigDecimal amount = cost.decimalValue().stripTrailingZeros();
    if (amount.signum() < 0
        || amount.scale() > 12
        || (long) amount.precision() - amount.scale() > 26) return null;
    try {
      return new CostReceipt(amount, Currency.getInstance(currency.textValue()).getCurrencyCode());
    } catch (IllegalArgumentException unknownCurrency) {
      return null;
    }
  }

  private Long token(JsonNode value) {
    if (value == null || value.isNull()) return null;
    if (!value.isIntegralNumber() || !value.canConvertToLong() || value.longValue() < 0)
      throw failure("INVALID_LLM_RESPONSE");
    return value.longValue();
  }

  private void validateMessages(List<Message> messages) {
    if (messages == null || messages.isEmpty() || messages.size() > 20) throw inputError();
    long total = 0;
    for (var message : messages) {
      if (message == null
          || message.role() == null
          || !Set.of("system", "user", "assistant").contains(message.role())
          || message.content() == null
          || message.content().isBlank()) throw inputError();
      total += message.content().length();
      if (total > 20000) throw inputError();
    }
  }

  private BusinessException inputError() {
    return new BusinessException(400, "INVALID_LLM_INPUT", "LLM消息角色、数量或文本长度不合法");
  }

  private BusinessException failure(String code) {
    return new BusinessException(503, code, "LLM服务暂不可用，请检查选定提供方或稍后重试");
  }

  private static final class LimitedSubscriber implements HttpResponse.BodySubscriber<byte[]> {
    private final CompletableFuture<byte[]> result = new CompletableFuture<>();
    private final ByteArrayOutputStream data = new ByteArrayOutputStream();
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
        if (buffer.remaining() > MAX_BYTES - data.size()) {
          subscription.cancel();
          result.completeExceptionally(new IllegalArgumentException("LLM_RESPONSE_TOO_LARGE"));
          return;
        }
        byte[] bytes = new byte[buffer.remaining()];
        buffer.get(bytes);
        data.writeBytes(bytes);
      }
      subscription.request(1);
    }

    public void onError(Throwable error) {
      result.completeExceptionally(error);
    }

    public void onComplete() {
      result.complete(data.toByteArray());
    }
  }
}
