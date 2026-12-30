/*
 *  Copyright 2024 Collate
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

package org.openmetadata.service.jdbi3;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.openmetadata.service.security.DefaultAuthorizer.getSubjectContext;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.ws.rs.core.SecurityContext;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.entity.activity.ActivityEvent;
import org.openmetadata.schema.entity.data.DataContract;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.ActivityEventType;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.jdbi3.ActivityStreamRepository.ActivityPage;
import org.openmetadata.service.security.DefaultAuthorizer;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

class ActivityStreamRepositoryTest {

  private SimpleMeterRegistry meterRegistry;

  @BeforeEach
  void registerMeters() {
    meterRegistry = new SimpleMeterRegistry();
    Metrics.addRegistry(meterRegistry);
  }

  @AfterEach
  void unregisterMeters() {
    Metrics.removeRegistry(meterRegistry);
    meterRegistry.close();
  }

  @Test
  void buildActorReferenceCountsSystemEventWhenUserNameMissing() {
    CollectionDAO.ActivityStreamDAO dao = mock(CollectionDAO.ActivityStreamDAO.class);
    ActivityStreamRepository repository = new ActivityStreamRepository(dao);

    ChangeEvent changeEvent = changeEventWith(/* userName */ null);
    EntityInterface<?> entity = tableEntity();

    repository.createFromChangeEvent(changeEvent, entity);

    Counter counter =
        meterRegistry
            .find("activity_stream.unresolved_actor")
            .tag("kind", "system_event")
            .counter();
    assertEquals(1.0, counter.count());
  }

  @Test
  void buildActorReferenceCountsHardDeletedWhenUserNotFound() {
    CollectionDAO.ActivityStreamDAO dao = mock(CollectionDAO.ActivityStreamDAO.class);
    ActivityStreamRepository repository = new ActivityStreamRepository(dao);

    ChangeEvent changeEvent = changeEventWith("ghost-user");
    EntityInterface<?> entity = tableEntity();

    try (MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
      entityMock
          .when(() -> Entity.getEntityReferenceByName(Entity.USER, "ghost-user", Include.ALL))
          .thenThrow(new EntityNotFoundException("ghost"));

      repository.createFromChangeEvent(changeEvent, entity);
    }

    Counter counter =
        meterRegistry
            .find("activity_stream.unresolved_actor")
            .tag("kind", "hard_deleted")
            .counter();
    assertEquals(1.0, counter.count());
  }

  @Test
  void createFieldEventsFromChangeEventMapsEntityFieldsToEventTypes() {
    CollectionDAO.ActivityStreamDAO dao = mock(CollectionDAO.ActivityStreamDAO.class);
    ActivityStreamRepository repository = new ActivityStreamRepository(dao);

    ChangeDescription changeDescription =
        new ChangeDescription()
            .withFieldsAdded(
                List.of(
                    new FieldChange().withName("description").withNewValue("d"),
                    new FieldChange().withName("tags").withNewValue("t"),
                    new FieldChange().withName("owners").withNewValue("o")));
    ChangeEvent changeEvent =
        changeEventWith(null)
            .withEventType(EventType.ENTITY_UPDATED)
            .withChangeDescription(changeDescription);

    List<ActivityEvent> events =
        repository.createFieldEventsFromChangeEvent(changeEvent, tableEntity());

    Set<ActivityEventType> deliveredTypes =
        events.stream().map(ActivityEvent::getEventType).collect(Collectors.toSet());
    assertEquals(
        Set.of(
            ActivityEventType.DESCRIPTION_UPDATED,
            ActivityEventType.TAGS_UPDATED,
            ActivityEventType.OWNER_UPDATED),
        deliveredTypes);
  }

  @Test
  void createFieldEventsFromChangeEventRecordsStatusChanges() {
    ActivityStreamRepository repository =
        new ActivityStreamRepository(mock(CollectionDAO.ActivityStreamDAO.class));
    ChangeEvent changeEvent =
        changeEventWith(null)
            .withEventType(EventType.ENTITY_UPDATED)
            .withChangeDescription(
                new ChangeDescription()
                    .withFieldsUpdated(
                        List.of(
                            new FieldChange()
                                .withName("entityStatus")
                                .withOldValue("In Review")
                                .withNewValue("Approved"))));

    ActivityEvent event =
        repository.createFieldEventsFromChangeEvent(changeEvent, tableEntity()).getFirst();

    assertEquals(ActivityEventType.ENTITY_UPDATED, event.getEventType());
    assertEquals("entityStatus", event.getFieldName());
    assertEquals("Approved", event.getNewValue());
    assertTrue(event.getSummary().endsWith("changed to Approved"), event.getSummary());
  }

  @Test
  void listCountAndRetentionDoNotQueryConversationStorage() {
    CollectionDAO.ActivityStreamDAO dao = mock(CollectionDAO.ActivityStreamDAO.class);
    ActivityStreamRepository repository = new ActivityStreamRepository(dao);
    when(dao.list(0L, 25)).thenReturn(List.of());
    when(dao.count(0L)).thenReturn(0);
    when(dao.deleteOlderThan(100L, 500)).thenReturn(3);

    try (MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
      assertEquals(List.of(), repository.list(0L, 25));
      assertEquals(0, repository.count(0L));
      assertEquals(3, repository.deleteOlderThan(100L, 500));

      verify(dao).list(0L, 25);
      verify(dao).count(0L);
      verify(dao).deleteOlderThan(100L, 500);
      entityMock.verify(Entity::getConversationRepository, never());
    }
  }

  // startTs, not now - days, is the DAO lower bound when supplied, so a window
  // starting at the start of the day 30 days ago is fetched in full.
  @Test
  void listActivityEventsUsesStartTsAsLowerBoundWhenProvided() {
    long startTs =
        Instant.now().minus(30, ChronoUnit.DAYS).minus(2, ChronoUnit.HOURS).toEpochMilli();

    assertEquals(startTs, listActivityLowerBound(startTs));
  }

  @Test
  void listActivityEventsFallsBackToDaysWhenStartTsAbsent() {
    assertNear(daysAgo(30), listActivityLowerBound(null));
  }

  @Test
  void listActivityEventsFloorsStartTsAtThirtyOneDays() {
    assertNear(daysAgo(31), listActivityLowerBound(0L));
  }

  private static long listActivityLowerBound(Long startTs) {
    CollectionDAO.ActivityStreamDAO dao = mock(CollectionDAO.ActivityStreamDAO.class);
    ActivityStreamRepository repository = new ActivityStreamRepository(dao);
    SecurityContext securityContext = mock(SecurityContext.class);
    when(dao.list(anyLong(), eq(200))).thenReturn(List.of());

    try (MockedStatic<DefaultAuthorizer> ignored = asAdmin(securityContext)) {
      repository.listActivityEvents(
          securityContext, null, null, null, null, null, 30, startTs, 200);
    }

    ArgumentCaptor<Long> after = ArgumentCaptor.forClass(Long.class);
    verify(dao).list(after.capture(), eq(200));
    return after.getValue();
  }

  @Test
  void userActivityStopsBeforeEndTs() {
    assertEquals(1_000L, userActivityUpperBound(1_000L));
  }

  @Test
  void userActivityHasNoUpperBoundWithoutEndTs() {
    assertEquals(Long.MAX_VALUE, userActivityUpperBound(null));
  }

  @Test
  void entityActivityCountStopsBeforeEndTs() {
    CollectionDAO.ActivityStreamDAO dao = mock(CollectionDAO.ActivityStreamDAO.class);
    CollectionDAO collectionDAO = mock(CollectionDAO.class);
    SecurityContext securityContext = mock(SecurityContext.class);
    UUID tableId = UUID.randomUUID();
    when(collectionDAO.relationshipDAO())
        .thenReturn(mock(CollectionDAO.EntityRelationshipDAO.class));
    when(dao.countByEntity(eq(Entity.TABLE), eq(tableId.toString()), anyLong(), eq(1_000L)))
        .thenReturn(3);

    ResultList<ActivityEvent> countOnly;
    try (MockedStatic<DefaultAuthorizer> ignored = asAdmin(securityContext);
        MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
      entityMock.when(Entity::getCollectionDAO).thenReturn(collectionDAO);
      countOnly =
          new ActivityStreamRepository(dao)
              .getEntityActivityById(
                  securityContext,
                  Entity.TABLE,
                  tableId,
                  new ActivityPage(null, 30, null, 1_000L, 0));
    }

    assertEquals(3, countOnly.getPaging().getTotal());
  }

  @Test
  void entityActivityCountStartsAtStartTs() {
    CollectionDAO.ActivityStreamDAO dao = mock(CollectionDAO.ActivityStreamDAO.class);
    CollectionDAO collectionDAO = mock(CollectionDAO.class);
    SecurityContext securityContext = mock(SecurityContext.class);
    UUID tableId = UUID.randomUUID();
    long startTs = daysAgo(3);
    when(collectionDAO.relationshipDAO())
        .thenReturn(mock(CollectionDAO.EntityRelationshipDAO.class));
    when(dao.countByEntity(
            eq(Entity.TABLE), eq(tableId.toString()), eq(startTs), eq(Long.MAX_VALUE)))
        .thenReturn(2);

    ResultList<ActivityEvent> countOnly;
    try (MockedStatic<DefaultAuthorizer> ignored = asAdmin(securityContext);
        MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
      entityMock.when(Entity::getCollectionDAO).thenReturn(collectionDAO);
      countOnly =
          new ActivityStreamRepository(dao)
              .getEntityActivityById(
                  securityContext,
                  Entity.TABLE,
                  tableId,
                  new ActivityPage(null, 30, startTs, null, 0));
    }

    assertEquals(2, countOnly.getPaging().getTotal());
  }

  @Test
  void userActivityFullPageNamesTheNextPagesEndTs() {
    assertEquals("101", userActivityNextEndTs(null, 2, 300L, 100L));
  }

  @Test
  void userActivityShortPageIsTheLast() {
    assertNull(userActivityNextEndTs(null, 3, 300L, 100L));
  }

  @Test
  void userActivityFullPageWithinOneMillisecondMovesPastIt() {
    assertEquals("100", userActivityNextEndTs(101L, 2, 100L, 100L));
  }

  @Test
  void userActivityFirstFullPageWithinOneMillisecondMovesPastIt() {
    assertEquals("100", userActivityNextEndTs(null, 2, 100L, 100L));
  }

  @Test
  void userActivityKeepsAStartTsPastTheFeedsThirtyDayFloor() {
    long startTs = daysAgo(60);

    assertEquals(startTs, userActivityLowerBound(startTs));
  }

  @Test
  void userActivityFloorsStartTsAtItsNinetyDayCap() {
    assertNear(
        daysAgo(ActivityStreamRepository.MAX_PAGE_START_TS_DAYS),
        userActivityLowerBound(daysAgo(365)));
  }

  private static long userActivityLowerBound(Long startTs) {
    CollectionDAO.ActivityStreamDAO dao = mock(CollectionDAO.ActivityStreamDAO.class);
    SecurityContext securityContext = mock(SecurityContext.class);
    UUID userId = UUID.randomUUID();

    try (MockedStatic<DefaultAuthorizer> ignored = asAdmin(securityContext)) {
      new ActivityStreamRepository(dao)
          .getUserActivity(securityContext, userId, new ActivityPage(null, 30, startTs, null, 50));
    }

    ArgumentCaptor<Long> after = ArgumentCaptor.forClass(Long.class);
    verify(dao).listByActor(eq(userId.toString()), after.capture(), anyLong(), eq(50));
    return after.getValue();
  }

  private static String userActivityNextEndTs(Long endTs, int limit, long... timestamps) {
    CollectionDAO.ActivityStreamDAO dao = mock(CollectionDAO.ActivityStreamDAO.class);
    SecurityContext securityContext = mock(SecurityContext.class);
    UUID userId = UUID.randomUUID();
    when(dao.listByActor(eq(userId.toString()), anyLong(), anyLong(), eq(limit)))
        .thenReturn(
            Arrays.stream(timestamps)
                .mapToObj(
                    timestamp ->
                        JsonUtils.pojoToJson(
                            new ActivityEvent().withId(UUID.randomUUID()).withTimestamp(timestamp)))
                .toList());

    try (MockedStatic<DefaultAuthorizer> ignored = asAdmin(securityContext)) {
      return new ActivityStreamRepository(dao)
          .getUserActivity(securityContext, userId, new ActivityPage(null, 30, null, endTs, limit))
          .getPaging()
          .getAfter();
    }
  }

  private static long userActivityUpperBound(Long endTs) {
    CollectionDAO.ActivityStreamDAO dao = mock(CollectionDAO.ActivityStreamDAO.class);
    SecurityContext securityContext = mock(SecurityContext.class);
    UUID userId = UUID.randomUUID();

    try (MockedStatic<DefaultAuthorizer> ignored = asAdmin(securityContext)) {
      new ActivityStreamRepository(dao)
          .getUserActivity(securityContext, userId, new ActivityPage(null, 30, null, endTs, 50));
    }

    ArgumentCaptor<Long> before = ArgumentCaptor.forClass(Long.class);
    verify(dao).listByActor(eq(userId.toString()), anyLong(), before.capture(), eq(50));
    return before.getValue();
  }

  private static MockedStatic<DefaultAuthorizer> asAdmin(SecurityContext securityContext) {
    MockedStatic<DefaultAuthorizer> authMock = mockStatic(DefaultAuthorizer.class);
    SubjectContext subject = mock(SubjectContext.class);
    when(subject.isAdmin()).thenReturn(true);
    authMock.when(() -> getSubjectContext(securityContext)).thenReturn(subject);
    return authMock;
  }

  private static long daysAgo(int days) {
    return Instant.now().minus(days, ChronoUnit.DAYS).toEpochMilli();
  }

  // Bounds computed from Instant.now() drift by test runtime; a few seconds is plenty.
  private static void assertNear(long expected, long actual) {
    assertTrue(Math.abs(actual - expected) < 5_000, "expected ~" + expected + ", got " + actual);
  }

  private static ChangeEvent changeEventWith(String userName) {
    return new ChangeEvent()
        .withId(UUID.randomUUID())
        .withEventType(EventType.ENTITY_CREATED)
        .withEntityType(Entity.TABLE)
        .withEntityId(UUID.randomUUID())
        .withTimestamp(System.currentTimeMillis())
        .withUserName(userName);
  }

  @Test
  void contractActivityTakesItsAssetDomainsSoDomainScopedFeedsKeepIt() {
    ActivityStreamRepository repository =
        new ActivityStreamRepository(mock(CollectionDAO.ActivityStreamDAO.class));
    EntityReference domain =
        new EntityReference().withId(UUID.randomUUID()).withType(Entity.DOMAIN).withName("sales");
    Table asset =
        new Table()
            .withId(UUID.randomUUID())
            .withFullyQualifiedName("svc.db.schema.table")
            .withDomains(List.of(domain));
    EntityReference assetRef = new EntityReference().withId(asset.getId()).withType(Entity.TABLE);
    DataContract contract =
        new DataContract()
            .withId(UUID.randomUUID())
            .withName("contract")
            .withFullyQualifiedName("svc.db.schema.table.dataContract_contract")
            .withEntity(assetRef);
    ChangeEvent changeEvent =
        changeEventWith(null)
            .withEventType(EventType.ENTITY_CREATED)
            .withEntityType("dataContract");

    try (MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
      entityMock
          .when(() -> Entity.getEntity(assetRef, Entity.FIELD_DOMAINS, Include.ALL))
          .thenReturn(asset);

      ActivityEvent event =
          repository.createFieldEventsFromChangeEvent(changeEvent, contract).getFirst();

      assertEquals(List.of(domain), event.getDomains());
    }
  }

  private static EntityInterface<?> tableEntity() {
    return new Table().withId(UUID.randomUUID()).withFullyQualifiedName("svc.db.schema.table");
  }

  @Test
  void insertBindsNullActorIdWhenActorIsAbsent() {
    CollectionDAO.ActivityStreamDAO dao = mock(CollectionDAO.ActivityStreamDAO.class);
    ActivityStreamRepository repository = new ActivityStreamRepository(dao);

    ActivityEvent event =
        baseEvent()
            // actor omitted entirely — null
            .withActor(null);

    assertDoesNotThrow(() -> repository.insert(event));

    CollectionDAO.ActivityStreamRow row = captureSingleRow(dao);
    assertEquals(event.getId().toString(), row.id());
    assertEquals(ActivityEventType.ENTITY_CREATED.value(), row.eventType());
    assertNull(row.actorId());
    assertNull(row.actorName());
  }

  @Test
  void insertBindsNullActorIdButPreservesActorNameWhenIdMissing() {
    CollectionDAO.ActivityStreamDAO dao = mock(CollectionDAO.ActivityStreamDAO.class);
    ActivityStreamRepository repository = new ActivityStreamRepository(dao);

    // Hard-deleted-user shape: actor reference carries the userName but no id.
    ActivityEvent event =
        baseEvent().withActor(new EntityReference().withType(Entity.USER).withName("ghost-user"));

    assertDoesNotThrow(() -> repository.insert(event));

    CollectionDAO.ActivityStreamRow row = captureSingleRow(dao);
    assertNull(row.actorId());
    assertEquals("ghost-user", row.actorName());
  }

  @Test
  void insertDelegatesToSingleElementBatch() {
    CollectionDAO.ActivityStreamDAO dao = mock(CollectionDAO.ActivityStreamDAO.class);
    ActivityStreamRepository repository = new ActivityStreamRepository(dao);

    repository.insert(baseEvent());

    assertEquals(1, captureRows(dao).size());
  }

  @Test
  void insertBatchSkipsNullsAndNoOpsOnEmpty() {
    CollectionDAO.ActivityStreamDAO dao = mock(CollectionDAO.ActivityStreamDAO.class);
    ActivityStreamRepository repository = new ActivityStreamRepository(dao);

    repository.insertBatch(Arrays.asList(baseEvent(), null, baseEvent()));
    assertEquals(2, captureRows(dao).size());

    repository.insertBatch(List.of());
    repository.insertBatch(null);
    // empty/null are no-ops
    verify(dao, times(1)).insertBatch(any());
  }

  @Test
  void insertBatchRemovesNulCharactersFromStoredValues() {
    CollectionDAO.ActivityStreamDAO dao = mock(CollectionDAO.ActivityStreamDAO.class);
    ActivityStreamRepository repository = new ActivityStreamRepository(dao);
    ActivityEvent event =
        baseEvent()
            .withSummary("summary\u0000")
            .withFieldName("field\u0000")
            .withOldValue("old\u0000")
            .withNewValue("new\u0000");

    repository.insertBatch(List.of(event));

    CollectionDAO.ActivityStreamRow row = captureSingleRow(dao);
    assertEquals("summary", row.summary());
    assertEquals("field", row.fieldName());
    assertEquals("old", row.oldValue());
    assertEquals("new", row.newValue());
    ActivityEvent storedEvent = JsonUtils.readValue(row.json(), ActivityEvent.class);
    assertEquals("summary", storedEvent.getSummary());
    assertEquals("field", storedEvent.getFieldName());
    assertEquals("old", storedEvent.getOldValue());
    assertEquals("new", storedEvent.getNewValue());
  }

  private static CollectionDAO.ActivityStreamRow captureSingleRow(
      CollectionDAO.ActivityStreamDAO dao) {
    List<CollectionDAO.ActivityStreamRow> rows = captureRows(dao);
    assertEquals(1, rows.size());
    return rows.get(0);
  }

  @SuppressWarnings("unchecked")
  private static List<CollectionDAO.ActivityStreamRow> captureRows(
      CollectionDAO.ActivityStreamDAO dao) {
    ArgumentCaptor<List<CollectionDAO.ActivityStreamRow>> captor =
        ArgumentCaptor.forClass(List.class);
    verify(dao).insertBatch(captor.capture());
    return captor.getValue();
  }

  private ActivityEvent baseEvent() {
    EntityReference entityRef =
        new EntityReference()
            .withId(UUID.randomUUID())
            .withType(Entity.TABLE)
            .withFullyQualifiedName("svc.db.schema.table");
    return new ActivityEvent()
        .withId(UUID.randomUUID())
        .withEventType(ActivityEventType.ENTITY_CREATED)
        .withEntity(entityRef)
        .withTimestamp(System.currentTimeMillis());
  }
}
