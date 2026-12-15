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

import io.oncall.alert.platform.Digests;
import io.oncall.common.BusinessException;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/** Character-based Markdown slices with exact source lines; no tokenizer or execution. */
@Component
public class MarkdownChunker {
  private static final int TARGET_CHARACTERS = 1500;
  private static final int MAX_CHARACTERS = 3000;
  private static final int MAX_CHUNKS = 200;
  private static final Pattern HEADING = Pattern.compile("^ {0,3}#{1,6}\\s+(.+?)\\s*#*\\s*$");
  private static final Pattern FENCE = Pattern.compile("^ {0,3}(`{3,}|~{3,})(.*)$");

  public record Chunk(
      int chunkNo,
      String sectionTitle,
      int startLine,
      int endLine,
      String textContent,
      String textSha256) {}

  public List<Chunk> split(String markdown) {
    if (markdown == null || markdown.isBlank()) throw invalid("文档正文不能为空");
    String source = markdown.replace("\r\n", "\n").replace('\r', '\n');
    List<Chunk> chunks = new ArrayList<>();
    StringBuilder current = new StringBuilder();
    String section = "正文";
    char fenceCharacter = 0;
    int fenceLength = 0;
    int startLine = 1, endLine = 1, lineNumber = 1, offset = 0;
    while (offset < source.length()) {
      int next = source.indexOf('\n', offset);
      int lineEnd = next < 0 ? source.length() : next + 1;
      String line = source.substring(offset, lineEnd);
      String plain = line.endsWith("\n") ? line.substring(0, line.length() - 1) : line;
      var heading = HEADING.matcher(plain);
      if (fenceCharacter == 0 && heading.matches()) {
        append(chunks, current, section, startLine, endLine);
        section = heading.group(1).strip();
        if (section.length() > 300) section = section.substring(0, safeEnd(section, 300));
        startLine = lineNumber;
      }
      var fence = FENCE.matcher(plain);
      boolean closing = false;
      if (fence.matches()) {
        String run = fence.group(1);
        boolean uniform = run.chars().allMatch(c -> c == run.charAt(0));
        if (uniform) {
          if (fenceCharacter == 0) {
            fenceCharacter = run.charAt(0);
            fenceLength = run.length();
          } else if (run.charAt(0) == fenceCharacter
              && run.length() >= fenceLength
              && fence.group(2).isBlank()) closing = true;
        }
      }
      int lineOffset = 0;
      while (lineOffset < line.length()) {
        if (current.length() == 0) startLine = lineNumber;
        int available = MAX_CHARACTERS - current.length();
        int amount = Math.min(available, line.length() - lineOffset);
        if (amount > 0
            && lineOffset + amount < line.length()
            && Character.isHighSurrogate(line.charAt(lineOffset + amount - 1))
            && Character.isLowSurrogate(line.charAt(lineOffset + amount))) amount--;
        if (amount == 0) {
          append(chunks, current, section, startLine, endLine);
          continue;
        }
        current.append(line, lineOffset, lineOffset + amount);
        endLine = lineNumber;
        lineOffset += amount;
        if (current.length() >= MAX_CHARACTERS || lineOffset < line.length())
          append(chunks, current, section, startLine, endLine);
      }
      if (closing) fenceCharacter = 0;
      if (fenceCharacter == 0 && plain.isBlank() && current.length() >= TARGET_CHARACTERS)
        append(chunks, current, section, startLine, endLine);
      offset = lineEnd;
      lineNumber++;
    }
    append(chunks, current, section, startLine, endLine);
    return List.copyOf(chunks);
  }

  private int safeEnd(String value, int end) {
    return Character.isHighSurrogate(value.charAt(end - 1))
            && Character.isLowSurrogate(value.charAt(end))
        ? end - 1
        : end;
  }

  private void append(
      List<Chunk> chunks, StringBuilder current, String section, int start, int end) {
    if (current.isEmpty()) return;
    if (chunks.size() >= MAX_CHUNKS) throw invalid("文档切片超过200个，请拆分文档");
    String text = current.toString();
    chunks.add(new Chunk(chunks.size() + 1, section, start, end, text, Digests.sha256(text)));
    current.setLength(0);
  }

  private BusinessException invalid(String message) {
    return new BusinessException(400, "INVALID_MARKDOWN", message);
  }
}
