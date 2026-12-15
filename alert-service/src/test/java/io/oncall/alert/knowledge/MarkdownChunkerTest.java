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

import io.oncall.alert.platform.Digests;
import io.oncall.common.BusinessException;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class MarkdownChunkerTest {
  private final MarkdownChunker chunker = new MarkdownChunker();

  private String joined(java.util.List<MarkdownChunker.Chunk> chunks) {
    return chunks.stream().map(MarkdownChunker.Chunk::textContent).collect(Collectors.joining());
  }

  @Test
  void headingsProduceTraceableSectionsWithoutLosingContent() {
    String text = "# Recovery\nCheck metrics.\n\n## Pool\nInspect HikariPool.\n";
    var chunks = chunker.split(text);
    assertThat(joined(chunks)).isEqualTo(text);
    assertThat(chunks).hasSize(2);
    assertThat(chunks.get(0).sectionTitle()).isEqualTo("Recovery");
    assertThat(chunks.get(0).startLine()).isEqualTo(1);
    assertThat(chunks.get(0).endLine()).isEqualTo(3);
    assertThat(chunks.get(1).sectionTitle()).isEqualTo("Pool");
    assertThat(chunks.get(1).startLine()).isEqualTo(4);
  }

  @Test
  void normalizesWindowsAndLegacyLineEndings() {
    assertThat(joined(chunker.split("# title\r\nbody\rother"))).isEqualTo("# title\nbody\nother");
  }

  @Test
  void codeFenceHeadingsAreLiteralContent() {
    var chunks =
        chunker.split(
            "# Manual\n```sh\n# must not become a section\necho safe\n```\n## Next\nDone");
    assertThat(chunks).hasSize(2);
    assertThat(chunks.get(0).sectionTitle()).isEqualTo("Manual");
    assertThat(chunks.get(1).sectionTitle()).isEqualTo("Next");
  }

  @Test
  void tildeFencesAlsoKeepHeadingLiteral() {
    assertThat(chunker.split("# Manual\n~~~\n# literal\n~~~\n")).hasSize(1);
  }

  @Test
  void splitsOversizedCodeWithoutDroppingAnyLine() {
    String text = "# Code\n```text\n" + "line with code content\n".repeat(400) + "```\n";
    var chunks = chunker.split(text);
    assertThat(joined(chunks)).isEqualTo(text);
    assertThat(chunks)
        .allSatisfy(
            c -> {
              assertThat(c.textContent().length()).isLessThanOrEqualTo(3000);
              assertThat(c.sectionTitle()).isEqualTo("Code");
            });
  }

  @Test
  void longUnicodeLineNeverCutsSurrogatePair() {
    String text = "a".repeat(2999) + "😀".repeat(1600);
    var chunks = chunker.split(text);
    assertThat(joined(chunks)).isEqualTo(text);
    assertThat(chunks)
        .allSatisfy(
            c -> {
              assertThat(c.startLine()).isEqualTo(1);
              assertThat(c.endLine()).isEqualTo(1);
              assertThat(
                      Character.isHighSurrogate(
                          c.textContent().charAt(c.textContent().length() - 1)))
                  .isFalse();
              assertThat(Character.isLowSurrogate(c.textContent().charAt(0))).isFalse();
            });
  }

  @Test
  void blankInputCannotProduceReadyEmptyDocument() {
    for (String s : new String[] {"", " ", "\n\t"})
      assertThatThrownBy(() -> chunker.split(s)).isInstanceOf(BusinessException.class);
    assertThatThrownBy(() -> chunker.split(null)).isInstanceOf(BusinessException.class);
  }

  @Test
  void hashesNumberingAndReturnedListAreStable() {
    var chunks = chunker.split("# First\nalpha\n## Second\nbeta");
    for (int i = 0; i < chunks.size(); i++) {
      assertThat(chunks.get(i).chunkNo()).isEqualTo(i + 1);
      assertThat(chunks.get(i).textSha256()).isEqualTo(Digests.sha256(chunks.get(i).textContent()));
    }
    assertThat(chunker.split("# First\nalpha\n## Second\nbeta")).isEqualTo(chunks);
    assertThatThrownBy(() -> chunks.clear()).isInstanceOf(UnsupportedOperationException.class);
  }

  @Test
  void excessiveChunksFailInsteadOfSilentlyTruncating() {
    assertThatThrownBy(() -> chunker.split("# heading\ntext\n".repeat(201)))
        .isInstanceOf(BusinessException.class);
  }

  @Test
  void preservesHtmlAndCommandsAsUnexecutedText() {
    String text = "# Input\n<script>alert(1)</script>\nDROP TABLE incident;\n$(whoami)";
    assertThat(joined(chunker.split(text))).isEqualTo(text);
  }

  @Test
  void paragraphsCanSplitAtSemanticBlankBoundary() {
    String text = "paragraph\n".repeat(170) + "\n" + "next\n".repeat(20);
    var chunks = chunker.split(text);
    assertThat(chunks.size()).isGreaterThan(1);
    assertThat(joined(chunks)).isEqualTo(text);
  }
}
