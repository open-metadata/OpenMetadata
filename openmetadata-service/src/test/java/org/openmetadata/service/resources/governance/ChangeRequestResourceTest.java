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
import static org.mockito.Mockito.when;

import com.macasaet.fernet.Key;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.core.SecurityContext;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.governance.changeRequest.ChangeRequest;
import org.openmetadata.service.Entity;
import org.openmetadata.service.fernet.KeyRing;
import org.openmetadata.service.governance.approval.ChangeRequestVisibility;
import org.openmetadata.service.governance.approval.ChangeRequestVisibility.MembershipPage;
import org.openmetadata.service.governance.approval.ChangeRequestVisibility.MembershipPosition;
import org.openmetadata.service.governance.approval.ChangeRequestVisibility.MembershipQuery;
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
  void cursorExposesNoPositionAndIsBoundToCallerProductAndStatus() {
    final var codec = new MembershipRequestCursor(KeyRing.NONE);
    final var product = UUID.randomUUID();
    final var position = new MembershipPosition(12345L, UUID.randomUUID().toString());
    final var binding = new MembershipRequestCursor.Binding(product, true, "alice");
    final var after = codec.encode(position, binding);

    assertEquals(MembershipPosition.START, codec.decode(null, binding));
    assertEquals(position, codec.decode(after, binding));
    assertFalse(
        new String(Base64.getUrlDecoder().decode(after), StandardCharsets.ISO_8859_1)
            .contains(position.id()));
    assertThrows(BadRequestException.class, () -> codec.decode("not!base64", binding));
    assertThrows(
        BadRequestException.class,
        () -> codec.decode(RestUtil.encodeCursor("12345:" + position.id()), binding));
    assertThrows(
        BadRequestException.class,
        () -> codec.decode(after, new MembershipRequestCursor.Binding(product, false, "alice")));
    assertThrows(
        BadRequestException.class,
        () -> codec.decode(after, new MembershipRequestCursor.Binding(product, true, "bob")));
    assertThrows(
        BadRequestException.class,
        () ->
            codec.decode(
                after, new MembershipRequestCursor.Binding(UUID.randomUUID(), true, "alice")));
  }

  @Test
  void cursorRemainsReadableAcrossServersWithTheSamePrivateKey() {
    final var ring = KeyRing.parse(Key.generateKey(new SecureRandom()).serialise());
    final var binding = new MembershipRequestCursor.Binding(UUID.randomUUID(), false, "alice");
    final var position = new MembershipPosition(10L, UUID.randomUUID().toString());
    final var after = new MembershipRequestCursor(ring).encode(position, binding);

    assertEquals(position, new MembershipRequestCursor(ring).decode(after, binding));
    assertThrows(
        BadRequestException.class,
        () -> new MembershipRequestCursor(KeyRing.NONE).decode(after, binding));
  }

  @Test
  void historyReturnsAContinuationForAnEmptyPageAndConsumesItOnTheNextRequest() {
    final var authorizer = mock(Authorizer.class);
    final var context = mock(SecurityContext.class);
    final var resource = new ChangeRequestResource(authorizer);
    final var product = UUID.randomUUID();
    final var last = membershipRequest(12);
    final var boundary = new MembershipPosition(14, UUID.randomUUID().toString());
    when(context.getUserPrincipal()).thenReturn(() -> "alice");

    try (var visibility = mockStatic(ChangeRequestVisibility.class)) {
      visibility
          .when(
              () ->
                  ChangeRequestVisibility.listDataProductRequests(
                      authorizer,
                      context,
                      product,
                      new MembershipQuery(false, 2, MembershipPosition.START)))
          .thenReturn(new MembershipPage(List.of(), boundary));
      visibility
          .when(
              () ->
                  ChangeRequestVisibility.listDataProductRequests(
                      authorizer, context, product, new MembershipQuery(false, 2, boundary)))
          .thenReturn(new MembershipPage(List.of(last), null));

      final var page = resource.listMembershipHistory(context, product, 2, null);
      assertTrue(page.data().isEmpty());
      final var lastPage = resource.listMembershipHistory(context, product, 2, page.after());
      assertEquals(List.of(last), lastPage.data());
      assertNull(lastPage.after());
    }
  }

  @Test
  void productListingPagesTheVisibleOpenRequestsFromItsScope() {
    final var authorizer = mock(Authorizer.class);
    final var context = mock(SecurityContext.class);
    final var product = UUID.randomUUID();
    final var pending = membershipRequest(12);
    when(context.getUserPrincipal()).thenReturn(() -> "alice");

    try (var visibility = mockStatic(ChangeRequestVisibility.class)) {
      visibility
          .when(
              () ->
                  ChangeRequestVisibility.listDataProductRequests(
                      authorizer,
                      context,
                      product,
                      new MembershipQuery(true, 4, MembershipPosition.START)))
          .thenReturn(new MembershipPage(List.of(pending), null));

      assertEquals(
          List.of(pending),
          new ChangeRequestResource(authorizer)
              .listDataProductMembershipRequests(context, product, "open", 4, null)
              .data());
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
