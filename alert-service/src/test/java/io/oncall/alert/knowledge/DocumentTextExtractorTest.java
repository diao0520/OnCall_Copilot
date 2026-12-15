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

import io.oncall.common.BusinessException;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.zip.*;
import org.apache.pdfbox.pdmodel.*;
import org.apache.pdfbox.pdmodel.encryption.*;
import org.apache.pdfbox.pdmodel.font.*;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

class DocumentTextExtractorTest {
  final DocumentTextExtractor extractor = new DocumentTextExtractor();

  static KnowledgeModels.Upload metadata() {
    return new KnowledgeModels.Upload(
        "恢复流程",
        "RUNBOOK",
        "order-service",
        "dev",
        null,
        null,
        null,
        null,
        null,
        "SCOPE",
        "",
        "ignored.md",
        null);
  }

  String extract(String filename, byte[] bytes) {
    return extractor
        .extract(
            new MockMultipartFile("file", filename, "application/octet-stream", bytes), metadata())
        .content();
  }

  static byte[] docx(String xml) throws IOException {
    var bytes = new ByteArrayOutputStream();
    try (var zip = new ZipOutputStream(bytes)) {
      zip.putNextEntry(new ZipEntry("[Content_Types].xml"));
      zip.write("<Types/>".getBytes(StandardCharsets.UTF_8));
      zip.closeEntry();
      zip.putNextEntry(new ZipEntry("word/document.xml"));
      zip.write(xml.getBytes(StandardCharsets.UTF_8));
      zip.closeEntry();
    }
    return bytes.toByteArray();
  }

  static byte[] pdf(boolean text, boolean encrypted) throws IOException {
    try (var doc = new PDDocument()) {
      var page = new PDPage();
      doc.addPage(page);
      if (text)
        try (var stream = new PDPageContentStream(doc, page)) {
          stream.beginText();
          stream.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
          stream.newLineAtOffset(30, 700);
          stream.showText("HikariPool recovery: inspect connection timeout");
          stream.endText();
        }
      if (encrypted)
        doc.protect(
            new StandardProtectionPolicy("owner-secret", "user-secret", new AccessPermission()));
      var bytes = new ByteArrayOutputStream();
      doc.save(bytes);
      return bytes.toByteArray();
    }
  }

  @Test
  void extractsUtf8AndNormalizesNewlines() {
    assertThat(extract("值班.TXT", "\uFEFF连接池\r\n检查超时".getBytes(StandardCharsets.UTF_8)))
        .isEqualTo("连接池\n检查超时");
    assertThatThrownBy(() -> extract("invalid.txt", new byte[] {(byte) 0xc3, 0x28}))
        .isInstanceOf(BusinessException.class)
        .extracting("code")
        .isEqualTo("DOCUMENT_PARSE_FAILED");
  }

  @Test
  void extractsPdfAndRejectsEncryptedOrScannedPdf() throws Exception {
    assertThat(extract("runbook.pdf", pdf(true, false))).contains("HikariPool recovery");
    assertThatThrownBy(() -> extract("locked.pdf", pdf(true, true)))
        .isInstanceOf(BusinessException.class)
        .extracting("code")
        .isEqualTo("ENCRYPTED_DOCUMENT");
    assertThatThrownBy(() -> extract("scan.pdf", pdf(false, false)))
        .isInstanceOf(BusinessException.class)
        .extracting("code")
        .isEqualTo("DOCUMENT_TEXT_EMPTY");
  }

  @Test
  void extractsDocxParagraphsAndTableCellsInOrder() throws Exception {
    String xml =
        "<w:document xmlns:w='http://schemas.openxmlformats.org/wordprocessingml/2006/main'><w:body>"
            + "<w:p><w:r><w:t>连接池</w:t><w:tab/><w:t>检查</w:t></w:r></w:p>"
            + "<w:tbl><w:tr><w:tc><w:p><w:r><w:t>超时</w:t></w:r></w:p></w:tc></w:tr></w:tbl>"
            + "</w:body></w:document>";
    assertThat(extract("runbook.docx", docx(xml))).contains("连接池\t检查\n", "超时");
  }

  @Test
  void rejectsXmlEntitiesCorruptFilesAndArchiveExpansion() throws Exception {
    assertThatThrownBy(
            () ->
                extract(
                    "bad.docx",
                    docx("<!DOCTYPE x [<!ENTITY e SYSTEM 'file:///not-readable'>]><x>&e;</x>")))
        .isInstanceOf(BusinessException.class)
        .extracting("code")
        .isEqualTo("DOCUMENT_PARSE_FAILED");
    for (String filename : new String[] {"bad.pdf", "bad.docx"})
      assertThatThrownBy(() -> extract(filename, "not a document".getBytes(StandardCharsets.UTF_8)))
          .isInstanceOf(BusinessException.class)
          .extracting("code")
          .isEqualTo("DOCUMENT_PARSE_FAILED");
    assertThatThrownBy(() -> extract("bomb.docx", docx("a".repeat(4 * 1024 * 1024 + 1))))
        .isInstanceOf(BusinessException.class)
        .extracting("code")
        .isEqualTo("DOCUMENT_TOO_LARGE");
  }

  @Test
  void rejectsUnsafeNamesEmptyControlCharactersAndLimits() {
    for (String filename : new String[] {"../file.txt", "a.exe", "dir/file.pdf", "a..docx"})
      assertThatThrownBy(() -> extract(filename, new byte[] {65}))
          .isInstanceOf(BusinessException.class);
    assertThatThrownBy(() -> extract("blank.txt", new byte[] {32}))
        .isInstanceOf(BusinessException.class);
    assertThatThrownBy(() -> extract("nul.txt", new byte[] {0, 65}))
        .isInstanceOf(BusinessException.class);
    assertThatThrownBy(
            () -> extract("huge.txt", new byte[DocumentTextExtractor.MAX_FILE_BYTES + 1]))
        .isInstanceOf(BusinessException.class)
        .extracting("code")
        .isEqualTo("DOCUMENT_TOO_LARGE");
    assertThatThrownBy(
            () -> extract("huge.txt", "a".repeat(200001).getBytes(StandardCharsets.UTF_8)))
        .isInstanceOf(BusinessException.class)
        .extracting("code")
        .isEqualTo("DOCUMENT_TOO_LARGE");
  }
}
