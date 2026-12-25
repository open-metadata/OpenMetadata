package org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.runApp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.BiConsumer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.app.App;
import org.openmetadata.schema.entity.app.AppExtension.ExtensionType;
import org.openmetadata.schema.entity.app.AppRunRecord;
import org.openmetadata.schema.entity.app.AppType;
import org.openmetadata.schema.entity.applications.configuration.internal.DataAssetsConfig;
import org.openmetadata.schema.entity.applications.configuration.internal.DataInsightsAppConfig;
import org.openmetadata.schema.entity.applications.configuration.internal.ModuleConfiguration;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.apps.scheduler.AppAlreadyRunningException;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.createAndRunIngestionPipeline.RunIngestionPipelineImpl;
import org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.wait.NodeRun;
import org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.wait.RunPort.Start;
import org.openmetadata.service.jdbi3.AppRepository;

/** Data Insights, an internal app: which app runs, how it starts, and how its run went. */
class RunAppImplTest {
  private static final String APP_NAME = "DataInsightsApplication";
  private static final DatabaseService SERVICE = new DatabaseService().withName("warehouse");

  private final AppRepository repository = mock(AppRepository.class);
  private final List<Map<String, Object>> triggered = new ArrayList<>();
  private BiConsumer<App, Map<String, Object>> trigger = (app, config) -> triggered.add(config);
  private final App app =
      new App()
          .withName(APP_NAME)
          .withAppType(AppType.Internal)
          .withAppConfiguration(
              new DataInsightsAppConfig()
                  .withModuleConfiguration(
                      new ModuleConfiguration()
                          .withDataAssets(new DataAssetsConfig().withRetention(7))));

  @BeforeEach
  void setUp() {
    when(repository.getByName(any(), eq(APP_NAME), any())).thenReturn(app);
  }

  @Test
  void onlyAnInstalledDataInsightsAppRuns() {
    String otherApp = "SearchIndexingApplication";
    when(repository.getByName(any(), eq(otherApp), any()))
        .thenReturn(new App().withName(otherApp).withAppType(AppType.Internal));
    when(repository.getByName(any(), eq("Missing"), any()))
        .thenThrow(EntityNotFoundException.byMessage("not installed"));

    assertEquals(Optional.of(app), apps().findRunnableApp(APP_NAME));
    assertEquals(Optional.empty(), apps().findRunnableApp(otherApp));
    assertEquals(Optional.empty(), apps().findRunnableApp("Missing"));
  }

  @Test
  void anInternalAppStartsForTheServiceAlone() {
    assertEquals(Start.STARTED, apps().start(app, SERVICE, mock(NodeRun.class)));

    DataInsightsAppConfig config =
        JsonUtils.convertValue(triggered.getFirst(), DataInsightsAppConfig.class);
    assertEquals(
        "warehouse",
        config.getModuleConfiguration().getDataAssets().getServiceFilter().getServiceName());
    assertEquals(false, config.getModuleConfiguration().getAppAnalytics().getEnabled());
  }

  @Test
  void anAppStillRunningForSomeoneElseIsNotStartedYet() {
    trigger =
        (running, config) -> {
          throw new AppAlreadyRunningException();
        };

    assertEquals(Start.NOT_YET, apps().start(app, SERVICE, mock(NodeRun.class)));
  }

  @Test
  void aRunThatEndedWellIsASuccess() {
    givenTheLatestRun(appRun(AppRunRecord.Status.SUCCESS));
    assertEquals(Optional.of(true), outcome());

    givenTheLatestRun(appRun(AppRunRecord.Status.COMPLETED));
    assertEquals(Optional.of(true), outcome());
  }

  @Test
  void aRunThatFailedIsAFailure() {
    givenTheLatestRun(appRun(AppRunRecord.Status.FAILED));

    assertEquals(Optional.of(false), outcome());
  }

  @Test
  void aRunWithNoExecutionTimeOrNoRecordYetIsStillGoing() {
    givenTheLatestRun(new AppRunRecord().withStatus(AppRunRecord.Status.RUNNING));
    assertEquals(Optional.empty(), outcome());

    givenRuns(List.of());
    assertEquals(Optional.empty(), outcome());
  }

  /**
   * The app runs once at a time, so the run this node started is the first one recorded since it
   * started it: a later run another node started once it ended is never read as this node's.
   */
  @Test
  void aCheckReadsTheFirstRunSinceTheNodeStartedItsRun() {
    givenTheLatestRun(appRun(AppRunRecord.Status.SUCCESS));

    apps().outcome(app, mock(NodeRun.class), 1_000L, 60_000L);

    verify(repository)
        .listAppExtensionInWindowByName(
            app, 1_000L, Long.MAX_VALUE, 1, 0, AppRunRecord.class, ExtensionType.STATUS);
  }

  @Test
  void aFailedRunReadFailsTheCheck() {
    when(repository.listAppExtensionInWindowByName(
            any(), anyLong(), anyLong(), anyInt(), anyInt(), eq(AppRunRecord.class), any()))
        .thenThrow(new IllegalStateException("connection lost"));

    assertThrows(IllegalStateException.class, this::outcome);
  }

  private RunAppImpl apps() {
    return new RunAppImpl(repository, trigger, mock(RunIngestionPipelineImpl.class));
  }

  private Optional<Boolean> outcome() {
    return apps().outcome(app, mock(NodeRun.class), System.currentTimeMillis(), 60_000L);
  }

  private void givenTheLatestRun(AppRunRecord appRunRecord) {
    givenRuns(List.of(appRunRecord));
  }

  private void givenRuns(List<AppRunRecord> runs) {
    when(repository.listAppExtensionInWindowByName(
            any(), anyLong(), anyLong(), anyInt(), anyInt(), eq(AppRunRecord.class), any()))
        .thenReturn(runs);
  }

  private static AppRunRecord appRun(AppRunRecord.Status status) {
    return new AppRunRecord().withStatus(status).withExecutionTime(1L);
  }
}
