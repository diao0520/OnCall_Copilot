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
package io.oncall.alert.ingest;

import io.oncall.alert.platform.RequestContext;
import com.fasterxml.jackson.databind.*;
import io.oncall.common.*;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Validator;
import java.io.IOException;
import java.util.List;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/alerts/webhook")
public class WebhookController {
  public static final int MAX_BODY = RequestContext.STANDARD_BODY_LIMIT;
  private final WebhookSignature signature;
  private final io.micrometer.core.instrument.Counter duplicateDeliveries;
  private final AlertIngestion ingestion;
  private final ObjectMapper mapper;
  private final Validator validator;
  private final SkyWalkingAdapter skywalking;
  private final SkyWalkingProperties skyProperties;

  public WebhookController(
      WebhookSignature signature,
      io.micrometer.core.instrument.MeterRegistry meters,
      AlertIngestion ingestion,
      ObjectMapper mapper,
      Validator validator,
      SkyWalkingAdapter skywalking,
      SkyWalkingProperties skyProperties) {
    this.signature = signature;
    duplicateDeliveries = meters.counter("oncall.ingest.duplicate");
    this.ingestion = ingestion;
    this.mapper = mapper;
    this.validator = validator;
    this.skywalking = skywalking;
    this.skyProperties = skyProperties;
  }

  @PostMapping(value = "/{sourceCode}", consumes = "application/json")
  @org.springframework.transaction.annotation.Transactional
  ResponseEntity<?> ingest(@PathVariable String sourceCode, HttpServletRequest request)
      throws IOException {
    var probe = ingestion.observeWebhookTransaction(request);
    byte[] body = request.getInputStream().readNBytes(MAX_BODY + 1);
    if (body.length > MAX_BODY) throw new BusinessException(413, "PAYLOAD_TOO_LARGE", "请求体不能超过1MB");
    signature.verify(
        body,
        request.getHeader("X-OnCall-Timestamp"),
        request.getHeader("X-OnCall-Nonce"),
        request.getHeader("X-OnCall-Signature"));
    if (probe != null) probe.stage("body_authenticated");
    List<GenericAlert> alerts;
    if (probe != null) probe.stage("source_lock_begin");
    var source = ingestion.lockWebhookSource(sourceCode);
    if (probe != null) probe.stage("source_lock");
    if (source == null) throw new BusinessException(403, "SOURCE_DISABLED", "来源不存在或已停用");
    if ("SKYWALKING".equals(source.type()))
      alerts =
          skywalking.normalize(
              body,
              new SkyWalkingSourceSettings(
                  source.environment(), source.cluster(), source.namespace()));
    else {
      GenericAlert alert;
      try {
        alert =
            mapper
                .readerFor(GenericAlert.class)
                .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .readValue(body);
      } catch (IOException e) {
        throw new BusinessException(400, "INVALID_ALERT", "告警JSON格式不合法");
      }
      if (alert == null || !validator.validate(alert).isEmpty())
        throw new BusinessException(400, "INVALID_ALERT", "告警必填字段或取值不合法");
      alerts = List.of(alert);
    }
    if (probe != null) probe.stage("normalized");
    var result =
        ingestion.acceptBatch(
            sourceCode, request.getHeader("X-OnCall-Nonce"), alerts, RequestContext.id(request));
    if (probe != null) probe.stage("ingestion");
    if (result.duplicateDelivery()) duplicateDeliveries.increment();
    return ResponseEntity.accepted()
        .body(ApiResponse.of("ACCEPTED", "告警已持久化，等待异步处理", result, RequestContext.id(request)));
  }
}
