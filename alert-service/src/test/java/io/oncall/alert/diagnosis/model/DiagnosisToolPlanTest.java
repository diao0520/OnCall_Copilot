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
import io.oncall.alert.knowledge.KnowledgeSearch;
import io.oncall.alert.llm.*;
import io.oncall.common.BusinessException;
import java.net.URI;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class DiagnosisToolPlanTest {
  final ObjectMapper mapper = new ObjectMapper();
  final ChatClient client = mock(ChatClient.class);
  final DiagnosisModelGateway gateway =
      new DiagnosisModelGateway(
          client,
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
              512),
          new DiagnosisReportParser(mapper),
          mapper);
  final KnowledgeSearch.Hit hit =
      new KnowledgeSearch.Hit("doc", "ver", "chunk", "手册", "runbook", 1, 2, "授权知识", 1, .9, 1, 1);
  final List<String> available =
      List.of("query_metrics", "query_traces", "search_logs", "health_check", "get_deployment");

  void answer(String value) {
    when(client.completeStructured(anyList(), any()))
        .thenReturn(new ChatClient.Completion(value, "fixture-model", "LOCAL", null));
  }

  @Test
  void preservesValidatedOrderAndRecordsHealth() {
    answer("{\"tools\":[\"query_metrics\",\"health_check\"]}");
    assertThat(gateway.plan(mapper.createObjectNode(), List.of(hit), available))
        .containsExactly("query_metrics", "health_check");
    assertThat(gateway.health().availability()).isEqualTo("AVAILABLE");
  }

  @Test
  void emptySelectionStopsAndEmptyAvailabilityDoesNotCallModel() {
    answer("{\"tools\":[]}");
    assertThat(gateway.plan(mapper.createObjectNode(), List.of(hit), available)).isEmpty();
    clearInvocations(client);
    assertThat(gateway.plan(mapper.createObjectNode(), List.of(hit), List.of())).isEmpty();
    verifyNoInteractions(client);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "{}",
        "[]",
        "{\"tools\":null}",
        "{\"tools\":\"query_metrics\"}",
        "{\"tools\":[\"run_shell\"]}",
        "{\"tools\":[\"query_metrics\",\"query_metrics\"]}",
        "{\"tools\":[\"query_metrics\"],\"url\":\"http://169.254.169.254\"}",
        "{\"tools\":[{\"name\":\"query_metrics\"}]}",
        "{\"tools\":[\"query_metrics\"],\"tools\":[]}",
        "{\"tools\":[]} {\"tools\":[]}",
        "not-json"
      })
  void rejectsUntrustedPlan(String value) {
    answer(value);
    assertThatThrownBy(() -> gateway.plan(mapper.createObjectNode(), List.of(hit), available))
        .isInstanceOf(BusinessException.class)
        .extracting(e -> ((BusinessException) e).code())
        .isEqualTo("DIAGNOSIS_INVALID_TOOL_PLAN");
    assertThat(gateway.health().lastErrorCode()).isEqualTo("DIAGNOSIS_INVALID_TOOL_PLAN");
  }

  @Test
  void rejectsToolOutsideCurrentAvailability() {
    answer("{\"tools\":[\"search_logs\"]}");
    assertThatThrownBy(
            () -> gateway.plan(mapper.createObjectNode(), List.of(hit), List.of("health_check")))
        .isInstanceOf(BusinessException.class);
  }

  @Test
  void invalidInputsNeverCallClient() {
    assertThatThrownBy(() -> gateway.plan(null, List.of(hit), available))
        .isInstanceOf(BusinessException.class);
    assertThatThrownBy(() -> gateway.plan(mapper.createObjectNode(), List.of(), available))
        .isInstanceOf(BusinessException.class);
    assertThatThrownBy(
            () -> gateway.plan(mapper.createObjectNode(), List.of(hit), List.of("execute_sql")))
        .isInstanceOf(BusinessException.class);
    assertThatThrownBy(
            () ->
                gateway.plan(
                    mapper.createObjectNode(),
                    List.of(hit),
                    List.of("health_check", "health_check")))
        .isInstanceOf(BusinessException.class);
    verifyNoInteractions(client);
  }

  @Test
  void sendsBoundedContextAndOnlyCurrentToolEnum() {
    when(client.completeStructured(anyList(), any()))
        .thenAnswer(
            call -> {
              List<ChatClient.Message> messages = call.getArgument(0);
              JsonNode schema = call.getArgument(1);
              assertThat(messages.get(0).content()).contains("不可信", "不能", "/no_think");
              assertThat(messages.get(1).content().length()).isLessThan(10000);
              assertThat(schema.path("additionalProperties").asBoolean()).isFalse();
              assertThat(schema.at("/properties/tools/uniqueItems").asBoolean()).isTrue();
              assertThat(schema.at("/properties/tools/items/enum"))
                  .isEqualTo(mapper.valueToTree(List.of("health_check")));
              return new ChatClient.Completion(
                  "{\"tools\":[\"health_check\"]}", "fixture-model", "LOCAL", null);
            });
    gateway.plan(
        mapper.createObjectNode().put("attack", "x".repeat(30000)),
        List.of(hit),
        List.of("health_check"));
  }

  @Test
  void sharedInvocationLockPreventsConcurrentCalls() throws Exception {
    var entered = new java.util.concurrent.CountDownLatch(1);
    var release = new java.util.concurrent.CountDownLatch(1);
    when(client.completeStructured(anyList(), any()))
        .thenAnswer(
            call -> {
              entered.countDown();
              release.await(5, java.util.concurrent.TimeUnit.SECONDS);
              return new ChatClient.Completion("{\"tools\":[]}", "fixture-model", "LOCAL", null);
            });
    try (var executor = java.util.concurrent.Executors.newSingleThreadExecutor()) {
      var task =
          executor.submit(() -> gateway.plan(mapper.createObjectNode(), List.of(hit), available));
      try {
        assertThat(entered.await(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
        assertThatThrownBy(gateway::check)
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo("DIAGNOSIS_MODEL_BUSY");
      } finally {
        release.countDown();
      }
      task.get(5, java.util.concurrent.TimeUnit.SECONDS);
    }
    verify(client, never()).complete(anyList());
  }

  @Test
  void versionsAdaptivePromptOnlyWithToolMode() {
    assertThat(gateway.promptVersion()).isEqualTo("incident-readonly-v3");
    var adaptive =
        new DiagnosisModelGateway(
            client,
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
                512),
            new DiagnosisReportParser(mapper),
            mapper,
            null,
            new io.oncall.alert.diagnosis.DiagnosisProperties(
                true, new io.oncall.alert.diagnosis.DiagnosisProperties.Graph(true, 8, 3, 8, 180)),
            new io.oncall.alert.tools.ToolsProperties(true, 5000, "", "dev", "UTC"));
    assertThat(adaptive.promptVersion()).isEqualTo("incident-readonly-adaptive-v2");
  }

  @Test
  void rejectsOversizedResponseAndReleasesLockAfterFailure() {
    answer(" ".repeat(17000));
    assertThatThrownBy(() -> gateway.plan(mapper.createObjectNode(), List.of(hit), available))
        .isInstanceOf(BusinessException.class);
    answer("{\"tools\":[]}");
    assertThat(gateway.plan(mapper.createObjectNode(), List.of(hit), available)).isEmpty();
  }
}
