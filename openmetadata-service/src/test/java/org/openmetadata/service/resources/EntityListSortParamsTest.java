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

package org.openmetadata.service.resources;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import jakarta.ws.rs.BadRequestException;
import org.junit.jupiter.api.Test;
import org.openmetadata.service.jdbi3.ListFilter;

class EntityListSortParamsTest {

  @Test
  void withoutSortByTheFilterKeepsTheNameOrder() {
    ListFilter filter = new EntityListSortParams(null, "asc").applyTo(new ListFilter());

    assertFalse(filter.isDisplayNameSort());
    assertNull(filter.getSortField());
  }

  @Test
  void displayNameSortCarriesANormalisedDirection() {
    ListFilter descending =
        new EntityListSortParams("displayName", "DESC").applyTo(new ListFilter());
    ListFilter defaulted = new EntityListSortParams("displayName", null).applyTo(new ListFilter());

    assertTrue(descending.isDisplayNameSort());
    assertTrue(descending.isDescending());
    assertEquals("asc", defaulted.getSortOrder());
    assertFalse(defaulted.isDescending());
  }

  @Test
  void anUnsupportedFieldOrDirectionIsABadRequest() {
    EntityListSortParams field = new EntityListSortParams("description", "asc");
    EntityListSortParams order = new EntityListSortParams("displayName", "sideways");

    assertThrows(BadRequestException.class, () -> field.applyTo(new ListFilter()));
    assertThrows(BadRequestException.class, () -> order.applyTo(new ListFilter()));
  }
}
