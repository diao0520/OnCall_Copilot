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
package io.oncall.alert.diagnosis.model;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.*;
import io.oncall.alert.analytics.api.CostLedger;
import io.oncall.alert.knowledge.KnowledgeSearch;
import io.oncall.alert.llm.*;
import io.oncall.common.BusinessException;
import java.math.BigDecimal;
import java.net.URI;
import java.util.*;
import org.junit.jupiter.api.Test;

class DiagnosisModelGatewayTest {
  final ObjectMapper mapper = new ObjectMapper();
  final ChatClient client = mock(ChatClient.class);
  final DiagnosisReportParser parser = mock(DiagnosisReportParser.class);
  final LlmProperties properties =
      new LlmProperties(
          true,
          LlmProperties.Provider.LOCAL,
          URI.create("http://127.0.0.1:11434/v1/chat/completions"),
          "fixture-model",
          "",
          null,
          "",
          "",
          60,
          512);
  final DiagnosisModelGateway gateway =
      new DiagnosisModelGateway(client, properties, parser, mapper);
  final KnowledgeSearch.Hit hit =
      new KnowledgeSearch.Hit("doc", "ver", "chunk", "手册", "正文", 1, 2, "授权知识", 1, .9, 1, 1);

  @Test
  void noEvidenceNeverCallsModel() {
    assertThatThrownBy(() -> gateway.generate(mapper.createObjectNode(), List.of()))
        .isInstanceOf(BusinessException.class);
    verifyNoInteractions(client);
    assertThat(gateway.health().availability()).isEqualTo("UNKNOWN");
  }

  @Test
  void validReportRecordsHealthAndVersion() {
    when(parser.incidentSchema(anyList(), anyList()))
        .thenAnswer(
            call ->
                new DiagnosisReportParser(mapper)
                    .incidentSchema(call.getArgument(0), call.getArgument(1)));
    when(client.completeStructured(anyList(), any()))
        .thenReturn(new ChatClient.Completion("{}", "fixture-model", "LOCAL", null));
    when(parser.parseIncident("{}", List.of(hit), List.of()))
        .thenReturn(mapper.createObjectNode().put("summary", "待验证"));
    assertThat(gateway.generate(mapper.createObjectNode(), List.of(hit)).path("summary").asText())
        .isEqualTo("待验证");
    assertThat(gateway.health().availability()).isEqualTo("AVAILABLE");
    assertThat(gateway.health().lastLatencyMs()).isGreaterThanOrEqualTo(0);
    assertThat(gateway.promptVersion()).isEqualTo("incident-readonly-v3");
    assertThat(gateway.model()).isEqualTo("fixture-model");
    assertThat(gateway.provider()).isEqualTo("LOCAL");
  }

  @Test
  void tracksSessionUsageEvenWhenTheStructuredReportIsRejected() {
    var ledger = mock(CostLedger.class);
    var measured = new DiagnosisModelGateway(client, properties, parser, mapper, ledger);
    var receipt = new ChatClient.CostReceipt(new BigDecimal("0.125"), "USD");
    when(client.completeStructured(anyList(), any()))
        .thenReturn(
            new ChatClient.Completion(
                "{}", "fixture-model", "LOCAL", new ChatClient.Usage(12L, 5L, receipt)));
    when(parser.parseIncident(anyString(), anyList(), anyList()))
        .thenThrow(new BusinessException(503, "INVALID_DIAGNOSIS_REPORT", "safe"));
    assertThatThrownBy(
            () ->
                ModelUsageSession.run(
                    "session-fixture",
                    () -> measured.generate(mapper.createObjectNode(), List.of(hit))))
        .isInstanceOf(BusinessException.class);
    verify(ledger)
        .record(
            "session-fixture",
            "fixture-model",
            "LOCAL",
            12L,
            5L,
            receipt.amount(),
            receipt.currency());
    assertThat(ModelUsageSession.current()).isNull();
  }

  @Test
  void malformedModelReportIsFailureWithSafeCode() {
    when(parser.incidentSchema(anyList(), anyList()))
        .thenAnswer(
            call ->
                new DiagnosisReportParser(mapper)
                    .incidentSchema(call.getArgument(0), call.getArgument(1)));
    when(client.completeStructured(anyList(), any()))
        .thenReturn(new ChatClient.Completion("{}", "fixture-model", "LOCAL", null));
    when(parser.parseIncident(anyString(), anyList(), anyList()))
        .thenThrow(new BusinessException(503, "INVALID_DIAGNOSIS_REPORT", "safe"));
    assertThatThrownBy(() -> gateway.generate(mapper.createObjectNode(), List.of(hit)))
        .isInstanceOf(BusinessException.class);
    assertThat(gateway.health().lastErrorCode()).isEqualTo("INVALID_DIAGNOSIS_REPORT");
  }

  @Test
  void healthCheckHasNoAutomaticFallbackAndRecordsFailure() {
    when(client.complete(anyList()))
        .thenThrow(new BusinessException(503, "LLM_UNAVAILABLE", "safe"));
    var result = gateway.check();
    assertThat(result.availability()).isEqualTo("UNAVAILABLE");
    assertThat(result.lastErrorCode()).isEqualTo("LLM_UNAVAILABLE");
    verify(client).complete(anyList());
    doReturn(new ChatClient.Completion("ok", "fixture-model", "LOCAL", null))
        .when(client)
        .complete(anyList());
    assertThat(gateway.check().availability()).isEqualTo("AVAILABLE");
  }

  @Test
  void concurrentHealthProbeCannotStartAnotherModelRequest() throws Exception {
    var entered = new java.util.concurrent.CountDownLatch(1);
    var release = new java.util.concurrent.CountDownLatch(1);
    when(parser.incidentSchema(anyList(), anyList()))
        .thenAnswer(
            call ->
                new DiagnosisReportParser(mapper)
                    .incidentSchema(call.getArgument(0), call.getArgument(1)));
    when(parser.parseIncident(anyString(), anyList(), anyList()))
        .thenReturn(mapper.createObjectNode());
    when(client.completeStructured(anyList(), any()))
        .thenAnswer(
            call -> {
              entered.countDown();
              release.await(5, java.util.concurrent.TimeUnit.SECONDS);
              return new ChatClient.Completion("{}", "fixture-model", "LOCAL", null);
            });
    try (var executor = java.util.concurrent.Executors.newSingleThreadExecutor()) {
      var task = executor.submit(() -> gateway.generate(mapper.createObjectNode(), List.of(hit)));
      try {
        assertThat(entered.await(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
        assertThatThrownBy(gateway::check)
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo("DIAGNOSIS_MODEL_BUSY");
        verify(client, never()).complete(anyList());
      } finally {
        release.countDown();
      }
      task.get(5, java.util.concurrent.TimeUnit.SECONDS);
    }
  }

  @Test
  void largePromptInputIsBoundedAndInstructionsSeparateFromEvidence() {
    when(parser.incidentSchema(anyList(), anyList()))
        .thenAnswer(
            call ->
                new DiagnosisReportParser(mapper)
                    .incidentSchema(call.getArgument(0), call.getArgument(1)));
    when(client.completeStructured(anyList(), any()))
        .thenAnswer(
            invocation -> {
              List<ChatClient.Message> messages = invocation.getArgument(0);
              assertThat(messages.get(0).content()).contains("不可信数据", "/no_think");
              assertThat(messages.get(1).content().length()).isLessThan(10000);
              return new ChatClient.Completion("{}", "fixture-model", "LOCAL", null);
            });
    when(parser.parseIncident(anyString(), anyList(), anyList()))
        .thenReturn(mapper.createObjectNode());
    gateway.generate(mapper.createObjectNode().put("untrusted", "x".repeat(30000)), List.of(hit));
  }

  @Test
  void generationUsesBoundedRealReferenceSchemaAndExplicitStepTemplate() {
    when(parser.incidentSchema(anyList(), anyList()))
        .thenAnswer(
            call ->
                new DiagnosisReportParser(mapper)
                    .incidentSchema(call.getArgument(0), call.getArgument(1)));
    when(client.completeStructured(anyList(), any()))
        .thenAnswer(
            call -> {
              List<ChatClient.Message> messages = call.getArgument(0);
              JsonNode schema = call.getArgument(1);
              assertThat(schema.at("/properties/possibleCauses/maxItems").asInt()).isEqualTo(1);
              assertThat(schema.at("/properties/troubleshootingSteps/minItems").asInt())
                  .isEqualTo(1);
              assertThat(schema.at("/properties/troubleshootingSteps/maxItems").asInt())
                  .isEqualTo(2);
              assertThat(schema.at("/properties/metricClaims/maxItems").asInt()).isZero();
              assertThat(
                      schema.at(
                          "/properties/possibleCauses/items/properties/evidenceIds/items/enum"))
                  .containsExactly(mapper.getNodeFactory().textNode("chunk"));
              assertThat(messages.get(0).content())
                  .contains("metricClaims", "knowledgeCitations", "queryStartAt", "queryEndAt");
              return new ChatClient.Completion("{}", "fixture-model", "LOCAL", null);
            });
    when(parser.parseIncident(anyString(), anyList(), anyList()))
        .thenReturn(mapper.createObjectNode());
    gateway.generate(mapper.createObjectNode(), List.of(hit));
    verify(client, times(1)).completeStructured(anyList(), any());
  }

  @Test
  void invalidReportDoesNotTriggerHiddenModelRetry() {
    when(parser.incidentSchema(anyList(), anyList()))
        .thenAnswer(
            call ->
                new DiagnosisReportParser(mapper)
                    .incidentSchema(call.getArgument(0), call.getArgument(1)));
    when(client.completeStructured(anyList(), any()))
        .thenReturn(new ChatClient.Completion("{}", "fixture-model", "LOCAL", null));
    when(parser.parseIncident(anyString(), anyList(), anyList()))
        .thenThrow(new BusinessException(503, "DIAGNOSIS_REPORT_REFERENCE_UNKNOWN", "safe"));
    assertThatThrownBy(() -> gateway.generate(mapper.createObjectNode(), List.of(hit)))
        .isInstanceOf(BusinessException.class);
    assertThat(gateway.health().lastErrorCode()).isEqualTo("DIAGNOSIS_REPORT_REFERENCE_UNKNOWN");
    verify(client, times(1)).completeStructured(anyList(), any());
    verify(client, never()).complete(anyList());
  }
}
