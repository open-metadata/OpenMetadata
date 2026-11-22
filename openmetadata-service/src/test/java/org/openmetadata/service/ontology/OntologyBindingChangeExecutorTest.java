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

package org.openmetadata.service.ontology;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.net.URI;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.type.OntologyBindingAssetType;
import org.openmetadata.schema.type.OntologyBindingChange;
import org.openmetadata.schema.type.OntologyChangeOperation;
import org.openmetadata.schema.type.OntologyChangeOperationType;
import org.openmetadata.service.exception.PreconditionFailedException;
import org.openmetadata.service.jdbi3.OntologyConceptBindingDAO.BindingRow;

/** Which binding revision a binding operation must have been built against to be written. */
class OntologyBindingChangeExecutorTest {
  private static final UUID OPERATION_ID = UUID.fromString("7a1c0f5e-3f0b-4f43-9a5c-6a0d6de0b001");
  private static final UUID TABLE_ID = UUID.fromString("9d2f6f0a-51b7-4b0e-8a44-0f4a4a1c0002");
  private static final UUID CLASS_ID = UUID.fromString("5b0e7a52-9d1c-4f0e-b7a1-2c3d4e5f0003");
  private static final BindingRow BOUND =
      new BindingRow(
          UUID.randomUUID(), TABLE_ID, OntologyBindingAssetType.TABLE, "hash", List.of());
  private static final String STALE =
      "The binding of class https://example.org/sales/Customer to table "
          + TABLE_ID
          + " changed since operation '"
          + OPERATION_ID
          + "' was built: the operation carries ";

  @Test
  void anOperationBuiltAgainstTheCurrentRevisionCommitsTheNextOne() {
    assertEquals(4L, guard(3.0).next(3L, BOUND));
    assertEquals(1L, guard(0.0).next(0L, null));
  }

  @Test
  void anOperationThatBindsANewTableCarriesNoRevision() {
    assertEquals(8L, guard(null).next(7L, null));
  }

  @Test
  void aSetThatWritesTwoBindingsOfOneClassIsJudgedAgainstTheRevisionBeforeItsFirstWrite() {
    final Map<UUID, Long> revisionsBefore = new HashMap<>();

    assertEquals(4L, guard(3.0, revisionsBefore).next(3L, BOUND));
    assertEquals(5L, guard(3.0, revisionsBefore).next(4L, BOUND));
    assertEquals(6L, guard(null, revisionsBefore).next(5L, null));
    final PreconditionFailedException refusal =
        assertThrows(
            PreconditionFailedException.class, () -> guard(2.0, revisionsBefore).next(6L, BOUND));

    assertEquals(
        STALE + "binding revision 2 and the class is at binding revision 3", refusal.getMessage());
  }

  @Test
  void anOperationBuiltAgainstAnEarlierRevisionIsRefusedWithItsBindingNamed() {
    final PreconditionFailedException refusal =
        assertThrows(PreconditionFailedException.class, () -> guard(3.0).next(4L, BOUND));

    assertEquals(
        STALE + "binding revision 3 and the class is at binding revision 4", refusal.getMessage());
    assertEquals(412, refusal.getResponse().getStatus());
  }

  @Test
  void anOperationBuiltBeforeItsTableWasBoundIsRefusedOnceTheTableIsBound() {
    final PreconditionFailedException refusal =
        assertThrows(PreconditionFailedException.class, () -> guard(null).next(2L, BOUND));

    assertEquals(
        STALE + "no binding revision and the class is at binding revision 2", refusal.getMessage());
    assertEquals(412, refusal.getResponse().getStatus());
  }

  /** The guard of an operation that is the first of its set to write to the class. */
  private static OntologyConceptBindingService.RevisionGuard guard(final Double builtAgainst) {
    return guard(builtAgainst, new HashMap<>());
  }

  private static OntologyConceptBindingService.RevisionGuard guard(
      final Double builtAgainst, final Map<UUID, Long> revisionsBefore) {
    return OntologyBindingChangeExecutor.revisionGuard(
        new OntologyChangeOperation()
            .withId(OPERATION_ID)
            .withOperationType(OntologyChangeOperationType.UPSERT_BINDING)
            .withBaseVersion(builtAgainst)
            .withBinding(
                new OntologyBindingChange()
                    .withClassIri(URI.create("https://example.org/sales/Customer"))
                    .withTableId(TABLE_ID)),
        CLASS_ID,
        revisionsBefore);
  }
}
