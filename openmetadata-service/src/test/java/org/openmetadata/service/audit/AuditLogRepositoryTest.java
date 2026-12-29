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

package org.openmetadata.service.audit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.security.ViewPermissionFilter;
import org.slf4j.LoggerFactory;
import org.slf4j.Marker;

/**
 * Verifies that {@link AuditLogRepository#write(ChangeEvent)} re-emits each persisted audit entry
 * through the AUDIT-marked logger so the dedicated {@code audit.log} appender is fed, that the file
 * emission is gated on an actual DB insert (so the publisher + consumer dual-write path and
 * multi-server replays do not produce duplicate lines), and that supported event types (including
 * lineage) are persisted.
 */
class AuditLogRepositoryTest {

  private static final String AUDIT_MARKER_NAME = "AUDIT";
  private static final String BOT_USER = "ingestion-bot";
  private static final String SUMMARY_AS_LISTED = "Added steward: as listed";
  private static final String RAW_JSON_AS_LISTED = "{\"listed\":true}";

  private CollectionDAO.AuditLogDAO auditLogDAO;
  private AuditLogRepository repository;
  private Logger auditLogger;
  private ListAppender<ILoggingEvent> appender;

  @BeforeEach
  void setUp() {
    CollectionDAO collectionDAO = mock(CollectionDAO.class);
    auditLogDAO = mock(CollectionDAO.AuditLogDAO.class);
    when(collectionDAO.auditLogDAO()).thenReturn(auditLogDAO);
    repository = new AuditLogRepository(collectionDAO);

    auditLogger = (Logger) LoggerFactory.getLogger(AuditLogRepository.class);
    appender = new ListAppender<>();
    appender.start();
    auditLogger.addAppender(appender);
  }

  @AfterEach
  void tearDown() {
    auditLogger.detachAppender(appender);
  }

  @Test
  void writeEmitsAuditMarkerWhenRowInserted() {
    when(auditLogDAO.insert(any())).thenReturn(1);

    repository.write(changeEvent());

    List<ILoggingEvent> auditEvents = auditEvents();
    assertEquals(1, auditEvents.size());
    String message = auditEvents.getFirst().getFormattedMessage();
    assertTrue(message.contains("user=" + BOT_USER), message);
    assertTrue(message.contains("eventType=" + EventType.ENTITY_CREATED.value()), message);
  }

  @Test
  void writeSkipsAuditMarkerWhenRowDeduplicated() {
    when(auditLogDAO.insert(any())).thenReturn(0);

    repository.write(changeEvent());

    assertEquals(0, auditEvents().size());
  }

  @Test
  void writePersistsLineageChangeEvents() {
    String lineageFqn = "service.db.schema.source--upstream-->service.db.schema.target";
    for (EventType eventType :
        List.of(
            EventType.ENTITY_LINEAGE_ADDED,
            EventType.ENTITY_LINEAGE_UPDATED,
            EventType.ENTITY_LINEAGE_DELETED)) {
      repository.write(
          new ChangeEvent()
              .withId(UUID.randomUUID())
              .withEventType(eventType)
              .withEntityType("lineage")
              .withEntityId(UUID.randomUUID())
              .withEntityFullyQualifiedName(lineageFqn)
              .withTimestamp(System.currentTimeMillis()));
    }

    ArgumentCaptor<AuditLogRecord> recordCaptor = ArgumentCaptor.forClass(AuditLogRecord.class);
    verify(auditLogDAO, times(3)).insert(recordCaptor.capture());
    assertEquals(
        List.of("entityLineageAdded", "entityLineageUpdated", "entityLineageDeleted"),
        recordCaptor.getAllValues().stream().map(AuditLogRecord::getEventType).toList());
    recordCaptor
        .getAllValues()
        .forEach(
            record -> {
              assertEquals("lineage", record.getEntityType());
              assertEquals(lineageFqn, record.getEntityFQN());
            });
  }

  @Test
  void listEmitsPredicatesOnlyForFiltersThatAreSet() {
    stubList();

    repository.list("alice", null, null, null, null, null, null, null, null, 25, null, null);

    String condition = capturedListCondition();
    assertTrue(condition.contains("user_name = :userName"), condition);
    assertFalse(condition.contains("service_name"), condition);
    assertFalse(condition.contains("entity_type"), condition);
    assertFalse(condition.contains("IS NULL OR"), condition);
    // No cursor was supplied, so the keyset predicate must not be planned either.
    assertFalse(condition.contains("event_ts <"), condition);
  }

  @Test
  void listFiltersEntityFqnThroughItsIndexedHash() {
    stubList();

    repository.list(
        null, null, null, null, "svc.db.schema.table", null, null, null, null, 25, null, null);

    String condition = capturedListCondition();
    assertTrue(condition.contains("entity_fqn_hash = :entityFQNHASH"), condition);
    assertFalse(condition.contains("entity_fqn = :entityFQN"), condition);
  }

  @Test
  void listBoundsTheTotalCount() {
    stubList();

    repository.list(null, null, null, null, null, null, null, null, null, 25, null, null);

    ArgumentCaptor<Integer> countLimit = ArgumentCaptor.forClass(Integer.class);
    verify(auditLogDAO)
        .count(
            any(),
            countLimit.capture(),
            any(),
            any(),
            any(),
            any(),
            any(),
            any(),
            any(),
            any(),
            any(),
            any());
    assertEquals(10_000, countLimit.getValue());
  }

  @Test
  void listResolvesAuthEventFqnWithoutAPerRowLookup() {
    when(auditLogDAO.list(
            any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(),
            any(), any(), any(), anyInt()))
        .thenReturn(
            List.of(
                AuditLogRecord.builder()
                    .id(1L)
                    .eventTs(1L)
                    .eventType(EventType.USER_LOGIN.value())
                    .userName("alice")
                    .entityType(Entity.USER)
                    .entityId(UUID.randomUUID().toString())
                    .build()));
    stubCount();

    ResultList<AuditLogEntry> result =
        repository.list(null, null, null, null, null, null, null, null, null, 25, null, null);

    assertEquals("alice", result.getData().getFirst().getEntityFQN());
  }

  @Test
  void anEventAboutAUserListsItsEmailMaskedForCallersWhoDoNotReadEmails() {
    stubAUserEventWithEmails();

    AuditLogEntry masked =
        repository
            .list(null, null, null, null, null, null, null, null, null, 25, null, null, false)
            .getData()
            .getFirst();
    AuditLogEntry plain =
        repository
            .list(null, null, null, null, null, null, null, null, null, 25, null, null, true)
            .getData()
            .getFirst();

    assertFalse(masked.getSummary().contains("alice@"), masked.getSummary());
    assertFalse(masked.getRawEventJson().contains("alice@"), masked.getRawEventJson());
    assertFalse(JsonUtils.pojoToJson(masked.getChangeEvent()).contains("alice@"));
    assertTrue(plain.getSummary().contains("alice@example.com"), plain.getSummary());
  }

  @Test
  void anExportMasksUserEmailsForARequesterWhoDoesNotReadThem() throws Exception {
    stubAUserEventWithEmails();
    ByteArrayOutputStream masked = new ByteArrayOutputStream();
    ByteArrayOutputStream plain = new ByteArrayOutputStream();

    repository.streamExportAsJson(
        masked, null, null, null, null, null, 0L, 1L, null, 10, false, null);
    repository.streamExportAsJson(
        plain, null, null, null, null, null, 0L, 1L, null, 10, true, null);

    assertFalse(masked.toString(StandardCharsets.UTF_8).contains("alice@"));
    assertTrue(plain.toString(StandardCharsets.UTF_8).contains("alice@example.com"));
  }

  @Test
  void searchTextSplitsTagFqnsSoTheGlossaryNameMatches() {
    String tags = "[{\"tagFQN\":\"Sales Glossary.Revenue\",\"source\":\"Glossary\"}]";
    repository.write(
        changeEvent()
            .withEventType(EventType.ENTITY_UPDATED)
            .withEntityFullyQualifiedName("svc.db.schema.orders")
            .withChangeDescription(
                new ChangeDescription()
                    .withFieldsAdded(
                        List.of(
                            new FieldChange().withName("tags").withNewValue(tags),
                            new FieldChange()
                                .withName("columns.amount.tags")
                                .withNewValue(tags.replace("Sales", "Finance"))))
                    .withFieldsUpdated(
                        List.of(
                            new FieldChange()
                                .withName("description")
                                .withOldValue("Old. Text")
                                .withNewValue("New. Text")))));

    ArgumentCaptor<AuditLogRecord> recordCaptor = ArgumentCaptor.forClass(AuditLogRecord.class);
    verify(auditLogDAO).insert(recordCaptor.capture());
    String searchText = recordCaptor.getValue().getSearchText();
    assertTrue(searchText.contains("sales glossary.revenue sales glossary revenue"), searchText);
    assertTrue(searchText.contains("finance glossary revenue"), searchText);
    assertFalse(searchText.contains("new  text"), searchText);
  }

  @Test
  void searchTextSplitsTheEntityFqnSoTheAssetNameMatches() {
    repository.write(
        changeEvent()
            .withEventType(EventType.ENTITY_SOFT_DELETED)
            .withEntityFullyQualifiedName("svc.db.schema.orders"));

    ArgumentCaptor<AuditLogRecord> recordCaptor = ArgumentCaptor.forClass(AuditLogRecord.class);
    verify(auditLogDAO).insert(recordCaptor.capture());
    String searchText = recordCaptor.getValue().getSearchText();
    assertTrue(searchText.contains("svc.db.schema.orders"), searchText);
    assertTrue(searchText.endsWith(" svc db schema orders"), searchText);
  }

  @Test
  void searchTextCapTrimsTheSplitFqnBeforeAnyFieldValue() {
    List<FieldChange> fields = new ArrayList<>();
    for (char c = 'a'; c <= 'i'; c++) {
      fields.add(new FieldChange().withName("f" + c).withNewValue(String.valueOf(c).repeat(200)));
    }
    // 1996 chars without the split FQN: fits the 2000 cap only if the split FQN goes last
    String lastValue = "j".repeat(60);
    fields.add(new FieldChange().withName("fj").withNewValue(lastValue));
    repository.write(
        changeEvent()
            .withEventType(EventType.ENTITY_UPDATED)
            .withEntityFullyQualifiedName("service_name.database_name.schema_name.table_name")
            .withChangeDescription(new ChangeDescription().withFieldsUpdated(fields)));

    ArgumentCaptor<AuditLogRecord> recordCaptor = ArgumentCaptor.forClass(AuditLogRecord.class);
    verify(auditLogDAO).insert(recordCaptor.capture());
    String searchText = recordCaptor.getValue().getSearchText();
    assertTrue(searchText.contains(lastValue), "len=" + searchText.length());
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void appRecordsUseTheSameProjectionForAllReaders(boolean readsUserEmails) throws Exception {
    for (Object snapshot : List.of(appSnapshot(), JsonUtils.pojoToJson(appSnapshot()))) {
      ChangeEvent event =
          new ChangeEvent()
              .withId(UUID.randomUUID())
              .withEventType(EventType.ENTITY_UPDATED)
              .withEntityType(Entity.APPLICATION)
              .withEntityFullyQualifiedName("configuration-test")
              .withEntity(snapshot)
              .withChangeDescription(
                  new ChangeDescription()
                      .withFieldsAdded(
                          List.of(
                              new FieldChange()
                                  .withName("privateConfiguration")
                                  .withNewValue("runtime-parameter")))
                      .withFieldsUpdated(
                          List.of(
                              new FieldChange()
                                  .withName("openMetadataServerConnection.securityConfig.jwtToken")
                                  .withOldValue("runtime-old")
                                  .withNewValue("runtime-new"),
                              new FieldChange().withName("description").withNewValue("kept")))
                      .withFieldsDeleted(
                          List.of(
                              new FieldChange()
                                  .withName("openMetadataServerConnection")
                                  .withOldValue("runtime-deleted"))));
      stubAppRecord(JsonUtils.pojoToJson(event));
      AuditLogEntry entry =
          repository
              .list(
                  null,
                  null,
                  null,
                  null,
                  null,
                  null,
                  null,
                  null,
                  null,
                  25,
                  null,
                  null,
                  readsUserEmails)
              .getData()
              .getFirst();
      String response = JsonUtils.pojoToJson(entry);
      assertFalse(response.contains("runtime-"), response);
      assertTrue(response.contains("kept"), response);
      assertEquals(1, entry.getChangeEvent().getChangeDescription().getFieldsUpdated().size());
      ByteArrayOutputStream output = new ByteArrayOutputStream();
      repository.streamExportAsJson(
          output, null, null, null, null, null, 0L, 1L, null, 1, readsUserEmails, null);
      assertFalse(output.toString(StandardCharsets.UTF_8).contains("runtime-"));
    }
  }

  @Test
  void invalidAppRecordDoesNotReturnItsRawPayload() {
    stubAppRecord("{invalid runtime-value");
    AuditLogEntry entry =
        repository
            .list(null, null, null, null, null, null, null, null, null, 25, null, null)
            .getData()
            .getFirst();
    assertFalse(JsonUtils.pojoToJson(entry).contains("runtime-value"));
  }

  @ParameterizedTest
  @ValueSource(strings = {"not-json", "[]", "null"})
  void invalidAppSnapshotsAreOmitted(String snapshot) {
    stubAppRecord(
        JsonUtils.pojoToJson(
            new ChangeEvent()
                .withEntity(snapshot)
                .withEntityType(Entity.APPLICATION)
                .withEventType(EventType.ENTITY_CREATED)));
    AuditLogEntry entry =
        repository
            .list(null, null, null, null, null, null, null, null, null, 25, null, null)
            .getData()
            .getFirst();
    assertEquals(null, entry.getChangeEvent().getEntity());
  }

  @Test
  void incrementalAppChangesUseTheSameProjection() {
    ChangeDescription changes =
        new ChangeDescription()
            .withFieldsUpdated(
                List.of(
                    new FieldChange()
                        .withName("privateConfiguration[parameter]")
                        .withNewValue("runtime-value"),
                    new FieldChange()
                        .withName("openMetadataServerConnection/securityConfig")
                        .withOldValue("runtime-old")));
    stubAppRecord(
        JsonUtils.pojoToJson(
            new ChangeEvent()
                .withEventType(EventType.ENTITY_UPDATED)
                .withEntityType(Entity.APPLICATION)
                .withIncrementalChangeDescription(changes)
                .withEntity(
                    Map.of(
                        "name", "configuration-test", "incrementalChangeDescription", changes))));
    AuditLogEntry entry =
        repository
            .list(null, null, null, null, null, null, null, null, null, 25, null, null)
            .getData()
            .getFirst();
    assertFalse(JsonUtils.pojoToJson(entry).contains("runtime-"));
  }

  @Test
  void skillAuditWithholdsUnparseableRawEventsAndPreservesOtherTypes() {
    AuditLogEntry skill =
        AuditLogEntry.builder()
            .entityType(Entity.AI_SKILL)
            .eventType("entityUpdated")
            .summary("entityUpdated")
            .rawEventJson("{invalid fixture")
            .build();
    AuditLogEntry table = entryRecording(stewardsAdded("[\"test-team\"]"));
    table.setEntityType(Entity.TABLE);

    repository.showSkillEvents(List.of(skill, table), mock(ViewPermissionFilter.class), null);

    assertNull(skill.getRawEventJson());
    assertEquals("entityUpdated", skill.getSummary());
    assertEquals(RAW_JSON_AS_LISTED, table.getRawEventJson());
    assertEquals(SUMMARY_AS_LISTED, table.getSummary());
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void skillAuditProjectsPackageAndReferenceChangesInBothStoredEntityFormats(boolean encoded) {
    UUID skillId = UUID.randomUUID();
    EntityReference visible =
        new EntityReference().withId(UUID.randomUUID()).withType(Entity.TABLE);
    EntityReference missing =
        new EntityReference().withId(UUID.randomUUID()).withType(Entity.TABLE);
    List<EntityReference> references = List.of(visible, missing);
    ChangeDescription change =
        new ChangeDescription()
            .withFieldsUpdated(
                List.of(
                    new FieldChange()
                        .withName("instructions")
                        .withOldValue("old body")
                        .withNewValue("new body"),
                    new FieldChange().withName("files.guide.md").withNewValue("file text"),
                    new FieldChange()
                        .withName("dataSources")
                        .withNewValue(JsonUtils.pojoToJson(references)),
                    new FieldChange().withName("description").withNewValue("documented metadata")));
    var entity =
        Map.of(
            "id",
            skillId,
            "name",
            "demo",
            "instructions",
            "new body",
            "dataSources",
            references,
            "changeDescription",
            change,
            "incrementalChangeDescription",
            change);
    ChangeEvent event =
        new ChangeEvent()
            .withEntityType(Entity.AI_SKILL)
            .withEntityId(skillId)
            .withEventType(EventType.ENTITY_UPDATED)
            .withChangeDescription(change)
            .withIncrementalChangeDescription(change)
            .withEntity(encoded ? JsonUtils.pojoToJson(entity) : entity);
    AuditLogEntry entry = entryRecording(JsonUtils.deepCopy(event, ChangeEvent.class));
    entry.setEntityId(skillId);
    entry.setEntityType(Entity.AI_SKILL);
    ViewPermissionFilter permissions = mock(ViewPermissionFilter.class);
    when(permissions.viewableIds(any(), any())).thenReturn(Set.of(visible.getId()));

    repository.showSkillEvents(List.of(entry), permissions, null);

    assertEquals(encoded, entry.getChangeEvent().getEntity() instanceof String);
    String response = JsonUtils.pojoToJson(entry);
    assertTrue(response.contains(visible.getId().toString()));
    assertTrue(entry.getSummary().contains("documented metadata"));
    assertTrue(entry.getRawEventJson().contains("documented metadata"));
    for (String hidden :
        List.of("old body", "new body", "file text", "guide.md", missing.getId().toString())) {
      assertFalse(response.contains(hidden), hidden);
    }
  }

  @Test
  void skillAuditPreservesMetadataChangesWhenTheSnapshotCannotBeRead() {
    ChangeEvent event =
        new ChangeEvent()
            .withEntityType(Entity.AI_SKILL)
            .withEventType(EventType.ENTITY_UPDATED)
            .withEntity("incomplete fixture")
            .withChangeDescription(
                new ChangeDescription()
                    .withFieldsUpdated(
                        List.of(
                            new FieldChange().withName("instructions").withNewValue("body fixture"),
                            new FieldChange()
                                .withName("displayName")
                                .withNewValue("Renamed skill"))));
    AuditLogEntry entry = entryRecording(JsonUtils.deepCopy(event, ChangeEvent.class));
    entry.setEntityType(Entity.AI_SKILL);

    repository.showSkillEvents(List.of(entry), mock(ViewPermissionFilter.class), null);

    assertNull(entry.getChangeEvent().getEntity());
    assertEquals("Updated displayName: Renamed skill", entry.getSummary());
    assertFalse(entry.getRawEventJson().contains("fixture"));
  }

  @Test
  void anEntryShownThroughAViewCarriesWhatTheViewShowsInItsEventSummaryAndRawJson() {
    ChangeEvent shown = stewardsAdded("[\"shown-team\"]");
    AuditLogEntry entry = entryRecording(stewardsAdded("[\"hidden-team\",\"shown-team\"]"));

    repository.showThrough(entry, stored -> shown);

    assertSame(shown, entry.getChangeEvent());
    assertEquals("Added steward: shown-team", entry.getSummary());
    assertFalse(entry.getRawEventJson().contains("hidden-team"), entry.getRawEventJson());
    assertTrue(entry.getRawEventJson().contains("shown-team"), entry.getRawEventJson());
  }

  @Test
  void anEntryWhoseViewShowsTheStoredEventKeepsItsSummaryAndRawJson() {
    ChangeEvent stored = stewardsAdded("[\"hidden-team\",\"shown-team\"]");
    AuditLogEntry entry = entryRecording(stored);

    repository.showThrough(entry, event -> event);

    assertSame(stored, entry.getChangeEvent());
    assertEquals(SUMMARY_AS_LISTED, entry.getSummary());
    assertEquals(RAW_JSON_AS_LISTED, entry.getRawEventJson());
  }

  @Test
  void anEntryWithNoChangeEventIsShownAsItWasListed() {
    AuditLogEntry entry = AuditLogEntry.builder().summary("User logged in").build();

    repository.showThrough(entry, absent -> new ChangeEvent());

    assertNull(entry.getChangeEvent());
    assertEquals("User logged in", entry.getSummary());
  }

  private static AuditLogEntry entryRecording(ChangeEvent stored) {
    return AuditLogEntry.builder()
        .changeEvent(stored)
        .summary(SUMMARY_AS_LISTED)
        .rawEventJson(RAW_JSON_AS_LISTED)
        .build();
  }

  private static ChangeEvent stewardsAdded(String stewards) {
    return new ChangeEvent()
        .withEventType(EventType.ENTITY_UPDATED)
        .withEntityType(Entity.GLOSSARY_TERM)
        .withChangeDescription(
            new ChangeDescription()
                .withFieldsAdded(
                    List.of(
                        new FieldChange()
                            .withName("propertyValues.steward")
                            .withNewValue(stewards))));
  }

  private Object appSnapshot() {
    return Map.of(
        "name",
        "configuration-test",
        "privateConfiguration",
        Map.of("parameter", "runtime-private"),
        "openMetadataServerConnection",
        Map.of("securityConfig", Map.of("jwtToken", "runtime-token")),
        "description",
        "kept");
  }

  private void stubAppRecord(String json) {
    when(auditLogDAO.list(
            any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(),
            any(), any(), any(), anyInt()))
        .thenReturn(
            List.of(
                AuditLogRecord.builder()
                    .id(1L)
                    .eventTs(1L)
                    .eventType(EventType.ENTITY_UPDATED.value())
                    .entityType(Entity.APPLICATION)
                    .entityFQN("configuration-test")
                    .eventJson(json)
                    .build()));
    stubCount();
  }

  private void stubAUserEventWithEmails() {
    ChangeEvent event =
        new ChangeEvent()
            .withId(UUID.randomUUID())
            .withEventType(EventType.ENTITY_UPDATED)
            .withEntityType(Entity.USER)
            .withEntityFullyQualifiedName("alice")
            .withEntity("{\"name\":\"alice\",\"email\":\"alice@example.com\"}")
            .withChangeDescription(
                new ChangeDescription()
                    .withFieldsUpdated(
                        List.of(
                            new FieldChange()
                                .withName("email")
                                .withOldValue("alice@old.example.com")
                                .withNewValue("alice@example.com"))));
    when(auditLogDAO.list(
            any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(),
            any(), any(), any(), anyInt()))
        .thenAnswer(
            invocation ->
                List.of(
                    AuditLogRecord.builder()
                        .id(1L)
                        .eventTs(1L)
                        .eventType(EventType.ENTITY_UPDATED.value())
                        .userName("admin")
                        .entityType(Entity.USER)
                        .entityId(UUID.randomUUID().toString())
                        .entityFQN("alice")
                        .eventJson(JsonUtils.pojoToJson(event))
                        .build()));
    stubCount();
  }

  private void stubList() {
    when(auditLogDAO.list(
            any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(),
            any(), any(), any(), anyInt()))
        .thenReturn(List.of());
    stubCount();
  }

  private void stubCount() {
    when(auditLogDAO.count(
            any(), anyInt(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any()))
        .thenReturn(0);
  }

  private String capturedListCondition() {
    ArgumentCaptor<String> condition = ArgumentCaptor.forClass(String.class);
    verify(auditLogDAO)
        .list(
            condition.capture(),
            any(),
            any(),
            any(),
            any(),
            any(),
            any(),
            any(),
            any(),
            any(),
            any(),
            any(),
            any(),
            any(),
            any(),
            anyInt());
    return condition.getValue();
  }

  private List<ILoggingEvent> auditEvents() {
    return appender.list.stream().filter(this::hasAuditMarker).toList();
  }

  private boolean hasAuditMarker(ILoggingEvent event) {
    Marker marker = event.getMarker();
    return marker != null && AUDIT_MARKER_NAME.equals(marker.getName());
  }

  private ChangeEvent changeEvent() {
    return new ChangeEvent()
        .withId(UUID.randomUUID())
        .withEventType(EventType.ENTITY_CREATED)
        .withEntityType(Entity.TABLE)
        .withEntityId(UUID.randomUUID())
        .withUserName(BOT_USER)
        .withTimestamp(System.currentTimeMillis());
  }
}
