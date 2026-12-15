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
package io.oncall.alert.platform;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.oncall.alert.platform.WebhookCapacityProbe;
import io.oncall.common.ApiResponse;
import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.IOException;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.http.HttpMethod;
import org.springframework.http.InvalidMediaTypeException;
import org.springframework.http.MediaType;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.web.filter.OncePerRequestFilter;

public final class RequestContext extends OncePerRequestFilter {
  public static final int STANDARD_BODY_LIMIT = 1024 * 1024;
  private static final Logger LOG = LoggerFactory.getLogger(RequestContext.class);
  private static final OrRequestMatcher DOCUMENT_UPLOAD =
      new OrRequestMatcher(
          PathPatternRequestMatcher.withDefaults()
              .matcher(HttpMethod.POST, "/api/v1/knowledge/documents"),
          PathPatternRequestMatcher.withDefaults()
              .matcher(HttpMethod.POST, "/api/v1/knowledge/documents/{id}/versions"));
  private final ObjectMapper mapper;
  private final int limit;
  private final long documentRequestLimit;
  private final ConcurrentHashMap<String, Window> windows = new ConcurrentHashMap<>();

  private record Window(long minute, int count) {}

  public RequestContext(ObjectMapper mapper, int limit, long documentRequestLimit) {
    this.mapper = mapper;
    this.limit = limit;
    this.documentRequestLimit = documentRequestLimit;
  }

  public static String id(HttpServletRequest request) {
    return (String) request.getAttribute("requestId");
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest req, HttpServletResponse res, FilterChain chain)
      throws ServletException, IOException {
    String supplied = req.getHeader("X-Request-Id");
    String valid = TraceContext.validId(supplied);
    String id = valid == null ? UUID.randomUUID().toString() : valid;
    req.setAttribute("requestId", id);
    res.setHeader("X-Request-Id", id);
    MDC.put("requestId", id);
    var probe = WebhookCapacityProbe.start(req, id);
    try {
      if (req.getContentLengthLong() > STANDARD_BODY_LIMIT) {
        if (!isDocumentUpload(req)) {
          reject(req, res, 413, "PAYLOAD_TOO_LARGE", "请求体不能超过 1 MB");
          return;
        }
        if (documentRequestLimit >= 0 && req.getContentLengthLong() > documentRequestLimit) {
          reject(req, res, 413, "DOCUMENT_TOO_LARGE", "文档上传请求超过大小上限");
          return;
        }
      }
      long minute = Instant.now().getEpochSecond() / 60;
      windows.entrySet().removeIf(e -> e.getValue().minute() < minute);
      if (windows.size() >= 10000 && !windows.containsKey(req.getRemoteAddr())) {
        reject(req, res, 429, "RATE_LIMITED", "请求过于频繁");
        return;
      }
      Window window =
          windows.compute(
              req.getRemoteAddr(),
              (key, old) ->
                  new Window(minute, old == null || old.minute() != minute ? 1 : old.count() + 1));
      if (window.count() > limit) {
        res.setHeader("Retry-After", "60");
        reject(req, res, 429, "RATE_LIMITED", "请求过于频繁");
        return;
      }
      if (!java.util.Set.of("GET", "HEAD", "OPTIONS").contains(req.getMethod())
          && !req.getRequestURI().startsWith("/api/v1/alerts/webhook/")
          && !"web".equals(req.getHeader("X-OnCall-Client"))) {
        reject(req, res, 403, "CSRF_CHECK_FAILED", "后台写请求缺少客户端校验头");
        return;
      }
      chain.doFilter(req, res);
      if (res.getStatus() == 202
          && req.getRequestURI().startsWith(req.getContextPath() + "/api/v1/alerts/webhook/"))
        LOG.debug("Webhook 接入已持久化");
    } finally {
      if (probe != null) probe.response(res.getStatus());
      MDC.remove("requestId");
    }
  }

  private boolean isDocumentUpload(HttpServletRequest request) {
    String contentType = request.getContentType();
    if (contentType == null || !DOCUMENT_UPLOAD.matches(request)) return false;
    try {
      return MediaType.MULTIPART_FORM_DATA.includes(MediaType.parseMediaType(contentType));
    } catch (InvalidMediaTypeException invalid) {
      return false;
    }
  }

  private void reject(
      HttpServletRequest req, HttpServletResponse res, int status, String code, String message)
      throws IOException {
    res.setStatus(status);
    res.setContentType("application/json;charset=UTF-8");
    mapper.writeValue(res.getOutputStream(), ApiResponse.of(code, message, null, id(req)));
  }
}
