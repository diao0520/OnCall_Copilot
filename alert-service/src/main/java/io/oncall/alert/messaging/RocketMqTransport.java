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
package io.oncall.alert.messaging;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.oncall.alert.platform.TraceContext;
import io.oncall.alert.platform.WorkerConnectionScope;
import io.oncall.alert.platform.WorkerSchedulers;
import java.util.Collections;
import java.util.Map;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;
import org.apache.rocketmq.client.consumer.DefaultMQPushConsumer;
import org.apache.rocketmq.client.consumer.listener.ConsumeConcurrentlyStatus;
import org.apache.rocketmq.client.hook.FilterMessageContext;
import org.apache.rocketmq.client.hook.FilterMessageHook;
import org.apache.rocketmq.client.producer.DefaultMQProducer;
import org.apache.rocketmq.client.producer.SendStatus;
import org.apache.rocketmq.common.message.Message;
import org.apache.rocketmq.common.message.MessageExt;
import org.slf4j.*;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "oncall.messaging.mode", havingValue = "rocketmq")
public class RocketMqTransport implements MessageTransport, TicketEventPublisher, DisposableBean {
  private static final Logger LOG = LoggerFactory.getLogger(RocketMqTransport.class);
  private static final boolean TRACE_DELIVERY = Boolean.getBoolean("oncall.capacity.mq-delivery");
  private final Map<MessageExt, PullPoint> pullPoints =
      TRACE_DELIVERY ? Collections.synchronizedMap(new WeakHashMap<>()) : Map.of();

  private record PullPoint(long epochMs, long nanos) {}

  private final MessagingProperties properties;
  private final MessageConsumer handler;
  private final ObjectMapper mapper;
  private final String ticketTopic;
  private final int consumeThreadsMin;
  private final int consumeThreadsMax;
  private final AtomicInteger active = new AtomicInteger();
  private final LongAdder started = new LongAdder();
  private final LongAdder finished = new LongAdder();
  private DefaultMQProducer producer;
  private DefaultMQPushConsumer consumer;
  private boolean closed;
  private final String instance = "oncall-" + UUID.randomUUID();

  public RocketMqTransport(
      MessagingProperties properties,
      MessageConsumer handler,
      ObjectMapper mapper,
      @Value("${oncall.ticket-outbox.topic:oncall-ticket-event}") String ticketTopic) {
    this.properties = properties;
    this.handler = handler;
    this.mapper = mapper;
    if (ticketTopic == null || !ticketTopic.matches("[A-Za-z0-9_-]{1,100}"))
      throw new IllegalArgumentException("Invalid ticket outbox topic");
    if (ticketTopic.equals(properties.topic()))
      throw new IllegalArgumentException("工单 Topic 必须有效且与告警 Topic 不同");
    this.ticketTopic = ticketTopic;
    this.consumeThreadsMin = properties.consumeThreadsMin();
    this.consumeThreadsMax = properties.consumeThreadsMax();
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
    try (var context = TraceContext.open(envelope.traceId())) {
      send(properties.topic(), "ALERT_RECEIVED", envelope.eventId(), envelope, TRACE_DELIVERY);
      if (TraceContext.currentId() != null)
        LOG.debug("Broker 已确认告警发布 eventId={}", envelope.eventId());
    }
  }

  @Override
  public void publishTicket(TicketEvent event) throws Exception {
    send(ticketTopic, event.eventType(), event.eventId(), event, false);
  }

  private void send(String topic, String tag, String eventId, Object payload, boolean trace)
      throws Exception {
    var result =
        producer()
            .send(
                new Message(topic, tag, eventId, mapper.writeValueAsBytes(payload)),
                properties.sendTimeoutMs());
    if (trace && result.getSendStatus() == SendStatus.SEND_OK) {
      var queue = result.getMessageQueue();
      LOG.info(
          "CAP_MQ_ACK {} {} {} {} {} {} {}",
          eventId,
          queue.getTopic(),
          queue.getBrokerName(),
          queue.getQueueId(),
          result.getQueueOffset(),
          System.currentTimeMillis(),
          System.nanoTime());
    }
    if (result.getSendStatus() != SendStatus.SEND_OK)
      throw new IllegalStateException("Broker未确认可靠接收");
  }

  @Scheduled(
      scheduler = WorkerSchedulers.DELIVERY,
      fixedDelayString = "${oncall.messaging.consumer-start-delay-ms:5000}",
      initialDelay = 1000)
  public synchronized void ensureConsumer() {
    if (closed || !properties.consumerEnabled() || consumer != null) return;
    var created = new DefaultMQPushConsumer(properties.consumerGroup());
    created.setNamesrvAddr(properties.namesrv());
    created.setInstanceName(instance);
    created.setConsumeFromWhere(
        org.apache.rocketmq.common.consumer.ConsumeFromWhere.CONSUME_FROM_FIRST_OFFSET);
    created.setConsumeThreadMin(consumeThreadsMin);
    created.setConsumeThreadMax(consumeThreadsMax);
    created.setConsumeMessageBatchMaxSize(1);
    created.setMaxReconsumeTimes(5);
    if (TRACE_DELIVERY)
      created
          .getDefaultMQPushConsumerImpl()
          .registerFilterMessageHook(
              new FilterMessageHook() {
                @Override
                public String hookName() {
                  return "capacity-decoded-pull";
                }

                @Override
                public void filterMessage(FilterMessageContext context) {
                  var point = new PullPoint(System.currentTimeMillis(), System.nanoTime());
                  for (var message : context.getMsgList()) pullPoints.put(message, point);
                }
              });
    created.registerMessageListener(
        (org.apache.rocketmq.client.consumer.listener.MessageListenerConcurrently)
            (messages, context) ->
                WorkerConnectionScope.call(
                    () -> {
                      long listenerStarted = TRACE_DELIVERY ? System.nanoTime() : 0;
                      started.increment();
                      active.incrementAndGet();
                      try {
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
                            if (TRACE_DELIVERY
                                && envelope != null
                                && envelope.eventId() != null
                                && envelope.eventId().matches("[a-fA-F0-9-]{36}")) {
                              var point = pullPoints.get(message);
                              var queue = context.getMessageQueue();
                              LOG.info(
                                  "CAP_MQ_DELIVERY {} {} {} {} {} {} {} {} {} {}",
                                  envelope.eventId(),
                                  queue.getTopic(),
                                  queue.getBrokerName(),
                                  queue.getQueueId(),
                                  message.getQueueOffset(),
                                  message.getReconsumeTimes(),
                                  point == null ? -1 : point.epochMs(),
                                  point == null ? -1 : point.nanos(),
                                  listenerStarted,
                                  System.nanoTime());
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
                      } finally {
                        active.decrementAndGet();
                        finished.increment();
                      }
                    }));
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

  @Scheduled(scheduler = WorkerSchedulers.DELIVERY, fixedDelay = 2000, initialDelay = 2000)
  public synchronized void sampleCapacity() {
    if (!Boolean.getBoolean("oncall.capacity.stages") || consumer == null) return;
    try {
      var implementation = consumer.getDefaultMQPushConsumerImpl();
      var running = implementation.consumerRunningInfo();
      long now = System.currentTimeMillis();
      LOG.info(
          "CAP_MQ_POOL {} {} {} {} {}",
          now,
          implementation.getConsumeMessageService().getCorePoolSize(),
          active.get(),
          started.sum(),
          finished.sum());
      running
          .getMqTable()
          .forEach(
              (queue, state) ->
                  LOG.info(
                      "CAP_MQ_QUEUE {} {} {} {} {} {}",
                      now,
                      queue.getQueueId(),
                      state.getCommitOffset(),
                      state.getCachedMsgCount(),
                      state.getCachedMsgMinOffset(),
                      state.getCachedMsgMaxOffset()));
    } catch (RuntimeException exception) {
      LOG.warn("容量快照失败：{}", exception.getClass().getSimpleName());
    }
  }

  @Override
  public synchronized void destroy() {
    closed = true;
    if (consumer != null) consumer.shutdown();
    if (producer != null) producer.shutdown();
  }
}
