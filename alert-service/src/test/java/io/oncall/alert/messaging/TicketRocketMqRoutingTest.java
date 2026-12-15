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

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.oncall.alert.platform.TraceContext;
import java.time.Instant;
import java.util.List;
import org.apache.rocketmq.client.producer.DefaultMQProducer;
import org.apache.rocketmq.client.producer.SendResult;
import org.apache.rocketmq.client.producer.SendStatus;
import org.apache.rocketmq.common.message.Message;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

class TicketRocketMqRoutingTest {
  private final MessagingProperties properties =
      new MessagingProperties(
          "rocketmq",
          "127.0.0.1:19876",
          "alerts",
          "alert-consumers",
          "producer",
          false,
          3000,
          30,
          5,
          10);
  private final ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();

  @Test
  void routesTicketMessagesSeparatelyAndRequiresBrokerConfirmation() throws Exception {
    var transport = new RocketMqTransport(properties, null, mapper, "tickets");
    var producer = mock(DefaultMQProducer.class);
    ReflectionTestUtils.setField(transport, "producer", producer);
    var ok = new SendResult();
    ok.setSendStatus(SendStatus.SEND_OK);
    var refused = new SendResult();
    refused.setSendStatus(SendStatus.FLUSH_DISK_TIMEOUT);
    when(producer.send(any(Message.class), eq(3000L)))
        .thenAnswer(
            call -> {
              assertThat(TraceContext.currentId()).isEqualTo("request-alert-1");
              return ok;
            })
        .thenReturn(ok, refused);

    Instant now = Instant.parse("2026-11-30T00:00:00Z");
    var alert =
        new MessageEnvelope(
            "a", "ALERT_RECEIVED", 1, "ALERT", "alert", 1, now, "test", "request-alert-1");
    var ticket = new TicketEvent("t", "TICKET_UPDATED", 1, "incident", "work", now);
    transport.publish(alert);
    assertThat(TraceContext.currentId()).isNull();
    transport.publishTicket(ticket);
    assertThatThrownBy(() -> transport.publishTicket(ticket))
        .isInstanceOf(IllegalStateException.class);

    var messages = ArgumentCaptor.forClass(Message.class);
    verify(producer, times(3)).send(messages.capture(), eq(3000L));
    List<Message> sent = messages.getAllValues();
    assertThat(sent.get(0).getTopic()).isEqualTo("alerts");
    assertThat(sent.get(0).getTags()).isEqualTo("ALERT_RECEIVED");
    assertThat(mapper.readValue(sent.get(0).getBody(), MessageEnvelope.class)).isEqualTo(alert);
    assertThat(sent.get(1).getTopic()).isEqualTo("tickets");
    assertThat(sent.get(1).getTags()).isEqualTo("TICKET_UPDATED");
    assertThat(sent.get(1).getKeys()).isEqualTo("t");
    assertThat(mapper.readValue(sent.get(1).getBody(), TicketEvent.class)).isEqualTo(ticket);
    assertThat(sent.get(2).getBody()).isEqualTo(sent.get(1).getBody());
  }

  @Test
  void rejectsTheAlertTopicForTicketEvents() {
    assertThatThrownBy(() -> new RocketMqTransport(properties, null, mapper, "alerts"))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
