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

package org.openmetadata.csv;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import jakarta.ws.rs.core.Response;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.service.Entity;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.util.RestUtil.PutResponse;

class CsvSearchBatchTest {
  @AfterEach
  void clearAnyDanglingScope() {
    SearchRepository.clearSearchWriteDeferred();
  }

  @Test
  void test_defersTargetEntitySearchWritesAndRunsCascadeWritesInline() {
    final User user = new User().withId(UUID.randomUUID()).withFullyQualifiedName("alice");
    final AtomicBoolean userInlineWriteRan = new AtomicBoolean(false);
    final AtomicBoolean teamCascadeWriteRan = new AtomicBoolean(false);

    final CsvSearchBatch batch = CsvSearchBatch.open(Entity.USER);
    assertTrue(SearchRepository.isSearchWriteDeferralActive());

    batch.execute(
        user,
        () -> {
          SearchRepository.deferOrRunSearchWrite(
              () -> userInlineWriteRan.set(true),
              SearchRepository.UPDATE_ENTITY_INDEX_OPERATION,
              user.getId().toString(),
              user.getFullyQualifiedName(),
              Entity.USER);
          SearchRepository.deferOrRunSearchWrite(
              () -> teamCascadeWriteRan.set(true),
              "propagateTeamMembers",
              UUID.randomUUID().toString(),
              "Engineering",
              Entity.TEAM);
          return new PutResponse<>(Response.Status.OK, user, EventType.ENTITY_UPDATED);
        },
        PutResponse::getEntity);

    assertFalse(userInlineWriteRan.get());
    assertFalse(teamCascadeWriteRan.get());

    final List<EntityInterface<?>> toBulkIndex = batch.close();

    assertFalse(SearchRepository.isSearchWriteDeferralActive());
    assertEquals(List.of(user), toBulkIndex);
    assertFalse(userInlineWriteRan.get());
    assertTrue(teamCascadeWriteRan.get());
  }

  @Test
  void test_discardsCapturedWritesWhenWriteThrows() {
    final User user = new User().withId(UUID.randomUUID()).withFullyQualifiedName("failing");
    final CsvSearchBatch batch = CsvSearchBatch.open(Entity.USER);

    assertThrows(
        IllegalStateException.class,
        () ->
            batch.<PutResponse<User>>execute(
                user,
                () -> {
                  SearchRepository.deferOrRunSearchWrite(
                      () -> {},
                      SearchRepository.UPDATE_ENTITY_INDEX_OPERATION,
                      user.getId().toString(),
                      user.getFullyQualifiedName(),
                      Entity.USER);
                  throw new IllegalStateException("db write failed");
                },
                PutResponse::getEntity));

    assertTrue(batch.close().isEmpty());
    assertFalse(SearchRepository.isSearchWriteDeferralActive());
  }
}
