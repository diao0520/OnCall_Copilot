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

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.*;
import org.springframework.boot.context.properties.source.*;
import org.springframework.context.annotation.*;
import org.springframework.core.env.Environment;

@Configuration
@EnableConfigurationProperties(EmbeddingProviderProperties.class)
public class VectorConfiguration {
  @Bean
  VectorProperties vectorProperties(Environment environment, EmbeddingProviderProperties provider) {
    if (provider.provider() == EmbeddingProviderProperties.Provider.CUSTOM)
      return Binder.get(environment)
          .bind("oncall.vector", Bindable.of(VectorProperties.class))
          .orElseThrow(() -> new IllegalArgumentException("缺少向量配置"));
    // Read transport settings without validating the unused legacy model profile.
    List<ConfigurationPropertySource> sources = new ArrayList<>();
    sources.add(new MapConfigurationPropertySource(Map.of("oncall.vector.enabled", "false")));
    ConfigurationPropertySources.get(environment).forEach(sources::add);
    VectorProperties base =
        new Binder(sources, new PropertySourcesPlaceholdersResolver(environment))
            .bind("oncall.vector", Bindable.of(VectorProperties.class))
            .orElseThrow(() -> new IllegalArgumentException("缺少向量配置"));
    return provider.resolve(
        base, environment.getProperty("oncall.vector.enabled", Boolean.class, false));
  }

  @Bean
  EmbeddingClient embeddingClient(VectorProperties properties, ObjectMapper mapper) {
    return new EmbeddingClient(properties, mapper);
  }

  @Bean
  MilvusVectorStore milvusVectorStore(VectorProperties properties, ObjectMapper mapper) {
    return new MilvusVectorStore(properties, mapper);
  }
}
