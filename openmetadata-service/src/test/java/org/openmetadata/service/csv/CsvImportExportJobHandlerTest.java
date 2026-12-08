package org.openmetadata.service.csv;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;
import org.openmetadata.csv.CsvImportProgressCallback;
import org.openmetadata.schema.entity.data.Metric;
import org.openmetadata.schema.jobs.BackgroundJob;
import org.openmetadata.schema.type.ApiStatus;
import org.openmetadata.schema.type.csv.CsvImportResult;
import org.openmetadata.service.Entity;
import org.openmetadata.service.config.CsvImportExportConfiguration;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.jobs.BackgroundJobException;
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
    // The upload reaches the runner as a file, as the real manager writes it from the payload
    // store.
    doAnswer(
            invocation -> {
              Files.writeString(invocation.getArgument(1, Path.class), "name*\nmetric\n");
              return null;
            })
        .when(jobs)
        .copyImportCsvTo(any(), any());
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
      CsvImportExportJobHandler handler = new CsvImportExportJobHandler(jobs, user -> false);
      if (fails) {
        assertThrows(BackgroundJobException.class, () -> handler.runJob(job));
      } else {
        handler.runJob(job);
      }
      assertNull(ImpersonationContext.getImpersonatedBy());
    }
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void anImportReadsTheTargetsExportOnlyWhenItsImporterPassedTheExportCheck(boolean passed)
      throws IOException {
    CsvAsyncJobManager jobs = mock(CsvAsyncJobManager.class);
    doAnswer(
            invocation -> {
              Files.writeString(invocation.getArgument(1, Path.class), "name*\nmetric\n");
              return null;
            })
        .when(jobs)
        .copyImportCsvTo(any(), any());
    CollectionDAO dao = mock(CollectionDAO.class, RETURNS_DEEP_STUBS);
    when(dao.userDAO().findEntityByName(anyString()))
        .thenThrow(new EntityNotFoundException("No websocket recipient"));
    @SuppressWarnings("unchecked")
    EntityRepository<Metric> repository = mock(EntityRepository.class);
    when(repository.exportToCsv("anchor", "editor", false)).thenReturn("name*\r\nmetric\r\n");
    when(repository.importFromCsv(
            anyString(),
            anyString(),
            anyBoolean(),
            anyString(),
            anyBoolean(),
            any(CsvImportProgressCallback.class)))
        .thenReturn(new CsvImportResult().withNumberOfRowsProcessed(1));
    Map<String, Object> args = new HashMap<>();
    args.put("operation", "IMPORT");
    args.put("entityType", Entity.METRIC);
    args.put("targetFqn", "anchor");
    args.put("dryRun", true);
    // Decided when the job was queued; a job queued without it reads no export either.
    if (passed) {
      args.put("readsCurrentState", true);
    }
    BackgroundJob job = new BackgroundJob().withId(2L).withCreatedBy("editor").withJobArgs(args);
    try (MockedStatic<Entity> entities = mockStatic(Entity.class)) {
      entities.when(Entity::getCollectionDAO).thenReturn(dao);
      entities.when(() -> Entity.getEntityRepository(Entity.METRIC)).thenReturn(repository);
      new CsvImportExportJobHandler(jobs, user -> false).runJob(job);
    }

    verify(repository, times(passed ? 1 : 0)).exportToCsv("anchor", "editor", false);
  }

  @Test
  void anImportJobRefusesAFileTheCatalogFillsPastTheUploadLimit() throws IOException {
    // One column uploaded, 97 bytes with CRLF line ends, so re-encoding alone keeps its rows
    // under the limit; the export fills each row with a long description, which takes it past.
    StringBuilder export = new StringBuilder("name*,description\r\n");
    StringBuilder upload = new StringBuilder("name*\r\n");
    for (int i = 0; i < 20; i++) {
      export.append("m").append(i).append(",\"A metric's description, long enough to fill\"\r\n");
      upload.append("m").append(i).append("\r\n");
    }
    CsvAsyncJobManager jobs = mock(CsvAsyncJobManager.class);
    doAnswer(
            invocation -> {
              Files.writeString(invocation.getArgument(1, Path.class), upload.toString());
              return null;
            })
        .when(jobs)
        .copyImportCsvTo(any(), any());
    CollectionDAO dao = mock(CollectionDAO.class, RETURNS_DEEP_STUBS);
    when(dao.userDAO().findEntityByName(anyString()))
        .thenThrow(new EntityNotFoundException("No websocket recipient"));
    @SuppressWarnings("unchecked")
    EntityRepository<Metric> repository = mock(EntityRepository.class);
    when(repository.exportToCsv("anchor", "editor", false)).thenReturn(export.toString());
    when(repository.getCsvKeyHeaders(false)).thenReturn(List.of("name"));
    Map<String, Object> args = new HashMap<>();
    args.put("operation", "IMPORT");
    args.put("entityType", Entity.METRIC);
    args.put("targetFqn", "anchor");
    args.put("dryRun", true);
    args.put("readsCurrentState", true);
    BackgroundJob job = new BackgroundJob().withId(3L).withCreatedBy("editor").withJobArgs(args);
    CsvImportExportConfiguration limited = new CsvImportExportConfiguration();
    limited.setMaxImportBytes(upload.length());
    CsvAsyncJobManager.configure(limited);
    try (MockedStatic<Entity> entities = mockStatic(Entity.class)) {
      entities.when(Entity::getCollectionDAO).thenReturn(dao);
      entities.when(() -> Entity.getEntityRepository(Entity.METRIC)).thenReturn(repository);
      new CsvImportExportJobHandler(jobs, user -> true).runJob(job);
    } finally {
      CsvAsyncJobManager.configure(new CsvImportExportConfiguration());
    }

    ArgumentCaptor<CsvImportResult> result = ArgumentCaptor.forClass(CsvImportResult.class);
    verify(jobs).completeImportJob(eq("3"), result.capture(), anyString());
    assertEquals(ApiStatus.ABORTED, result.getValue().getStatus());
    assertTrue(
        result.getValue().getAbortReason().contains("Filled with the catalog's values"),
        result.getValue().getAbortReason());
    verify(repository, times(0))
        .importFromCsv(
            anyString(),
            anyString(),
            anyBoolean(),
            anyString(),
            anyBoolean(),
            any(CsvImportProgressCallback.class));
  }

  @Test
  void aBurstOfRowsChecksTheJobForCancellationOnceASecondPerCallback() {
    CsvAsyncJobManager jobs = mock(CsvAsyncJobManager.class);
    long[] now = {0};
    CsvImportExportJobHandler handler =
        new CsvImportExportJobHandler(jobs, user -> false, () -> now[0]);
    BackgroundJob job = new BackgroundJob();
    job.setId(7L);
    job.setCreatedBy("admin");
    org.openmetadata.csv.CsvImportProgressCallback importCallback =
        handler.importProgressCallback(job);
    org.openmetadata.csv.CsvExportProgressCallback exportCallback =
        handler.exportProgressCallback(job);

    for (int row = 0; row < 1_000; row++) {
      importCallback.checkpoint();
      exportCallback.checkpoint();
    }
    // Each callback checks at once, then at most once a second: one read each, not 1,000.
    verify(jobs, times(2)).checkpoint("7");

    now[0] += ThrottledCheckpoint.INTERVAL.toNanos();
    importCallback.checkpoint();
    exportCallback.checkpoint();
    verify(jobs, times(4)).checkpoint("7");
  }
}
