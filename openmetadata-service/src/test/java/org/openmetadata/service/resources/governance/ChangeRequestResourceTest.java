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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import jakarta.ws.rs.BadRequestException;
import java.util.UUID;
import org.junit.jupiter.api.Test;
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
