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
package io.oncall.alert.knowledge.vector;

import java.net.URI;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("oncall.embedding")
public record EmbeddingProviderProperties(
    @DefaultValue("CUSTOM") Provider provider,
    @DefaultValue("http://127.0.0.1:11434/v1/embeddings") URI localEndpoint,
    @DefaultValue("qwen3-embedding:0.6b") String localModel,
    @DefaultValue("1024") int localDimension,
    @DefaultValue("ollama-qwen3-embedding-0.6b-v1") String localRevision,
    @DefaultValue("oncall_local_qwen3_embedding_v1") String localCollection,
    URI externalEndpoint,
    String externalModel,
    String externalApiKey,
    @DefaultValue("1536") int externalDimension,
    @DefaultValue("external-v1") String externalRevision,
    @DefaultValue("oncall_external_embedding_v1") String externalCollection) {
  public enum Provider {
    CUSTOM,
    LOCAL,
    EXTERNAL
  }

  public VectorProperties resolve(VectorProperties original) {
    return resolve(original, original.enabled());
  }

  public VectorProperties resolve(VectorProperties original, boolean enabled) {
    if (provider == null) throw new IllegalArgumentException("请选择Embedding提供方");
    if (provider == Provider.CUSTOM) return original;
    boolean local = provider == Provider.LOCAL;
    URI endpoint = local ? localEndpoint : externalEndpoint;
    if (enabled) {
      if (endpoint == null) throw new IllegalArgumentException("所选Embedding提供方尚未配置地址");
      VectorProperties.validateEndpoint(endpoint);
      if (local
          && !java.util.Set.of("127.0.0.1", "localhost", "::1", "[::1]")
              .contains(endpoint.getHost().toLowerCase(java.util.Locale.ROOT)))
        throw new IllegalArgumentException("本地Embedding只能连接本机地址");
      if (!local && !"https".equalsIgnoreCase(endpoint.getScheme()))
        throw new IllegalArgumentException("外部Embedding必须使用HTTPS");
    }
    return new VectorProperties(
        enabled,
        endpoint,
        local ? "" : externalApiKey,
        local ? localModel : externalModel,
        local ? localDimension : externalDimension,
        local ? localRevision : externalRevision,
        original.milvusEndpoint(),
        original.milvusToken(),
        local ? localCollection : externalCollection,
        original.timeoutSeconds(),
        original.batchSize(),
        original.embeddingSendDimensions());
  }

  @Override
  public String toString() {
    return "EmbeddingProviderProperties[provider=" + provider + ", externalApiKey=[REDACTED]]";
  }
}
