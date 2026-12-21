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
