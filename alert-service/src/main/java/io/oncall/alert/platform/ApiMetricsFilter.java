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

import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.concurrent.TimeUnit;
import org.springframework.boot.autoconfigure.security.SecurityProperties;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
@Order(SecurityProperties.DEFAULT_FILTER_ORDER - 1)
public class ApiMetricsFilter extends OncePerRequestFilter {
  private final MeterRegistry meters;

  public ApiMetricsFilter(MeterRegistry meters) {
    this.meters = meters;
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    String path = request.getRequestURI().substring(request.getContextPath().length());
    boolean ingest =
        request.getMethod().equals("POST") && path.startsWith("/api/v1/alerts/webhook/");
    boolean list = request.getMethod().equals("GET") && path.equals("/api/v1/incidents");
    long started = System.nanoTime();
    try {
      chain.doFilter(request, response);
    } finally {
      if (ingest) {
        meters.counter("oncall.ingest.requests").increment();
        meters
            .timer("oncall.ingest.latency")
            .record(System.nanoTime() - started, TimeUnit.NANOSECONDS);
        if (response.getStatus() >= 400)
          meters
              .counter("oncall.ingest.rejected", "reason", Integer.toString(response.getStatus()))
              .increment();
      }
      if (list && response.getStatus() == 200)
        meters
            .timer("oncall.incident.list.latency")
            .record(System.nanoTime() - started, TimeUnit.NANOSECONDS);
    }
  }
}
