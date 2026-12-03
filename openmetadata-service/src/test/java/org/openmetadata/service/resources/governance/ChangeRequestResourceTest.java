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

package org.openmetadata.service.resources.governance;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;

import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.core.SecurityContext;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.governance.changeRequest.ChangeRequest;
import org.openmetadata.service.Entity;
import org.openmetadata.service.governance.approval.ChangeRequestVisibility;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.util.RestUtil;

/**
 * Unit tests for the {@code statusGroup} query param parsing in {@link ChangeRequestResource}. The
 * param is a single group token the server owns; {@code open} selects the open (Pending/Approved)
 * set, anything else surfaces a 400 so a caller sees a clear error instead of an opaque empty
 * result.
 */
class ChangeRequestResourceTest {

  @Test
  void historyCursorRoundTripsItsTimestampAndTieBreaker() {
    String id = UUID.randomUUID().toString();
    var cursor = ChangeRequestResource.parseHistoryCursor(RestUtil.encodeCursor("12345:" + id));

    assertEquals(12345L, cursor.time());
    assertEquals(id, cursor.id());
    assertEquals(Long.MAX_VALUE, ChangeRequestResource.parseHistoryCursor("").time());
  }

  @Test
  void malformedHistoryCursorIsBadRequest() {
    assertThrows(
        BadRequestException.class, () -> ChangeRequestResource.parseHistoryCursor("not!base64"));
    assertThrows(
        BadRequestException.class,
        () -> ChangeRequestResource.parseHistoryCursor(RestUtil.encodeCursor("12:not-a-uuid")));
    assertThrows(
        BadRequestException.class,
        () -> ChangeRequestResource.parseHistoryCursor(RestUtil.encodeCursor("12")));
  }

  @Test
  void membershipHistoryUsesLastReturnedRowAsCursorAndOmitsTheLookahead() {
    final var authorizer = mock(Authorizer.class);
    final var context = mock(SecurityContext.class);
    final var resource = new ChangeRequestResource(authorizer);
    final var product = UUID.randomUUID();
    final var newest = membershipRequest(12);
    final var second = membershipRequest(12);
    final var last = membershipRequest(10);
    final var expectedCursor = RestUtil.encodeCursor("12:" + second.getId());

    try (var visibility = mockStatic(ChangeRequestVisibility.class)) {
      visibility
          .when(
              () ->
                  ChangeRequestVisibility.listDataProductHistory(
                      authorizer, context, product, 2, Long.MAX_VALUE, ""))
          .thenReturn(List.of(newest, second, last));
      visibility
          .when(
              () ->
                  ChangeRequestVisibility.listDataProductHistory(
                      authorizer, context, product, 2, 12L, second.getId().toString()))
          .thenReturn(List.of(last));

      final var page = resource.listMembershipHistory(context, product, 2, null);
      assertEquals(List.of(newest, second), page.data());
      assertEquals(expectedCursor, page.after());
      final var lastPage = resource.listMembershipHistory(context, product, 2, page.after());
      assertEquals(List.of(last), lastPage.data());
      assertNull(lastPage.after());
    }
  }

  @Test
  void productListingReturnsOnlyTheVisibleOpenRequestsFromItsScope() {
    final var authorizer = mock(Authorizer.class);
    final var context = mock(SecurityContext.class);
    final var product = UUID.randomUUID();
    final var pending = membershipRequest(12);
    try (var visibility = mockStatic(ChangeRequestVisibility.class)) {
      visibility
          .when(
              () ->
                  ChangeRequestVisibility.listForDataProduct(authorizer, context, product, 4, true))
          .thenReturn(List.of(pending));

      assertEquals(
          List.of(pending),
          new ChangeRequestResource(authorizer)
              .listDataProductMembershipRequests(context, product, "open", 4)
              .getData());
    }
  }

  private static ChangeRequest membershipRequest(long updatedAt) {
    return new ChangeRequest()
        .withId(UUID.randomUUID())
        .withEntityType(Entity.TABLE)
        .withUpdatedAt(updatedAt);
  }

  @Test
  void nullParamYieldsNoFilter() {
    assertFalse(ChangeRequestResource.parseStatusGroup(null));
  }

  @Test
  void blankParamYieldsNoFilter() {
    assertFalse(ChangeRequestResource.parseStatusGroup(""));
    assertFalse(ChangeRequestResource.parseStatusGroup("   "));
  }

  @Test
  void openGroupIsParsed() {
    assertTrue(ChangeRequestResource.parseStatusGroup("open"));
  }

  @Test
  void openGroupIsCaseInsensitiveAndTrimmed() {
    assertTrue(ChangeRequestResource.parseStatusGroup("  Open  "));
    assertTrue(ChangeRequestResource.parseStatusGroup("OPEN"));
  }

  @Test
  void unknownGroupThrowsBadRequest() {
    BadRequestException e =
        assertThrows(
            BadRequestException.class, () -> ChangeRequestResource.parseStatusGroup("Nope"));
    assertTrue(e.getMessage().contains("Nope"));
    assertTrue(e.getMessage().contains("open"));
  }

  @Test
  void closedGroupIsNotSupported() {
    // Only the open group is exposed; a closed group is a 400 rather than a silent empty page.
    BadRequestException e =
        assertThrows(
            BadRequestException.class, () -> ChangeRequestResource.parseStatusGroup("closed"));
    assertTrue(e.getMessage().contains("closed"));
  }
}
