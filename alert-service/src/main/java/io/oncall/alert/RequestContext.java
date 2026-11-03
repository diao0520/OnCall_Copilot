package io.oncall.alert;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.oncall.common.ApiResponse;
import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.IOException;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.MDC;
import org.springframework.web.filter.OncePerRequestFilter;

public final class RequestContext extends OncePerRequestFilter {
  private final ObjectMapper mapper;
  private final int limit;
  private final ConcurrentHashMap<String, Window> windows = new ConcurrentHashMap<>();

  private record Window(long minute, int count) {}

  public RequestContext(ObjectMapper mapper, int limit) {
    this.mapper = mapper;
    this.limit = limit;
  }

  public static String id(HttpServletRequest request) {
    return (String) request.getAttribute("requestId");
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest req, HttpServletResponse res, FilterChain chain)
      throws ServletException, IOException {
    String supplied = req.getHeader("X-Request-Id");
    String id =
        supplied != null && supplied.matches("[A-Za-z0-9._-]{1,100}")
            ? supplied
            : UUID.randomUUID().toString();
    req.setAttribute("requestId", id);
    res.setHeader("X-Request-Id", id);
    MDC.put("requestId", id);
    try {
      if (req.getContentLengthLong() > WebhookController.MAX_BODY) {
        reject(req, res, 413, "PAYLOAD_TOO_LARGE", "请求体不能超过 1 MB");
        return;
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
    } finally {
      MDC.remove("requestId");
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
