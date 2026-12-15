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

import io.oncall.alert.platform.OnCallProperties;
import io.oncall.common.BusinessException;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.time.*;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Component;

@Component
public class WebhookSignature {
  private final byte[] secret;

  public WebhookSignature(OnCallProperties properties) {
    secret = properties.webhookSecret().getBytes(StandardCharsets.UTF_8);
  }

  public void verify(byte[] body, String timestamp, String nonce, String signature) {
    if (timestamp == null
        || nonce == null
        || !nonce.matches("[A-Za-z0-9._-]{8,100}")
        || signature == null
        || !signature.matches("sha256=[a-fA-F0-9]{64}")) fail();
    Instant sent;
    try {
      sent = Instant.parse(timestamp);
    } catch (DateTimeException e) {
      throw invalid();
    }
    if (sent.isBefore(Instant.now().minusSeconds(300))
        || sent.isAfter(Instant.now().plusSeconds(300))) fail();
    try {
      Mac mac = Mac.getInstance("HmacSHA256");
      mac.init(new SecretKeySpec(secret, "HmacSHA256"));
      mac.update((timestamp + "\n" + nonce + "\n").getBytes(StandardCharsets.UTF_8));
      if (!MessageDigest.isEqual(
          mac.doFinal(body), HexFormat.of().parseHex(signature.substring(7)))) fail();
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }

  private void fail() {
    throw invalid();
  }

  private BusinessException invalid() {
    return new BusinessException(401, "WEBHOOK_AUTH_FAILED", "来源签名或时间窗校验失败");
  }
}
