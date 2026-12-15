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
package io.oncall.alert.llm;

import static org.assertj.core.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.oncall.alert.knowledge.vector.*;
import java.net.URI;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

@EnabledIfEnvironmentVariable(named = "ONCALL_REAL_MODEL_TEST", matches = "true")
class LocalModelsRealTest {
  @Test
  void actualLocalEmbeddingReturnsExpectedDimension() {
    var properties =
        new VectorProperties(
            true,
            URI.create("http://127.0.0.1:11434/v1/embeddings"),
            "",
            "qwen3-embedding:0.6b",
            1024,
            "ollama-qwen3-embedding-0.6b-v1",
            URI.create("http://127.0.0.1:19530"),
            "",
            "oncall_local_qwen3_embedding_v1",
            15,
            1,
            false);
    var result =
        new EmbeddingClient(properties, new ObjectMapper()).embed(List.of("数据库连接池耗尽，检查慢事务和连接泄漏。"));
    assertThat(result).hasSize(1);
    assertThat(result.getFirst()).hasSize(1024);
    assertThat(result.getFirst()).allMatch(Float::isFinite);
    assertThat(result.getFirst()).anyMatch(value -> value != 0f);
  }

  @Test
  void actualLocalChatReturnsTextWithoutExternalFallback() {
    var properties =
        new LlmProperties(
            true,
            LlmProperties.Provider.LOCAL,
            URI.create("http://127.0.0.1:11434/v1/chat/completions"),
            "qwen3:1.7b",
            "",
            null,
            "",
            "",
            120,
            512);
    var result =
        new ChatClient(properties, new ObjectMapper())
            .complete(List.of(new ChatClient.Message("user", "请只回复：本地模型连接成功。 /no_think")));
    assertThat(result.content()).isNotBlank();
    assertThat(result.provider()).isEqualTo("LOCAL");
  }
}
