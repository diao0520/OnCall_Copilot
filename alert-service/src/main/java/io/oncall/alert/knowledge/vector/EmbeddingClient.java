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

public class EmbeddingClient {
  private final VectorProperties properties;
  private final VectorHttp http;

  public EmbeddingClient(VectorProperties properties, ObjectMapper mapper) {
    this.properties = properties;
    this.http = new VectorHttp(mapper, properties);
  }

  public List<List<Float>> embed(List<String> inputs) {
    if (!properties.enabled()) throw new VectorUnavailableException("VECTOR_NOT_CONFIGURED");
    if (inputs == null
        || inputs.isEmpty()
        || inputs.size() > properties.batchSize()
        || inputs.stream().anyMatch(s -> s == null || s.isBlank() || s.length() > 10000))
      throw new IllegalArgumentException("Embedding输入批次或文本不合法");
    var body = new LinkedHashMap<String, Object>();
    body.put("model", properties.embeddingModel());
    body.put("input", List.copyOf(inputs));
    body.put("encoding_format", "float");
    if (properties.embeddingSendDimensions()) body.put("dimensions", properties.dimension());
    var response =
        http.post(
            properties.embeddingEndpoint(),
            body,
            properties.embeddingApiKey(),
            "EMBEDDING_UNAVAILABLE");
    var data = response == null ? null : response.get("data");
    if (data == null || !data.isArray() || data.size() != inputs.size())
      throw new VectorUnavailableException("INVALID_EMBEDDING_RESPONSE");
    List<List<Float>> ordered = new ArrayList<>(Collections.nCopies(inputs.size(), null));
    for (var item : data) {
      var index = item.get("index");
      if (index == null || !index.isIntegralNumber() || !index.canConvertToInt())
        throw new VectorUnavailableException("INVALID_EMBEDDING_RESPONSE");
      int number = index.asInt();
      if (number < 0 || number >= inputs.size() || ordered.get(number) != null)
        throw new VectorUnavailableException("INVALID_EMBEDDING_RESPONSE");
      var values = item.get("embedding");
      if (values == null || !values.isArray() || values.size() != properties.dimension())
        throw new VectorUnavailableException("INVALID_EMBEDDING_RESPONSE");
      List<Float> vector = new ArrayList<>();
      for (var value : values) {
        if (!value.isNumber()
            || !Double.isFinite(value.doubleValue())
            || !Float.isFinite(value.floatValue()))
          throw new VectorUnavailableException("INVALID_EMBEDDING_RESPONSE");
        vector.add(value.floatValue());
      }
      validateVector(vector, properties.dimension());
      ordered.set(number, List.copyOf(vector));
    }
    return List.copyOf(ordered);
  }

  static void validateVector(List<Float> vector, int dimension) {
    if (vector == null || vector.size() != dimension)
      throw new VectorUnavailableException("INVALID_VECTOR_DIMENSION");
    double norm = 0;
    for (Float value : vector) {
      if (value == null || !Float.isFinite(value))
        throw new VectorUnavailableException("INVALID_VECTOR_VALUE");
      norm += (double) value * value;
    }
    if (!Double.isFinite(norm) || norm == 0)
      throw new VectorUnavailableException("INVALID_VECTOR_VALUE");
  }
}
