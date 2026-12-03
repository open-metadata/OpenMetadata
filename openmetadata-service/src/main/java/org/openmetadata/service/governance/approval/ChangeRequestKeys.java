/*
 *  Copyright 2026 Collate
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

package org.openmetadata.service.governance.approval;

import jakarta.ws.rs.BadRequestException;
import java.util.List;
import java.util.UUID;
import org.apache.commons.codec.digest.DigestUtils;
import org.openmetadata.schema.governance.changeRequest.ChangeRequest;
import org.openmetadata.schema.governance.changeRequest.ChangeRequestOrigin;
import org.openmetadata.schema.governance.changeRequest.ChangeRequestStatus;
import org.openmetadata.schema.governance.changeRequest.MutationOp;
import org.openmetadata.schema.governance.changeRequest.MutationOpType;
import org.openmetadata.service.Entity;

/** Stable identifiers derived from a change request. */
public final class ChangeRequestKeys {
  private static final String SUBMITTED_SIGNAL = "changeRequestSubmitted-%s-%s";

  private ChangeRequestKeys() {}

  /** Unique while an intercepted request is pending; null otherwise so the unique index ignores it. */
  public static String activeInterceptKey(ChangeRequest request) {
    boolean active =
        request.getStatus() == ChangeRequestStatus.PENDING
            && request.getOrigin() == ChangeRequestOrigin.INTERCEPTED;
    return active
        ? activeInterceptKey(
            request.getEntityId(), request.getRequestedBy(), request.getDataProductId())
        : null;
  }

  public static String activeInterceptKey(UUID entityId, String requestedBy) {
    return "%s:%s".formatted(entityId, requestedBy);
  }

  static String activeInterceptKey(UUID entityId, String requestedBy, UUID productId) {
    return productId == null
        ? activeInterceptKey(entityId, requestedBy)
        : "data-product:%s:%s:%s"
            .formatted(entityId, productId, DigestUtils.sha256Hex(requestedBy));
  }

  static UUID dataProductScope(List<MutationOp> operations) {
    boolean membershipHeld = operations.stream().anyMatch(ChangeRequestKeys::heldMembership);
    UUID product = null;
    if (membershipHeld) {
      if (operations.size() != 1 || operations.getFirst().getOp() == MutationOpType.SET) {
        throw new BadRequestException(
            "Submit each data product membership change on its own for separate approval.");
      }
      product = UUID.fromString(operations.getFirst().getKey());
    }
    return product;
  }

  private static boolean heldMembership(MutationOp operation) {
    return Entity.FIELD_DATA_PRODUCTS.equals(operation.getField())
        && Boolean.TRUE.equals(operation.getGated());
  }

  /**
   * Flowable signal that starts one hook workflow for one entity type. Scoping it to the workflow
   * means a request reaches only the workflow that holds it; a suspended or undeployed workflow on
   * the same entity type cannot fail its delivery.
   */
  public static String submittedSignalId(String workflowName, String entityType) {
    return SUBMITTED_SIGNAL.formatted(workflowName, entityType);
  }
}
