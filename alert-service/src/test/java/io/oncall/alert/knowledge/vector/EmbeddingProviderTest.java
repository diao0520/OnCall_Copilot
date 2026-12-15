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
package io.oncall.alert.knowledge.vector;

import static org.assertj.core.api.Assertions.*;

import java.net.URI;
import org.junit.jupiter.api.Test;

class EmbeddingProviderTest {
  VectorProperties original() {
    return new VectorProperties(
        true,
        URI.create("http://127.0.0.1:11434/v1/embeddings"),
        "legacy-key",
        "old",
        384,
        "old-v1",
        URI.create("http://127.0.0.1:19530"),
        "milvus-key",
        "old_collection",
        10,
        16,
        false);
  }

  EmbeddingProviderProperties settings(
      EmbeddingProviderProperties.Provider provider, URI local, URI external) {
    return new EmbeddingProviderProperties(
        provider,
        local,
        "qwen3-embedding:0.6b",
        1024,
        "local-v1",
        "local_collection",
        external,
        "cloud-embedding",
        "external-secret",
        1536,
        "external-v1",
        "external_collection");
  }

  @Test
  void localAndExternalHaveDistinctProfilesWithoutFallback() {
    var selected =
        settings(
                EmbeddingProviderProperties.Provider.LOCAL,
                URI.create("http://127.0.0.1:11434/v1/embeddings"),
                URI.create("https://provider.example/v1/embeddings"))
            .resolve(original());
    assertThat(selected.embeddingModel()).isEqualTo("qwen3-embedding:0.6b");
    assertThat(selected.dimension()).isEqualTo(1024);
    assertThat(selected.embeddingApiKey()).isEmpty();
    assertThat(selected.collection()).isEqualTo("local_collection");
    assertThat(selected.milvusToken()).isEqualTo("milvus-key");
    var cloud =
        settings(
                EmbeddingProviderProperties.Provider.EXTERNAL,
                null,
                URI.create("https://provider.example/v1/embeddings"))
            .resolve(original());
    assertThat(cloud.embeddingModel()).isEqualTo("cloud-embedding");
    assertThat(cloud.dimension()).isEqualTo(1536);
    assertThat(cloud.collection()).isEqualTo("external_collection");
    assertThat(cloud.embeddingApiKey()).isEqualTo("external-secret");
  }

  @Test
  void externalMustBeHttpsAndLocalMustBeLoopback() {
    assertThatThrownBy(
            () ->
                settings(
                        EmbeddingProviderProperties.Provider.EXTERNAL,
                        null,
                        URI.create("http://provider.example/v1/embeddings"))
                    .resolve(original()))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(
            () ->
                settings(
                        EmbeddingProviderProperties.Provider.LOCAL,
                        URI.create("https://provider.example/v1/embeddings"),
                        null)
                    .resolve(original()))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void customPreservesExistingContractAndSecretsAreRedacted() {
    var p = settings(EmbeddingProviderProperties.Provider.CUSTOM, null, null);
    var source = original();
    assertThat(p.resolve(source)).isSameAs(source);
    assertThat(p.toString()).doesNotContain("external-secret").contains("REDACTED");
  }

  @Test
  void disabledAllowsLaterExternalConfigurationWithoutNetwork() {
    var off =
        new VectorProperties(
            false,
            null,
            "",
            "",
            384,
            "v1",
            URI.create("http://127.0.0.1:19530"),
            "",
            "off",
            10,
            16,
            false);
    assertThat(
            settings(EmbeddingProviderProperties.Provider.EXTERNAL, null, null)
                .resolve(off)
                .enabled())
        .isFalse();
  }

  @Test
  void localSpringBindingDoesNotRequireUnusedLegacyModelConfiguration() {
    new org.springframework.boot.test.context.runner.ApplicationContextRunner()
        .withUserConfiguration(VectorConfiguration.class)
        .withBean(
            com.fasterxml.jackson.databind.ObjectMapper.class,
            com.fasterxml.jackson.databind.ObjectMapper::new)
        .withPropertyValues(
            "oncall.vector.enabled=true",
            "oncall.embedding.provider=LOCAL",
            "oncall.vector.embedding-model=",
            "oncall.embedding.local-model=qwen3-embedding:0.6b",
            "oncall.embedding.local-dimension=1024")
        .run(
            context -> {
              assertThat(context).hasNotFailed();
              assertThat(context.getBean(VectorProperties.class).dimension()).isEqualTo(1024);
              assertThat(context.getBean(VectorProperties.class).enabled()).isTrue();
            });
  }

  @Test
  void externalSpringBindingSelectsOnlyExplicitExternalProfile() {
    new org.springframework.boot.test.context.runner.ApplicationContextRunner()
        .withUserConfiguration(VectorConfiguration.class)
        .withBean(
            com.fasterxml.jackson.databind.ObjectMapper.class,
            com.fasterxml.jackson.databind.ObjectMapper::new)
        .withPropertyValues(
            "oncall.vector.enabled=true",
            "oncall.embedding.provider=EXTERNAL",
            "oncall.embedding.external-endpoint=https://provider.example/v1/embeddings",
            "oncall.embedding.external-model=external-model",
            "oncall.embedding.external-dimension=1536",
            "oncall.embedding.external-api-key=fixture-secret")
        .run(
            context -> {
              assertThat(context).hasNotFailed();
              assertThat(context.getBean(VectorProperties.class).embeddingModel())
                  .isEqualTo("external-model");
              assertThat(context.getBean(VectorProperties.class).dimension()).isEqualTo(1536);
            });
  }
}
