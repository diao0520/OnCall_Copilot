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

import jakarta.servlet.http.HttpServletRequest;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

public final class WebhookCapacityProbe {
  private static final boolean ENABLED = Boolean.getBoolean("oncall.capacity.webhook");
  private static final String ATTRIBUTE = WebhookCapacityProbe.class.getName();
  private static final Logger LOG = LoggerFactory.getLogger("io.oncall.alert.WebhookCapacityProbe");

  private final String requestId;
  private final long entered = System.nanoTime();
  private long previous = entered;
  private long connectionId = -1;

  private WebhookCapacityProbe(String requestId) {
    this.requestId = requestId;
  }

  public static WebhookCapacityProbe start(HttpServletRequest request, String requestId) {
    if (!ENABLED
        || !"POST".equals(request.getMethod())
        || !request
            .getRequestURI()
            .startsWith(request.getContextPath() + "/api/v1/alerts/webhook/")) {
      return null;
    }
    var probe = new WebhookCapacityProbe(requestId);
    request.setAttribute(ATTRIBUTE, probe);
    probe.stage("filter_enter");
    return probe;
  }

  public static WebhookCapacityProbe enterTransaction(
      HttpServletRequest request, Supplier<Long> connectionId) {
    if (!ENABLED || !(request.getAttribute(ATTRIBUTE) instanceof WebhookCapacityProbe probe)) {
      return null;
    }
    probe.stage("tx_entry");
    try {
      Long id = connectionId.get();
      if (id != null) probe.connectionId = id;
      probe.stage("connection_id");
    } catch (DataAccessException ignored) {
      probe.stage("connection_unavailable");
    }
    if (TransactionSynchronizationManager.isSynchronizationActive()) {
      TransactionSynchronizationManager.registerSynchronization(
          new TransactionSynchronization() {
            @Override
            public void beforeCommit(boolean readOnly) {
              probe.stage("before_commit");
            }

            @Override
            public void afterCommit() {
              probe.stage("after_commit");
            }

            @Override
            public void afterCompletion(int status) {
              probe.stage("tx_completed", status);
            }
          });
    }
    return probe;
  }

  public void stage(String name) {
    stage(name, -1);
  }

  private void stage(String name, int status) {
    long now = System.nanoTime();
    LOG.info(
        "CAP_WEBHOOK {} {} {} {} {} {}",
        requestId,
        name,
        System.currentTimeMillis(),
        now - previous,
        connectionId,
        status);
    previous = now;
  }

  public void response(int status) {
    stage("response", status);
  }
}
