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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.PATCH;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.core.SecurityContext;
import java.lang.reflect.Method;
import java.net.URI;
import java.security.Principal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.MockedConstruction;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.openmetadata.schema.api.data.DeclineOntologyDefinitions;
import org.openmetadata.schema.api.data.MatchOntologyDeclinedDefinitions;
import org.openmetadata.schema.entity.data.OntologyChangeSet;
import org.openmetadata.schema.entity.data.OntologyConcept;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.OntologyChangeOperation;
import org.openmetadata.schema.type.OntologyChangeOperationType;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.OntologyChangeSetRepository;
import org.openmetadata.service.jdbi3.OntologyDeclinedDefinitionDAO;
import org.openmetadata.service.security.AuthorizationException;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.policyevaluator.OperationContext;
import org.openmetadata.service.security.policyevaluator.ResourceContext;
import org.openmetadata.service.security.policyevaluator.ResourceContextInterface;
import org.openmetadata.service.util.EntityUtil.Fields;

/**
 * The declined-definition endpoints return or store the IRIs of a change set's operations, so each
 * asks the right that reading those operations needs before it reads or writes anything. A new
 * endpoint on the path fails this test until its row is added below, and the rows are then held to
 * their word by calling each endpoint with a caller the authorizer refuses.
 */
class OntologyDeclinedDefinitionRightsTest {
  private static final String BASE = "/v1/ontologies/{id}/declinedDefinitions";
  private static final String DRAFT_READ = "EditAll on the ontology";

  private static final Map<String, String> RIGHT_OF =
      Map.of(
          "POST " + BASE,
          "EditAll on the change set, then "
              + DRAFT_READ
              + " that owns it, then the ontology match",
          "GET " + BASE,
          DRAFT_READ,
          "POST " + BASE + "/match",
          DRAFT_READ);

  private final UUID ontologyId = UUID.randomUUID();
  private final UUID otherOntologyId = UUID.randomUUID();
  private final UUID changeSetId = UUID.randomUUID();
  private final SecurityContext caller = Mockito.mock(SecurityContext.class);

  /** A decision of the mocked authorizer: the resource type, its id and the operation asked. */
  private record Asked(String resourceType, Object scope, MetadataOperation operation) {}

  @Test
  void everyDeclinedDefinitionEndpointStatesItsRight() {
    final Map<String, Method> endpoints = new TreeMap<>();
    for (final Method method : OntologyResource.class.getMethods()) {
      final String endpoint = endpointOf(method);
      if (endpoint != null && endpoint.contains("declinedDefinitions")) {
        endpoints.put(endpoint, method);
      }
    }

    assertEquals(RIGHT_OF.keySet(), endpoints.keySet());
    RIGHT_OF.forEach((endpoint, right) -> assertFalse(right.isBlank(), endpoint));
  }

  @Test
  void aCallerRefusedTheDraftReadStoresNothingAndLearnsNothing() {
    final Scene scene = new Scene(ontologyId, Set.of(ontologyId));

    try (Scene.Open ignored = scene.open()) {
      assertThrows(
          AuthorizationException.class,
          () -> scene.endpoint().decline(caller, ontologyId, scene.request()));
    }

    assertEquals(
        List.of(
            new Asked(Entity.ONTOLOGY_CHANGE_SET, changeSetId, MetadataOperation.EDIT_ALL),
            new Asked(Entity.ONTOLOGY, ontologyId, MetadataOperation.EDIT_ALL)),
        scene.asked);
    Mockito.verifyNoInteractions(scene.dao);
  }

  @Test
  void aChangeSetOfAnotherOntologyIsRefusedTheReadBeforeItIsRefusedTheMismatch() {
    final Scene scene = new Scene(otherOntologyId, Set.of(otherOntologyId));

    try (Scene.Open ignored = scene.open()) {
      assertThrows(
          AuthorizationException.class,
          () -> scene.endpoint().decline(caller, ontologyId, scene.request()));
    }

    assertEquals(
        new Asked(Entity.ONTOLOGY, otherOntologyId, MetadataOperation.EDIT_ALL),
        scene.asked.getLast());
    Mockito.verifyNoInteractions(scene.dao);
  }

  @Test
  void aCallerWhoMayReadTheChangeSetOfAnotherOntologyIsToldItDoesNotBelong() {
    final Scene scene = new Scene(otherOntologyId, Set.of());

    try (Scene.Open ignored = scene.open()) {
      final BadRequestException refusal =
          assertThrows(
              BadRequestException.class,
              () -> scene.endpoint().decline(caller, ontologyId, scene.request()));
      assertEquals(
          "Change set '" + changeSetId + "' does not belong to ontology '" + ontologyId + "'",
          refusal.getMessage());
    }

    Mockito.verifyNoInteractions(scene.dao);
  }

  @Test
  void aCallerWhoMayReadTheChangeSetDeclinesItsOperation() {
    final Scene scene = new Scene(ontologyId, Set.of());

    try (Scene.Open ignored = scene.open()) {
      assertEquals(
          1, scene.endpoint().decline(caller, ontologyId, scene.request()).getRecords().size());
    }

    Mockito.verify(scene.dao).insertIfAbsent(Mockito.any());
  }

  @Test
  void listAndMatchAskTheDraftReadRightOnTheOntologyBeforeTheyReadAnything() {
    final Scene scene = new Scene(ontologyId, Set.of(ontologyId));

    try (Scene.Open ignored = scene.open()) {
      assertThrows(
          AuthorizationException.class, () -> scene.endpoint().list(caller, ontologyId, 50, null));
      assertThrows(
          AuthorizationException.class,
          () ->
              scene
                  .endpoint()
                  .match(
                      caller,
                      ontologyId,
                      new MatchOntologyDeclinedDefinitions().withCandidates(List.of())));
    }

    assertEquals(
        List.of(
            new Asked(Entity.ONTOLOGY, ontologyId, MetadataOperation.EDIT_ALL),
            new Asked(Entity.ONTOLOGY, ontologyId, MetadataOperation.EDIT_ALL)),
        scene.asked);
    Mockito.verifyNoInteractions(scene.dao);
  }

  /**
   * One change set holding one concept, owned by {@code changeSetOntology}, and an authorizer that
   * refuses the draft read right on the ontologies it is given.
   */
  private final class Scene {
    final List<Asked> asked = new ArrayList<>();
    final OntologyDeclinedDefinitionDAO dao = Mockito.mock(OntologyDeclinedDefinitionDAO.class);
    private final Authorizer authorizer = Mockito.mock(Authorizer.class);
    private final OntologyChangeSet changeSet;
    private final UUID operationId = UUID.randomUUID();

    Scene(final UUID changeSetOntology, final Set<UUID> refusedOntologies) {
      changeSet =
          new OntologyChangeSet()
              .withId(changeSetId)
              .withOntology(new EntityReference().withId(changeSetOntology).withType("ontology"))
              .withOperations(
                  List.of(
                      new OntologyChangeOperation()
                          .withId(operationId)
                          .withOperationType(OntologyChangeOperationType.UPSERT_CONCEPT)
                          .withConcept(
                              new OntologyConcept()
                                  .withId(UUID.randomUUID())
                                  .withName("Order")
                                  .withIri(URI.create("https://example.org/sales/Order")))));
      Mockito.doAnswer(
              call -> {
                final ResourceContextInterface context = call.getArgument(2);
                final OperationContext operation = call.getArgument(1);
                final Object scope = scopes.get(context);
                asked.add(
                    new Asked(
                        context.getResource(), scope, operation.getOperations(context).getFirst()));
                if (Entity.ONTOLOGY.equals(context.getResource())
                    && refusedOntologies.contains(scope)) {
                  throw new AuthorizationException("denied");
                }
                return null;
              })
          .when(authorizer)
          .authorize(
              Mockito.any(SecurityContext.class),
              Mockito.any(OperationContext.class),
              Mockito.any(ResourceContextInterface.class));
      final Principal principal = Mockito.mock(Principal.class);
      Mockito.when(principal.getName()).thenReturn("editor");
      Mockito.when(caller.getUserPrincipal()).thenReturn(principal);
    }

    private final Map<Object, Object> scopes = new java.util.IdentityHashMap<>();

    DeclineOntologyDefinitions request() {
      return new DeclineOntologyDefinitions()
          .withChangeSetId(changeSetId)
          .withOperationIds(Set.of(operationId));
    }

    OntologyDeclinedDefinitionEndpoint endpoint() {
      return new OntologyDeclinedDefinitionEndpoint(authorizer);
    }

    Open open() {
      final MockedStatic<Entity> entity = Mockito.mockStatic(Entity.class);
      final CollectionDAO collection = Mockito.mock(CollectionDAO.class);
      Mockito.when(collection.ontologyDeclinedDefinitionDAO()).thenReturn(dao);
      entity.when(Entity::getCollectionDAO).thenReturn(collection);
      final OntologyChangeSetRepository repository =
          Mockito.mock(OntologyChangeSetRepository.class);
      Mockito.when(repository.getFields("operations")).thenReturn(Mockito.mock(Fields.class));
      Mockito.when(
              repository.get(
                  Mockito.isNull(),
                  Mockito.eq(changeSetId),
                  Mockito.any(Fields.class),
                  Mockito.eq(Include.ALL),
                  Mockito.eq(false)))
          .thenReturn(changeSet);
      entity
          .when(() -> Entity.getEntityRepository(Entity.ONTOLOGY_CHANGE_SET))
          .thenReturn(repository);
      final MockedConstruction<ResourceContext> contexts =
          Mockito.mockConstruction(
              ResourceContext.class,
              (context, creation) -> {
                scopes.put(context, creation.arguments().get(1));
                Mockito.when(context.getResource())
                    .thenReturn((String) creation.arguments().get(0));
              });
      return new Open(entity, contexts);
    }

    record Open(MockedStatic<Entity> entity, MockedConstruction<ResourceContext> contexts)
        implements AutoCloseable {
      @Override
      public void close() {
        contexts.close();
        entity.close();
      }
    }
  }

  private static String endpointOf(final Method method) {
    final String verb = verbOf(method);
    final Path own = method.getAnnotation(Path.class);
    final Path base = OntologyResource.class.getAnnotation(Path.class);
    return verb == null ? null : verb + " " + base.value() + (own == null ? "" : own.value());
  }

  private static String verbOf(final Method method) {
    String verb = null;
    verb = method.isAnnotationPresent(GET.class) ? "GET" : verb;
    verb = method.isAnnotationPresent(POST.class) ? "POST" : verb;
    verb = method.isAnnotationPresent(PUT.class) ? "PUT" : verb;
    verb = method.isAnnotationPresent(DELETE.class) ? "DELETE" : verb;
    verb = method.isAnnotationPresent(PATCH.class) ? "PATCH" : verb;
    return verb;
  }
}
