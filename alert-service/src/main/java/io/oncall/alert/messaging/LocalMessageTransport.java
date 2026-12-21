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
package io.oncall.alert.messaging;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "oncall.messaging.mode", havingValue = "local", matchIfMissing = true)
public class LocalMessageTransport implements MessageTransport {
  private final MessageConsumer consumer;

  public LocalMessageTransport(MessageConsumer consumer) {
    this.consumer = consumer;
  }

  @Override
  public void publish(MessageEnvelope envelope) {
    if (consumer.consume(envelope) == MessageConsumer.Result.QUARANTINED)
      throw new IllegalArgumentException("本地消息被隔离");
  }
}
