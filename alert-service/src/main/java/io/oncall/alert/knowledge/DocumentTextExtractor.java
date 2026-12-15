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

import static io.oncall.alert.knowledge.KnowledgeRepository.error;

import io.oncall.common.BusinessException;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.*;
import java.util.*;
import java.util.zip.ZipInputStream;
import javax.xml.stream.*;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException;
import org.apache.pdfbox.text.PDFTextStripper;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;

/** Extracts inert text only; never executes macros, links, embedded files or PDF actions. */
@Component
public class DocumentTextExtractor {
  static final int MAX_FILE_BYTES = 10 * 1024 * 1024;
  static final int MAX_TEXT_BYTES = 512 * 1024;
  static final int MAX_CHARACTERS = 200000;
  private static final String WORD_NS =
      "http://schemas.openxmlformats.org/wordprocessingml/2006/main";
  private static final String STRICT_WORD_NS = "http://purl.oclc.org/ooxml/wordprocessingml/main";

  public KnowledgeModels.Upload extract(MultipartFile file, KnowledgeModels.Upload metadata) {
    String filename = file.getOriginalFilename();
    validateFilename(filename);
    if (file.isEmpty()) throw error(400, "EMPTY_DOCUMENT", "上传文件不能为空");
    if (file.getSize() > MAX_FILE_BYTES) throw tooLarge();
    try (InputStream input = file.getInputStream()) {
      byte[] bytes = input.readNBytes(MAX_FILE_BYTES + 1);
      if (bytes.length > MAX_FILE_BYTES) throw tooLarge();
      String extension = filename.substring(filename.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
      String text =
          switch (extension) {
            case "pdf" -> pdf(bytes);
            case "docx" -> docx(bytes);
            default -> utf8(bytes);
          };
      text = text.replace("\r\n", "\n").replace('\r', '\n');
      if (text.startsWith("\uFEFF")) text = text.substring(1);
      validateText(text);
      return new KnowledgeModels.Upload(
          metadata.title(),
          metadata.docType(),
          metadata.service(),
          metadata.environment(),
          metadata.component(),
          metadata.tags(),
          metadata.versionRange(),
          metadata.effectiveFrom(),
          metadata.effectiveTo(),
          metadata.visibility(),
          text,
          filename,
          metadata.expectedVersion());
    } catch (BusinessException e) {
      throw e;
    } catch (InvalidPasswordException e) {
      throw error(422, "ENCRYPTED_DOCUMENT", "请上传未加密的 PDF 文档");
    } catch (IOException | XMLStreamException | IllegalArgumentException e) {
      throw error(422, "DOCUMENT_PARSE_FAILED", "文档损坏或格式不受支持，请检查后重新上传");
    }
  }

  static void validateFilename(String filename) {
    if (filename == null
        || filename.length() > 160
        || filename.contains("..")
        || filename.contains("/")
        || filename.contains("\\")
        || !filename.toLowerCase(Locale.ROOT).matches("[^\\p{Cntrl}]+\\.(md|txt|pdf|docx)"))
      throw error(415, "UNSUPPORTED_DOCUMENT", "请选择合法文件名的 MD、TXT、PDF 或 DOCX 文档");
  }

  static void requireTextUpload(String filename) {
    validateFilename(filename);
    if (!filename.toLowerCase(Locale.ROOT).matches(".+\\.(md|txt)"))
      throw error(415, "BINARY_UPLOAD_REQUIRED", "PDF 和 DOCX 请使用 multipart 文件上传");
  }

  static void validateText(String text) {
    if (text.length() > MAX_CHARACTERS
        || text.getBytes(StandardCharsets.UTF_8).length > MAX_TEXT_BYTES) throw tooLarge();
    if (text.isBlank()) throw error(422, "DOCUMENT_TEXT_EMPTY", "文档未提取到文本；扫描 PDF 请先执行 OCR");
    if (text.codePoints()
        .anyMatch(c -> Character.isISOControl(c) && c != '\n' && c != '\r' && c != '\t'))
      throw error(400, "INVALID_DOCUMENT_CONTENT", "文档包含非法控制字符");
  }

  private String utf8(byte[] bytes) throws CharacterCodingException {
    return StandardCharsets.UTF_8
        .newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT)
        .decode(ByteBuffer.wrap(bytes))
        .toString();
  }

  private String pdf(byte[] bytes) throws IOException {
    if (bytes.length < 5 || !new String(bytes, 0, 5, StandardCharsets.US_ASCII).equals("%PDF-"))
      throw error(422, "DOCUMENT_PARSE_FAILED", "文件内容不是 PDF");
    try (var document = Loader.loadPDF(bytes)) {
      if (document.isEncrypted() || !document.getCurrentAccessPermission().canExtractContent())
        throw error(422, "ENCRYPTED_DOCUMENT", "不支持加密或禁止提取文本的 PDF");
      if (document.getNumberOfPages() > 500) throw tooLarge();
      var output = new LimitedWriter();
      var stripper = new PDFTextStripper();
      stripper.setSortByPosition(true);
      stripper.writeText(document, output);
      return output.toString();
    }
  }

  private String docx(byte[] bytes) throws IOException, XMLStreamException {
    if (bytes.length < 4 || bytes[0] != 'P' || bytes[1] != 'K')
      throw error(422, "DOCUMENT_PARSE_FAILED", "文件内容不是 DOCX");
    byte[] document = null;
    boolean contentTypes = false;
    int entries = 0, total = 0;
    // Bound every entry and the total expanded archive before handing XML to the parser.
    try (var zip = new ZipInputStream(new ByteArrayInputStream(bytes))) {
      for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
        if (++entries > 1000) throw tooLarge();
        byte[] part = zip.readNBytes(4 * 1024 * 1024 + 1);
        total += part.length;
        if (part.length > 4 * 1024 * 1024 || total > 20 * 1024 * 1024) throw tooLarge();
        if (entry.getName().equals("word/document.xml")) {
          if (document != null) throw error(422, "DOCUMENT_PARSE_FAILED", "DOCX 包含重复正文");
          document = part;
        }
        if (entry.getName().equals("[Content_Types].xml")) contentTypes = true;
      }
    }
    if (document == null || !contentTypes)
      throw error(422, "DOCUMENT_PARSE_FAILED", "DOCX 缺少正文或包元数据");
    var factory = XMLInputFactory.newFactory();
    factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
    factory.setProperty("javax.xml.stream.isSupportingExternalEntities", false);
    factory.setXMLResolver(
        (publicId, systemId, baseUri, namespace) -> {
          throw new XMLStreamException("External entities disabled");
        });
    var xml = factory.createXMLStreamReader(new ByteArrayInputStream(document));
    var output = new LimitedWriter();
    boolean inText = false, rootSeen = false;
    try {
      while (xml.hasNext()) {
        int event = xml.next();
        if (event == XMLStreamConstants.DTD || event == XMLStreamConstants.ENTITY_REFERENCE)
          throw new XMLStreamException("DTD and entities disabled");
        boolean element =
            event == XMLStreamConstants.START_ELEMENT || event == XMLStreamConstants.END_ELEMENT;
        boolean word =
            element
                && (WORD_NS.equals(xml.getNamespaceURI())
                    || STRICT_WORD_NS.equals(xml.getNamespaceURI()));
        if (event == XMLStreamConstants.START_ELEMENT && word) {
          String tag = xml.getLocalName();
          if (tag.equals("document")) rootSeen = true;
          if (tag.equals("t")) inText = true;
          if (tag.equals("tab")) output.append('\t');
          if (tag.equals("br") || tag.equals("cr")) output.append('\n');
        } else if (event == XMLStreamConstants.CHARACTERS && inText) {
          output.write(xml.getText());
        } else if (event == XMLStreamConstants.END_ELEMENT && word) {
          String tag = xml.getLocalName();
          if (tag.equals("t")) inText = false;
          if (tag.equals("p") || tag.equals("tr")) output.append('\n');
          if (tag.equals("tc")) output.append('\t');
        }
      }
    } finally {
      xml.close();
    }
    if (!rootSeen) throw new XMLStreamException("Missing Word document root");
    return output.toString();
  }

  private static BusinessException tooLarge() {
    return error(413, "DOCUMENT_TOO_LARGE", "文件上限 10 MiB，提取正文上限 512 KiB / 200000 字符");
  }

  private static final class LimitedWriter extends Writer {
    private final StringBuilder text = new StringBuilder();

    @Override
    public void write(char[] chars, int offset, int length) {
      if (text.length() + length > MAX_CHARACTERS) throw tooLarge();
      text.append(chars, offset, length);
    }

    @Override
    public void flush() {}

    @Override
    public void close() {}

    @Override
    public String toString() {
      return text.toString();
    }
  }
}
