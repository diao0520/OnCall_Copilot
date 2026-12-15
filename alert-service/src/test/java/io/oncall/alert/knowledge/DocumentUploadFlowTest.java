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
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "spring.datasource.url=jdbc:h2:mem:document-upload;MODE=MySQL;DB_CLOSE_DELAY=-1",
      "spring.datasource.username=sa",
      "spring.datasource.password=",
      "oncall.webhook-secret=test-secret-with-at-least-32-characters",
      "oncall.admin-password=test-admin-password",
      "oncall.operator-password=test-operator-password",
      "oncall.worker-enabled=false",
      "oncall.messaging.mode=local",
      "oncall.notification.enabled=false",
      "oncall.knowledge.worker-enabled=false",
      "oncall.vector.enabled=false",
      "oncall.requests-per-minute=20000"
    })
@AutoConfigureMockMvc
class DocumentUploadFlowTest {
  @LocalServerPort int port;
  @Autowired MockMvc mvc;
  @Autowired ObjectMapper mapper;
  @Autowired JdbcTemplate jdbc;
  @Autowired KnowledgeWorker worker;

  Map<String, Object> metadata() {
    return new HashMap<>(
        Map.of(
            "title",
            "文件恢复流程",
            "docType",
            "RUNBOOK",
            "service",
            "order-service",
            "environment",
            "dev",
            "visibility",
            "SCOPE"));
  }

  @Test
  void filesArePersistedChunkedPublishedSearchedAndVersioned() throws Exception {
    var files =
        Map.of(
            "recovery.txt",
            "HikariPool text recovery".getBytes(StandardCharsets.UTF_8),
            "recovery.pdf",
            DocumentTextExtractorTest.pdf(true, false),
            "recovery.docx",
            DocumentTextExtractorTest.docx(
                "<w:document xmlns:w='http://schemas.openxmlformats.org/wordprocessingml/2006/main'><w:body><w:p><w:r><w:t>HikariPool Word recovery</w:t></w:r></w:p></w:body></w:document>"));
    for (var file : files.entrySet()) {
      var meta = metadata();
      var response =
          mvc.perform(
                  multipart("/api/v1/knowledge/documents")
                      .file(
                          new MockMultipartFile(
                              "file", file.getKey(), "application/octet-stream", file.getValue()))
                      .file(
                          new MockMultipartFile(
                              "metadata", "", "application/json", mapper.writeValueAsBytes(meta)))
                      .header("X-OnCall-Client", "web")
                      .with(httpBasic("admin", "test-admin-password")))
              .andReturn()
              .getResponse();
      assertThat(response.getStatus()).isEqualTo(202);
      var accepted = mapper.readTree(response.getContentAsString()).path("data");
      String doc = accepted.path("docId").asText(), version = accepted.path("versionId").asText();
      assertThat(
              jdbc.queryForObject(
                  "SELECT filename FROM kb_document_version WHERE id=?", String.class, version))
          .isEqualTo(file.getKey());
      worker.dispatch();
      long revision =
          jdbc.queryForObject("SELECT version FROM kb_document WHERE id=?", Long.class, doc);
      var published =
          mvc.perform(
                  post("/api/v1/knowledge/documents/" + doc + "/publish")
                      .contentType("application/json")
                      .content(
                          mapper.writeValueAsBytes(
                              Map.of("versionId", version, "expectedVersion", revision)))
                      .header("X-OnCall-Client", "web")
                      .with(httpBasic("admin", "test-admin-password")))
              .andReturn()
              .getResponse();
      assertThat(published.getStatus()).isEqualTo(200);
      var search =
          mvc.perform(
                  post("/api/v1/knowledge/search")
                      .contentType("application/json")
                      .content(
                          mapper.writeValueAsBytes(
                              Map.of(
                                  "query",
                                  "HikariPool",
                                  "service",
                                  "order-service",
                                  "environment",
                                  "dev",
                                  "strategy",
                                  "BM25")))
                      .header("X-OnCall-Client", "web")
                      .with(httpBasic("operator", "test-operator-password")))
              .andReturn()
              .getResponse();
      assertThat(search.getStatus()).isEqualTo(200);
      assertThat(
              mapper
                  .readTree(search.getContentAsString())
                  .path("data")
                  .path("items")
                  .findValuesAsText("docId"))
          .contains(doc);
      meta.put("expectedVersion", revision + 1);
      var updated =
          mvc.perform(
                  multipart("/api/v1/knowledge/documents/" + doc + "/versions")
                      .file(
                          new MockMultipartFile(
                              "file",
                              "new.txt",
                              "text/plain",
                              ("HikariPool updated " + doc).getBytes(StandardCharsets.UTF_8)))
                      .file(
                          new MockMultipartFile(
                              "metadata", "", "application/json", mapper.writeValueAsBytes(meta)))
                      .header("X-OnCall-Client", "web")
                      .with(httpBasic("admin", "test-admin-password")))
              .andReturn()
              .getResponse();
      assertThat(updated.getStatus()).isEqualTo(202);
      assertThat(
              jdbc.queryForObject(
                  "SELECT active_version_id FROM kb_document WHERE id=?", String.class, doc))
          .isEqualTo(version);
    }
  }

  @Test
  void realMultipartRequestsUseDocumentLimitsOnlyForUploadRoutes() throws Exception {
    byte[] docx = largeDocx();
    try (var client = HttpClient.newHttpClient()) {
      var created = upload(client, "/api/v1/knowledge/documents", docx, metadata());
      assertThat(created.statusCode()).isEqualTo(202);
      String id = mapper.readTree(created.body()).path("data").path("docId").asText();
      worker.dispatch();
      var updatedMetadata = metadata();
      updatedMetadata.put(
          "expectedVersion",
          jdbc.queryForObject("SELECT version FROM kb_document WHERE id=?", Long.class, id));
      var updated =
          upload(
              client,
              "/api/v1/knowledge/documents/" + id + "/versions",
              largeDocx(),
              updatedMetadata);
      assertThat(updated.statusCode()).describedAs(updated.body()).isEqualTo(202);

      var oversized =
          upload(client, "/api/v1/knowledge/documents", new byte[10 * 1024 * 1024 + 1], metadata());
      assertThat(oversized.statusCode()).isEqualTo(413);
      assertThat(mapper.readTree(oversized.body()).path("code").asText())
          .isEqualTo("DOCUMENT_TOO_LARGE");

      var other = upload(client, "/api/v1/knowledge/search", docx, metadata());
      assertThat(other.statusCode()).isEqualTo(413);
      assertThat(mapper.readTree(other.body()).path("code").asText())
          .isEqualTo("PAYLOAD_TOO_LARGE");
    }
  }

  private HttpResponse<String> upload(
      HttpClient client, String path, byte[] file, Map<String, Object> metadata) throws Exception {
    String boundary = "oncall-test-document";
    var body = new ByteArrayOutputStream();
    List.of(
            ("--"
                    + boundary
                    + "\r\nContent-Disposition: form-data; name=\"metadata\"\r\n"
                    + "Content-Type: application/json\r\n\r\n")
                .getBytes(StandardCharsets.UTF_8),
            mapper.writeValueAsBytes(metadata),
            ("\r\n--"
                    + boundary
                    + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"large.docx\"\r\n"
                    + "Content-Type: application/octet-stream\r\n\r\n")
                .getBytes(StandardCharsets.UTF_8),
            file,
            ("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8))
        .forEach(body::writeBytes);
    String credentials =
        Base64.getEncoder()
            .encodeToString("admin:test-admin-password".getBytes(StandardCharsets.UTF_8));
    var request =
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
            .header("Authorization", "Basic " + credentials)
            .header("X-OnCall-Client", "web")
            .header("Content-Type", "multipart/form-data; boundary=" + boundary)
            .POST(HttpRequest.BodyPublishers.ofByteArray(body.toByteArray()))
            .build();
    return client.send(request, HttpResponse.BodyHandlers.ofString());
  }

  private byte[] largeDocx() throws Exception {
    var output = new ByteArrayOutputStream();
    try (var zip = new ZipOutputStream(output)) {
      zip.setLevel(0);
      zip.putNextEntry(new ZipEntry("[Content_Types].xml"));
      zip.write(
          "<Types xmlns='http://schemas.openxmlformats.org/package/2006/content-types'/>"
              .getBytes(StandardCharsets.UTF_8));
      zip.closeEntry();
      zip.putNextEntry(new ZipEntry("word/document.xml"));
      zip.write(
          ("<w:document xmlns:w='http://schemas.openxmlformats.org/wordprocessingml/2006/main'>"
                  + "<w:body><w:p><w:r><w:t>Recovery "
                  + UUID.randomUUID()
                  + "</w:t></w:r></w:p></w:body></w:document>")
              .getBytes(StandardCharsets.UTF_8));
      zip.closeEntry();
      zip.putNextEntry(new ZipEntry("word/media/payload.bin"));
      zip.write(new byte[1024 * 1024]);
      zip.closeEntry();
    }
    return output.toByteArray();
  }

  @Test
  void invalidAndUnauthorizedUploadsDoNotPersist() throws Exception {
    int before = jdbc.queryForObject("SELECT COUNT(*) FROM kb_document", Integer.class);
    for (String user : List.of("admin", "operator")) {
      var response =
          mvc.perform(
                  multipart("/api/v1/knowledge/documents")
                      .file(
                          new MockMultipartFile(
                              "file", "broken.pdf", "application/pdf", new byte[] {1, 2, 3}))
                      .file(
                          new MockMultipartFile(
                              "metadata",
                              "",
                              "application/json",
                              mapper.writeValueAsBytes(metadata())))
                      .header("X-OnCall-Client", "web")
                      .with(
                          httpBasic(
                              user,
                              user.equals("admin")
                                  ? "test-admin-password"
                                  : "test-operator-password")))
              .andReturn()
              .getResponse();
      assertThat(response.getStatus()).isEqualTo(user.equals("admin") ? 422 : 403);
    }
    var invalid = metadata();
    invalid.put("service", "../invalid");
    var response =
        mvc.perform(
                multipart("/api/v1/knowledge/documents")
                    .file(new MockMultipartFile("file", "valid.txt", "text/plain", new byte[] {65}))
                    .file(
                        new MockMultipartFile(
                            "metadata", "", "application/json", mapper.writeValueAsBytes(invalid)))
                    .header("X-OnCall-Client", "web")
                    .with(httpBasic("admin", "test-admin-password")))
            .andReturn()
            .getResponse();
    assertThat(response.getStatus()).isEqualTo(400);
    assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM kb_document", Integer.class))
        .isEqualTo(before);
  }
}
