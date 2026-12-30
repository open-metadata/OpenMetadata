/*
 *  Copyright 2021 Collate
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

package org.openmetadata.service.events;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;

import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.container.ContainerResponseContext;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.openmetadata.schema.entity.ai.Env;
import org.openmetadata.schema.entity.ai.McpConnectionConfig;
import org.openmetadata.schema.entity.ai.McpServer;
import org.openmetadata.schema.entity.data.DataContract;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.entity.datacontract.DataContractResult;
import org.openmetadata.schema.entity.teams.AuthenticationMechanism;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.ContractExecutionStatus;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.secrets.masker.PasswordEntityMasker;
import org.openmetadata.service.security.auth.CatalogSecurityContext;
import org.openmetadata.service.util.RestUtil;

class ChangeEventsTest {

  @Test
  void mcpEventsMaskConnectionsWithoutMutatingStoredEntities() {
    final McpServer server =
        new McpServer()
            .withId(UUID.randomUUID())
            .withName("mcp")
            .withVersion(0.2)
            .withConnectionConfig(
                new McpConnectionConfig()
                    .withUrl("https://secret.example.com")
                    .withArgs(List.of("secret-argument"))
                    .withEnv(new Env().withAdditionalProperty("SETTING", "secret-env")))
            .withChangeDescription(
                new ChangeDescription()
                    .withPreviousVersion(0.1)
                    .withFieldsUpdated(
                        List.of(
                            new FieldChange()
                                .withName("connectionConfig")
                                .withOldValue("old-secret")
                                .withNewValue("new-secret"))));
    final String original = JsonUtils.pojoToJson(server);

    final ContainerResponseContext unchanged = updateResponse(server);
    when(unchanged.getHeaderString(RestUtil.CHANGE_CUSTOM_HEADER))
        .thenReturn(EventType.ENTITY_NO_CHANGE.value());
    assertTrue(ChangeEvents.getChangeEventFromResponseContext(unchanged, "admin").isEmpty());

    final ChangeEvent event =
        ChangeEvents.createChangeEventForEntity("admin", EventType.ENTITY_UPDATED, server);

    assertFalse(JsonUtils.pojoToJson(event).contains("secret"));
    assertEquals(
        PasswordEntityMasker.PASSWORD_MASK,
        event.getChangeDescription().getFieldsUpdated().getFirst().getNewValue());
    assertEquals(original, JsonUtils.pojoToJson(server));
  }

  @Test
  void maskedResponseSerializesTheViewAndRecordsTheOriginalChange() {
    ChangeDescription change =
        new ChangeDescription()
            .withPreviousVersion(0.1)
            .withFieldsUpdated(
                List.of(new FieldChange().withName("description").withNewValue("updated")));
    Glossary original =
        new Glossary()
            .withId(UUID.randomUUID())
            .withName("sales")
            .withFullyQualifiedName("sales")
            .withVersion(0.2)
            .withDescription("updated")
            .withChangeDescription(change);
    Glossary masked =
        JsonUtils.deepCopy(original, Glossary.class)
            .withDescription(null)
            .withChangeDescription(null);
    RestUtil.MaskedEntity<Glossary> body = new RestUtil.MaskedEntity<>(original, masked);
    ContainerResponseContext response = mock(ContainerResponseContext.class);
    when(response.hasEntity()).thenReturn(true);
    when(response.getEntity()).thenReturn(body);
    when(response.getHeaderString(RestUtil.CHANGE_CUSTOM_HEADER))
        .thenReturn(EventType.ENTITY_UPDATED.value());

    ChangeEvent event =
        ChangeEvents.getChangeEventFromResponseContext(response, "editor").orElseThrow();

    assertEquals(JsonUtils.pojoToJsonNode(masked), JsonUtils.pojoToJsonNode(body));
    assertEquals(change, event.getChangeDescription());
    assertSame(original, event.getEntity());
  }

  @Test
  void deleteEventsAreDatedAtTheDeleteNotTheLastEdit() {
    long lastEditedAt = System.currentTimeMillis() - 30L * 24 * 60 * 60 * 1000;
    Glossary glossary =
        new Glossary()
            .withId(UUID.randomUUID())
            .withName("sales")
            .withFullyQualifiedName("sales")
            .withVersion(0.2)
            .withUpdatedAt(lastEditedAt);

    long before = System.currentTimeMillis();
    ChangeEvent deleted =
        ChangeEvents.createChangeEventForEntity("admin", EventType.ENTITY_DELETED, glossary);
    ChangeEvent updated =
        ChangeEvents.createChangeEventForEntity("admin", EventType.ENTITY_UPDATED, glossary);

    assertTrue(deleted.getTimestamp() >= before, "delete dated " + deleted.getTimestamp());
    assertEquals(lastEditedAt, updated.getTimestamp());
    assertEquals(lastEditedAt, glossary.getUpdatedAt());
  }

  @Test
  void hardDeleteEventsDoNotCarryTheLastEdit() {
    ChangeDescription lastEdit =
        new ChangeDescription()
            .withPreviousVersion(0.1)
            .withFieldsAdded(
                List.of(new FieldChange().withName("description").withNewValue("edited")));
    Glossary glossary =
        new Glossary()
            .withId(UUID.randomUUID())
            .withName("sales")
            .withFullyQualifiedName("sales")
            .withVersion(0.2)
            .withChangeDescription(lastEdit);

    ChangeEvent deleted =
        ChangeEvents.createChangeEventForEntity("admin", EventType.ENTITY_DELETED, glossary);
    ChangeEvent softDeleted =
        ChangeEvents.createChangeEventForEntity("admin", EventType.ENTITY_SOFT_DELETED, glossary);

    assertNull(deleted.getChangeDescription());
    assertTrue(ChangeEvents.getUpdatedField(deleted).isEmpty());
    assertEquals(0.2, deleted.getPreviousVersion());
    assertEquals(0.2, deleted.getCurrentVersion());
    assertEquals(lastEdit, softDeleted.getChangeDescription());
    assertEquals(0.1, softDeleted.getPreviousVersion());
  }

  @Test
  void storedEventsKeepTheirPreviousVersion() {
    Glossary glossary =
        new Glossary()
            .withId(UUID.randomUUID())
            .withName("sales")
            .withFullyQualifiedName("sales")
            .withVersion(0.3)
            .withChangeDescription(
                new ChangeDescription()
                    .withPreviousVersion(0.2)
                    .withFieldsAdded(
                        List.of(new FieldChange().withName("description").withNewValue("e"))));

    ChangeEvent updated =
        ChangeEventHandler.entityChangeEvent("admin", EventType.ENTITY_UPDATED, glossary);
    ChangeEvent deleted =
        ChangeEventHandler.entityChangeEvent("admin", EventType.ENTITY_DELETED, glossary);

    assertEquals(0.2, updated.getPreviousVersion());
    assertEquals(0.3, deleted.getPreviousVersion());
  }

  @Test
  void getUpdatedFieldNormalizesNestedFieldsAndExtensions() {
    ChangeDescription description =
        new ChangeDescription()
            .withFieldsAdded(List.of(new FieldChange().withName("columns.comment.description")))
            .withFieldsUpdated(List.of(new FieldChange().withName("extension.customProperty")))
            .withFieldsDeleted(List.of(new FieldChange().withName("owners")));

    Set<String> updatedFields =
        ChangeEvents.getUpdatedField(new ChangeEvent().withChangeDescription(description));

    assertEquals(Set.of("description", Entity.FIELD_EXTENSION, "owners"), updatedFields);
  }

  @Test
  void getUpdatedFieldKeepsGlossaryPropertyChangesUnderTheirOwnField() {
    ChangeDescription description =
        new ChangeDescription()
            .withFieldsAdded(List.of(new FieldChange().withName("propertyValues.owners")))
            .withFieldsUpdated(
                List.of(
                    new FieldChange().withName("propertyValues.description"),
                    new FieldChange().withName("propertyDefinitions.tags")))
            .withFieldsDeleted(List.of(new FieldChange().withName("propertyValues.a.b")));

    Set<String> updatedFields =
        ChangeEvents.getUpdatedField(new ChangeEvent().withChangeDescription(description));

    assertEquals(Set.of("propertyValues", "propertyDefinitions"), updatedFields);
  }

  @Test
  void getChangeEventFromResponseContextPassesThroughExistingChangeEvents() {
    ChangeEvent changeEvent =
        new ChangeEvent().withEntityType(Entity.TABLE).withEventType(EventType.ENTITY_UPDATED);
    ContainerResponseContext responseContext = mock(ContainerResponseContext.class);
    when(responseContext.getHeaderString(RestUtil.CHANGE_CUSTOM_HEADER))
        .thenReturn(EventType.ENTITY_UPDATED.value());
    when(responseContext.hasEntity()).thenReturn(true);
    when(responseContext.getEntity()).thenReturn(changeEvent);

    Optional<ChangeEvent> result =
        ChangeEvents.getChangeEventFromResponseContext(responseContext, "alice");

    assertTrue(result.isPresent());
    assertSame(changeEvent, result.get());
  }

  @Test
  void onlyChangedWritesMaskAndInsertAnAttributedEntity() {
    final CountingUser user = new CountingUser();
    user.withId(UUID.randomUUID())
        .withName("alice")
        .withFullyQualifiedName("alice")
        .withEmail("alice@example.org")
        .withAuthenticationMechanism(new AuthenticationMechanism().withConfig("secret"));
    final ContainerRequestContext request = mock(ContainerRequestContext.class);
    when(request.getMethod()).thenReturn("PATCH");
    when(request.getSecurityContext())
        .thenReturn(
            new CatalogSecurityContext(() -> "editor", "https", "Bearer", Set.of(), false, "bot"));
    final ContainerResponseContext unchanged = updateResponse(user);
    when(unchanged.getHeaderString(RestUtil.CHANGE_CUSTOM_HEADER))
        .thenReturn(EventType.ENTITY_NO_CHANGE.value());
    final ChangeEventHandler handler = new ChangeEventHandler();
    final List<String> inserts = new ArrayList<>();
    try (MockedStatic<Entity> entityMock = entityLookups()) {
      final CollectionDAO dao = mock(CollectionDAO.class, RETURNS_DEEP_STUBS);
      entityMock.when(Entity::getCollectionDAO).thenReturn(dao);
      final CollectionDAO.ChangeEventDAO events = dao.changeEventDAO();
      doAnswer(call -> inserts.add(call.getArgument(0))).when(events).insert(anyString());

      handler.process(request, unchanged);
      handler.process(
          request,
          updateResponse(
              new ChangeEvent()
                  .withEntityType(Entity.USER)
                  .withEventType(EventType.ENTITY_NO_CHANGE)
                  .withEntity(user)));
      assertEquals(0, user.serializations);
      assertTrue(inserts.isEmpty());

      handler.process(request, updateResponse(user));
      assertEquals(1, user.serializations);
      assertEquals(1, inserts.size());
      final ChangeEvent event = JsonUtils.readValue(inserts.getFirst(), ChangeEvent.class);
      assertEquals(Entity.USER, event.getEntityType());
      assertEquals("alice", event.getEntityFullyQualifiedName());
      assertEquals("editor", event.getUserName());
      assertEquals("bot", event.getImpersonatedBy());
      assertFalse(inserts.getFirst().contains("secret"));
      assertEquals(
          "alice@example.org",
          JsonUtils.readTree((String) event.getEntity()).path("email").asText());
    }
  }

  private static final class CountingUser extends User {
    private int serializations;

    @Override
    public String getEmail() {
      serializations++;
      return super.getEmail();
    }

    @Override
    public EntityReference getEntityReference() {
      return super.getEntityReference().withType(Entity.USER);
    }
  }

  // The event handler and contract result lookup use the static Entity registry until #39679.
  private static MockedStatic<Entity> entityLookups() {
    return mockStatic(Entity.class);
  }

  @Test
  void getChangeEventFromResponseContextSkipsRunningDataContractResultsAndBuildsFinalEvents() {
    ContainerResponseContext runningResponse = mock(ContainerResponseContext.class);
    when(runningResponse.getHeaderString(RestUtil.CHANGE_CUSTOM_HEADER))
        .thenReturn(EventType.ENTITY_UPDATED.value());
    when(runningResponse.hasEntity()).thenReturn(true);
    when(runningResponse.getEntity())
        .thenReturn(
            new DataContractResult()
                .withDataContractFQN("service.sales.orders.contract")
                .withContractExecutionStatus(ContractExecutionStatus.Running));

    assertTrue(ChangeEvents.getChangeEventFromResponseContext(runningResponse, "alice").isEmpty());

    UUID tableId = UUID.randomUUID();
    String contractFqn = "service.sales.orders.contract";
    DataContract contract =
        new DataContract()
            .withId(UUID.randomUUID())
            .withName("orders_contract")
            .withFullyQualifiedName(contractFqn)
            .withEntity(new EntityReference().withType(Entity.TABLE).withId(tableId));
    DataContract contractSpy = spy(contract);
    doReturn(new EntityReference().withType(Entity.DATA_CONTRACT))
        .when(contractSpy)
        .getEntityReference();

    EntityReference fullEntityReference =
        new EntityReference()
            .withId(tableId)
            .withType(Entity.TABLE)
            .withFullyQualifiedName("service.sales.orders");
    DataContractResult result =
        new DataContractResult()
            .withDataContractFQN(contractFqn)
            .withContractExecutionStatus(ContractExecutionStatus.Failed)
            .withTimestamp(789L);

    try (MockedStatic<Entity> entityMock = entityLookups()) {
      entityMock
          .when(
              () ->
                  Entity.getEntityByName(
                      Entity.DATA_CONTRACT,
                      contractFqn,
                      "*",
                      org.openmetadata.schema.type.Include.ALL))
          .thenReturn(contractSpy);
      entityMock
          .when(
              () ->
                  Entity.getEntityReferenceById(
                      Entity.TABLE, tableId, org.openmetadata.schema.type.Include.NON_DELETED))
          .thenReturn(fullEntityReference);

      ChangeEvent changeEvent =
          ChangeEvents.getDataContractResultEvent(result, "alice", EventType.ENTITY_UPDATED);

      assertEquals(contractFqn, changeEvent.getEntityFullyQualifiedName());
      assertEquals("alice", changeEvent.getUserName());
      assertEquals(Entity.DATA_CONTRACT, changeEvent.getEntityType());
      assertEquals(
          Entity.DATA_CONTRACT_RESULT,
          changeEvent.getChangeDescription().getFieldsUpdated().getFirst().getName());
      assertEquals(fullEntityReference, contractSpy.getEntity());
    }
  }

  @Test
  void aResponseThatShowsItsCallerACopyRecordsTheStoredEntity() {
    GlossaryTerm stored = termHolding("5f1c0c1e-0000-4000-8000-000000000001", "hidden-from-caller");
    GlossaryTerm shown = termHolding("5f1c0c1e-0000-4000-8000-000000000001");
    ContainerResponseContext response = updateResponse(RecordedEntity.shownAs(shown, stored));

    ChangeEvent event =
        ChangeEvents.getChangeEventFromResponseContext(response, "alice").orElseThrow();

    assertSame(stored, event.getEntity());
    assertEquals(
        "[\"5f1c0c1e-0000-4000-8000-000000000001\",\"hidden-from-caller\"]",
        event.getChangeDescription().getFieldsAdded().getFirst().getNewValue());
  }

  @Test
  void aChangeEventBodyShownAsACopyRecordsTheStoredEvent() {
    GlossaryTerm stored = termHolding("5f1c0c1e-0000-4000-8000-000000000001", "hidden-from-caller");
    ChangeEvent storedEvent =
        new ChangeEvent().withEventType(EventType.ENTITY_UPDATED).withEntity(stored);
    ChangeEvent shownEvent =
        ChangeEventHandler.copyChangeEvent(storedEvent)
            .withEntity(termHolding("5f1c0c1e-0000-4000-8000-000000000001"));
    ContainerResponseContext response =
        updateResponse(RecordedEntity.shownAs(shownEvent, storedEvent));

    ChangeEvent event =
        ChangeEvents.getChangeEventFromResponseContext(response, "alice").orElseThrow();

    assertSame(storedEvent, event);
  }

  @Test
  void aResponseThatShowsTheStoredEntityRecordsIt() {
    GlossaryTerm stored = termHolding("5f1c0c1e-0000-4000-8000-000000000001");
    ContainerResponseContext response = updateResponse(stored);

    ChangeEvent event =
        ChangeEvents.getChangeEventFromResponseContext(response, "alice").orElseThrow();

    assertSame(stored, event.getEntity());
  }

  private static ContainerResponseContext updateResponse(Object body) {
    ContainerResponseContext response = mock(ContainerResponseContext.class);
    when(response.getHeaderString(RestUtil.CHANGE_CUSTOM_HEADER))
        .thenReturn(EventType.ENTITY_UPDATED.value());
    when(response.getStatus()).thenReturn(200);
    when(response.hasEntity()).thenReturn(true);
    when(response.getEntity()).thenReturn(body);
    return response;
  }

  private static GlossaryTerm termHolding(String... ids) {
    return new GlossaryTerm()
        .withId(UUID.fromString("5f1c0c1e-0000-4000-8000-0000000000aa"))
        .withName("customer")
        .withFullyQualifiedName("sales.customer")
        .withVersion(0.2)
        .withPropertyValues(Map.of("steward", List.of(ids)))
        .withChangeDescription(
            new ChangeDescription()
                .withPreviousVersion(0.1)
                .withFieldsAdded(
                    List.of(
                        new FieldChange()
                            .withName("propertyValues.steward")
                            .withNewValue(JsonUtils.pojoToJson(List.of(ids))))));
  }
}
