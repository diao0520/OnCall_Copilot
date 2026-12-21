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
package io.oncall.alert.tickets;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.Instant;
import java.util.List;
import java.util.Set;

public final class TicketModels {
  private TicketModels() {}

  public record Payload(
      @NotBlank @Size(max = 200) String title,
      @NotBlank @Size(max = 4000) String solutionProposal,
      @NotBlank @Size(max = 100) String assigneeId) {}

  public record CreateApproval(
      @NotBlank @Size(max = 36) String incidentId,
      @NotNull @PositiveOrZero Long expectedIncidentVersion,
      @Size(max = 36) String sessionId,
      @NotBlank @Size(max = 200) String title,
      @NotBlank @Size(max = 4000) String solutionProposal,
      @NotBlank @Size(max = 100) String assigneeId,
      @Pattern(regexp = "PRIMARY") String purpose,
      @NotBlank @Pattern(regexp = "LOW|MEDIUM|HIGH") String riskLevel) {}

  public record Decision(
      @NotBlank @Pattern(regexp = "APPROVE|REJECT|CANCEL") String action,
      @NotNull @PositiveOrZero Long expectedVersion,
      @NotBlank @Size(max = 1500) String reason,
      @Valid Payload editedPayload) {}

  public record Execute(
      @NotBlank @Size(max = 36) String approvalId, @NotNull @PositiveOrZero Long approvedVersion) {}

  public record Action(
      @NotBlank @Size(max = 40) String action,
      @NotNull @PositiveOrZero Long expectedVersion,
      @NotBlank @Size(max = 1500) String reason,
      @Size(max = 100) String assigneeId,
      @Size(max = 4000) String actualActions,
      @Size(max = 4000) String actionResult,
      @Size(max = 4000) String evidence,
      Instant performedAt) {}

  public record Capabilities(
      boolean canRequest,
      boolean canApprove,
      boolean canExecute,
      boolean canAssign,
      Set<String> services,
      Set<String> environments,
      List<String> assignees) {}

  public record Approval(
      String approvalId,
      String incidentId,
      String sessionId,
      String status,
      String executionStatus,
      long version,
      Long approvedVersion,
      String requestedBy,
      String approverId,
      String reason,
      String riskLevel,
      String purpose,
      long incidentVersion,
      JsonNode originalPayload,
      JsonNode approvedPayload,
      String payloadHash,
      String approvedPayloadHash,
      Instant createdAt,
      Instant expiresAt,
      Instant decidedAt,
      String workOrderId,
      String errorCode) {}

  public record WorkOrder(
      String workOrderId,
      String incidentId,
      String approvalId,
      String orderNo,
      String title,
      String severity,
      String service,
      String environment,
      String purpose,
      String assigneeId,
      String solutionProposal,
      String status,
      long version,
      String actualActions,
      String actionResult,
      String evidence,
      Instant performedAt,
      String createdBy,
      Instant createdAt,
      Instant updatedAt,
      List<String> allowedActions) {}

  public record Execution(
      String executionId,
      String status,
      String errorCode,
      String workOrderId,
      String requestedBy,
      long approvedVersion,
      Instant occurredAt) {}

  public record History(
      String historyId,
      String action,
      String fromStatus,
      String toStatus,
      String actorId,
      String reason,
      Instant occurredAt) {}

  public record Disposition(
      String dispositionId,
      String workOrderId,
      long workOrderVersion,
      String actualActions,
      String actionResult,
      String evidence,
      Instant performedAt,
      String actorId,
      String reason,
      Instant createdAt) {}

  public record DispositionPage(List<Disposition> items, long total, int page, int size) {}
}
