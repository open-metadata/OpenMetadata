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

package org.openmetadata.service.resources.ontology;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.util.UUID;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.MockedStatic;
import org.openmetadata.schema.entity.data.RelationshipType;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.RelationshipTypeRepository;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.seeding.SeedDataGate;

class RelationshipTypeSeedLoaderTest {
  @ParameterizedTest(name = "seeding due: {0}")
  @ValueSource(booleans = {true, false})
  void storedTypesAreAddedToSearchOnlyWhenSeedingIsDue(final boolean seedingDue)
      throws IOException {
    final RelationshipTypeRepository repository = mock(RelationshipTypeRepository.class);
    final SearchRepository search = mock(SearchRepository.class);
    final SeedDataGate gate = mock(SeedDataGate.class);
    final RelationshipType stored =
        new RelationshipType().withId(UUID.randomUUID()).withName("stored");
    when(repository.findByNameOrNull(anyString(), eq(Include.ALL))).thenReturn(stored);
    when(gate.shouldSeed()).thenReturn(seedingDue);

    try (MockedStatic<Entity> entity = mockStatic(Entity.class);
        MockedStatic<SeedDataGate> gates = mockStatic(SeedDataGate.class)) {
      entity.when(Entity::getSearchRepository).thenReturn(search);
      gates.when(SeedDataGate::getInstance).thenReturn(gate);

      RelationshipTypeSeedLoader.load(repository);
    }

    verify(search, seedingDue ? atLeastOnce() : never())
        .updateEntity(any(EntityReference.class), eq(Include.ALL));
    verify(repository, never()).create(any(), any());
  }
}
