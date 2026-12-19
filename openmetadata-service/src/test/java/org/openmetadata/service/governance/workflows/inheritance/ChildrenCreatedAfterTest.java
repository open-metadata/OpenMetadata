/*
 *  Copyright 2026 Collate
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */
package org.openmetadata.service.governance.workflows.inheritance;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openmetadata.service.jdbi3.EntityDAO.VersionStamp;

class ChildrenCreatedAfterTest {
  private static final long CHANGED_AT = 1_000L;

  @Test
  void aChildStillAtItsFirstVersionAndWrittenAfterTheChangeWasCreatedAfterIt() {
    VersionStamp created = new VersionStamp(UUID.randomUUID(), 0.1, CHANGED_AT + 1);

    assertEquals(
        Set.of(created.id()),
        ChildrenCreatedAfter.createdAfter(List.of(created), Map.of(), CHANGED_AT));
  }

  @Test
  void aChildWhoseFirstVersionIsAfterTheChangeWasCreatedAfterIt() {
    VersionStamp updated = new VersionStamp(UUID.randomUUID(), 0.2, CHANGED_AT + 5);

    assertEquals(
        Set.of(updated.id()),
        ChildrenCreatedAfter.createdAfter(
            List.of(updated), Map.of(updated.id(), CHANGED_AT + 1), CHANGED_AT));
  }

  @Test
  void aChildCreatedBeforeTheChangeStarts() {
    VersionStamp untouched = new VersionStamp(UUID.randomUUID(), 0.1, CHANGED_AT - 1);
    VersionStamp editedSince = new VersionStamp(UUID.randomUUID(), 0.3, CHANGED_AT + 5);

    assertTrue(
        ChildrenCreatedAfter.createdAfter(
                List.of(untouched, editedSince),
                Map.of(editedSince.id(), CHANGED_AT - 10),
                CHANGED_AT)
            .isEmpty());
  }

  @Test
  void aChildWhoseCreationTimeIsUnknownStarts() {
    VersionStamp noFirstVersion = new VersionStamp(UUID.randomUUID(), 0.2, CHANGED_AT + 5);
    VersionStamp noTime = new VersionStamp(UUID.randomUUID(), 0.1, null);

    assertTrue(
        ChildrenCreatedAfter.createdAfter(List.of(noFirstVersion, noTime), Map.of(), CHANGED_AT)
            .isEmpty());
  }
}
