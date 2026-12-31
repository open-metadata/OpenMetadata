/*
 *  Copyright 2026 Collate.
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */
package org.openmetadata.service.jdbi3;

import java.util.function.Consumer;
import java.util.function.Supplier;
import org.openmetadata.schema.entity.ai.AIApplication;
import org.openmetadata.schema.entity.ai.GovernanceMetadata;
import org.openmetadata.schema.entity.ai.LLMModel;
import org.openmetadata.schema.entity.ai.McpGovernanceMetadata;
import org.openmetadata.schema.entity.ai.McpServer;
import org.openmetadata.schema.type.EntityStatus;

/**
 * Keeps an AI asset's top-level {@code entityStatus} — driven by the AI Asset
 * Approval governance workflow, the same Flowable engine that powers Glossary Term
 * approvals — in sync with the nested governance registration status the AI
 * Governance dashboard reads.
 *
 * <p>Forward: when the workflow (or the intake resource) moves {@code entityStatus}
 * to an approval-flow state, the registration status is updated to match. On an
 * {@code Approved} transition the approver ({@code approvedBy}/{@code approvedAt}) is
 * stamped from {@code updatedBy} when not already set, so workflow-driven approvals
 * record who approved just like the REST {@code approve()} path.
 * Reverse: when {@code entityStatus} is unset (existing or freshly seeded assets),
 * it is derived from the registration status so the asset converges to a consistent
 * state on its next save without a separate backfill migration. Shadow AI
 * ({@code Unregistered}) and {@code Registered} assets are left untouched in both
 * directions.
 *
 * <p>{@code Draft}, {@code Deprecated}, and {@code Archived} are lifecycle states that
 * sit outside the registration approval flow — they have no registration-status
 * equivalent and are intentionally left untouched in both directions.
 */
final class AIAssetStatusSync {
  private static final String STATUS_PENDING_APPROVAL = "PendingApproval";
  private static final String STATUS_APPROVED = "Approved";
  private static final String STATUS_REJECTED = "Rejected";
  private static final String LLM_STATUS_PENDING_REVIEW = "PendingReview";

  private AIAssetStatusSync() {}

  static void sync(AIApplication app) {
    EntityStatus status = app.getEntityStatus();
    if (isApprovalStatus(status)) {
      GovernanceMetadata governance = governanceMetadata(app);
      governance.setRegistrationStatus(
          GovernanceMetadata.RegistrationStatus.fromValue(registrationFor(status)));
      stampApprover(
          status,
          app.getUpdatedBy(),
          governance::getApprovedBy,
          governance::setApprovedBy,
          governance::setApprovedAt);
    } else if (isUnset(status)) {
      EntityStatus derived = entityStatusFor(registrationOf(app));
      if (derived != null) {
        app.setEntityStatus(derived);
      }
    }
  }

  static void sync(McpServer server) {
    EntityStatus status = server.getEntityStatus();
    if (isApprovalStatus(status)) {
      McpGovernanceMetadata governance = governanceMetadata(server);
      governance.setRegistrationStatus(
          McpGovernanceMetadata.RegistrationStatus.fromValue(registrationFor(status)));
      stampApprover(
          status,
          server.getUpdatedBy(),
          governance::getApprovedBy,
          governance::setApprovedBy,
          governance::setApprovedAt);
    } else if (isUnset(status)) {
      EntityStatus derived = entityStatusFor(registrationOf(server));
      if (derived != null) {
        server.setEntityStatus(derived);
      }
    }
  }

  static void sync(LLMModel model) {
    EntityStatus status = model.getEntityStatus();
    if (isApprovalStatus(status)) {
      model.setGovernanceStatus(LLMModel.GovernanceStatus.fromValue(llmGovernanceFor(status)));
    } else if (isUnset(status)) {
      EntityStatus derived = stageForGovernanceStatus(model);
      if (derived != null) {
        model.setEntityStatus(derived);
      }
    }
  }

  /** Withdraws an approval, so the next one names the reviewer who gives it. */
  static void returnToDraft(AIApplication app) {
    app.setEntityStatus(EntityStatus.DRAFT);
    final GovernanceMetadata governance = app.getGovernanceMetadata();
    if (governance != null) {
      governance
          .withRegistrationStatus(GovernanceMetadata.RegistrationStatus.REGISTERED)
          .withApprovedBy(null)
          .withApprovedAt(null);
    }
  }

  static void returnToDraft(McpServer server) {
    server.setEntityStatus(EntityStatus.DRAFT);
    final McpGovernanceMetadata governance = server.getGovernanceMetadata();
    if (governance != null) {
      governance
          .withRegistrationStatus(McpGovernanceMetadata.RegistrationStatus.REGISTERED)
          .withApprovedBy(null)
          .withApprovedAt(null);
    }
  }

  /** A model drafted in the registry carries no governance status either. */
  static void returnToDraft(LLMModel model) {
    model.setEntityStatus(EntityStatus.DRAFT);
    model.setGovernanceStatus(null);
  }

  private static boolean isApprovalStatus(EntityStatus status) {
    return status == EntityStatus.IN_REVIEW
        || status == EntityStatus.APPROVED
        || status == EntityStatus.REJECTED;
  }

  private static boolean isUnset(EntityStatus status) {
    return status == null || status == EntityStatus.UNPROCESSED;
  }

  /**
   * Stamps the approver on an {@code Approved} transition when not already set. The two AI
   * governance-metadata POJOs share no supertype, so callers pass method references to their
   * respective approver getter/setters rather than the metadata object itself.
   */
  private static void stampApprover(
      EntityStatus status,
      String updatedBy,
      Supplier<String> currentApprovedBy,
      Consumer<String> setApprovedBy,
      Consumer<Long> setApprovedAt) {
    if (status == EntityStatus.APPROVED && currentApprovedBy.get() == null && updatedBy != null) {
      setApprovedBy.accept(updatedBy);
      setApprovedAt.accept(System.currentTimeMillis());
    }
  }

  private static String registrationFor(EntityStatus status) {
    String result;
    switch (status) {
      case APPROVED -> result = STATUS_APPROVED;
      case REJECTED -> result = STATUS_REJECTED;
      default -> result = STATUS_PENDING_APPROVAL;
    }
    return result;
  }

  private static String llmGovernanceFor(EntityStatus status) {
    String result;
    switch (status) {
      case APPROVED -> result = STATUS_APPROVED;
      case REJECTED -> result = STATUS_REJECTED;
      default -> result = LLM_STATUS_PENDING_REVIEW;
    }
    return result;
  }

  private static EntityStatus entityStatusFor(String registrationStatus) {
    EntityStatus result = null;
    if (registrationStatus != null) {
      switch (registrationStatus) {
        case STATUS_PENDING_APPROVAL -> result = EntityStatus.IN_REVIEW;
        case STATUS_APPROVED -> result = EntityStatus.APPROVED;
        case STATUS_REJECTED -> result = EntityStatus.REJECTED;
        default -> result = null;
      }
    }
    return result;
  }

  private static EntityStatus entityStatusForLlm(String governanceStatus) {
    EntityStatus result = null;
    if (governanceStatus != null) {
      switch (governanceStatus) {
        case LLM_STATUS_PENDING_REVIEW -> result = EntityStatus.IN_REVIEW;
        case STATUS_APPROVED -> result = EntityStatus.APPROVED;
        case STATUS_REJECTED -> result = EntityStatus.REJECTED;
        default -> result = null;
      }
    }
    return result;
  }

  private static String registrationOf(AIApplication app) {
    GovernanceMetadata governance = app.getGovernanceMetadata();
    return governance == null || governance.getRegistrationStatus() == null
        ? null
        : governance.getRegistrationStatus().value();
  }

  private static String registrationOf(McpServer server) {
    McpGovernanceMetadata governance = server.getGovernanceMetadata();
    return governance == null || governance.getRegistrationStatus() == null
        ? null
        : governance.getRegistrationStatus().value();
  }

  static EntityStatus stageForGovernanceStatus(LLMModel model) {
    return entityStatusForLlm(
        model.getGovernanceStatus() == null ? null : model.getGovernanceStatus().value());
  }

  private static GovernanceMetadata governanceMetadata(AIApplication app) {
    GovernanceMetadata governance = app.getGovernanceMetadata();
    if (governance == null) {
      governance = new GovernanceMetadata();
      app.setGovernanceMetadata(governance);
    }
    return governance;
  }

  private static McpGovernanceMetadata governanceMetadata(McpServer server) {
    McpGovernanceMetadata governance = server.getGovernanceMetadata();
    if (governance == null) {
      governance = new McpGovernanceMetadata();
      server.setGovernanceMetadata(governance);
    }
    return governance;
  }
}
