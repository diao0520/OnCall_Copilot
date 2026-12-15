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
package io.oncall.alert.knowledge;

import java.text.Normalizer;
import java.util.*;
import java.util.regex.Pattern;

/** Request-scoped sparse inverted index over the caller's authorized, published chunks. */
public final class Bm25Index {
  private static final double K1 = 1.2;
  private static final double B = 0.75;
  private static final Pattern TOKENS =
      Pattern.compile(
          "\\p{IsHan}+|[\\p{L}\\p{N}&&[^\\p{IsHan}]]+(?:[._-][\\p{L}\\p{N}&&[^\\p{IsHan}]]+)*");
  private final Map<String, Map<String, Integer>> postings = new HashMap<>();
  private final Map<String, Integer> lengths = new HashMap<>();
  private final double averageLength;

  public record Document(String id, String text) {}

  public record ScoredDocument(String id, double score) {}

  public Bm25Index(List<Document> documents) {
    long total = 0;
    for (Document document : documents) {
      if (lengths.containsKey(document.id()))
        throw new IllegalArgumentException("Duplicate document ID");
      List<String> terms = tokenize(document.text());
      lengths.put(document.id(), terms.size());
      total += terms.size();
      for (String term : terms) {
        postings
            .computeIfAbsent(term, ignored -> new HashMap<>())
            .merge(document.id(), 1, Integer::sum);
      }
    }
    averageLength = lengths.isEmpty() ? 0 : (double) total / lengths.size();
  }

  public List<ScoredDocument> search(String query, int limit) {
    if (limit < 1 || averageLength == 0) return List.of();
    Map<String, Double> scores = new HashMap<>();
    for (String term : new LinkedHashSet<>(tokenize(query))) {
      Map<String, Integer> matches = postings.get(term);
      if (matches == null) continue;
      double idf = Math.log(1 + (lengths.size() - matches.size() + 0.5) / (matches.size() + 0.5));
      matches.forEach(
          (id, frequency) -> {
            double normalization = K1 * (1 - B + B * lengths.get(id) / averageLength);
            scores.merge(id, idf * frequency * (K1 + 1) / (frequency + normalization), Double::sum);
          });
    }
    return scores.entrySet().stream()
        .map(entry -> new ScoredDocument(entry.getKey(), entry.getValue()))
        .sorted(
            Comparator.comparingDouble(ScoredDocument::score)
                .reversed()
                .thenComparing(ScoredDocument::id))
        .limit(limit)
        .toList();
  }

  /**
   * Latin identifiers stay whole; Han unigrams and adjacent bigrams support unsegmented queries.
   */
  public static List<String> tokenize(String text) {
    String normalized = Normalizer.normalize(text, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
    var matcher = TOKENS.matcher(normalized);
    List<String> terms = new ArrayList<>();
    while (matcher.find()) {
      String token = matcher.group();
      if (Character.UnicodeScript.of(token.codePointAt(0)) != Character.UnicodeScript.HAN) {
        terms.add(token);
        continue;
      }
      int[] points = token.codePoints().toArray();
      for (int i = 0; i < points.length; i++) {
        terms.add(new String(points, i, 1));
        if (i + 1 < points.length) terms.add(new String(points, i, 2));
      }
    }
    return List.copyOf(terms);
  }
}
