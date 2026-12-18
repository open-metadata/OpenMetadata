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

import java.util.UUID;
import org.apache.commons.codec.digest.DigestUtils;
import org.openmetadata.schema.governance.changeRequest.ChangeRequest;
import org.openmetadata.schema.governance.changeRequest.ChangeRequestOrigin;
import org.openmetadata.schema.governance.changeRequest.ChangeRequestStatus;
import org.openmetadata.schema.utils.JsonUtils;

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
            request.getEntityId(), request.getRequestedBy(), request.getImpersonatedBy())
        : null;
  }

  static String activeInterceptKey(UUID entityId, String requestedBy, String impersonatedBy) {
    final String[] writer = {entityId.toString(), requestedBy, impersonatedBy};
    return "v2:" + DigestUtils.sha256Hex(JsonUtils.pojoToJson(writer));
  }

  static String legacyActiveInterceptKey(UUID entityId, String requestedBy) {
    return "%s:%s".formatted(entityId, requestedBy);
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
