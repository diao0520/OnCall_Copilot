package io.oncall.alert.messaging;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.UUID;
import org.apache.rocketmq.client.consumer.DefaultMQPushConsumer;
import org.apache.rocketmq.client.consumer.listener.ConsumeConcurrentlyStatus;
import org.apache.rocketmq.client.producer.DefaultMQProducer;
import org.apache.rocketmq.client.producer.SendStatus;
import org.apache.rocketmq.common.message.Message;
import org.slf4j.*;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "oncall.messaging.mode", havingValue = "rocketmq")
public class RocketMqTransport implements MessageTransport, DisposableBean {
  private static final Logger LOG = LoggerFactory.getLogger(RocketMqTransport.class);
  private final MessagingProperties properties;
  private final MessageConsumer handler;
  private final ObjectMapper mapper;
  private DefaultMQProducer producer;
  private DefaultMQPushConsumer consumer;
  private boolean closed;
  private final String instance = "oncall-" + UUID.randomUUID();

  public RocketMqTransport(
      MessagingProperties properties, MessageConsumer handler, ObjectMapper mapper) {
    this.properties = properties;
    this.handler = handler;
    this.mapper = mapper;
  }

  private synchronized DefaultMQProducer producer() throws Exception {
    if (closed) throw new IllegalStateException("消息组件已关闭");
    if (producer == null) {
      var created = new DefaultMQProducer(properties.producerGroup());
      created.setNamesrvAddr(properties.namesrv());
      created.setInstanceName(instance);
      created.setSendMsgTimeout(properties.sendTimeoutMs());
      created.setRetryTimesWhenSendFailed(0);
      created.setRetryTimesWhenSendAsyncFailed(0);
      try {
        created.start();
        producer = created;
      } catch (Exception e) {
        created.shutdown();
        throw e;
      }
    }
    return producer;
  }

  @Override
  public void publish(MessageEnvelope envelope) throws Exception {
    var result =
        producer()
            .send(
                new Message(
                    properties.topic(),
                    "ALERT_RECEIVED",
                    envelope.eventId(),
                    mapper.writeValueAsBytes(envelope)),
                properties.sendTimeoutMs());
    if (result.getSendStatus() != SendStatus.SEND_OK)
      throw new IllegalStateException("Broker未确认可靠接收");
  }

  @Scheduled(
      fixedDelayString = "${oncall.messaging.consumer-start-delay-ms:5000}",
      initialDelay = 1000)
  public synchronized void ensureConsumer() {
    if (closed || !properties.consumerEnabled() || consumer != null) return;
    var created = new DefaultMQPushConsumer(properties.consumerGroup());
    created.setNamesrvAddr(properties.namesrv());
    created.setInstanceName(instance);
    created.setConsumeFromWhere(
        org.apache.rocketmq.common.consumer.ConsumeFromWhere.CONSUME_FROM_FIRST_OFFSET);
    created.setConsumeThreadMin(1);
    created.setConsumeThreadMax(4);
    created.setConsumeMessageBatchMaxSize(1);
    created.setMaxReconsumeTimes(5);
    created.registerMessageListener(
        (org.apache.rocketmq.client.consumer.listener.MessageListenerConcurrently)
            (messages, context) -> {
              for (var message : messages) {
                try {
                  byte[] body = message.getBody();
                  if (body.length > 65536) {
                    handler.quarantine(body, "PAYLOAD_TOO_LARGE", message.getMsgId());
                    continue;
                  }
                  MessageEnvelope envelope;
                  try {
                    envelope =
                        mapper
                            .readerFor(MessageEnvelope.class)
                            .with(
                                com.fasterxml.jackson.databind.DeserializationFeature
                                    .FAIL_ON_TRAILING_TOKENS)
                            .readValue(body);
                  } catch (java.io.IOException e) {
                    handler.quarantine(body, "INVALID_JSON", message.getMsgId());
                    continue;
                  }
                  handler.consume(envelope);
                } catch (Exception e) {
                  LOG.warn(
                      "MQ消费待重试 messageId={} type={}",
                      message.getMsgId(),
                      e.getClass().getSimpleName());
                  context.setDelayLevelWhenNextConsume(1);
                  return ConsumeConcurrentlyStatus.RECONSUME_LATER;
                }
              }
              return ConsumeConcurrentlyStatus.CONSUME_SUCCESS;
            });
    try {
      created.subscribe(properties.topic(), "*");
      created.start();
      consumer = created;
      LOG.info("RocketMQ消费者已启动 group={}", properties.consumerGroup());
    } catch (Exception e) {
      created.shutdown();
      LOG.warn("RocketMQ消费者暂不可用 type={}", e.getClass().getSimpleName());
    }
  }

  @Override
  public synchronized void destroy() {
    closed = true;
    if (consumer != null) consumer.shutdown();
    if (producer != null) producer.shutdown();
  }
}
