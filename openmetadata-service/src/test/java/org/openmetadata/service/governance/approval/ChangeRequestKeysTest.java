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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import jakarta.ws.rs.BadRequestException;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.governance.changeRequest.ChangeRequest;
import org.openmetadata.schema.governance.changeRequest.ChangeRequestOrigin;
import org.openmetadata.schema.governance.changeRequest.ChangeRequestStatus;
import org.openmetadata.schema.governance.changeRequest.MutationOp;
import org.openmetadata.schema.governance.changeRequest.MutationOpType;
import org.openmetadata.service.Entity;

class ChangeRequestKeysTest {
  @Test
  void pendingMembershipKeySeparatesProductsAndRetainsLegacyScope() {
    UUID asset = UUID.randomUUID();
    UUID product = UUID.randomUUID();
    ChangeRequest request =
        new ChangeRequest()
            .withEntityId(asset)
            .withRequestedBy("steward")
            .withOrigin(ChangeRequestOrigin.INTERCEPTED)
            .withStatus(ChangeRequestStatus.PENDING)
            .withDataProductId(product);

    String first = ChangeRequestKeys.activeInterceptKey(request);
    assertEquals(first, ChangeRequestKeys.activeInterceptKey(request));
    request.setDataProductId(UUID.randomUUID());
    assertNotEquals(first, ChangeRequestKeys.activeInterceptKey(request));
    request.setDataProductId(product);
    request.setRequestedBy("other-steward");
    assertNotEquals(first, ChangeRequestKeys.activeInterceptKey(request));
    request.setDataProductId(null);
    assertEquals(asset + ":other-steward", ChangeRequestKeys.activeInterceptKey(request));
    request.setStatus(ChangeRequestStatus.REJECTED);
    assertNull(ChangeRequestKeys.activeInterceptKey(request));
    request.setStatus(ChangeRequestStatus.PENDING);
    request.setOrigin(ChangeRequestOrigin.EXPLICIT);
    assertNull(ChangeRequestKeys.activeInterceptKey(request));
  }

  @Test
  void scopesSingleHeldAddsAndRemovesButRejectsCombinedOrReplacementEdits() {
    UUID product = UUID.randomUUID();
    MutationOp membership =
        new MutationOp()
            .withField(Entity.FIELD_DATA_PRODUCTS)
            .withGated(true)
            .withOp(MutationOpType.ADD)
            .withKey(product.toString());
    MutationOp description =
        new MutationOp().withField("description").withGated(true).withOp(MutationOpType.SET);

    assertNull(ChangeRequestKeys.dataProductScope(List.of(description)));
    assertEquals(product, ChangeRequestKeys.dataProductScope(List.of(membership)));
    membership.setOp(MutationOpType.REMOVE);
    assertEquals(product, ChangeRequestKeys.dataProductScope(List.of(membership)));
    assertThrows(
        BadRequestException.class,
        () -> ChangeRequestKeys.dataProductScope(List.of(membership, description)));
    membership.setOp(MutationOpType.SET);
    assertThrows(
        BadRequestException.class, () -> ChangeRequestKeys.dataProductScope(List.of(membership)));
    membership.setGated(false);
    assertNull(ChangeRequestKeys.dataProductScope(List.of(membership, description)));
  }

  @Test
  void submittedSignalScopeIsBothWorkflowAndEntityType() {
    String signal = ChangeRequestKeys.submittedSignalId("ownerReview", "table");
    assertNotEquals(signal, ChangeRequestKeys.submittedSignalId("ownerReview", "topic"));
    assertNotEquals(signal, ChangeRequestKeys.submittedSignalId("otherReview", "table"));
  }
}
