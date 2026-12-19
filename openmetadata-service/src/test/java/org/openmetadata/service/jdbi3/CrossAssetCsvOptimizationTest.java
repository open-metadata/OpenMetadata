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

package org.openmetadata.service.jdbi3;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import jakarta.json.JsonPatch;
import jakarta.ws.rs.core.Response;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.openmetadata.schema.entity.data.Database;
import org.openmetadata.schema.entity.data.Directory;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.entity.services.DriveService;
import org.openmetadata.schema.entity.teams.Team;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.tests.TestDefinition;
import org.openmetadata.schema.type.ApiStatus;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.csv.CsvFile;
import org.openmetadata.schema.type.csv.CsvImportResult;
import org.openmetadata.service.Entity;
import org.openmetadata.service.search.LiveSearchWrites;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.security.policyevaluator.SubjectContext;
import org.openmetadata.service.util.EntityUtil.Fields;
import org.openmetadata.service.util.RestUtil.PatchResponse;
import org.openmetadata.service.util.RestUtil.PutResponse;

@Isolated
class CrossAssetCsvOptimizationTest {
  @AfterEach
  void cleanUpDeferredSearchScope() {
    SearchRepository.clearSearchWriteDeferred();
  }

  @Test
  void test_databaseServiceRecursiveExportAppendsDirectlyWithSingleFormulaEscape()
      throws Exception {
    final DatabaseService service =
        new DatabaseService()
            .withId(UUID.randomUUID())
            .withName("svc")
            .withFullyQualifiedName("svc");
    final Database database =
        new Database()
            .withId(UUID.randomUUID())
            .withName("db1")
            .withFullyQualifiedName("svc.db1")
            .withDescription("=SUM(A1)");
    final DatabaseRepository databaseRepo = mock(DatabaseRepository.class);

    doAnswer(
            invocation -> {
              final CsvFile target = invocation.getArgument(3);
              final List<String> childRow = new ArrayList<>();
              childRow.add("schema1");
              childRow.add("");
              childRow.add("=HYPERLINK(\"http://x\")");
              for (int i = 3; i < 12; i++) {
                childRow.add("");
              }
              childRow.add(Entity.DATABASE_SCHEMA);
              childRow.add("svc.db1.schema1");
              target.getRecords().add(childRow);
              return null;
            })
        .when(databaseRepo)
        .appendToCsv(eq("svc.db1"), eq("admin"), eq(true), any(CsvFile.class));

    try (MockedStatic<Entity> entityMock = Mockito.mockStatic(Entity.class)) {
      entityMock.when(() -> Entity.getEntityRepository(Entity.DATABASE)).thenReturn(databaseRepo);

      final String csv =
          new DatabaseServiceRepository.DatabaseServiceCsv(service, "admin", true)
              .exportAllCsv(List.of(database), true, null);

      verify(databaseRepo, times(1))
          .appendToCsv(eq("svc.db1"), eq("admin"), eq(true), any(CsvFile.class));
      verify(databaseRepo, never()).exportToCsv(anyString(), anyString(), anyBoolean());
      assertTrue(csv.contains("'=SUM(A1)"), "Database formula cell must be escaped once: " + csv);
      assertTrue(
          csv.contains("'=HYPERLINK(\"\"http://x\"\")"),
          "Child schema formula cell must be escaped once without double-escaping: " + csv);
      assertFalse(csv.contains("''="), "Must never double-escape formula cells: " + csv);
    }
  }

  @Test
  void test_driveServiceRecursiveExportAppendsDirectlyWithoutDoubleParsing() throws Exception {
    final DriveService service =
        new DriveService()
            .withId(UUID.randomUUID())
            .withName("gdrive")
            .withFullyQualifiedName("gdrive");
    final Directory dir =
        new Directory()
            .withId(UUID.randomUUID())
            .withName("reports")
            .withFullyQualifiedName("gdrive.reports")
            .withDescription("=SUM(B1)");
    final DirectoryRepository directoryRepo = mock(DirectoryRepository.class);

    doAnswer(
            invocation -> {
              final CsvFile target = invocation.getArgument(3);
              final List<String> childRow = new ArrayList<>();
              childRow.add("sub");
              childRow.add("");
              childRow.add("=HYPERLINK(\"http://y\")");
              for (int i = 3; i < 14; i++) {
                childRow.add("");
              }
              target.getRecords().add(childRow);
              return null;
            })
        .when(directoryRepo)
        .appendToCsv(eq("gdrive.reports"), eq("admin"), eq(true), any(CsvFile.class));

    try (MockedStatic<Entity> entityMock = Mockito.mockStatic(Entity.class)) {
      entityMock.when(() -> Entity.getEntityRepository(Entity.DIRECTORY)).thenReturn(directoryRepo);

      final String csv =
          new DriveServiceRepository.DriveServiceCsv(service, "admin", true)
              .exportAllCsv(List.of(dir), true, null);

      verify(directoryRepo, times(1))
          .appendToCsv(eq("gdrive.reports"), eq("admin"), eq(true), any(CsvFile.class));
      verify(directoryRepo, never()).exportToCsv(anyString(), anyString(), anyBoolean());
      assertTrue(csv.contains("'=SUM(B1)"), "Directory formula must be escaped once: " + csv);
      assertFalse(csv.contains("''="), "Must never double-escape formula cells: " + csv);
    }
  }

  @Test
  void test_tableCsvSkipsPatchWhenColumnsUnchangedAndPreservesOrdinalPositions() throws Exception {
    final UUID tableId = UUID.randomUUID();
    final Column existingCol =
        new Column()
            .withName("order_id")
            .withFullyQualifiedName("svc.db.s.orders.order_id")
            .withDataType(ColumnDataType.BIGINT)
            .withDataTypeDisplay("bigint")
            .withDescription("Order identifier")
            .withOrdinalPosition(7);
    final Table table =
        new Table()
            .withId(tableId)
            .withName("orders")
            .withFullyQualifiedName("svc.db.s.orders")
            .withColumns(new ArrayList<>(List.of(existingCol)));

    final TableRepository tableRepo = mock(TableRepository.class);
    final SearchRepository searchRepo = mock(SearchRepository.class);

    final String header =
        "column.name*,column.displayName,column.description,column.dataTypeDisplay,column.dataType*,column.arrayDataType,column.dataLength,column.tags,column.glossaryTerms\n";
    final String unchangedCsv = header + "order_id,,Order identifier,bigint,BIGINT,,,,\n";

    try (MockedStatic<Entity> entityMock = Mockito.mockStatic(Entity.class)) {
      entityMock.when(() -> Entity.getEntityRepository(Entity.TABLE)).thenReturn(tableRepo);
      entityMock.when(Entity::getSearchRepository).thenReturn(searchRepo);

      final CsvImportResult unchangedResult =
          new TableRepository.TableCsv(table, "admin").importCsv(unchangedCsv, false);

      assertEquals(
          ApiStatus.SUCCESS,
          unchangedResult.getStatus(),
          "Unexpected abort/failure: "
              + unchangedResult.getAbortReason()
              + " / "
              + unchangedResult.getImportResultsCsv());
      assertEquals(7, table.getColumns().getFirst().getOrdinalPosition());
      verify(tableRepo, never()).patch(any(), any(UUID.class), anyString(), any(JsonPatch.class));

      // Edit existing column AND add a new column -> patch runs, existing stays 7, new gets 8
      when(tableRepo.patch(isNull(), eq(tableId), eq("admin"), any(JsonPatch.class)))
          .thenReturn(new PatchResponse<>(Response.Status.OK, table, EventType.ENTITY_UPDATED));
      final String editedCsv =
          header
              + "order_id,,Updated order identifier,bigint,BIGINT,,,,\n"
              + "created_at,,Creation time,timestamp,TIMESTAMP,,,,\n";

      final CsvImportResult editedResult =
          new TableRepository.TableCsv(table, "admin").importCsv(editedCsv, false);

      assertEquals(ApiStatus.SUCCESS, editedResult.getStatus());
      final ArgumentCaptor<JsonPatch> patchCaptor = ArgumentCaptor.forClass(JsonPatch.class);
      verify(tableRepo, times(1)).patch(isNull(), eq(tableId), eq("admin"), patchCaptor.capture());
      assertFalse(patchCaptor.getValue().toJsonArray().isEmpty());
      assertEquals(7, table.getColumns().get(0).getOrdinalPosition());
      assertEquals(8, table.getColumns().get(1).getOrdinalPosition());
      assertEquals("Updated order identifier", table.getColumns().get(0).getDescription());
    }
  }

  @Test
  void test_userCsvSkipsUnchangedUserAndDefersSearchWriteForEditedUser() throws Exception {
    final UUID teamId = UUID.randomUUID();
    final UUID aliceId = UUID.randomUUID();
    final UUID bobId = UUID.randomUUID();
    final Team engTeam =
        new Team().withId(teamId).withName("Engineering").withFullyQualifiedName("Engineering");
    final EntityReference engRef =
        new EntityReference()
            .withId(teamId)
            .withType(Entity.TEAM)
            .withName("Engineering")
            .withFullyQualifiedName("Engineering");

    final User storedAlice =
        new User()
            .withId(aliceId)
            .withName("alice")
            .withFullyQualifiedName("alice")
            .withDisplayName("Alice")
            .withDescription("Data engineer")
            .withEmail("alice@example.com")
            .withTimezone("UTC")
            .withIsAdmin(false)
            .withTeams(List.of(engRef));
    final User storedBob =
        new User()
            .withId(bobId)
            .withName("bob")
            .withFullyQualifiedName("bob")
            .withDisplayName("Bob")
            .withDescription("Old bio")
            .withEmail("bob@example.com")
            .withTimezone("UTC")
            .withIsAdmin(false)
            .withTeams(List.of(engRef));

    final UserRepository userRepo = mock(UserRepository.class);
    final SearchRepository searchRepo = mock(SearchRepository.class);
    final CollectionDAO collectionDAO = mock(CollectionDAO.class);
    final CollectionDAO.ChangeEventDAO changeEventDAO = mock(CollectionDAO.ChangeEventDAO.class);
    final SubjectContext adminSubject = mock(SubjectContext.class);
    when(adminSubject.isAdmin()).thenReturn(true);
    when(collectionDAO.changeEventDAO()).thenReturn(changeEventDAO);

    when(userRepo.getFields(anyString())).thenReturn(Fields.EMPTY_FIELDS);
    when(userRepo.findMatchForImport(any(User.class)))
        .thenAnswer(
            inv -> {
              User candidate = inv.getArgument(0);
              return "alice".equals(candidate.getName()) ? storedAlice : storedBob;
            });
    when(userRepo.get(isNull(), eq(aliceId), any(Fields.class), eq(Include.ALL), eq(false)))
        .thenReturn(storedAlice);
    when(userRepo.get(isNull(), eq(bobId), any(Fields.class), eq(Include.ALL), eq(false)))
        .thenReturn(storedBob);
    when(userRepo.isUpdateForImport(any(User.class))).thenReturn(true);

    final LiveSearchWrites liveWrites = mock(LiveSearchWrites.class);
    when(searchRepo.getLiveWrites()).thenReturn(liveWrites);
    final AtomicBoolean inlineUserSearchRan = new AtomicBoolean(false);
    when(userRepo.createOrUpdate(isNull(), any(User.class), eq("admin")))
        .thenAnswer(
            inv -> {
              User written = inv.getArgument(1);
              written.setId(bobId);
              assertTrue(SearchRepository.isSearchWriteDeferralActive());
              SearchRepository.deferOrRunSearchWrite(
                  () -> inlineUserSearchRan.set(true),
                  SearchRepository.UPDATE_ENTITY_INDEX_OPERATION,
                  bobId.toString(),
                  written.getFullyQualifiedName(),
                  Entity.USER);
              return new PutResponse<>(Response.Status.OK, written, EventType.ENTITY_UPDATED);
            });

    final String csv =
        "name*,displayName,description,email*,timezone,isAdmin,teams*,Roles\n"
            + "alice,Alice,Data engineer,alice@example.com,UTC,false,Engineering,\n"
            + "bob,Bob,Updated bio,bob@example.com,UTC,false,Engineering,\n";

    try (MockedStatic<Entity> entityMock = Mockito.mockStatic(Entity.class);
        MockedStatic<SubjectContext> subjectMock = Mockito.mockStatic(SubjectContext.class)) {
      entityMock.when(() -> Entity.getEntityRepository(Entity.USER)).thenReturn(userRepo);
      entityMock.when(Entity::getSearchRepository).thenReturn(searchRepo);
      entityMock.when(Entity::getCollectionDAO).thenReturn(collectionDAO);
      entityMock
          .when(
              () ->
                  Entity.getEntityReferenceByName(
                      eq(Entity.TEAM), eq("Engineering"), eq(Include.NON_DELETED)))
          .thenReturn(engRef);
      subjectMock.when(() -> SubjectContext.getSubjectContext("admin")).thenReturn(adminSubject);

      final CsvImportResult result =
          new UserRepository.UserCsv(engTeam, "admin").importCsv(csv, false);

      assertEquals(
          ApiStatus.SUCCESS,
          result.getStatus(),
          "Unexpected abort/failure: "
              + result.getAbortReason()
              + " / "
              + result.getImportResultsCsv());
      assertEquals(2, result.getNumberOfRowsPassed());
      // Only bob (modified) was written; alice (unchanged) was skipped without a DB write.
      verify(userRepo, times(1)).createOrUpdate(isNull(), any(User.class), eq("admin"));
      // Team lookup hit the bounded per-import reference cache across both rows.
      entityMock.verify(
          () ->
              Entity.getEntityReferenceByName(
                  eq(Entity.TEAM), eq("Engineering"), eq(Include.NON_DELETED)),
          times(1));
      // Bob's own search write was folded into the one the import queues.
      assertFalse(inlineUserSearchRan.get());
      verify(liveWrites, times(1)).updateEntityIndexReadAt(any(User.class), anyLong());
    }
  }

  @Test
  void test_testCaseCsvCachesTestDefinitionAcrossRows() throws Exception {
    final TestDefinition def =
        new TestDefinition()
            .withId(UUID.randomUUID())
            .withName("columnValuesToBeNotNull")
            .withFullyQualifiedName("columnValuesToBeNotNull");
    final Table table =
        new Table()
            .withId(UUID.randomUUID())
            .withName("orders")
            .withFullyQualifiedName("svc.db.s.orders");
    final TestCaseRepository testCaseRepo = mock(TestCaseRepository.class);
    final TestDefinitionRepository testDefRepo = mock(TestDefinitionRepository.class);
    final SearchRepository searchRepo = mock(SearchRepository.class);
    final SubjectContext adminSubject = mock(SubjectContext.class);
    when(adminSubject.isAdmin()).thenReturn(true);

    when(testCaseRepo.findByNameOrNull(anyString(), eq(Include.ALL))).thenReturn(null);
    when(testDefRepo.findByNameOrNull(eq("columnValuesToBeNotNull"), eq(Include.NON_DELETED)))
        .thenReturn(def);

    final String csv =
        "name*,displayName,description,testDefinition*,entityFQN*,testSuite,parameterValues,computePassedFailedRowCount,useDynamicAssertion,inspectionQuery,tags,glossaryTerms\n"
            + "tc1,,desc1,columnValuesToBeNotNull,svc.db.s.orders,,,,,,,\n"
            + "tc2,,desc2,columnValuesToBeNotNull,svc.db.s.orders,,,,,,,\n"
            + "tc3,,desc3,columnValuesToBeNotNull,svc.db.s.orders,,,,,,,\n";

    try (MockedStatic<Entity> entityMock = Mockito.mockStatic(Entity.class);
        MockedStatic<SubjectContext> subjectMock = Mockito.mockStatic(SubjectContext.class)) {
      entityMock.when(() -> Entity.getEntityRepository(Entity.TEST_CASE)).thenReturn(testCaseRepo);
      entityMock
          .when(() -> Entity.getEntityRepository(Entity.TEST_DEFINITION))
          .thenReturn(testDefRepo);
      entityMock.when(Entity::getSearchRepository).thenReturn(searchRepo);
      entityMock
          .when(
              () ->
                  Entity.getEntityByName(
                      eq(Entity.TABLE),
                      eq("svc.db.s.orders"),
                      anyString(),
                      eq(Include.NON_DELETED)))
          .thenReturn(table);
      subjectMock.when(() -> SubjectContext.getSubjectContext("admin")).thenReturn(adminSubject);

      final CsvImportResult result =
          new TestCaseRepository.TestCaseCsv("admin", null).importCsv(csv, true);

      assertEquals(
          ApiStatus.SUCCESS,
          result.getStatus(),
          "Unexpected abort/failure: "
              + result.getAbortReason()
              + " / "
              + result.getImportResultsCsv());
      assertEquals(3, result.getNumberOfRowsPassed());
      verify(testDefRepo, times(1))
          .findByNameOrNull(eq("columnValuesToBeNotNull"), eq(Include.NON_DELETED));
    }
  }
}
