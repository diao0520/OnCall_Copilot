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

import java.net.URI;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("oncall.vector")
public record VectorProperties(
    @DefaultValue("false") boolean enabled,
    @DefaultValue("http://127.0.0.1:11434/v1/embeddings") URI embeddingEndpoint,
    @DefaultValue("") String embeddingApiKey,
    @DefaultValue("") String embeddingModel,
    @DefaultValue("384") int dimension,
    @DefaultValue("v1") String modelRevision,
    @DefaultValue("http://127.0.0.1:19530") URI milvusEndpoint,
    @DefaultValue("") String milvusToken,
    @DefaultValue("oncall_knowledge_v1") String collection,
    @DefaultValue("10") int timeoutSeconds,
    @DefaultValue("16") int batchSize,
    @DefaultValue("false") boolean embeddingSendDimensions) {
  public VectorProperties {
    if (dimension < 1
        || dimension > 4096
        || timeoutSeconds < 1
        || timeoutSeconds > 15
        || batchSize < 1
        || batchSize > 32) throw new IllegalArgumentException("向量配置的维度、批次或超时不合法");
    if (collection == null
        || !collection.matches("[A-Za-z_][A-Za-z0-9_]{0,99}")
        || modelRevision == null
        || !modelRevision.matches("[A-Za-z0-9._-]{1,100}"))
      throw new IllegalArgumentException("向量集合或模型修订标识不合法");
    if (enabled) {
      validateEndpoint(embeddingEndpoint);
      validateEndpoint(milvusEndpoint);
      if (!embeddingEndpoint.getPath().endsWith("/embeddings")
          || !(milvusEndpoint.getPath().isEmpty() || milvusEndpoint.getPath().equals("/")))
        throw new IllegalArgumentException("向量服务端点路径不合法");
      if (embeddingModel == null || embeddingModel.isBlank() || embeddingModel.length() > 120)
        throw new IllegalArgumentException("启用向量检索时必须指定Embedding模型");
    }
    embeddingApiKey = embeddingApiKey == null ? "" : embeddingApiKey;
    milvusToken = milvusToken == null ? "" : milvusToken;
    if (embeddingApiKey.indexOf('\n') >= 0
        || embeddingApiKey.indexOf('\r') >= 0
        || milvusToken.indexOf('\n') >= 0
        || milvusToken.indexOf('\r') >= 0
        || embeddingApiKey.length() > 1000
        || milvusToken.length() > 1000) throw new IllegalArgumentException("向量凭据格式不合法");
  }

  static void validateEndpoint(URI uri) {
    if (uri == null
        || uri.getHost() == null
        || uri.getUserInfo() != null
        || uri.getFragment() != null
        || uri.getRawQuery() != null) throw new IllegalArgumentException("向量服务地址不合法");
    boolean local =
        uri.getHost().equalsIgnoreCase("localhost")
            || uri.getHost().equals("127.0.0.1")
            || uri.getHost().equals("[::1]")
            || uri.getHost().equals("::1");
    if (!"https".equalsIgnoreCase(uri.getScheme())
        && !("http".equalsIgnoreCase(uri.getScheme()) && local))
      throw new IllegalArgumentException("向量服务仅允许HTTPS或本机HTTP");
  }

  @Override
  public String toString() {
    return "VectorProperties[enabled="
        + enabled
        + ", embeddingApiKey=[REDACTED], milvusToken=[REDACTED], embeddingModel="
        + embeddingModel
        + ", dimension="
        + dimension
        + ", modelRevision="
        + modelRevision
        + ", collection="
        + collection
        + "]";
  }
}
