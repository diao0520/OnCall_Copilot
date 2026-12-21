/*
 * Copyright 2026 mumu
 *
 * Licensed under the MIT + NO CLAUDE License (MITNC-1.0).
 * SPDX-License-Identifier: LicenseRef-MITNC-1.0
 *
 * You may obtain a copy of the License at
 *
 *     https://github.com/the-shop/mitnc/blob/main/LICENSE
 *
 * Section 2 (NO CLAUDE EXCLUSION AND RESERVATION OF RIGHTS) applies:
 * no license, permission, or right of any kind is granted to any Excluded Party.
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
