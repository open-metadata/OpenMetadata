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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import jakarta.ws.rs.core.SecurityContext;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.MockedConstruction;
import org.mockito.Mockito;
import org.openmetadata.schema.entity.data.OntologyChangeSet;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.security.AuthorizationException;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.policyevaluator.OperationContext;
import org.openmetadata.service.security.policyevaluator.ResourceContext;
import org.openmetadata.service.security.policyevaluator.ResourceContextInterface;

class OntologyChangeSetReadAccessTest {
  private static final SecurityContext CALLER = Mockito.mock(SecurityContext.class);

  @Test
  void aCallerWhoMayEditTheOntologyMayReadItsDraft() {
    try (MockedConstruction<ResourceContext> ignored =
        Mockito.mockConstruction(ResourceContext.class)) {
      assertTrue(
          OntologyChangeSetReadAccess.mayRead(
              grantingOnly(Entity.ONTOLOGY), CALLER, OntologyChangeSetReadAccessTest::draft));
    }
  }

  @Test
  void aCallerRefusedTheOntologyMayNotReadItsDraft() {
    try (MockedConstruction<ResourceContext> ignored =
        Mockito.mockConstruction(ResourceContext.class)) {
      assertFalse(
          OntologyChangeSetReadAccess.mayRead(
              grantingOnly(Entity.GLOSSARY), CALLER, OntologyChangeSetReadAccessTest::draft));
    }
  }

  @Test
  void aDraftThatCannotBeLoadedIsNotShown() {
    assertFalse(
        OntologyChangeSetReadAccess.mayRead(
            grantingOnly(Entity.ONTOLOGY),
            CALLER,
            () -> {
              throw new EntityNotFoundException("gone");
            }));
  }

  @Test
  void aScopeThatNoLongerExistsIsNotShown() {
    final Authorizer missingScope = Mockito.mock(Authorizer.class);
    Mockito.doThrow(new EntityNotFoundException("ontology gone"))
        .when(missingScope)
        .authorize(
            Mockito.any(SecurityContext.class),
            Mockito.any(OperationContext.class),
            Mockito.any(ResourceContextInterface.class));

    try (MockedConstruction<ResourceContext> ignored =
        Mockito.mockConstruction(ResourceContext.class)) {
      assertFalse(
          OntologyChangeSetReadAccess.mayRead(
              missingScope, CALLER, OntologyChangeSetReadAccessTest::draft));
    }
  }

  @Test
  void aHistoryKeepsTheSnapshotsOfReadableDraftsAndDecidesEachDraftOnce() {
    final OntologyChangeSet readable = draft();
    final OntologyChangeSet unreadable = draft();
    final OntologyChangeSet gone = draft();
    final List<OntologyChangeSet> snapshots =
        List.of(readable, unreadable, readable, gone, unreadable, readable, gone);
    final Map<UUID, Integer> loads = new HashMap<>();
    final Map<Object, Object> scopeOf = new IdentityHashMap<>();
    final Authorizer authorizer = refusing(scopeOf, unreadable.getOntology().getId());

    try (MockedConstruction<ResourceContext> ignored =
        Mockito.mockConstruction(
            ResourceContext.class,
            (context, creation) -> scopeOf.put(context, creation.arguments().get(1)))) {
      final List<OntologyChangeSet> kept =
          OntologyChangeSetReadAccess.readable(
              authorizer,
              CALLER,
              snapshots,
              id -> {
                loads.merge(id, 1, Integer::sum);
                if (id.equals(gone.getId())) {
                  throw new EntityNotFoundException("gone");
                }
                return snapshots.stream().filter(s -> s.getId().equals(id)).findFirst().get();
              });

      assertEquals(List.of(readable, readable, readable), kept);
    }
    assertEquals(Map.of(readable.getId(), 1, unreadable.getId(), 1, gone.getId(), 1), loads);
  }

  private static Authorizer refusing(final Map<Object, Object> scopeOf, final UUID ontologyId) {
    final Authorizer authorizer = Mockito.mock(Authorizer.class);
    Mockito.doAnswer(
            call -> {
              if (ontologyId.equals(scopeOf.get(call.getArgument(2)))) {
                throw new AuthorizationException("denied");
              }
              return null;
            })
        .when(authorizer)
        .authorize(
            Mockito.any(SecurityContext.class),
            Mockito.any(OperationContext.class),
            Mockito.any(ResourceContextInterface.class));
    return authorizer;
  }

  private static OntologyChangeSet draft() {
    return new OntologyChangeSet()
        .withId(UUID.randomUUID())
        .withOntology(new EntityReference().withId(UUID.randomUUID()).withType(Entity.ONTOLOGY))
        .withOperations(List.of());
  }

  private static Authorizer grantingOnly(final String resource) {
    final Authorizer authorizer = Mockito.mock(Authorizer.class);
    Mockito.doAnswer(
            call -> {
              final OperationContext operation = call.getArgument(1);
              final boolean granted =
                  resource.equals(operation.getResource())
                      && operation.getOperations(null).equals(List.of(MetadataOperation.EDIT_ALL));
              if (!granted) {
                throw new AuthorizationException("denied");
              }
              return null;
            })
        .when(authorizer)
        .authorize(
            Mockito.any(SecurityContext.class),
            Mockito.any(OperationContext.class),
            Mockito.any(ResourceContextInterface.class));
    return authorizer;
  }
}
