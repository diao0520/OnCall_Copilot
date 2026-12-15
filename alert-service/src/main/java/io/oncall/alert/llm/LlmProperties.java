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

import java.net.URI;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("oncall.llm")
public record LlmProperties(
    @DefaultValue("false") boolean enabled,
    @DefaultValue("LOCAL") Provider provider,
    @DefaultValue("http://127.0.0.1:11434/v1/chat/completions") URI localEndpoint,
    @DefaultValue("") String localModel,
    @DefaultValue("") String localApiKey,
    URI externalEndpoint,
    @DefaultValue("") String externalModel,
    @DefaultValue("") String externalApiKey,
    @DefaultValue("60") int timeoutSeconds,
    @DefaultValue("512") int maxOutputTokens) {
  public enum Provider {
    LOCAL,
    EXTERNAL
  }

  public LlmProperties {
    if (provider == null
        || timeoutSeconds < 5
        || timeoutSeconds > 120
        || maxOutputTokens < 64
        || maxOutputTokens > 4096) throw new IllegalArgumentException("LLM提供方、超时或输出上限配置不合法");
    localApiKey = key(localApiKey);
    externalApiKey = key(externalApiKey);
    localModel = localModel == null ? "" : localModel;
    externalModel = externalModel == null ? "" : externalModel;
    if (enabled) {
      URI selected = provider == Provider.LOCAL ? localEndpoint : externalEndpoint;
      validate(selected, provider);
      String model = provider == Provider.LOCAL ? localModel : externalModel;
      if (model.isBlank()
          || model.length() > 120
          || model.chars().anyMatch(Character::isISOControl))
        throw new IllegalArgumentException("启用LLM时必须配置合法的选定模型");
    }
  }

  private static String key(String value) {
    String result = value == null ? "" : value;
    if (result.length() > 1000 || result.chars().anyMatch(Character::isISOControl))
      throw new IllegalArgumentException("LLM凭据格式不合法");
    return result;
  }

  private static void validate(URI uri, Provider provider) {
    if (uri == null
        || uri.getHost() == null
        || uri.getUserInfo() != null
        || uri.getRawQuery() != null
        || uri.getFragment() != null
        || !uri.getPath().endsWith("/chat/completions"))
      throw new IllegalArgumentException("LLM端点格式不合法");
    boolean loopback =
        uri.getHost().equalsIgnoreCase("localhost")
            || uri.getHost().equals("127.0.0.1")
            || uri.getHost().equals("[::1]")
            || uri.getHost().equals("::1");
    if (provider == Provider.LOCAL
        && (!loopback
            || !(uri.getScheme().equalsIgnoreCase("http")
                || uri.getScheme().equalsIgnoreCase("https"))))
      throw new IllegalArgumentException("本地LLM仅允许本机HTTP或HTTPS");
    if (provider == Provider.EXTERNAL && !uri.getScheme().equalsIgnoreCase("https"))
      throw new IllegalArgumentException("外部LLM必须使用HTTPS");
  }

  public URI endpoint() {
    return provider == Provider.LOCAL ? localEndpoint : externalEndpoint;
  }

  public String model() {
    return provider == Provider.LOCAL ? localModel : externalModel;
  }

  public String apiKey() {
    return provider == Provider.LOCAL ? localApiKey : externalApiKey;
  }

  @Override
  public String toString() {
    return "LlmProperties[enabled="
        + enabled
        + ", provider="
        + provider
        + ", localApiKey=[REDACTED], externalApiKey=[REDACTED], endpoints=[REDACTED], timeoutSeconds="
        + timeoutSeconds
        + ", maxOutputTokens="
        + maxOutputTokens
        + "]";
  }
}
