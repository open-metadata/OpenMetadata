package org.openmetadata.service.csv;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;
import org.openmetadata.csv.CsvImportProgressCallback;
import org.openmetadata.schema.entity.data.Metric;
import org.openmetadata.schema.jobs.BackgroundJob;
import org.openmetadata.schema.type.ApiStatus;
import org.openmetadata.schema.type.csv.CsvImportResult;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.jobs.BackgroundJobException;
import org.openmetadata.service.jobs.JobDAO;
import org.openmetadata.service.security.ImpersonationContext;

class CsvImportExportJobHandlerTest {
  @AfterEach
  void clearContext() {
    ImpersonationContext.clear();
  }

  static Stream<Arguments> importActors() {
    return Stream.of(
        Arguments.of("bot", false),
        Arguments.of("bot", true),
        Arguments.of(null, false),
        Arguments.of(null, true));
  }

  @ParameterizedTest
  @MethodSource("importActors")
  void importReplacesWorkerAttributionAndClearsItOnEveryExit(String bot, boolean fails)
      throws IOException {
    CsvAsyncJobManager jobs = mock(CsvAsyncJobManager.class);
    CollectionDAO dao = mock(CollectionDAO.class, RETURNS_DEEP_STUBS);
    when(dao.userDAO().findEntityByName(anyString()))
        .thenThrow(new EntityNotFoundException("No websocket recipient"));
    @SuppressWarnings("unchecked")
    EntityRepository<Metric> repository = mock(EntityRepository.class);
    when(repository.importFromCsv(
            anyString(),
            anyString(),
            anyBoolean(),
            anyString(),
            anyBoolean(),
            any(CsvImportProgressCallback.class)))
        .thenAnswer(
            invocation -> {
              assertEquals(bot, ImpersonationContext.getImpersonatedBy());
              if (fails) {
                throw new IOException("Import failed");
              }
              return new CsvImportResult().withNumberOfRowsProcessed(1);
            });
    Map<String, Object> args = new HashMap<>();
    args.put("operation", "IMPORT");
    args.put("entityType", Entity.METRIC);
    args.put("targetFqn", "anchor");
    args.put("csv", "name*\nmetric\n");
    args.put("impersonatedBy", bot);
    BackgroundJob job = new BackgroundJob().withId(1L).withCreatedBy("editor").withJobArgs(args);
    try (MockedStatic<Entity> entities = mockStatic(Entity.class)) {
      entities.when(Entity::getCollectionDAO).thenReturn(dao);
      entities.when(() -> Entity.getEntityRepository(Entity.METRIC)).thenReturn(repository);
      ImpersonationContext.setImpersonatedBy("previous-job");
      CsvImportExportJobHandler handler = new CsvImportExportJobHandler(jobs);
      if (fails) {
        assertThrows(BackgroundJobException.class, () -> handler.runJob(job));
      } else {
        handler.runJob(job);
      }
      assertNull(ImpersonationContext.getImpersonatedBy());
    }
  }

  @Test
  void importThrottlesProgressDatabaseWritesAcrossSmallBatches() throws IOException {
    CsvAsyncJobManager jobs = mock(CsvAsyncJobManager.class);
    CollectionDAO dao = mock(CollectionDAO.class, RETURNS_DEEP_STUBS);
    when(dao.userDAO().findEntityByName(anyString()))
        .thenThrow(new EntityNotFoundException("No websocket recipient"));
    @SuppressWarnings("unchecked")
    EntityRepository<Metric> repository = mock(EntityRepository.class);
    when(repository.importFromCsv(
            anyString(),
            anyString(),
            anyBoolean(),
            anyString(),
            anyBoolean(),
            any(CsvImportProgressCallback.class)))
        .thenAnswer(
            invocation -> {
              CsvImportProgressCallback callback = invocation.getArgument(5);
              for (int batch = 1; batch <= 10; batch++) {
                callback.onProgress(batch * 100, 1000, batch, "batch " + batch);
              }
              return new CsvImportResult().withNumberOfRowsProcessed(1000);
            });
    Map<String, Object> args = new HashMap<>();
    args.put("operation", "IMPORT");
    args.put("entityType", Entity.METRIC);
    args.put("targetFqn", "anchor");
    args.put("csv", "name*\nmetric\n");
    BackgroundJob job = new BackgroundJob().withId(42L).withCreatedBy("editor").withJobArgs(args);
    try (MockedStatic<Entity> entities = mockStatic(Entity.class)) {
      entities.when(Entity::getCollectionDAO).thenReturn(dao);
      entities.when(() -> Entity.getEntityRepository(Entity.METRIC)).thenReturn(repository);
      new CsvImportExportJobHandler(jobs).runJob(job);
      // 10 rapid 100-row batches throttle down to 3 writes: batch 1 (100), batch 6 (600), final
      // (1000).
      verify(jobs, times(3)).updateProgress(eq("42"), anyInt(), eq(1000), anyString());
    }
  }

  @Test
  void completeImportJobCompressesLargeResultsAndRoundTripsCleanly() {
    JobDAO jobDao = mock(JobDAO.class);
    CsvAsyncJobManager.initialize(jobDao);
    String largeCsv = "status,details,name\n" + "success,Entity updated,row\n".repeat(4000);
    CsvImportResult largeResult =
        new CsvImportResult()
            .withStatus(ApiStatus.SUCCESS)
            .withNumberOfRowsProcessed(4000)
            .withNumberOfRowsPassed(4000)
            .withImportResultsCsv(largeCsv);

    CsvAsyncJobManager.getInstance().completeImportJob("77", largeResult, "Import completed.");

    ArgumentCaptor<String> storedPayload = ArgumentCaptor.forClass(String.class);
    verify(jobDao)
        .completeJob(
            eq(77L),
            eq("COMPLETED"),
            storedPayload.capture(),
            eq("Import completed."),
            eq(4000),
            eq(4000),
            anyLong(),
            anyLong());
    assertTrue(CsvExportPayload.isCompressed(storedPayload.getValue()));
    assertTrue(storedPayload.getValue().length() < largeCsv.length() / 5);

    when(jobDao.findCsvJobResultById(77L)).thenReturn(storedPayload.getValue());
    CsvImportResult decoded = CsvAsyncJobManager.getInstance().getImportResult("77");
    assertNotNull(decoded);
    assertEquals(ApiStatus.SUCCESS, decoded.getStatus());
    assertEquals(4000, decoded.getNumberOfRowsProcessed());
    assertEquals(largeCsv, decoded.getImportResultsCsv());
  }
}
