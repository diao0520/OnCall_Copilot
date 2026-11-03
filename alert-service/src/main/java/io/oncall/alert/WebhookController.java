package io.oncall.alert;

import com.fasterxml.jackson.databind.*;
import io.oncall.alert.adapter.*;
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
  public static final int MAX_BODY = 1024 * 1024;
  private final WebhookSignature signature;
  private final AlertIngestion ingestion;
  private final ObjectMapper mapper;
  private final Validator validator;
  private final SkyWalkingAdapter skywalking;
  private final SkyWalkingProperties skyProperties;

  public WebhookController(
      WebhookSignature signature,
      AlertIngestion ingestion,
      ObjectMapper mapper,
      Validator validator,
      SkyWalkingAdapter skywalking,
      SkyWalkingProperties skyProperties) {
    this.signature = signature;
    this.ingestion = ingestion;
    this.mapper = mapper;
    this.validator = validator;
    this.skywalking = skywalking;
    this.skyProperties = skyProperties;
  }

  @PostMapping(value = "/{sourceCode}", consumes = "application/json")
  ResponseEntity<?> ingest(@PathVariable String sourceCode, HttpServletRequest request)
      throws IOException {
    byte[] body = request.getInputStream().readNBytes(MAX_BODY + 1);
    if (body.length > MAX_BODY) throw new BusinessException(413, "PAYLOAD_TOO_LARGE", "请求体不能超过1MB");
    signature.verify(
        body,
        request.getHeader("X-OnCall-Timestamp"),
        request.getHeader("X-OnCall-Nonce"),
        request.getHeader("X-OnCall-Signature"));
    List<GenericAlert> alerts;
    if (sourceCode.equals("skywalking-demo"))
      alerts = skywalking.normalize(body, skyProperties.settings());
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
    var result =
        ingestion.acceptBatch(
            sourceCode, request.getHeader("X-OnCall-Nonce"), alerts, RequestContext.id(request));
    return ResponseEntity.accepted()
        .body(ApiResponse.of("ACCEPTED", "告警已持久化，等待异步处理", result, RequestContext.id(request)));
  }
}
