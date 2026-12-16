package org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.runApp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.openmetadata.schema.entity.app.App;
import org.openmetadata.schema.entity.app.AppExtension;
import org.openmetadata.schema.entity.app.AppRunRecord;
import org.openmetadata.schema.entity.app.AppType;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.AppException;
import org.openmetadata.service.jdbi3.AppRepository;

/** One check of an internal app's run: its latest run record since the start decides. */
class RunAppImplTest {
  private static final String APP_NAME = "DataInsightsApplication";
  private static final long TIMEOUT_MILLIS = 60_000;

  private final AppRepository repository = mock(AppRepository.class);
  private final App app = new App().withName(APP_NAME).withAppType(AppType.Internal);
  private MockedStatic<Entity> entity;

  @BeforeEach
  void setUp() {
    entity = mockStatic(Entity.class);
    entity.when(() -> Entity.getEntityRepository(Entity.APPLICATION)).thenReturn(repository);
    when(repository.getByName(any(), eq(APP_NAME), any())).thenReturn(app);
  }

  @AfterEach
  void tearDown() {
    entity.close();
  }

  @Test
  void anAppThisNodeDoesNotRunEndsTheNodeWithSuccessWithoutWaiting() {
    String otherApp = "SearchIndexingApplication";
    when(repository.getByName(any(), eq(otherApp), any()))
        .thenReturn(new App().withName(otherApp).withAppType(AppType.Internal));

    assertEquals(Optional.of(true), new RunAppImpl().start(null, otherApp, true, null));
  }

  @Test
  void aRunThatEndedWellIsASuccess() {
    givenTheLatestRun(appRun(AppRunRecord.Status.SUCCESS));
    assertEquals(Optional.of(true), checkNow());

    givenTheLatestRun(appRun(AppRunRecord.Status.COMPLETED));
    assertEquals(Optional.of(true), checkNow());
  }

  @Test
  void aRunThatFailedIsAFailure() {
    givenTheLatestRun(appRun(AppRunRecord.Status.FAILED));

    assertEquals(Optional.of(false), checkNow());
  }

  @Test
  void aRunWithNoExecutionTimeOrNoRecordYetIsStillGoing() {
    givenTheLatestRun(new AppRunRecord().withStatus(AppRunRecord.Status.RUNNING));
    assertEquals(Optional.empty(), checkNow());

    when(repository.getLatestAppRunsAfterStartTime(any(), anyLong()))
        .thenThrow(AppException.byExtension(AppExtension.ExtensionType.STATUS));
    assertEquals(Optional.empty(), checkNow());
  }

  @Test
  void aRunStillGoingPastTheTimeoutIsAFailure() {
    givenTheLatestRun(null);
    long startedBeforeTheTimeout = System.currentTimeMillis() - TIMEOUT_MILLIS - 1;

    assertEquals(
        Optional.of(false),
        new RunAppImpl().check(APP_NAME, startedBeforeTheTimeout, TIMEOUT_MILLIS));
  }

  @Test
  void aFailedRunReadFailsTheCheck() {
    when(repository.getLatestAppRunsAfterStartTime(any(), anyLong()))
        .thenThrow(new IllegalStateException("connection lost"));

    assertThrows(IllegalStateException.class, this::checkNow);
  }

  private void givenTheLatestRun(AppRunRecord appRunRecord) {
    when(repository.getLatestAppRunsAfterStartTime(any(), anyLong())).thenReturn(appRunRecord);
  }

  private Optional<Boolean> checkNow() {
    return new RunAppImpl().check(APP_NAME, System.currentTimeMillis(), TIMEOUT_MILLIS);
  }

  private static AppRunRecord appRun(AppRunRecord.Status status) {
    return new AppRunRecord().withStatus(status).withExecutionTime(1L);
  }
}
