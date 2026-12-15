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

import static org.assertj.core.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;

class Bm25IndexTest {
  private Bm25Index.Document doc(String id, String text) {
    return new Bm25Index.Document(id, text);
  }

  @Test
  void computesStandardBm25ScoreAndUsesTermFrequency() {
    var index = new Bm25Index(List.of(doc("a", "pool pool"), doc("b", "pool other")));
    var hits = index.search("pool", 10);
    double idf = Math.log(1 + 0.5 / 2.5);
    assertThat(hits.getFirst().id()).isEqualTo("a");
    assertThat(hits.getFirst().score()).isCloseTo(idf * 2 * 2.2 / 3.2, within(1e-12));
    assertThat(hits.get(1).score()).isCloseTo(idf, within(1e-12));
    assertThat(index.search("pool pool", 10)).isEqualTo(hits);
  }

  @Test
  void normalizesLengthAndRewardsRareTerms() {
    var index =
        new Bm25Index(
            List.of(doc("a", "pool"), doc("b", "pool noise noise noise"), doc("c", "rare")));
    assertThat(index.search("pool", 10).getFirst().id()).isEqualTo("a");
    assertThat(index.search("pool rare", 10).getFirst().id()).isEqualTo("c");
  }

  @Test
  void tokenizesChineseIdentifiersAndUnicodeWithoutSqlWildcardSemantics() {
    var index =
        new Bm25Index(
            List.of(doc("a", "连接池耗尽，检查 HikariPool 和 order-service。"), doc("b", "磁盘空间不足")));
    assertThat(index.search("连接池", 5))
        .extracting(Bm25Index.ScoredDocument::id)
        .containsExactly("a");
    assertThat(index.search("ＨＩＫＡＲＩＰＯＯＬ", 5)).hasSize(1);
    assertThat(index.search("order-service", 5)).hasSize(1);
    assertThat(index.search("% _ !", 5)).isEmpty();
    assertThat(Bm25Index.tokenize("𠀀池")).contains("𠀀", "𠀀池", "池");
    assertThat(Bm25Index.tokenize("HikariPool连接池")).contains("hikaripool", "连接", "接池");
  }

  @Test
  void handlesEmptyInputsAndDeterministicTies() {
    assertThat(new Bm25Index(List.of()).search("pool", 5)).isEmpty();
    assertThat(new Bm25Index(List.of(doc("a", ""))).search("pool", 5)).isEmpty();
    var index = new Bm25Index(List.of(doc("b", "pool"), doc("a", "pool")));
    assertThat(index.search("pool", 1))
        .extracting(Bm25Index.ScoredDocument::id)
        .containsExactly("a");
    assertThat(index.search("absent", 5)).isEmpty();
    assertThat(index.search("pool", 0)).isEmpty();
    assertThatThrownBy(() -> new Bm25Index(List.of(doc("a", "x"), doc("a", "y"))))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
