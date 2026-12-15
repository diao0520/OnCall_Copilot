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
package io.oncall.alert.tickets;

import java.sql.Timestamp;
import java.time.Instant;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Applies work-order writes after the recovery workflow has checked eligibility. */
@Repository
@Transactional(propagation = Propagation.MANDATORY)
public class WorkOrderRecoveryWrites {
  private final TicketPersistence persistence;

  public WorkOrderRecoveryWrites(TicketPersistence persistence) {
    this.persistence = persistence;
  }

  public void applyVerification(
      String id,
      String checkId,
      boolean close,
      Instant resolvedAt,
      String customerImpact,
      String actor,
      String reason) {
    Instant now = Instant.now();
    var transition = WorkOrderStatus.RecoveryTransition.verified(close);
    persistence.saveVerification(id, checkId, transition, resolvedAt, customerImpact, now, close);
    history(
        id,
        transition.name(),
        transition.from().name(),
        transition.to().name(),
        actor,
        reason,
        now);
    if (close) releaseActiveOrder(id);
  }

  public void applyManualClosure(
      String id,
      Instant resolvedAt,
      String customerImpact,
      Instant now,
      String actor,
      String reason) {
    var transition = WorkOrderStatus.RecoveryTransition.MANUAL_OVERRIDE;
    persistence.saveManualClosure(id, transition, resolvedAt, customerImpact, now);
    history(
        id,
        transition.name(),
        transition.from().name(),
        transition.to().name(),
        actor,
        reason,
        now);
  }

  public void releaseActiveOrder(String id) {
    persistence.releaseActiveOrder(id);
  }

  private void history(
      String id, String action, String from, String to, String actor, String reason, Instant now) {
    persistence.appendHistory(id, action, from, to, actor, reason, Timestamp.from(now));
  }
}
