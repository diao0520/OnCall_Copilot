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
